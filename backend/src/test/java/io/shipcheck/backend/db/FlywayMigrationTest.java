package io.shipcheck.backend.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.support.ThrowawayDatabase;
import java.sql.SQLException;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The migrations against a real PostgreSQL (the Compose service), in a throwaway database that is
 * created and dropped by the test, so the development database is never touched.
 */
@Tag("integration")
class FlywayMigrationTest {

    @Test
    void givenAnEmptyDatabase_whenMigrated_thenTheBaselineIsRecordedAndARepeatChangesNothing() throws SQLException {
        try (ThrowawayDatabase db = ThrowawayDatabase.createEmpty()) {
            Flyway flyway = db.flyway();

            MigrateResult first = flyway.migrate();
            MigrateResult second = flyway.migrate();

            assertTrue(first.success);
            assertTrue(first.migrationsExecuted >= 1, "the baseline runs on an empty database");
            assertEquals(0, second.migrationsExecuted, "a second run applies nothing");
            assertEquals("1", flyway.info().applied()[0].getVersion().getVersion());
            assertEquals(MigrationState.SUCCESS, flyway.info().applied()[0].getState());
            flyway.validate();
            assertEquals(first.migrationsExecuted, db.count("SELECT count(*) FROM flyway_schema_history WHERE success"));
        }
    }

    @Test
    void givenAnEmptyDatabase_whenCreated_thenItIsUtf8AndNamedAsATestDatabase() throws SQLException {
        try (ThrowawayDatabase db = ThrowawayDatabase.createEmpty()) {
            assertTrue(db.name().startsWith(ThrowawayDatabase.PREFIX), db.name());
            assertEquals(
                    "UTF8",
                    db.scalar("SELECT pg_encoding_to_char(encoding) FROM pg_database WHERE datname = current_database()"));
            assertEquals(db.name(), db.scalar("SELECT current_database()"));
        }
    }
}
