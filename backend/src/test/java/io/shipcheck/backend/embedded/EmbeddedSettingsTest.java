package io.shipcheck.backend.embedded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.startup.ConfigIssue;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("unit")
class EmbeddedSettingsTest {

    private static final Path CWD = Path.of("/opt/shipcheck/backend").toAbsolutePath();

    private static EmbeddedSettings.Result read(Map<String, String> env, Map<String, String> properties) {
        return EmbeddedSettings.read(env::get, properties::get, CWD);
    }

    @Test
    void givenADataFolderAndNoBinaryProperty_whenRead_thenTheBinariesAreThoseOfTheDefaultLayoutBelowTheWorkingDirectory() {
        EmbeddedSettings.Result result = read(Map.of("SHIPCHECK_DATA_DIR", "/home/u/.local/share/ShipCheck/data"), Map.of());

        assertTrue(result.valid());
        EmbeddedSettings settings = result.settings();
        assertEquals(Path.of("/home/u/.local/share/ShipCheck/data"), settings.dataDir());
        assertEquals(CWD.resolve("postgres/bin"), settings.binDir());
    }

    @Test
    void givenTheBinaryProperty_whenRead_thenItIsTheFolderOfTheBinaries() {
        EmbeddedSettings settings = read(
                        Map.of("SHIPCHECK_DATA_DIR", "/data"), Map.of("shipcheck.pg.bin-dir", "/usr/lib/postgresql/19/bin"))
                .settings();

        assertEquals(Path.of("/usr/lib/postgresql/19/bin"), settings.binDir());
    }

    @Test
    void givenARelativeBinaryProperty_whenRead_thenItIsRelativeToTheWorkingDirectory() {
        EmbeddedSettings settings = read(Map.of("SHIPCHECK_DATA_DIR", "/data"), Map.of("shipcheck.pg.bin-dir", "pg/../pg19/bin"))
                .settings();

        assertEquals(CWD.resolve("pg19/bin"), settings.binDir());
    }

    @Test
    void givenTheDataFolder_whenTheLayoutIsAsked_thenEverythingOfTheDatabaseIsBelowPostgres() {
        EmbeddedSettings settings = read(Map.of("SHIPCHECK_DATA_DIR", "/data"), Map.of()).settings();

        assertEquals(Path.of("/data/postgres"), settings.postgresDir());
        assertEquals(Path.of("/data/postgres/data"), settings.clusterDir());
        assertEquals(Path.of("/data/postgres/data.new"), settings.newClusterDir());
        assertEquals(Path.of("/data/postgres/password"), settings.passwordFile());
        assertEquals(Path.of("/data/postgres/postgres.log"), settings.logFile());
        assertEquals(Path.of("/data/postgres/tool.out"), settings.toolOutput());
        assertEquals(Path.of("/data/postgres/data/postmaster.pid"), settings.pidFile());
        assertEquals(Path.of("/data/postgres/data/shipcheck.conf"), settings.configFile());
        assertTrue(settings.tool("pg_ctl").startsWith(settings.binDir()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "relative/data", "data", "./data"})
    void givenNoUsableDataFolder_whenRead_thenItIsAnIssueThatNamesTheVariableAndNotTheValue(String raw) {
        EmbeddedSettings.Result result = read(Map.of("SHIPCHECK_DATA_DIR", raw), Map.of());

        assertFalse(result.valid());
        assertNull(result.settings());
        assertEquals(1, result.issues().size());
        assertEquals("SHIPCHECK_DATA_DIR", result.issues().get(0).variable());
        assertFalse(result.issues().get(0).describe().contains("relative"));
    }

    @Test
    void givenNoDataFolderAtAll_whenRead_thenItIsRequired() {
        EmbeddedSettings.Result result = read(Map.of(), Map.of());

        assertEquals(List.of(new ConfigIssue("SHIPCHECK_DATA_DIR", "is required in the desktop profile")), result.issues());
    }

    @Test
    void givenAPathWithANulCharacter_whenRead_thenItIsNotAValidPath() {
        EmbeddedSettings.Result result = read(Map.of("SHIPCHECK_DATA_DIR", "/data/\u0000x"), Map.of("shipcheck.pg.bin-dir", "a\u0000b"));

        assertEquals(
                List.of(
                        new ConfigIssue("SHIPCHECK_DATA_DIR", "must be a valid path"),
                        new ConfigIssue("shipcheck.pg.bin-dir", "must be a valid path")),
                result.issues());
    }

    @Test
    void givenADataFolderWithDotDotSegments_whenRead_thenItIsNormalized() {
        EmbeddedSettings settings = read(Map.of("SHIPCHECK_DATA_DIR", "/a/b/../data"), Map.of()).settings();

        assertEquals(Path.of("/a/data"), settings.dataDir());
    }

    @Test
    void givenTheDesktopProfile_whenTheFoldersAreConfigured_thenTheWorkFolderAndTheKeyStoreDeriveFromTheDataFolder() throws java.io.IOException {
        java.util.Properties properties = new java.util.Properties();
        try (java.io.InputStream in = EmbeddedSettingsTest.class.getResourceAsStream("/application.properties")) {
            properties.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        }

        // no fifth environment variable (DECISIONS.md #23): the one data folder drives all three
        assertEquals("${SHIPCHECK_DATA_DIR}/work", properties.getProperty("%desktop.shipcheck.work-dir"));
        assertEquals("${SHIPCHECK_DATA_DIR:${user.home}/.shipcheck}/secrets", properties.getProperty("shipcheck.secrets-dir"));
        assertEquals(Path.of("/data/postgres"), read(Map.of("SHIPCHECK_DATA_DIR", "/data"), Map.of()).settings().postgresDir());
    }
}
