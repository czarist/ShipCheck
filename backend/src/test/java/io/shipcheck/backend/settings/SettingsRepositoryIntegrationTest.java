package io.shipcheck.backend.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.support.ThrowawayDatabase;
import java.sql.SQLException;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;

/** V3 (the settings table) and its repository against a real PostgreSQL: the defaults of a fresh install, the checks, the round trip. */
@Tag("integration")
class SettingsRepositoryIntegrationTest {

    private static final String RESET =
            "UPDATE settings SET language = 'en', ai_enabled = false, ai_base_url = NULL, ai_model = NULL,"
                    + " ai_api_key_configured = false";
    private static final Instant NOW = Instant.parse("2026-12-15T14:03:22.418Z");

    private static ThrowawayDatabase db;
    private SettingsRepository repository;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    @BeforeEach
    void aFreshInstall() throws SQLException {
        db.execute(RESET);
        repository = new SettingsRepository(db.transactions());
    }

    private void rejectsCheck(String sql, String constraint) {
        PSQLException e = (PSQLException) assertThrows(SQLException.class, () -> db.execute(sql), sql);
        assertEquals("23514", e.getSQLState(), sql + " -> " + e.getMessage());
        assertEquals(constraint, e.getServerErrorMessage().getConstraint(), sql);
    }

    // ---- the migration ---------------------------------------------------------------------------

    @Test
    void givenTheMigration_whenTheTableIsRead_thenThereIsOneRowWithTheDefaultsOfAFreshInstall() throws SQLException {
        assertEquals(1, db.count("SELECT count(*) FROM settings"));
        assertEquals("en", db.scalar("SELECT language FROM settings WHERE id = 1"));
        assertEquals(0, db.count("SELECT count(*) FROM settings WHERE ai_enabled OR ai_api_key_configured OR ai_base_url IS NOT NULL OR ai_model IS NOT NULL"));
    }

    @Test
    void givenTheTable_whenAnotherRowOrABrokenValueIsWritten_thenTheTableRefusesIt() throws SQLException {
        PSQLException second = (PSQLException) assertThrows(SQLException.class, () -> db.execute(
                "INSERT INTO settings (id, language, ai_enabled, ai_api_key_configured, updated_at) VALUES (2, 'en', false, false, now())"));
        assertEquals("23514", second.getSQLState());
        assertEquals("settings_single_row", second.getServerErrorMessage().getConstraint());
        assertThrows(SQLException.class, () -> db.execute(
                "INSERT INTO settings (id, language, ai_enabled, ai_api_key_configured, updated_at) VALUES (1, 'en', false, false, now())"));

        rejectsCheck("UPDATE settings SET language = 'pt_BR'", "settings_language_format");
        rejectsCheck("UPDATE settings SET language = 'e'", "settings_language_format");
        rejectsCheck("UPDATE settings SET language = 'en-" + "a".repeat(40) + "'", "settings_language_format");
        rejectsCheck("UPDATE settings SET ai_base_url = ''", "settings_base_url_length");
        rejectsCheck("UPDATE settings SET ai_base_url = 'https://x/" + "a".repeat(2048) + "'", "settings_base_url_length");
        rejectsCheck("UPDATE settings SET ai_model = ''", "settings_model_length");
        rejectsCheck("UPDATE settings SET ai_model = '" + "m".repeat(201) + "'", "settings_model_length");
        db.execute("UPDATE settings SET ai_model = '" + "m".repeat(200) + "'");
    }

    @Test
    void givenTheTable_whenAiIsEnabledWithoutEverythingItNeeds_thenTheTableRefusesIt() throws SQLException {
        rejectsCheck("UPDATE settings SET ai_enabled = true", "settings_ai_complete_when_enabled");
        rejectsCheck(
                "UPDATE settings SET ai_enabled = true, ai_base_url = 'https://a.example/v1', ai_model = 'm'",
                "settings_ai_complete_when_enabled");
        rejectsCheck(
                "UPDATE settings SET ai_enabled = true, ai_base_url = 'https://a.example/v1', ai_api_key_configured = true",
                "settings_ai_complete_when_enabled");
        db.execute("UPDATE settings SET ai_enabled = true, ai_base_url = 'https://a.example/v1', ai_model = 'm', ai_api_key_configured = true");
        rejectsCheck("UPDATE settings SET ai_api_key_configured = false", "settings_ai_complete_when_enabled");
    }

    // ---- the repository --------------------------------------------------------------------------

    @Test
    void givenAFreshInstall_whenLoaded_thenTheDefaultsAreReturned() {
        assertEquals(Settings.defaults(), repository.load());
    }

    @Test
    void givenSettings_whenSavedAndLoaded_thenTheyComeBackAsTheyWentIn() {
        Settings configured = new Settings("pt-BR", new Settings.Ai(true, "https://api.example.com/v1", "glm-4.6", true));

        repository.save(configured, NOW);

        assertEquals(configured, repository.load());
        assertEquals(configured, new SettingsRepository(db.transactions()).load());
    }

    @Test
    void givenConfiguredSettings_whenTheMembersAreClearedAndSaved_thenTheNullsAreStored() throws SQLException {
        repository.save(new Settings("en", new Settings.Ai(true, "https://a.example/v1", "m", true)), NOW);

        repository.save(new Settings("en", new Settings.Ai(false, null, null, false)), NOW);

        assertEquals(Settings.defaults(), repository.load());
        assertEquals(1, db.count("SELECT count(*) FROM settings WHERE ai_base_url IS NULL AND ai_model IS NULL"));
    }

    @Test
    void givenASave_whenItIsMade_thenTheTimeOfTheChangeIsKeptAtMillisecondPrecision() throws SQLException {
        repository.save(Settings.defaults(), NOW);

        assertEquals("2026-12-15 14:03:22.418", db.scalar("SELECT to_char(updated_at AT TIME ZONE 'UTC', 'YYYY-MM-DD HH24:MI:SS.MS') FROM settings"));
    }

    @Test
    void givenSettingsThatBreakARule_whenSaved_thenTheDatabaseRefusesAndTheRowIsUnchanged() {
        Settings before = repository.load();

        assertThrows(
                io.shipcheck.backend.db.DatabaseException.class,
                () -> repository.save(new Settings("en", new Settings.Ai(true, null, null, false)), NOW));

        assertEquals(before, repository.load());
    }

    @Test
    void givenNoSettingsRow_whenLoadedOrSaved_thenItIsAnErrorNamingTheProblem() throws SQLException {
        db.execute("DELETE FROM settings");
        try {
            assertEquals("the settings row is missing", assertThrows(IllegalStateException.class, repository::load).getMessage());
            assertTrue(assertThrows(IllegalStateException.class, () -> repository.save(Settings.defaults(), NOW))
                    .getMessage()
                    .contains("missing"));
        } finally {
            db.execute("INSERT INTO settings (id, language, ai_enabled, ai_api_key_configured, updated_at) VALUES (1, 'en', false, false, now())");
        }
    }
}
