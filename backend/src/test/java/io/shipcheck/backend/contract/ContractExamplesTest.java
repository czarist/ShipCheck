package io.shipcheck.backend.contract;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.PendingContract;
import jakarta.inject.Inject;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The implementation answers exactly as the examples of docs/api.openapi.yaml say. Each test seeds the rows
 * that an example describes (ids, names, timestamps, counts), calls the operation and compares the body with
 * the example, then validates it against the schema of the document. So an example that the code cannot
 * produce, or a response the document does not describe, fails here.
 */
@QuarkusTest
@Tag("functional")
class ContractExamplesTest {

    private static final String PROJECT_ID = "0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c11";
    private static final String STARFALL_CREATED = "2026-12-15T14:03:22.418Z";

    @Inject
    DataSource dataSource;

    Fixtures fixtures;

    @BeforeEach
    void emptyModel() {
        fixtures = new Fixtures(dataSource);
        fixtures.reset();
    }

    private static JsonNode runs200(String name) {
        return Contract.operationExample("/projects/{projectId}/runs", "get", "200", name);
    }

    // ---- projects ------------------------------------------------------------------------------

    @Test
    void givenTwoProjectsOneWithThreeRuns_whenListed_thenTheBodyIsThePageExample() {
        JsonNode example = Contract.operationExample("/projects", "get", "200", "page");
        JsonNode starfall = example.get("items").get(0);
        JsonNode moonlit = example.get("items").get(1);
        fixtures.project(UUID.fromString(moonlit.get("id").asString()), moonlit.get("name").asString(), moonlit.get("createdAt").asString());
        fixtures.project(UUID.fromString(starfall.get("id").asString()), starfall.get("name").asString(), starfall.get("createdAt").asString());
        fixtures.runLike(starfall.get("lastRun"));
        fixtures.runLike(runs200("page").get("items").get(0));
        fixtures.runLike(runs200("page").get("items").get(1));

        Response response = authed().get("/api/v1/projects");

        assertEquals(200, response.statusCode());
        Contract.assertIsExample(response, example, "ProjectList");
    }

    @Test
    void givenNoProject_whenListed_thenTheBodyIsTheEmptyExample() {
        Response response = authed().get("/api/v1/projects");

        Contract.assertIsExample(response, Contract.operationExample("/projects", "get", "200", "empty"), "ProjectList");
    }

