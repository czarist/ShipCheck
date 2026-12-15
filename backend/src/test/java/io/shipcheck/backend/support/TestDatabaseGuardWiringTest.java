package io.shipcheck.backend.support;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The guard really runs at the start of a {@code @QuarkusTest} and has seen a test database. */
@QuarkusTest
@Tag("functional")
class TestDatabaseGuardWiringTest {

    @Inject
    TestDatabaseGuard guard;

    @Test
    void givenAnApplicationOfTheTests_whenItHasStarted_thenTheGuardCheckedItsTestDatabase() {
        String checked = guard.checkedDatabase();

        assertNotNull(checked, "the guard did not run at the start");
        assertTrue(checked.startsWith(ThrowawayDatabase.PREFIX), checked);
    }
}
