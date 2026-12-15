package io.shipcheck.backend.http;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.LogCapture;
import io.shipcheck.backend.support.TestSupportResource;
import jakarta.inject.Inject;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What an unexpected failure leaves in the log: the classes, the SQLState and the name of the constraint, and
 * never a message, because a message can quote a path of an analyzed file or a row of the database
 * ({@code SECURITY.md}, "Analyzed inputs"; {@code docs/api.md}, "Untrusted text").
 */
@QuarkusTest
@Tag("functional")
class FailureLogTest {

    @Inject
    DataSource dataSource;

    @Test
    void givenACheckViolationWhoseRowHoldsAPath_whenItIsLogged_thenTheLogNamesTheConstraintAndNeverThePath() {
        try (LogCapture log = new LogCapture()) {
            Response response = authed().get("/api/v1/_test/db-check-violation");

            Errors.assertError(response, 500, "server.internal", Map.of());
            assertFalse(response.asString().contains("secret-path-marker"));
            assertTrue(log.contains("Unexpected failure while handling a request"), "the failure is logged");
            assertTrue(log.contains("io.shipcheck.backend.db.DatabaseException"), log.lines().toString());
            assertTrue(log.contains("SQLState 23514, constraint artifact_size_not_negative"), log.lines().toString());
            assertFalse(log.contains("secret-path-marker"), "no path in the log: " + log.linesWith("secret-path-marker"));
            assertFalse(log.contains("Failing row"), "the row of the database is not logged");
            assertFalse(log.contains(TestSupportResource.PATH_MARKER));
        }
    }

    @Test
    void givenAUniqueViolationWhoseKeyHoldsAPath_whenItIsLogged_thenTheLogNamesTheIndexAndNeverThePath() {
        Fixtures fixtures = new Fixtures(dataSource);
        fixtures.reset();
        UUID project = fixtures.project("Starfall", "2026-12-15T14:03:22.418Z");
        UUID run = fixtures.run(project, "queued", "2026-12-15T14:04:00.000Z");
        fixtures.artifact(run, TestSupportResource.PATH_MARKER, 1);

        try (LogCapture log = new LogCapture()) {
            Response response = authed().get("/api/v1/_test/db-unique-violation/" + run);

            Errors.assertError(response, 500, "server.internal", Map.of());
            assertTrue(log.contains("SQLState 23505, constraint artifact_path_once"), log.lines().toString());
            assertFalse(log.contains("secret-path-marker"), "no path in the log: " + log.linesWith("secret-path-marker"));
            assertFalse(log.contains("already exists"), "the detail of the driver is not logged");
        } finally {
            fixtures.reset();
        }
    }

    @Test
    void givenAnExceptionWhoseMessageQuotesAFile_whenItIsLogged_thenTheLogHasTheClassAndThePlaceButNotTheMessage() {
        try (LogCapture log = new LogCapture()) {
            Response response = authed().get("/api/v1/_test/boom");

            Errors.assertError(response, 500, "server.internal", Map.of());
            assertTrue(log.contains("Unexpected failure while handling a request: java.lang.IllegalStateException"), log.lines().toString());
            assertTrue(log.contains("TestSupportResource.boom"), "the place of the failure is logged");
            assertFalse(log.contains(TestSupportResource.SECRET), "the message is not logged");
        }
    }
}