    @Test
    void givenTheStarfallRequest_whenAProjectIsCreated_thenItIsTheStarfallExampleWithItsIdAndTime() {
        JsonNode request = Contract.requestExample("/projects", "post", "starfall", "application/json");
        JsonNode example = Contract.operationExample("/projects", "post", "201", "starfall");

        Response response = authed().contentType("application/json").body(request.toString()).post("/api/v1/projects");

        assertEquals(201, response.statusCode());
        Contract.assertConforms(response, "Project");
        JsonNode body = Contract.json(response.asString());
        assertEquals(example.get("name"), body.get("name"));
        assertEquals(example.get("runCount"), body.get("runCount"));
        assertEquals(example.get("lastRun"), body.get("lastRun"));
        assertEquals("/api/v1/projects/" + body.get("id").asString(), response.header("Location"));
        assertTrue(body.get("createdAt").asString().matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}Z"));
        assertEquals(body, Contract.json(authed().get("/api/v1/projects/" + body.get("id").asString()).asString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"nameRequired", "nameBlank", "nameTooLong", "nameInvalidCharacters", "severalViolations", "bodyNotObject"})
    void givenABodyThatBreaksTheRules_whenAProjectIsCreated_thenTheBodyIsTheExampleOfTheViolation(String name) {
        String body = switch (name) {
            case "nameRequired" -> "{}";
            case "nameBlank" -> "{\"name\":\" \\u00a0\\t \"}";
            case "nameTooLong" -> "{\"name\":\"" + "x".repeat(121) + "\"}";
            case "nameInvalidCharacters" -> "{\"name\":\"a\\u0007b\"}";
            case "severalViolations" -> "{\"name\":7,\"color\":\"red\"}";
            default -> "[1]";
        };

        Response response = authed().contentType("application/json").body(body).post("/api/v1/projects");

        assertEquals(400, response.statusCode());
        Contract.assertIsExample(response, Contract.operationExample("/projects", "post", "400", name), "Error");
        assertEquals(0, count("project"));
    }

    @Test
    void givenABodyThatIsNotJson_whenAProjectIsCreated_thenItIsTheMalformedExample() {
        Response response = authed().contentType("application/json").body("{\"name\":").post("/api/v1/projects");

        assertEquals(400, response.statusCode());
        Contract.assertIsExample(response, Contract.operationExample("/projects", "post", "400", "malformed"), "Error");
    }

    @Test
    void givenAProjectWithThreeRunsTheLastFailed_whenRead_thenItIsTheWithRunsExample() {
        JsonNode example = Contract.operationExample("/projects/{projectId}", "get", "200", "withRuns");
        fixtures.project(UUID.fromString(PROJECT_ID), "Starfall", STARFALL_CREATED);
        fixtures.runLike(example.get("lastRun"));
        fixtures.runLike(runs200("page").get("items").get(0));
        fixtures.runLike(runs200("page").get("items").get(1));

        Response response = authed().get("/api/v1/projects/" + PROJECT_ID);

        assertEquals(200, response.statusCode());
        Contract.assertIsExample(response, example, "Project");
    }

    @Test
    void givenAProjectNeverAnalyzed_whenRead_thenItIsTheWithoutRunsExample() {
        JsonNode example = Contract.operationExample("/projects/{projectId}", "get", "200", "withoutRuns");
        fixtures.project(UUID.fromString(example.get("id").asString()), example.get("name").asString(), example.get("createdAt").asString());

        Response response = authed().get("/api/v1/projects/" + example.get("id").asString());

        Contract.assertIsExample(response, example, "Project");
    }

    @Test
    void givenNoSuchProject_whenItIsReadOrDeletedOrItsRunsAreListed_thenItIsTheProjectNotFoundExample() {
        JsonNode example = Contract.sharedExample("ProjectNotFound", "projectNotFound");
        String missing = "/api/v1/projects/0198f3c2-7b1e-7c3a-9d41-000000000000";

        for (Response response : new Response[] {authed().get(missing), authed().delete(missing), authed().get(missing + "/runs")}) {
            assertEquals(404, response.statusCode());
            Contract.assertIsExample(response, example, "Error");
        }
    }

    @Test
    void givenAProjectWithAQueuedRun_whenDeleted_thenItAndItsRunsAreGoneAndASecondDeleteIsNotFound() {
        UUID project = fixtures.project("Starfall", STARFALL_CREATED);
        UUID run = fixtures.run(project, "queued", "2026-12-15T14:30:00.512Z");
        fixtures.artifact(run, "a.bin", 1);

        Response deleted = authed().delete("/api/v1/projects/" + project);

        assertEquals(204, deleted.statusCode());
        assertEquals("no-store", deleted.header("Cache-Control"));
        assertEquals("", deleted.asString());
        assertEquals(0, count("analysis_run"));
        assertEquals(0, count("artifact"));
        assertEquals(404, authed().delete("/api/v1/projects/" + project).statusCode());
    }

    @Test
    void givenAProjectWithARunningRun_whenDeleted_thenItIsTheRunInProgressExampleAndNothingIsDeleted() {
        UUID project = fixtures.project("Starfall", STARFALL_CREATED);
        fixtures.run(project, "completed", "2026-12-15T14:05:41.220Z");
        fixtures.run(project, "running", "2026-12-15T14:27:03.844Z");

        Response response = authed().delete("/api/v1/projects/" + project);

        assertEquals(409, response.statusCode());
        Contract.assertIsExample(response, Contract.sharedExample("RunInProgress", "runInProgress"), "Error");
        assertEquals(2, count("analysis_run"));
        assertEquals(1, count("project"));
    }

    // ---- runs ----------------------------------------------------------------------------------

    @Test
    void givenTwoRuns_whenTheRunsOfTheProjectAreListed_thenTheBodyIsThePageExampleNewestFirst() {
        JsonNode example = runs200("page");
        fixtures.project(UUID.fromString(PROJECT_ID), "Starfall", STARFALL_CREATED);
        fixtures.runLike(example.get("items").get(1));
        fixtures.runLike(example.get("items").get(0));

        Response response = authed().get("/api/v1/projects/" + PROJECT_ID + "/runs");

        assertEquals(200, response.statusCode());
        Contract.assertIsExample(response, example, "RunList");
    }

    @Test
    void givenAProjectWhoseOnlyRunIsQueued_whenItsRunsAreListed_thenTheBodyIsTheQueuedExample() {
        JsonNode example = runs200("queued");
        JsonNode run = example.get("items").get(0);
        fixtures.project(UUID.fromString(run.get("projectId").asString()), "Moonlit Courier", "2026-12-14T09:12:40.105Z");
        fixtures.runLike(run);

        Response response = authed().get("/api/v1/projects/" + run.get("projectId").asString() + "/runs");

        assertEquals(200, response.statusCode());
        Contract.assertIsExample(response, example, "RunList");
    }

    @Test
    void givenAProjectWithoutRuns_whenItsRunsAreListed_thenTheBodyIsTheEmptyExample() {
        fixtures.project(UUID.fromString(PROJECT_ID), "Starfall", STARFALL_CREATED);

        Response response = authed().get("/api/v1/projects/" + PROJECT_ID + "/runs");

        Contract.assertIsExample(response, runs200("empty"), "RunList");
    }

    @ParameterizedTest
    @ValueSource(strings = {"completed", "running", "failed", "queued"})
    void givenARunOfTheExample_whenItIsRead_thenTheBodyIsTheExampleWithItsDerivedCounts(String name) {
        JsonNode example = Contract.operationExample("/runs/{runId}", "get", "200", name);
        fixtures.runLike(example);

        Response response = authed().get("/api/v1/runs/" + example.get("id").asString());

        assertEquals(200, response.statusCode());
        Contract.assertIsExample(response, example, "Run");
    }

    @Test
    void givenNoSuchRun_whenItIsReadDeletedOrItsListsAreRead_thenItIsTheRunNotFoundExample() {
        JsonNode example = Contract.sharedExample("RunNotFound", "runNotFound");
        String missing = "/api/v1/runs/0198f3c9-4d02-7a10-8e55-000000000000";

        for (Response response : new Response[] {
            authed().get(missing), authed().delete(missing), authed().get(missing + "/findings"), authed().get(missing + "/artifacts")
        }) {
            assertEquals(404, response.statusCode());
            Contract.assertIsExample(response, example, "Error");
        }
    }

    @Test
    void givenAQueuedRun_whenDeleted_thenItIsCancelledWithoutErrorAndAsecondDeleteIsNotFound() {
        UUID project = fixtures.project("Starfall", STARFALL_CREATED);
        UUID run = fixtures.run(project, "queued", "2026-12-15T14:30:00.512Z");
        fixtures.artifact(run, "a.bin", 1);

        Response response = authed().delete("/api/v1/runs/" + run);

        assertEquals(204, response.statusCode());
        assertEquals("no-store", response.header("Cache-Control"));
        assertEquals(0, count("analysis_run"));
        assertEquals(0, count("artifact"));
        assertEquals(404, authed().delete("/api/v1/runs/" + run).statusCode());
        assertEquals(1, count("project"));
    }

    @Test
    void givenARunningRun_whenDeleted_thenItIsTheRunInProgressExampleAndTheRunStays() {
        UUID project = fixtures.project("Starfall", STARFALL_CREATED);
        UUID run = fixtures.run(project, "running", "2026-12-15T14:27:03.844Z");

        Response response = authed().delete("/api/v1/runs/" + run);

        assertEquals(409, response.statusCode());
        Contract.assertIsExample(response, Contract.sharedExample("RunInProgress", "runInProgress"), "Error");
        assertEquals(1, count("analysis_run"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"completed", "failed"})
    void givenATerminalRun_whenDeleted_thenItIsDeletedWithItsFindingsAndArtifacts(String status) {
        UUID project = fixtures.project("Starfall", STARFALL_CREATED);
        UUID run = fixtures.run(project, status, "2026-12-15T14:05:41.220Z");
        fixtures.artifact(run, "a.bin", 1);
        fixtures.finding(run, "core", "core.input_empty", "medium", "{}", null, null, null);

        assertEquals(204, authed().delete("/api/v1/runs/" + run).statusCode());

        assertEquals(0, count("artifact"));
        assertEquals(0, count("finding"));
    }

    // ---- findings ------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(
            strings = {
                "page",
                "filesLimitExceeded",
                "bytesLimitExceeded",
                "skippedByLimits",
                "failedRun",
                "inputEmpty",
                "empty"
            })
    void givenTheFindingsOfAnExample_whenListed_thenTheBodyIsTheExample(String name) {
        JsonNode example = Contract.operationExample("/runs/{runId}/findings", "get", "200", name);
        UUID run = seedFindings(example);

        Response response = authed().get("/api/v1/runs/" + run + "/findings");

        assertEquals(200, response.statusCode());
        Contract.assertIsExample(response, example, "FindingList");
    }

    @Test
    void givenAFindingThatDoesNotMatchTheFilter_whenFilteredByCode_thenTheBodyIsTheModuleProblemsExample() {
        JsonNode example = Contract.operationExample("/runs/{runId}/findings", "get", "200", "moduleProblems");
        UUID run = seedFindings(example);
        fixtures.finding(run, "core", "core.input_empty", "medium", "{}", null, null, null);
        fixtures.finding(run, "core", "core.entry_skipped", "high", "{\"skipReason\":\"path_traversal\"}", null, null, null);

        Response response = authed()
                .queryParam("code", "core.module_failed", "core.findings_truncated")
                .get("/api/v1/runs/" + run + "/findings");

        Contract.assertIsExample(response, example, "FindingList");
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalidSeverity", "invalidCode", "emptyPathPrefix", "severalViolations"})
    void givenAQueryThatBreaksTheRules_whenFindingsAreListed_thenTheBodyIsTheExampleOfTheViolations(String name) {
        UUID project = fixtures.project("Starfall", STARFALL_CREATED);
        UUID run = fixtures.run(project, "completed", "2026-12-15T14:05:41.220Z");
        String query = switch (name) {
            case "invalidSeverity" -> "severity=urgent";
            case "invalidCode" -> "code=Core.Entry";
            case "emptyPathPrefix" -> "pathPrefix=";
            default -> "limit=0&offset=abc&sort=id";
        };

        Response response = authed().get("/api/v1/runs/" + run + "/findings?" + query);

        assertEquals(400, response.statusCode());
        Contract.assertIsExample(response, Contract.operationExample("/runs/{runId}/findings", "get", "400", name), "Error");
    }

    @ParameterizedTest
    @ValueSource(strings = {"limitOutOfRange", "offsetNotInteger", "invalidSort", "repeatedLimit"})
    void givenAQueryThatBreaksTheRules_whenAnyListIsRead_thenTheBodyIsTheSharedExample(String name) {
        UUID project = fixtures.project("Starfall", STARFALL_CREATED);
        UUID run = fixtures.run(project, "completed", "2026-12-15T14:05:41.220Z");
        String query = switch (name) {
            case "limitOutOfRange" -> "limit=0";
            case "offsetNotInteger" -> "offset=abc";
            case "invalidSort" -> "sort=id";
            default -> "limit=10&limit=20";
        };
        JsonNode example = Contract.sharedExample("InvalidQuery", name);

        for (String url : new String[] {"/api/v1/projects", "/api/v1/runs/" + run + "/artifacts"}) {
            Response response = authed().get(url + "?" + query);
            assertEquals(400, response.statusCode(), url);
            Contract.assertIsExample(response, example, "Error");
        }
    }

    // ---- artifacts and modules -----------------------------------------------------------------

    @Test
    void givenARunWithManyFiles_whenTheFirstThreeAreListed_thenTheBodyIsThePageExample() {
        JsonNode example = Contract.operationExample("/runs/{runId}/artifacts", "get", "200", "page");
        UUID project = fixtures.project("Starfall", STARFALL_CREATED);
        UUID run = fixtures.run(project, "completed", "2026-12-15T14:05:41.220Z");
        for (JsonNode item : example.get("items")) {
            fixtures.artifact(UUID.fromString(item.get("id").asString()), run, item.get("path").asString(), item.get("sizeBytes").asLong());
        }
        // the rest of the 1280 files sort after the three of the example
        fixtures.artifacts(run, 1277);
        fixtures.execute("UPDATE artifact SET path = 'zz-' || path WHERE path LIKE 'file-%'");

        Response response = authed().queryParam("limit", 3).get("/api/v1/runs/" + run + "/artifacts");

        assertEquals(200, response.statusCode());
        Contract.assertIsExample(response, example, "ArtifactList");
    }

    @Test
    void givenARunWithoutFiles_whenArtifactsAreListed_thenTheBodyIsTheEmptyExample() {
        UUID project = fixtures.project("Starfall", STARFALL_CREATED);
        UUID run = fixtures.run(project, "queued", "2026-12-15T14:30:00.512Z");

        Response response = authed().get("/api/v1/runs/" + run + "/artifacts");

        Contract.assertIsExample(response, Contract.operationExample("/runs/{runId}/artifacts", "get", "200", "empty"), "ArtifactList");
    }

    @Test
    void givenTheModulesOfTheApplication_whenModulesAreListed_thenTheBodyIsTheBuiltInExampleWithoutWhatIsPending() {
        Response response = authed().get("/api/v1/modules");

        assertEquals(200, response.statusCode());
        // the example shows the contract whole: the codes that no module declares yet are not in the running list,
        // and a module whose AI report is pending (B11 for Input Sequence) shows `aiReport` false
        JsonNode example = Contract.operationExample("/modules", "get", "200", "builtIn");
        for (JsonNode item : Contract.json(response.asString()).get("items")) {
            String id = item.get("id").asString();
            if (PendingContract.aiReportPending(id) && item.get("aiReport").asBoolean()) {
                fail("module " + id + " reports aiReport=true while PendingContract still lists its AI report as pending:"
                        + " the task that implements it removes it from there, and then this test compares the example as it is");
            }
        }
        ArrayNode items = Contract.YAML.createArrayNode();
        for (JsonNode item : example.get("items")) {
            if (PendingContract.MODULES.contains(item.get("id").asString())) {
                continue;
            }
            ObjectNode copy = (ObjectNode) item.deepCopy();
            if (PendingContract.aiReportPending(item.get("id").asString())) {
                copy.put("aiReport", false);
            }
            ArrayNode kept = Contract.YAML.createArrayNode();
            for (JsonNode code : item.get("findingCodes")) {
                if (!PendingContract.FINDING_CODES.contains(code.asString())) {
                    kept.add(code);
                }
            }
            copy.set("findingCodes", kept);
            items.add(copy);
        }
        ObjectNode expected = Contract.YAML.createObjectNode();
        expected.set("items", items);
        Contract.assertConforms(response, "ModuleList");
        assertEquals(
                expected,
                Contract.json(response.asString()),
                "aiReportPending=" + PendingContract.AI_REPORT_MODULES + ", pending codes " + PendingContract.FINDING_CODES
                        + "; running list: " + response.asString());
    }

    // ---- helpers -------------------------------------------------------------------------------

    /** Inserts the run of a findings example (it names it in every item) and its findings; returns the run. */
    private UUID seedFindings(JsonNode example) {
        JsonNode items = example.get("items");
        UUID project = fixtures.project("Starfall", STARFALL_CREATED);
        UUID run = items.isEmpty() ? UUID.fromString("0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30") : UUID.fromString(items.get(0).get("runId").asString());
        fixtures.run(run, project, "completed", "2026-12-15T14:05:41.220Z");
        for (JsonNode item : items) {
            fixtures.findingLike(item);
        }
        return run;
    }

    private int count(String table) {
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            rows.next();
            return rows.getInt(1);
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
