package io.shipcheck.backend.support;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The tests fail closed (F4): the database of an application that a test starts, and the one a fixture or a test
 * route writes to, is a test database or the unreachable one of the no-database profile, and nothing else.
 */
@Tag("unit")
class TestDatabasesTest {

    private static final String DEVELOPMENT = "jdbc:postgresql://postgres:5432/shipcheck";

    @Test
    void givenJdbcUrls_whenTheNameIsTaken_thenItIsWhatFollowsTheLastSlashWithoutTheParameters() {
        assertEquals("shipcheck", TestDatabases.nameOf(DEVELOPMENT));
        assertEquals("shipcheck_it_0a1b", TestDatabases.nameOf("jdbc:postgresql://postgres:5432/shipcheck_it_0a1b?user=x&password=secret"));
        assertEquals("", TestDatabases.nameOf("jdbc:postgresql://postgres:5432/"));
        assertEquals("shipcheck", TestDatabases.nameOf("jdbc:postgresql://postgres:5432/shipcheck?x=/shipcheck_it_a"));
        assertNull(TestDatabases.nameOf("jdbc:postgresql:?x=/y"), "the slash of a parameter is not one of the URL");
        assertNull(TestDatabases.nameOf("no-slash"));
        assertNull(TestDatabases.nameOf(null));
    }

    @Test
    void givenTheUrlsOfTheTests_whenChecked_thenOnlyTestDatabasesAndTheUnreachableOneAreAccepted() {
        assertDoesNotThrow(() -> TestDatabases.requireTestUrl("jdbc:postgresql://postgres:5432/shipcheck_it_0a1b2c3d4e5f"));
        assertDoesNotThrow(() -> TestDatabases.requireTestUrl(TestDatabases.UNREACHABLE_URL));

        for (String url : List.of(
                DEVELOPMENT,
                "jdbc:postgresql://postgres:5432/postgres",
                "jdbc:postgresql://postgres:5432/",
                "jdbc:postgresql://127.0.0.1:1/shipcheck",
                // only the exact URL of the no-database profile is accepted, not any database of that name
                "jdbc:postgresql://postgres:5432/shipcheck_unreachable",
                "jdbc:postgresql://127.0.0.1:1/shipcheck_unreachable?x=1",
                // a slash inside a parameter is not the start of the database name (the database is "shipcheck")
                "jdbc:postgresql://postgres:5432/shipcheck?x=/shipcheck_it_a",
                "jdbc:postgresql://postgres:5432/shipcheck?options=/shipcheck_it_0a1b2c3d4e5f",
                "no-slash")) {
            IllegalStateException refused = assertThrows(IllegalStateException.class, () -> TestDatabases.requireTestUrl(url), url);

            assertTrue(refused.getMessage().contains("refusing to run the tests"), refused.getMessage());
        }
        assertThrows(IllegalStateException.class, () -> TestDatabases.requireTestUrl(null));
    }

    @Test
    void givenAUrlWithCredentials_whenItIsRefused_thenTheMessageNamesTheDatabaseAndNothingElse() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> TestDatabases.requireTestUrl("jdbc:postgresql://postgres:5432/shipcheck?user=app&password=hunter2-marker"));

        assertTrue(refused.getMessage().contains("'shipcheck'"), refused.getMessage());
        assertFalse(refused.getMessage().contains("hunter2-marker"), refused.getMessage());
        assertFalse(refused.getMessage().contains("user=app"), refused.getMessage());
    }

    @Test
    void givenTheGuardOfTheStart_whenTheConfiguredDatabaseIsNotATestDatabase_thenTheStartIsRefusedAndNothingIsRemembered() {
        TestDatabaseGuard guard = new TestDatabaseGuard();
        guard.url = DEVELOPMENT;

        assertThrows(IllegalStateException.class, () -> guard.onStart(null));

        assertNull(guard.checkedDatabase());
    }

    @Test
    void givenTheGuardOfTheStart_whenTheConfiguredDatabaseIsATestDatabaseOrTheUnreachableOne_thenItIsAcceptedAndRemembered() {
        TestDatabaseGuard guard = new TestDatabaseGuard();
        guard.url = "jdbc:postgresql://postgres:5432/shipcheck_it_0a1b2c3d4e5f";
        guard.onStart(null);
        assertEquals("shipcheck_it_0a1b2c3d4e5f", guard.checkedDatabase());

        TestDatabaseGuard unreachable = new TestDatabaseGuard();
        unreachable.url = TestDatabases.UNREACHABLE_URL;
        unreachable.onStart(null);
        assertEquals("shipcheck_unreachable", unreachable.checkedDatabase());
    }
}
