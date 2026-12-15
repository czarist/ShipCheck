package io.shipcheck.backend.api;

import static io.restassured.RestAssured.given;
import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The behaviour of the read side that the examples of the contract do not show: which methods each path
 * allows, the canonical id, the order of the checks, the nulls on the wire and the deletes through HTTP.
 */
@QuarkusTest
@Tag("functional")
class ReadSideTest {

    private static final String P1 = "018f0000-0000-7000-8000-000000000001";
    private static final String R1 = "018f0000-0000-7000-8000-000000000010";

    @Inject
    DataSource dataSource;

    Fixtures fixtures;

    @BeforeEach
    void emptyModel() {
        fixtures = new Fixtures(dataSource);
        fixtures.reset();
    }

    /** The token, and the path is sent as written (no second round of percent-encoding). */
    private static RequestSpecification raw() {
        return authed().urlEncodingEnabled(false);
    }

    private UUID project() {
        return fixtures.project(UUID.fromString(P1), "Starfall", "2026-12-15T14:03:22.418Z");
    }

    private UUID run(String status) {
        project();
        fixtures.run(UUID.fromString(R1), UUID.fromString(P1), status, "2026-12-15T14:04:00.000Z");
        return UUID.fromString(R1);
    }

    private long count(String table) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT count(*) FROM " + table);
                ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getLong(1);
        }
    }

    // ---- start-up ------------------------------------------------------------------------------

    @Test
    void givenTheApplicationHasStarted_whenTheModuleTableIsRead_thenCoreIsThereWithItsVersionAndState() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT version, state FROM module WHERE id = 'core'");
                ResultSet rows = statement.executeQuery()) {
            assertTrue(rows.next(), "the module row is written at start");
            assertEquals("0.1.0", rows.getString(1));
            assertEquals("ready", rows.getString(2));
        }
    }

    /**
     * The application's database was created empty for this run ({@code TestDatabaseResource}), so a row of
     * {@code core} can only be the one that the {@code StartupEvent} observer wrote, after Flyway created the table;
     * a row left by an earlier run (a stale one) cannot satisfy this.
     */
    @Test
    void givenAFreshDatabase_whenTheApplicationHasStarted_thenTheStartupObserverWroteTheModuleRowAfterFlywayMigrated() throws SQLException {
        long jvmStart = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime();
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT current_database(), (SELECT count(*) FROM flyway_schema_history WHERE success),"
                                + " m.updated_at, (SELECT max(installed_on) FROM flyway_schema_history)"
                                + " <= (m.updated_at AT TIME ZONE current_setting('TimeZone'))"
                                + " FROM module m WHERE m.id = 'core'");
                ResultSet rows = statement.executeQuery()) {
            assertTrue(rows.next(), "the module row is written at start");
            assertTrue(rows.getString(1).startsWith("shipcheck_it_"), "the application runs on a database of its own: " + rows.getString(1));
            assertTrue(rows.getInt(2) >= 2, "Flyway applied the migrations at start");
            assertTrue(
                    rows.getTimestamp(3).toInstant().toEpochMilli() >= jvmStart,
                    "the row was written by this run, not left by an earlier one");
            assertTrue(rows.getBoolean(4), "Flyway finished before the observer recorded the modules");
        }
    }

    // ---- methods and CORS ----------------------------------------------------------------------

    @Test
    void givenEachPathOfTheReadSide_whenAMethodItLacksIsUsed_thenTheAnswerIs405WithTheAllowedOnes() {
        String project = "/api/v1/projects/" + P1;
        String run = "/api/v1/runs/" + R1;

        assertAllowed("put", "/api/v1/projects", "GET, POST");
        assertAllowed("delete", "/api/v1/projects", "GET, POST");
        assertAllowed("post", project, "GET, DELETE");
        assertAllowed("put", project, "GET, DELETE");
        assertAllowed("put", project + "/runs", "GET, POST");
        assertAllowed("delete", project + "/runs", "GET, POST");
        assertAllowed("post", run, "GET, DELETE");
        assertAllowed("post", run + "/findings", "GET");
        assertAllowed("delete", run + "/findings", "GET");
        assertAllowed("post", run + "/artifacts", "GET");
        assertAllowed("delete", "/api/v1/modules", "GET");
        assertAllowed("post", "/api/v1/modules", "GET");
    }

    private void assertAllowed(String method, String path, String allow) {
        Response response = authed().request(method.toUpperCase(), path);

        Errors.assertError(response, 405, "method.not_allowed");
        assertEquals(allow, response.header("Allow"), method + " " + path);
        assertEquals(List.of(allow.split(", ")), response.jsonPath().getList("params.allowed"), method + " " + path);
    }

    @Test
    void givenAnAllowedOrigin_whenAPreflightAsksForDeleteOrPost_thenItIsAnsweredWithoutAToken() {
        for (String method : List.of("DELETE", "POST", "GET")) {
            Response response = given().header("Origin", "http://localhost:4200")
                    .header("Access-Control-Request-Method", method)
                    .options("/api/v1/projects/" + P1);

            assertEquals(204, response.statusCode(), method);
            assertEquals("http://localhost:4200", response.header("Access-Control-Allow-Origin"));
            assertTrue(response.header("Access-Control-Allow-Methods").contains(method), method);
        }
    }

    // ---- the id in the path --------------------------------------------------------------------

    @Test
    void givenAnIdThatIsNotTheCanonicalForm_whenAProjectOrRunIsRead_thenItNamesNothing() {
        run("completed");
        // Sent exactly as written: the percent-encoded forms must reach the backend still encoded.
        List<String> notCanonical = List.of(
                P1.toUpperCase(),
                "%30" + P1.substring(1),
                "%7B" + P1 + "%7D",
                P1.replace("-", ""),
                "%20" + P1,
                P1 + "%20",
                "abc",
                "0",
                P1 + "0",
                "urn:uuid:" + P1,
                P1.replace("-", "%2D"));

        List<String> accepted = new java.util.ArrayList<>();
        for (String path : notCanonical) {
            for (String url : List.of("/api/v1/projects/" + path, "/api/v1/projects/" + path + "/runs", "/api/v1/runs/" + path, "/api/v1/runs/" + path + "/findings", "/api/v1/runs/" + path + "/artifacts")) {
                Response response = raw().get(url);
                if (response.statusCode() != 404) {
                    accepted.add(url + " -> " + response.statusCode());
                }
            }
        }
        assertEquals(List.of(), accepted, "no spelling but the canonical one names a resource");
        for (String path : notCanonical) {
            Errors.assertError(raw().get("/api/v1/projects/" + path), 404, "project.not_found", Map.of());
            Errors.assertError(raw().delete("/api/v1/projects/" + path), 404, "project.not_found", Map.of());
            Errors.assertError(raw().get("/api/v1/projects/" + path + "/runs"), 404, "project.not_found", Map.of());
            Errors.assertError(raw().get("/api/v1/runs/" + path), 404, "run.not_found", Map.of());
            Errors.assertError(raw().delete("/api/v1/runs/" + path), 404, "run.not_found", Map.of());
            Errors.assertError(raw().get("/api/v1/runs/" + path + "/findings"), 404, "run.not_found", Map.of());
            Errors.assertError(raw().get("/api/v1/runs/" + path + "/artifacts"), 404, "run.not_found", Map.of());
        }
        assertEquals(200, authed().get("/api/v1/projects/" + P1).statusCode(), "the canonical form still works");
    }

    @Test
    void givenAnIdThatIsWellFormedButUnknown_whenItIsUsed_thenTheErrorNamesTheKindOfResource() {
        String unknown = "018f0000-0000-7000-8000-0000000000ff";

        Errors.assertError(authed().get("/api/v1/projects/" + unknown), 404, "project.not_found", Map.of());
        Errors.assertError(authed().get("/api/v1/projects/" + unknown + "/runs"), 404, "project.not_found", Map.of());
        Errors.assertError(authed().get("/api/v1/runs/" + unknown), 404, "run.not_found", Map.of());
        Errors.assertError(authed().get("/api/v1/runs/" + unknown + "/findings"), 404, "run.not_found", Map.of());
        Errors.assertError(authed().get("/api/v1/runs/" + unknown + "/artifacts"), 404, "run.not_found", Map.of());
    }

    // ---- the order of the checks ---------------------------------------------------------------

    @Test
    void givenAnInvalidQueryAndAMissingResource_whenListed_thenTheQueryIsRejectedFirstAndTheStoredStateDoesNotMatter() {
        String unknown = "018f0000-0000-7000-8000-0000000000ff";
        run("completed");

        Response missing = authed().get("/api/v1/runs/" + unknown + "/findings?limit=0");
        Response present = authed().get("/api/v1/runs/" + R1 + "/findings?limit=0");

        Errors.assertError(missing, 400, "validation.failed");
        assertEquals(missing.asString(), present.asString(), "the same query gets the same answer whatever the database holds");
        Errors.assertError(authed().get("/api/v1/projects/" + unknown + "/runs?offset=-1"), 400, "validation.failed");
        Errors.assertError(authed().get("/api/v1/runs/" + unknown + "/artifacts?sort=id"), 400, "validation.failed");
    }

    @Test
    void givenAnInvalidQuery_whenListed_thenEveryViolationIsReportedInTheFixedOrderWithoutTheSubmittedValues() {
        Response response = authed().get("/api/v1/runs/" + R1 + "/findings?pathPrefix=&sort=secret-value&offset=abc&limit=999&severity=urgent&code=Bad");

        Errors.assertError(response, 400, "validation.failed");
        List<Map<String, Object>> violations = response.jsonPath().getList("params.violations");
        assertEquals(
                List.of("/query/limit", "/query/offset", "/query/sort", "/query/severity", "/query/code", "/query/pathPrefix"),
                violations.stream().map(violation -> violation.get("field")).toList());
        assertEquals(
                List.of("validation.out_of_range", "validation.invalid_type", "validation.invalid_value", "validation.invalid_value", "validation.invalid_value", "validation.empty"),
                violations.stream().map(violation -> violation.get("code")).toList());
        assertFalse(response.asString().contains("secret-value"));
        assertFalse(response.asString().contains("urgent"));
        assertFalse(response.asString().contains("abc"));
    }

    // ---- nulls on the wire ---------------------------------------------------------------------

    @Test
    void givenAProjectWithoutRunsAndAQueuedRun_whenRead_thenTheNullMembersArePresent() {
        project();
        JsonNode withoutRuns = Contract.json(authed().get("/api/v1/projects/" + P1).asString());
        fixtures.run(UUID.fromString(R1), UUID.fromString(P1), "queued", "2026-12-15T14:04:00.000Z");
        JsonNode queued = Contract.json(authed().get("/api/v1/runs/" + R1).asString());

        assertTrue(withoutRuns.has("lastRun") && withoutRuns.get("lastRun").isNull(), withoutRuns.toString());
        for (String member : List.of("phase", "engine", "startedAt", "finishedAt")) {
            assertTrue(queued.has(member) && queued.get(member).isNull(), member + " in " + queued);
        }
        assertEquals(0, queued.get("modules").size());
    }

    @Test
    void givenAFindingAboutTheRun_whenListed_thenItsLocationAndEvidenceAreNullMembers() {
        UUID run = run("completed");
        fixtures.finding(run, "core", "core.input_empty", "medium", "{}", null, null, null);

        JsonNode item = Contract.json(authed().get("/api/v1/runs/" + R1 + "/findings").asString()).get("items").get(0);

        assertTrue(item.get("location").has("path") && item.get("location").get("path").isNull(), item.toString());
        assertTrue(item.get("location").has("line") && item.get("location").get("line").isNull(), item.toString());
        assertTrue(item.get("evidence").has("excerpt") && item.get("evidence").get("excerpt").isNull(), item.toString());
        assertEquals("{}", item.get("params").toString());
    }

    // ---- create ---------------------------------------------------------------------------------

    @Test
    void givenABodyThatIsNotJsonByMediaType_whenAProjectIsCreated_thenItIs415() throws SQLException {
        Response text = authed().contentType("text/plain").body("{\"name\":\"x\"}").post("/api/v1/projects");
        Response noType = authed().body("{\"name\":\"x\"}").post("/api/v1/projects");

        Errors.assertError(text, 415, "request.unsupported_media_type");
        Errors.assertError(noType, 415, "request.unsupported_media_type");
        assertEquals(0, count("project"));
    }

    @Test
    void givenNoBodyOrATooLargeBody_whenAProjectIsCreated_thenItIsRefusedBeforeAnyRowIsWritten() throws SQLException {
        Response empty = authed().contentType("application/json").post("/api/v1/projects");
        Response large = authed().contentType("application/json").body("{\"name\":\"" + "x".repeat(70_000) + "\"}").post("/api/v1/projects");

        assertEquals(400, empty.statusCode(), empty.asString());
        Errors.assertError(large, 413, "request.too_large");
        assertEquals(0, count("project"));
    }

    @Test
    void givenANameWithSurroundingSpaces_whenAProjectIsCreated_thenItIsStoredTrimmedAndTwoProjectsMayShareAName() throws SQLException {
        Response first = authed().contentType("application/json").body("{\"name\":\"  Starfall \\u00a0\"}").post("/api/v1/projects");
        Response second = authed().contentType("application/json").body("{\"name\":\"Starfall\"}").post("/api/v1/projects");

        assertEquals(201, first.statusCode());
        assertEquals(201, second.statusCode());
        assertEquals("Starfall", first.jsonPath().getString("name"));
        assertFalse(first.jsonPath().getString("id").equals(second.jsonPath().getString("id")));
        assertEquals(2, count("project"));
        assertEquals(2, authed().get("/api/v1/projects?sort=name").jsonPath().getInt("total"));
    }

    // ---- deletes through HTTP ------------------------------------------------------------------

    @Test
    void givenRunsOfEachStatus_whenTheyAreDeleted_thenOnlyARunningOneIsRefused() throws SQLException {
        for (String status : List.of("queued", "completed", "failed")) {
            fixtures.reset();
            run(status);
            fixtures.finding(UUID.fromString(R1), "core", "core.x", "low", "{}", null, null, null);

            Response response = authed().delete("/api/v1/runs/" + R1);

            assertEquals(204, response.statusCode(), status);
            assertEquals("", response.asString());
            assertEquals("no-store", response.header("Cache-Control"));
            Errors.assertError(authed().get("/api/v1/runs/" + R1), 404, "run.not_found", Map.of());
            assertEquals(0, count("finding"), status);
            assertEquals(200, authed().get("/api/v1/projects/" + P1).statusCode(), "the project stays");
        }

        fixtures.reset();
        run("running");

        Errors.assertError(authed().delete("/api/v1/runs/" + R1), 409, "run.in_progress", Map.of());
        assertEquals(200, authed().get("/api/v1/runs/" + R1).statusCode());
        Errors.assertError(authed().delete("/api/v1/runs/018f0000-0000-7000-8000-0000000000ff"), 404, "run.not_found", Map.of());
    }

    @Test
    void givenAProject_whenItIsDeleted_thenItsRunsFindingsAndArtifactsGoAndARunningRunRefusesIt() throws SQLException {
        run("completed");
        fixtures.run(UUID.fromString("018f0000-0000-7000-8000-000000000011"), UUID.fromString(P1), "running", "2026-12-15T14:05:00.000Z");
        fixtures.finding(UUID.fromString(R1), "core", "core.x", "low", "{}", null, null, null);
        fixtures.artifact(UUID.fromString(R1), "a", 1);

        Errors.assertError(authed().delete("/api/v1/projects/" + P1), 409, "run.in_progress", Map.of());
        assertEquals(2, count("analysis_run"));

        fixtures.execute("UPDATE analysis_run SET status = 'failed', phase = NULL, finished_at = now() WHERE status = 'running'");
        Response deleted = authed().delete("/api/v1/projects/" + P1);

        assertEquals(204, deleted.statusCode());
        for (String table : List.of("project", "analysis_run", "finding", "artifact", "run_module")) {
            assertEquals(0, count(table), table);
        }
        Errors.assertError(authed().get("/api/v1/projects/" + P1), 404, "project.not_found", Map.of());
        Errors.assertError(authed().delete("/api/v1/projects/" + P1), 404, "project.not_found", Map.of());
    }

    // ---- lists through HTTP --------------------------------------------------------------------

    @Test
    void givenFindingsAndArtifacts_whenListedWithFiltersAndPaging_thenTheBodyHasThePageAndTheTotalOfTheFilter() {
        UUID run = run("completed");
        fixtures.finding(run, "core", "core.entry_skipped", "high", "{\"skipReason\":\"symlink\"}", "Data/a.bin", null, null);
        fixtures.finding(run, "core", "core.entry_skipped", "high", "{\"skipReason\":\"encrypted\"}", "Data/b.bin", null, null);
        fixtures.finding(run, "core", "core.entry_skipped", "low", "{\"skipReason\":\"special_file\"}", "100%_done/x", null, null);
        fixtures.artifacts(run, 7);

        JsonNode high = Contract.json(authed().get("/api/v1/runs/" + R1 + "/findings?severity=high&limit=1&offset=1&sort=path").asString());
        JsonNode percent = Contract.json(authed().queryParam("pathPrefix", "100%").get("/api/v1/runs/" + R1 + "/findings").asString());
        JsonNode wildcard = Contract.json(authed().get("/api/v1/runs/" + R1 + "/findings?pathPrefix=100_").asString());
        JsonNode files = Contract.json(authed().get("/api/v1/runs/" + R1 + "/artifacts?sort=-sizeBytes&limit=3").asString());

        assertEquals(2, high.get("total").asInt());
        assertEquals(1, high.get("limit").asInt());
        assertEquals(1, high.get("offset").asInt());
        assertEquals("Data/b.bin", high.get("items").get(0).get("location").get("path").asString());
        assertEquals(1, percent.get("total").asInt());
        assertEquals(0, wildcard.get("total").asInt());
        assertEquals(7, files.get("total").asInt());
        assertEquals(List.of("file-000006.bin", "file-000005.bin", "file-000004.bin"), files.get("items").findValuesAsString("path"));
    }

    /** Was "the routes of a later task are not there yet" until B6 implemented the settings. */
    @Test
    void givenTheSettingsRoutes_whenCalled_thenTheyAreThereAndOnlyTheSubPathIsUnknown() {
        assertEquals(200, authed().get("/api/v1/settings").statusCode());
        Errors.assertError(authed().patch("/api/v1/settings"), 400, "request.malformed", Map.of());
        Errors.assertError(authed().get("/api/v1/settings/x"), 404, "resource.not_found", Map.of());
    }
}
