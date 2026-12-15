package io.shipcheck.backend.api;

import static io.restassured.RestAssured.given;
import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code GET /runs/{runId}/modules/{moduleId}/result} (docs/api.md): the examples of the contract served byte for byte
 * from what is stored, and the order of the checks (run, module id, in progress, nothing to show).
 */
@QuarkusTest
@Tag("functional")
class ModuleResultApiTest {

    private static final String PROJECT = "018f0000-0000-7000-8000-000000000001";
    private static final String RUN = "019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f";
    private static final String PATH = "/api/v1/runs/" + RUN + "/modules/build_integrity/result";
    private static final String OPERATION = "/runs/{runId}/modules/{moduleId}/result";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Inject
    DataSource dataSource;

    Fixtures fixtures;

    @BeforeEach
    void emptyModel() {
        fixtures = new Fixtures(dataSource);
        fixtures.reset();
    }

    private void run(String runStatus) {
        fixtures.project(UUID.fromString(PROJECT), "Starfall", "2026-12-15T14:03:22.418Z");
        fixtures.run(UUID.fromString(RUN), UUID.fromString(PROJECT), runStatus, "2026-12-15T14:04:00.000Z");
    }

    private void module(String moduleStatus, JsonNode document) {
        fixtures.runModule(UUID.fromString(RUN), 0, "build_integrity", moduleStatus);
        if (document != null) {
            fixtures.execute(
                    "INSERT INTO module_result (run_id, module_id, schema, document) VALUES (?, 'build_integrity', 'build_integrity.summary/1', ?::jsonb)",
                    UUID.fromString(RUN),
                    JSON.writeValueAsString(document));
        }
    }

    private static JsonNode example(String name) {
        return Contract.operationExample(OPERATION, "get", "200", name);
    }

    private static RequestSpecification raw() {
        return authed().urlEncodingEnabled(false);
    }

    // ---- what is served -----------------------------------------------------------------------------

    @Test
    void givenEachExampleOfTheContract_whenItsDocumentIsStored_thenTheAnswerIsTheExampleExactly() {
        for (String name : List.of("brokenBuild", "invalidManifest", "noManifest")) {
            fixtures.reset();
            run("completed");
            JsonNode example = example(name);
            module("completed", example.get("document"));

            Response response = authed().get(PATH);

            Contract.assertIsExample(response, example, "ModuleResult");
            assertEquals("no-store", response.header("Cache-Control"), name);
        }
    }

    @Test
    void givenARunStillBeingProcessed_whenTheModuleAlreadyCompleted_thenItsDocumentIsServed() {
        run("running");
        module("completed", example("noManifest").get("document"));

        assertEquals(200, authed().get(PATH).statusCode());
    }

    // ---- what is not served ---------------------------------------------------------------------------

    @Test
    void givenARunThatDoesNotExistOrIsNotAnId_whenTheResultIsAsked_thenTheRunIsNotFound() {
        Errors.assertError(authed().get(PATH), 404, "run.not_found", Map.of());
        Errors.assertError(raw().get("/api/v1/runs/not-an-id/modules/build_integrity/result"), 404, "run.not_found", Map.of());
        Errors.assertError(raw().get("/api/v1/runs/" + RUN.toUpperCase() + "/modules/build_integrity/result"), 404, "run.not_found", Map.of());
    }

    @Test
    void givenARunThatExists_whenTheModuleIdIsNotAModuleId_thenTheModuleRunIsNotFound() {
        run("completed");

        for (String bad : List.of("UPPER", "a-b", "1abc", "a".repeat(41), "%62uild_integrity", "build%20integrity")) {
            Errors.assertError(raw().get("/api/v1/runs/" + RUN + "/modules/" + bad + "/result"), 404, "module_run.not_found", Map.of());
        }
    }

    @Test
    void givenAModuleThatTookNoPart_whenTheResultIsAskedOfAnEndedRun_thenItIsNotFoundAndWhileTheRunIsActiveItIsInProgress() {
        run("completed");
        Errors.assertError(authed().get(PATH), 404, "module_run.not_found", Map.of());
        Errors.assertError(authed().get("/api/v1/runs/" + RUN + "/modules/nope/result"), 404, "module_run.not_found", Map.of());

        fixtures.reset();
        run("queued");
        Errors.assertError(authed().get(PATH), 409, "module_run.in_progress", Map.of());

        fixtures.reset();
        run("running");
        Errors.assertError(authed().get(PATH), 409, "module_run.in_progress", Map.of());
    }

    @Test
    void givenAModuleThatIsRunning_whenTheResultIsAsked_thenItIsInProgress() {
        run("running");
        module("running", null);

        Errors.assertError(authed().get(PATH), 409, "module_run.in_progress", Map.of());
    }

    @Test
    void givenAModuleThatFailedWasSkippedOrPutNothing_whenTheResultIsAsked_thenThereIsNothingToShow() {
        for (String status : List.of("failed", "skipped", "completed")) {
            fixtures.reset();
            run("completed");
            module(status, null);

            Errors.assertError(authed().get(PATH), 404, "module_run.not_found", Map.of());
        }
    }

    // ---- the door -------------------------------------------------------------------------------------

    @Test
    void givenAnyOtherMethod_whenTheResultIsAsked_thenTheAnswerIs405WithGetAllowed() {
        run("completed");
        module("completed", example("noManifest").get("document"));

        for (String method : List.of("POST", "PUT", "DELETE", "PATCH")) {
            Response response = authed().request(method, PATH);

            Errors.assertError(response, 405, "method.not_allowed");
            assertEquals("GET", response.header("Allow"), method);
        }
    }

    @Test
    void givenNoToken_whenTheResultIsAsked_thenItIsRefusedAndNothingIsLeaked() {
        run("completed");
        module("completed", example("noManifest").get("document"));

        Response response = given().get(PATH);

        assertEquals(401, response.statusCode());
        assertFalse(response.asString().contains("manifestState"));
    }
}
