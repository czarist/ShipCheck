package io.shipcheck.backend.support;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.db.DatabaseException;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@link Fixtures#reset()} deletes every project, so it must never run against a database that is not a test
 * database: the development backend of the same Compose PostgreSQL keeps its data in {@code ${POSTGRES_DB}}.
 */
class FixturesGuardTest {

    @Tag("unit")
    @Test
    void givenTheNamesOfDatabases_whenChecked_thenOnlyThoseOfTheTestsAreAccepted() {
        assertDoesNotThrow(() -> Fixtures.requireTestDatabase("shipcheck_it_0a1b2c3d4e5f"));
        assertDoesNotThrow(() -> Fixtures.requireTestDatabase("shipcheck_it_"));

        for (String name : new String[] {"shipcheck", "postgres", "Shipcheck_it_x", "shipcheck_it", "x_shipcheck_it_x", "", null}) {
            IllegalStateException refused = assertThrows(IllegalStateException.class, () -> Fixtures.requireTestDatabase(name), String.valueOf(name));
            assertTrue(refused.getMessage().contains("refusing to use database"), refused.getMessage());
        }
    }

    /**
     * The development database stands in as a database that is not named like a test database: every method that
     * deletes or inserts refuses, not only reset(), and the rows that were there stay.
     */
    @Tag("integration")
    @Test
    void givenADatabaseThatIsNotNamedLikeATestDatabase_whenAFixtureWritesOrResets_thenItRefusesAndTheRowsStay() throws SQLException {
        try (ThrowawayDatabase standIn = ThrowawayDatabase.createEmpty("shipcheck_dev_stand_in_")) {
            standIn.flyway().migrate();
            standIn.execute("INSERT INTO project (id, name, created_at) VALUES ('018f0000-0000-7000-8000-000000000001', 'Starfall', now())");
            Fixtures fixtures = standIn.fixtures();
            UUID run = UUID.fromString("018f0000-0000-7000-8000-000000000002");

            for (Runnable write : List.<Runnable>of(
                    fixtures::reset,
                    () -> fixtures.project("Intruder", "2026-12-15T14:03:22.418Z"),
                    () -> fixtures.module("intruder", "0.1.0"),
                    () -> fixtures.artifacts(run, 3),
                    () -> fixtures.artifact(run, "a.txt", 1),
                    () -> fixtures.execute("DELETE FROM project"))) {
                IllegalStateException refused = assertThrows(IllegalStateException.class, write::run);

                assertTrue(refused.getMessage().contains(standIn.name()), refused.getMessage());
            }
            assertEquals(1, standIn.count("SELECT count(*) FROM project"), "nothing was deleted or added");
            assertEquals(0, standIn.count("SELECT count(*) FROM module"));
            assertEquals(0, standIn.count("SELECT count(*) FROM artifact"));
        }
    }

    @Tag("integration")
    @Test
    void givenAnotherDatabaseThanTheTestOnes_whenTheTestRoutesRunTheirInserts_thenTheyRefuseAndNothingIsWritten() throws SQLException {
        try (ThrowawayDatabase standIn = ThrowawayDatabase.createEmpty("shipcheck_dev_stand_in_")) {
            standIn.flyway().migrate();
            TestSupportResource routes = new TestSupportResource();
            routes.transactions = standIn.transactions();

            IllegalStateException refused = assertThrows(IllegalStateException.class, routes::dbCheckViolation);

            assertTrue(refused.getMessage().contains(standIn.name()), refused.getMessage());
            assertThrows(IllegalStateException.class, () -> routes.dbUniqueViolation("018f0000-0000-7000-8000-000000000002"));
            assertEquals(0, standIn.count("SELECT count(*) FROM artifact"));
        }
    }

    @Tag("integration")
    @Test
    void givenATestDatabase_whenTheTestRoutesRunTheirInserts_thenTheDatabaseAnswersAsBefore() throws SQLException {
        try (ThrowawayDatabase db = ThrowawayDatabase.create()) {
            TestSupportResource routes = new TestSupportResource();
            routes.transactions = db.transactions();

            DatabaseException failure = assertThrows(DatabaseException.class, routes::dbCheckViolation);

            assertEquals("artifact_size_not_negative", failure.constraint());
        }
    }

    @Tag("integration")
    @Test
    void givenATestDatabase_whenResetIsCalled_thenTheModelIsEmptied() throws SQLException {
        try (ThrowawayDatabase db = ThrowawayDatabase.create()) {
            db.fixtures().project("Starfall", "2026-12-15T14:03:22.418Z");

            db.fixtures().reset();

            assertEquals(0, db.count("SELECT count(*) FROM project"));
        }
    }
}
