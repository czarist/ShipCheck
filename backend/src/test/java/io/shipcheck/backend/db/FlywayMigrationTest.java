package io.shipcheck.backend.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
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
        Config config = ConfigProvider.getConfig();
        String adminUrl = config.getValue("quarkus.datasource.jdbc.url", String.class);
        String user = config.getValue("quarkus.datasource.username", String.class);
        String password = config.getValue("quarkus.datasource.password", String.class);
        byte[] random = new byte[6];
        new SecureRandom().nextBytes(random);
        String name = "shipcheck_it_" + HexFormat.of().formatHex(random);
        String url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + name;

        try (Connection admin = DriverManager.getConnection(adminUrl, user, password);
                Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
            try {
                Flyway flyway = Flyway.configure()
                        .dataSource(url, user, password)
                        .locations("classpath:db/migration")
                        .load();

                MigrateResult first = flyway.migrate();
                MigrateResult second = flyway.migrate();

                assertTrue(first.success);
                assertTrue(first.migrationsExecuted >= 1, "the baseline runs on an empty database");
                assertEquals(0, second.migrationsExecuted, "a second run applies nothing");
                assertEquals("1", flyway.info().applied()[0].getVersion().getVersion());
                assertEquals(MigrationState.SUCCESS, flyway.info().applied()[0].getState());
                flyway.validate();
                assertHistoryRows(url, user, password, first.migrationsExecuted);
            } finally {
                statement.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
            }
        }
    }

    private static void assertHistoryRows(String url, String user, String password, int expected) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, user, password);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT count(*) FROM flyway_schema_history WHERE success")) {
            assertTrue(rows.next());
            assertEquals(expected, rows.getInt(1));
        }
    }
}
