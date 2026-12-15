package io.shipcheck.backend.startup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class SettingsProducerTest {

    @Test
    void givenValidVariables_whenBuilt_thenTheSettingsCarryThem() {
        Map<String, String> environment = Map.of(
                "SHIPCHECK_SESSION_TOKEN", EnvironmentValidatorTest.TOKEN,
                "SHIPCHECK_ALLOWED_ORIGINS", "app://shipcheck",
                "SHIPCHECK_ALLOWED_HOSTS", "backend");

        RuntimeSettings settings = SettingsProducer.settings(environment::get, List.of("dev"));

        assertEquals(EnvironmentValidatorTest.TOKEN, settings.sessionToken());
        assertEquals(List.of("app://shipcheck"), settings.allowedOrigins());
        assertEquals(List.of("backend"), settings.allowedHosts());
    }

    @Test
    void givenNoToken_whenBuilt_thenStartupFailsWithAMessageThatNamesTheVariable() {
        IllegalStateException e = assertThrows(
                IllegalStateException.class, () -> SettingsProducer.settings(Map.<String, String>of()::get, List.of("dev")));

        assertTrue(e.getMessage().contains("SHIPCHECK_SESSION_TOKEN: is required"));
    }

    @Test
    void givenAnInvalidToken_whenBuilt_thenTheFailureNeverContainsIt() {
        Map<String, String> environment = Map.of("SHIPCHECK_SESSION_TOKEN", "secret-but-too-short");

        IllegalStateException e =
                assertThrows(IllegalStateException.class, () -> SettingsProducer.settings(environment::get, List.of("dev")));

        assertFalse(e.getMessage().contains("secret-but-too-short"));
    }

    @Test
    void givenExtraHostsOutsideDev_whenBuilt_thenTheyAreIgnored() {
        Map<String, String> environment = Map.of(
                "SHIPCHECK_SESSION_TOKEN", EnvironmentValidatorTest.TOKEN,
                "SHIPCHECK_PORT", "49152",
                "SHIPCHECK_ALLOWED_ORIGINS", "app://shipcheck",
                "SHIPCHECK_ALLOWED_HOSTS", "backend");

        assertEquals(List.of(), SettingsProducer.settings(environment::get, List.of("desktop")).allowedHosts());
    }

    @Test
    void givenTheProcessEnvironment_whenAVariableIsRead_thenOnlyTheEnvironmentAnswers() {
        String name = "SHIPCHECK_B2_NOT_AN_ENVIRONMENT_VARIABLE";
        System.setProperty(name, "from-a-system-property");
        try {
            ProcessEnvironment environment = new ProcessEnvironment();

            assertNull(environment.get(name), "a system property is not the environment");
            assertEquals(System.getenv("PATH"), environment.get("PATH"));
        } finally {
            System.clearProperty(name);
        }
    }
}
