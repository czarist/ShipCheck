package io.shipcheck.backend.support;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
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
            assertTrue(refused.getMessage().contains("refusing to empty"), refused.getMessage());
        }
    }

    @Tag("integration")
    @Test
    void givenADatabaseThatIsNotNamedLikeATestDatabase_whenResetIsCalled_thenItRefusesAndTheRowsStay() throws SQLException {
        try (ThrowawayDatabase standIn = ThrowawayDatabase.createEmpty("shipcheck_dev_stand_in_")) {
            standIn.flyway().migrate();
            Fixtures fixtures = standIn.fixtures();
            fixtures.project("Starfall", "2026-12-15T14:03:22.418Z");

            IllegalStateException refused = assertThrows(IllegalStateException.class, fixtures::reset);

            assertTrue(refused.getMessage().contains(standIn.name()), refused.getMessage());
            assertEquals(1, standIn.count("SELECT count(*) FROM project"), "nothing was deleted");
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
