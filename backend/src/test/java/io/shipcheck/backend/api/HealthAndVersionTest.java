package io.shipcheck.backend.api;

import static io.shipcheck.backend.support.Api.authed;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.matchesPattern;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.db.JdbcDatabaseProbe;
import io.shipcheck.backend.support.Errors;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@QuarkusTest
@Tag("functional")
class HealthAndVersionTest {

    @Test
    void givenARunningDatabase_whenHealthIsRequested_thenItIsUpWithTheDatabaseCheck() {
        authed().when().get("/api/v1/health").then()
                .statusCode(200)
                .contentType("application/json")
                .header("Cache-Control", "no-store")
                .body("status", equalTo("UP"))
                .body("checks.database", equalTo("UP"))
                .body("size()", equalTo(2))
                .body("checks.size()", equalTo(1));
    }

    @Test
    void givenADatabaseThatIsDown_whenHealthIsRequested_thenItIs503WithTheSameBodyShape() {
        QuarkusMock.installMockForType(
                new JdbcDatabaseProbe(null) {
                    @Override
                    public boolean isUp() {
                        return false;
                    }
                },
                JdbcDatabaseProbe.class);

        authed().when().get("/api/v1/health").then()
                .statusCode(503)
                .contentType("application/json")
                .header("Cache-Control", "no-store")
                .body("status", equalTo("DOWN"))
                .body("checks.database", equalTo("DOWN"))
                .body("size()", equalTo(2));
    }

    @Test
    void givenNoToken_whenHealthIsRequested_thenItIs401TokenMissing() {
        Response response = io.restassured.RestAssured.given().when().get("/api/v1/health");

        Errors.assertError(response, 401, "auth.token_missing", Map.of());
        assertEquals("Bearer", response.header("WWW-Authenticate"));
    }

    @Test
    void givenTheTokenOfTheSession_whenVersionIsRequested_thenTheApplicationAndContractVersionsAreReturned() {
        authed().when().get("/api/v1/version").then()
                .statusCode(200)
                .contentType("application/json")
                .header("Cache-Control", "no-store")
                .body("version", matchesPattern("\\d+\\.\\d+\\.\\d+\\.\\d+"))
                .body("apiVersion", equalTo("0.2.0"))
                .body("size()", equalTo(2));
    }

    @Test
    void givenAClientThatAcceptsOnlyHtml_whenVersionIsRequested_thenTheAnswerIsStillJson() {
        authed().header("Accept", "text/html").when().get("/api/v1/version").then()
                .statusCode(200)
                .contentType("application/json");
    }
}
