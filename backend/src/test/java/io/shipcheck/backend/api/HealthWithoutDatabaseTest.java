package io.shipcheck.backend.api;

import static io.shipcheck.backend.support.Api.authed;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.TestDatabases;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The backend with a database that cannot be reached: it still serves, and health says DOWN (503)
 * without a stack trace, a connection string or a password anywhere (docs/api.md, GET /health).
 */
@QuarkusTest
@TestProfile(HealthWithoutDatabaseTest.NoDatabase.class)
@Tag("functional")
class HealthWithoutDatabaseTest {

    /** Nothing listens on port 1 of the loopback interface: the connection is refused at once. */
    public static class NoDatabase implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "quarkus.datasource.jdbc.url", TestDatabases.UNREACHABLE_URL,
                    "quarkus.flyway.migrate-at-start", "false");
        }

        /** The global test database would be created for nothing (and its URL competes with the override). */
        @Override
        public boolean disableGlobalTestResources() {
            return true;
        }
    }

    private final List<String> lines = new CopyOnWriteArrayList<>();

    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord record) {
            StringWriter text = new StringWriter();
            text.append(record.getMessage() == null ? "" : record.getMessage());
            if (record.getParameters() != null) {
                for (Object parameter : record.getParameters()) {
                    text.append(' ').append(String.valueOf(parameter));
                }
            }
            if (record.getThrown() != null) {
                record.getThrown().printStackTrace(new PrintWriter(text, true));
            }
            lines.add(text.toString());
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    };

    @BeforeEach
    void attach() {
        Logger.getLogger("").addHandler(capture);
    }

    @AfterEach
    void detach() {
        Logger.getLogger("").removeHandler(capture);
    }

    @Test
    void givenADatabaseThatCannotBeReached_whenHealthIsRequested_thenItIs503DownAndTheLogHoldsNoSecret() {
        authed().get("/api/v1/health").then()
                .statusCode(503)
                .contentType("application/json")
                .header("Cache-Control", "no-store")
                .body("status", equalTo("DOWN"))
                .body("checks.database", equalTo("DOWN"))
                .body("size()", equalTo(2));

        assertTrue(lines.stream().anyMatch(line -> line.contains("Database check failed")), "the failure is logged");
        // The scan must not pass vacuously: without a password to look for, the test fails instead of skipping.
        Optional<String> configured = ConfigProvider.getConfig().getOptionalValue("quarkus.datasource.password", String.class);
        assertTrue(configured.isPresent(), "the test needs QUARKUS_DATASOURCE_PASSWORD (Compose sets it from POSTGRES_PASSWORD)");
        String password = configured.get();
        assertTrue(password.length() > 3, "the password is long enough to be searched for");
        assertFalse(lines.stream().anyMatch(line -> line.contains(password)), "the password is never logged");
        assertFalse(lines.stream().anyMatch(line -> line.contains("jdbc:postgresql")), "the connection string is never logged");
    }

    @Test
    void givenADatabaseThatCannotBeReached_whenVersionIsRequested_thenTheBackendStillAnswers() {
        authed().get("/api/v1/version").then().statusCode(200).body("apiVersion", equalTo("0.3.0"));
    }

    @Test
    void givenADatabaseThatCannotBeReached_whenModulesAreListed_thenTheyAreAnsweredFromTheRegistryAndStartupWasNotStopped() {
        authed().get("/api/v1/modules").then()
                .statusCode(200)
                .body("items.id", org.hamcrest.Matchers.hasItems("core", "build_integrity"))
                .body("items.find { it.id == 'core' }.state", equalTo("ready"))
                .body("items.find { it.id == 'core' }.findingCodes.size()", equalTo(7))
                .body("items.find { it.id == 'build_integrity' }.state", equalTo("ready"))
                .body("items.find { it.id == 'build_integrity' }.findingCodes.size()", equalTo(13));
    }

    @Test
    void givenADatabaseThatCannotBeReached_whenTheReadSideIsCalled_thenItIs500ServerInternalWithoutAnyDetail() {
        String id = "018f0000-0000-7000-8000-000000000001";

        for (var response : List.of(
                authed().get("/api/v1/projects"),
                authed().get("/api/v1/projects/" + id),
                authed().get("/api/v1/projects/" + id + "/runs"),
                authed().get("/api/v1/runs/" + id),
                authed().get("/api/v1/runs/" + id + "/findings"),
                authed().get("/api/v1/runs/" + id + "/artifacts"),
                authed().delete("/api/v1/runs/" + id),
                authed().delete("/api/v1/projects/" + id),
                authed().contentType("application/json").body("{\"name\":\"x\"}").post("/api/v1/projects"))) {
            Errors.assertError(response, 500, "server.internal", Map.of());
            assertFalse(response.asString().contains("jdbc"));
            assertFalse(response.asString().contains("127.0.0.1"));
        }
        assertFalse(lines.stream().anyMatch(line -> line.contains("jdbc:postgresql")), "the connection string is never logged");
    }

    @Test
    void givenADatabaseThatCannotBeReached_whenTheQueryIsInvalid_thenItIsStill400BecauseTheQueryComesFirst() {
        Errors.assertError(authed().get("/api/v1/projects?limit=0"), 400, "validation.failed");
    }
}
