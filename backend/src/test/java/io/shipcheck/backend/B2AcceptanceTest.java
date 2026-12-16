package io.shipcheck.backend;

import static io.restassured.RestAssured.given;
import static io.shipcheck.backend.support.Api.authed;
import static io.shipcheck.backend.support.Api.token;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.support.Errors;
import jakarta.inject.Inject;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * B2: Quarkus base, health checks, DB connection, migrations. The criteria that go through HTTP; the
 * ones about the process (exit code 78, loopback bind, JSON log, stop) are in {@code B2AcceptanceIT}.
 */
@QuarkusTest
@Tag("acceptance")
class B2AcceptanceTest {

    @Inject
    Flyway flyway;

    @Test
    void givenAConfiguredBackendAndADatabase_whenItStarts_thenTheMigrationsAreAppliedAndHealthIsUp() {
        assertTrue(flyway.info().applied().length >= 1, "the baseline migration ran at start");
        assertEquals(MigrationState.SUCCESS, flyway.info().applied()[0].getState());

        authed().get("/api/v1/health").then()
                .statusCode(200)
                .header("Cache-Control", "no-store")
                .body("status", equalTo("UP"))
                .body("checks.database", equalTo("UP"));
    }

    @Test
    void givenTheBackend_whenTheVersionIsAsked_thenTheApplicationAndContractVersionsAreAnswered() {
        authed().get("/api/v1/version").then()
                .statusCode(200)
                .body("version", matchesPattern("\\d+\\.\\d+\\.\\d+\\.\\d+"))
                .body("apiVersion", equalTo("0.4.0"));
    }

    @Test
    void givenARequestWithoutTheSessionToken_whenAnyEndpointIsCalled_thenItIsRefusedWithAChallenge() {
        Response response = given().get("/api/v1/health");

        Errors.assertError(response, 401, "auth.token_missing", Map.of());
        assertEquals("Bearer", response.header("WWW-Authenticate"));
    }

    @Test
    void givenAForeignHostHeader_whenAnyEndpointIsCalled_thenItIsRefusedBeforeTheToken() {
        Errors.assertError(
                given().header("Host", "evil.example").get("/api/v1/health"), 403, "request.host_not_allowed", Map.of());
        Errors.assertError(
                authed().header("Host", "evil.example").get("/api/v1/health"), 403, "request.host_not_allowed", Map.of());
    }

    @Test
    void givenTheConfiguredDevServerOrigin_whenAPreflightIsSent_thenItIsAnsweredWithoutAToken() {
        given().header("Origin", "http://localhost:4200")
                .header("Access-Control-Request-Method", "PATCH")
                .options("/api/v1/health")
                .then()
                .statusCode(204)
                .header("Access-Control-Allow-Origin", "http://localhost:4200")
                .header("Access-Control-Allow-Methods", "GET, POST, PATCH, DELETE, OPTIONS")
                .header("Access-Control-Allow-Headers", "Authorization, Content-Type");
    }

    @Test
    void givenTheDesktopAppOrigin_whenAPreflightIsSent_thenItIsAnsweredWithoutAToken() {
        given().header("Origin", "app://shipcheck")
                .header("Access-Control-Request-Method", "PATCH")
                .options("/api/v1/health")
                .then()
                .statusCode(204)
                .header("Access-Control-Allow-Origin", "app://shipcheck");
    }

    @Test
    void givenAForeignOrigin_whenAPreflightIsSent_thenItIsRefusedWithNoCorsHeaders() {
        given().header("Origin", "http://evil.example")
                .header("Access-Control-Request-Method", "GET")
                .options("/api/v1/health")
                .then()
                .statusCode(403)
                .header("Access-Control-Allow-Origin", nullValue());
    }

    @Test
    void givenTheFrameworkEndpoints_whenAskedOutsideTheDevProfile_thenTheyDoNotExist() {
        Errors.assertError(authed().get("/q/health"), 404, "resource.not_found", Map.of());
        Errors.assertError(authed().get("/q/openapi"), 404, "resource.not_found", Map.of());
        Errors.assertError(authed().get("/q/dev-ui"), 404, "resource.not_found", Map.of());
    }

    @Test
    void givenAnyFailure_whenTheBackendAnswers_thenTheBodyHasACodeAndParamsAndNoText() {
        Response response = authed().get("/api/v1/nothing");

        Errors.assertError(response, 404, "resource.not_found", Map.of());
        assertFalse(response.asString().contains(token()));
    }
}
