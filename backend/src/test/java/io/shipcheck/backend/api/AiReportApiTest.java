package io.shipcheck.backend.api;

import static io.shipcheck.backend.support.Api.authed;
import static io.shipcheck.backend.support.Api.token;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import io.shipcheck.backend.ai.ScriptedChatClient;
import io.shipcheck.backend.model.AiReportQueue.Outcome;
import io.shipcheck.backend.model.AiReportRepository;
import io.shipcheck.backend.support.AiSettings;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.RawHttp;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The three operations of the AI report (docs/api.md, REST 0.3.0): preview, request and read. The worker is off in this
 * profile, so a report that is requested stays {@code pending} until the test ends it through the repository, which is
 * what the worker does; the worker itself is proved by {@code AiReportWorkerTest} and {@code B9AcceptanceTest}. The
 * examples of the contract are served byte for byte, the checks come in the documented order, and no call is made to an AI
 * server unless a report is requested with working settings.
 */
@QuarkusTest
@Tag("functional")
class AiReportApiTest {

    private static final String PROJECT = "018f0000-0000-7000-8000-000000000001";
    private static final String RUN = "019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f";
    private static final String BASE = "/api/v1/runs/" + RUN + "/modules/build_integrity/ai-report";
    private static final String OPERATION = "/runs/{runId}/modules/{moduleId}/ai-report";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Inject
    DataSource dataSource;

    @Inject
    AiReportRepository reports;

    @ConfigProperty(name = "shipcheck.secrets-dir")
    String secretsDir;

    Fixtures fixtures;

    @BeforeEach
    void aFreshInstallWithoutRuns() throws IOException {
        fixtures = new Fixtures(dataSource);
        fixtures.reset();
        AiSettings.reset(fixtures, secretsDir);
        ScriptedChatClient.WIRE.reset();
    }

    @AfterEach
    void leaveAFreshInstall() throws IOException {
        fixtures.reset();
        AiSettings.reset(fixtures, secretsDir);
    }

    private void run(String runStatus) {
        fixtures.project(UUID.fromString(PROJECT), "Starfall", "2026-12-15T14:03:22.418Z");
        fixtures.run(UUID.fromString(RUN), UUID.fromString(PROJECT), runStatus, "2026-12-15T14:04:00.000Z");
    }

    private void completedModule() {
        run("completed");
        fixtures.runModule(UUID.fromString(RUN), 0, "build_integrity", "completed");
        JsonNode document = Contract.operationExample("/runs/{runId}/modules/{moduleId}/result", "get", "200", "brokenBuild").get("document");
        fixtures.execute(
                "INSERT INTO module_result (run_id, module_id, schema, document) VALUES (?, 'build_integrity', 'build_integrity.summary/1', ?::jsonb)",
                UUID.fromString(RUN),
                JSON.writeValueAsString(document));
    }

    private static RequestSpecification raw() {
        return authed().urlEncodingEnabled(false);
    }

    private static JsonNode example(String method, String status, String name) {
        return Contract.operationExample(OPERATION, method, status, name);
    }

    /** The oldest pending report ends as the worker would end it. */
    private void endLatestReport(Outcome outcome, Instant at) {
        assertTrue(reports.finish(reports.oldestPending().orElseThrow(), at, outcome));
    }

    // ---- the preview ---------------------------------------------------------------------------------

    @Test
    void givenACompletedModule_whenThePreviewIsAsked_thenItIsTheQuestionThatARequestWouldSendAndNoServerIsCalled() {
        completedModule();

        Response response = authed().get(BASE + "/preview");

        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "AiReportPreview");
        JsonNode preview = Contract.json(response.asString());
        assertEquals(RUN, preview.get("runId").asString());
        assertEquals("build_integrity", preview.get("moduleId").asString());
        assertEquals("build_integrity.report/1", preview.get("instructionId").asString());
        assertEquals("en", preview.get("language").asString());
        assertFalse(preview.get("truncated").asBoolean());
        assertTrue(preview.get("systemMessage").asString().contains("BEGIN-<nonce>"), "the real nonce is never shown");
        assertTrue(preview.get("instruction").asString().contains("at most 250 words"));
        List<String> labels = new ArrayList<>();
        preview.get("facts").forEach(fact -> labels.add(fact.get("label").asString()));
        assertEquals(List.of("build", "totals", "omitted"), labels.subList(0, 3));
        assertEquals(
                "name=Starfall version=0.3.1 platform=windows-x64 manifestState=ok",
                preview.get("facts").get(0).get("value").asString());
        assertEquals(0, ScriptedChatClient.WIRE.calls().size(), "a preview never contacts a server");
        assertEquals("no-store", response.header("Cache-Control"));
    }

    @Test
    void givenAnotherLanguageAndAiOff_whenThePreviewIsAsked_thenItWorksAndAnswersInThatLanguage() {
        completedModule();
        AiSettings.language("pt-BR");

        Response response = authed().get(BASE + "/preview");

        assertEquals(200, response.statusCode(), response.asString());
        assertEquals("pt-BR", Contract.json(response.asString()).get("language").asString());
        assertFalse(response.asString().contains(AiSettings.KEY));
    }

    @Test
    void givenARunThatDoesNotExistOrAModuleThatTookNoPart_whenThePreviewIsAsked_thenTheChecksComeInTheContractsOrder() {
        Errors.assertError(authed().get(BASE + "/preview"), 404, "run.not_found", Map.of());
        Errors.assertError(raw().get("/api/v1/runs/not-an-id/modules/build_integrity/ai-report/preview"), 404, "run.not_found", Map.of());

        run("completed");
        Errors.assertError(authed().get(BASE + "/preview"), 404, "module_run.not_found", Map.of());
        Errors.assertError(raw().get("/api/v1/runs/" + RUN + "/modules/UPPER/ai-report/preview"), 404, "module_run.not_found", Map.of());

        fixtures.reset();
        run("running");
        Errors.assertError(authed().get(BASE + "/preview"), 409, "module_run.in_progress", Map.of());
    }

    @Test
    void givenAModuleWithoutAnAiReport_whenThePreviewIsAsked_thenItIsNotFound() {
        completedModule();
        fixtures.runModule(UUID.fromString(RUN), 1, "core", "completed");

        Errors.assertError(authed().get("/api/v1/runs/" + RUN + "/modules/core/ai-report/preview"), 404, "module_run.not_found", Map.of());
    }

    // ---- the request ---------------------------------------------------------------------------------

    @Test
    void givenWorkingSettings_whenAReportIsRequested_thenItIsAcceptedPendingWithItsLocationAndNothingIsCalledByTheRequest() {
        completedModule();
        AiSettings.enable("pt-BR");

        Response accepted = authed().post(BASE);

        assertEquals(202, accepted.statusCode(), accepted.asString());
        Contract.assertConforms(accepted, "AiReport");
        assertEquals("/api/v1/runs/" + RUN + "/modules/build_integrity/ai-report", accepted.header("Location"));
        JsonNode report = Contract.json(accepted.asString());
        assertEquals("pending", report.get("status").asString());
        assertEquals("pt-BR", report.get("language").asString());
        assertEquals("build_integrity.report/1", report.get("instructionId").asString());
        assertTrue(report.get("finishedAt").isNull());
        assertTrue(report.get("text").isNull());
        assertTrue(report.get("failure").isNull());
        JsonNode preview = Contract.json(authed().get(BASE + "/preview").asString());
        assertEquals(preview.get("facts").size(), report.get("facts").get("sent").asInt(), "the report counts the facts of the preview");
        assertEquals(0, ScriptedChatClient.WIRE.calls().size(), "the worker is off here, and the request itself never calls");
        assertFalse(accepted.asString().contains(AiSettings.KEY));
    }

    @Test
    void givenAPendingReport_whenAnotherIsRequested_thenItIsConflictUntilTheFirstEndsAndThenItReplacesIt() {
        completedModule();
        AiSettings.enable("en");
        assertEquals(202, authed().post(BASE).statusCode());

        Errors.assertError(authed().post(BASE), 409, "ai_report.in_progress", Map.of());
        assertEquals("pending", authed().get(BASE).jsonPath().getString("status"));

        endLatestReport(Outcome.ready("A plain text answer."), Instant.now());
        Response ready = authed().get(BASE);
        assertEquals("ready", ready.jsonPath().getString("status"));
        assertEquals("A plain text answer.", ready.jsonPath().getString("text"));

        Response again = authed().post(BASE);
        assertEquals(202, again.statusCode(), again.asString());
        assertEquals("pending", again.jsonPath().getString("status"));
        assertNull(again.jsonPath().getString("text"), "the new report replaces the old answer");
    }

    @Test
    void givenAiOffOrNotConfigured_whenAReportIsRequested_thenItIsConflictAndNothingIsStoredOrCalled() throws IOException {
        completedModule();

        Errors.assertError(authed().post(BASE), 409, "ai.not_available", Map.of("reason", "disabled"));

        AiSettings.enable("en");
        AiSettings.removeKeyStore(secretsDir);
        Errors.assertError(authed().post(BASE), 409, "ai.not_available", Map.of("reason", "not_configured"));

        Errors.assertError(authed().get(BASE), 404, "ai_report.not_found", Map.of());
        assertEquals(0, ScriptedChatClient.WIRE.calls().size());
    }

    @Test
    void givenAPendingReport_whenAiIsTurnedOffAndAReportIsRequested_thenAiNotAvailableComesBeforeReportInProgress() {
        completedModule();
        AiSettings.enable("en");
        assertEquals(202, authed().post(BASE).statusCode());
        Errors.assertError(authed().post(BASE), 409, "ai_report.in_progress", Map.of());

        Response off = AiSettings.patch("{\"ai\":{\"enabled\":false}}");
        assertEquals(200, off.statusCode(), off.asString());

        Errors.assertError(authed().post(BASE), 409, "ai.not_available", Map.of("reason", "disabled"));
        assertEquals("pending", authed().get(BASE).jsonPath().getString("status"), "the pending report is left as it was");
    }

    @Test
    void givenTheChecksOfTheRequest_whenEachFails_thenTheFirstOneInTheContractsOrderWins() {
        // the run first, even when AI is off
        Errors.assertError(authed().post(BASE), 404, "run.not_found", Map.of());

        // then the module's row (404, or 409 while it runs), then whether it has an AI report; the operation's own checks
        // follow: AI available (ai.not_available) before a report that is pending (ai_report.in_progress)
        run("completed");
        Errors.assertError(authed().post(BASE), 404, "module_run.not_found", Map.of());
        fixtures.runModule(UUID.fromString(RUN), 0, "core", "completed");
        Errors.assertError(authed().post("/api/v1/runs/" + RUN + "/modules/core/ai-report"), 404, "module_run.not_found", Map.of());

        fixtures.reset();
        run("running");
        Errors.assertError(authed().post(BASE), 409, "module_run.in_progress", Map.of());

        fixtures.reset();
        completedModule();
        Errors.assertError(authed().post(BASE), 409, "ai.not_available", Map.of("reason", "disabled"));
    }

    @Test
    void givenABodyThatIsNotEmpty_whenAReportIsRequested_thenItIsMalformedBeforeAnythingIsLookedUp() throws IOException {
        // no run exists: the body is judged first
        Errors.assertError(authed().contentType("application/json").body("{}").post(BASE), 400, "request.malformed", Map.of());
        Errors.assertError(authed().contentType("text/plain").body("x").post(BASE), 400, "request.malformed", Map.of());

        String head = "POST " + BASE + " HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer " + token() + "\r\n";
        RawHttp.Response chunked = RawHttp.sendChunked(head, List.of("{}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(400, chunked.status());
        assertTrue(chunked.body().contains("request.malformed"), chunked.body());
    }

    @Test
    void givenAnEmptyBody_whenAReportIsRequested_thenItIsNotABody() throws IOException {
        String head = "POST " + BASE + " HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer " + token() + "\r\n";

        // no run: the empty body got through to the run check, which is a 404
        assertEquals(404, authed().post(BASE).statusCode());
        RawHttp.Response empty = RawHttp.send(head + "Content-Length: 0\r\nConnection: close\r\n\r\n");
        assertEquals(404, empty.status(), empty.body());
        RawHttp.Response chunked = RawHttp.sendChunked(head, List.of());
        assertEquals(404, chunked.status(), chunked.body());
        assertTrue(chunked.body().contains("run.not_found"));
    }

    @Test
    void givenNoToken_whenTheOperationsAreCalled_thenTheyAreUnauthorizedBeforeAnythingElse() {
        completedModule();
        AiSettings.enable("en");

        for (String path : List.of(BASE, BASE + "/preview")) {
            Response get = RestAssured.given().get(path);
            Errors.assertError(get, 401, "auth.token_missing", Map.of());
        }
        Errors.assertError(RestAssured.given().post(BASE), 401, "auth.token_missing", Map.of());
        assertEquals(404, authed().get(BASE).statusCode(), "nothing was stored by the calls without a token");
    }

    // ---- reading the report ---------------------------------------------------------------------------

    @Test
    void givenEachStatus_whenTheReportIsRead_thenTheAnswerIsTheExampleOfTheContractExactly() {
        completedModule();
        AiSettings.enable("en");
        UUID run = UUID.fromString(RUN);

        reports.request(run, "build_integrity", "build_integrity.report/1", "en", 12, false, Instant.parse("2026-12-15T14:03:11.204Z"));
        Contract.assertIsExample(authed().get(BASE), example("get", "200", "pending"), "AiReport");

        endLatestReport(Outcome.ready("The build does not look ready to ship. ..."), Instant.parse("2026-12-15T14:03:19.871Z"));
        Contract.assertIsExample(authed().get(BASE), example("get", "200", "ready"), "AiReport");

        reports.request(run, "build_integrity", "build_integrity.report/1", "en", 12, false, Instant.parse("2026-12-15T14:03:11.204Z"));
        endLatestReport(Outcome.failed("timeout", "total_timeout"), Instant.parse("2026-12-15T14:04:12.530Z"));
        Response failed = authed().get(BASE);
        Contract.assertIsExample(failed, example("get", "200", "failed"), "AiReport");
        assertEquals("no-store", failed.header("Cache-Control"));
    }

    @Test
    void givenAnInterruptedReport_whenItIsRead_thenItHasAStatusAndNoCause() {
        completedModule();
        reports.request(UUID.fromString(RUN), "build_integrity", "build_integrity.report/1", "en", 3, true, Instant.now());
        endLatestReport(Outcome.interrupted(), Instant.now());

        Response response = authed().get(BASE);

        Contract.assertConforms(response, "AiReport");
        assertEquals("interrupted", response.jsonPath().getString("failure.status"));
        assertNull(response.jsonPath().getString("failure.cause"));
        assertTrue(response.jsonPath().getBoolean("facts.truncated"));
    }

    @Test
    void givenNothingWasAsked_whenTheReportIsRead_thenTheNotFoundSaysWhatIsMissing() {
        Errors.assertError(authed().get(BASE), 404, "run.not_found", Map.of());
        Errors.assertError(raw().get("/api/v1/runs/" + RUN.toUpperCase() + "/modules/build_integrity/ai-report"), 404, "run.not_found", Map.of());

        run("completed");
        Errors.assertError(authed().get(BASE), 404, "module_run.not_found", Map.of());

        fixtures.runModule(UUID.fromString(RUN), 0, "build_integrity", "completed");
        Errors.assertError(authed().get(BASE), 404, "ai_report.not_found", Map.of());
        Errors.assertError(raw().get("/api/v1/runs/" + RUN + "/modules/Bad-Id/ai-report"), 404, "module_run.not_found", Map.of());
    }

    @Test
    void givenARunBeingProcessed_whenTheReportIsRead_thenItIsNotFoundRatherThanInProgress() {
        run("running");

        // the contract: a read of the report has 404 answers only
        Errors.assertError(authed().get(BASE), 404, "module_run.not_found", Map.of());
    }

    // ---- delete and methods -----------------------------------------------------------------------------

    @Test
    void givenAPendingReport_whenTheRunIsDeleted_thenTheReportIsGoneWithIt() {
        completedModule();
        AiSettings.enable("en");
        assertEquals(202, authed().post(BASE).statusCode());

        Response deleted = authed().delete("/api/v1/runs/" + RUN);

        assertEquals(204, deleted.statusCode(), deleted.asString());
        Errors.assertError(authed().get(BASE), 404, "run.not_found", Map.of());
        assertTrue(reports.oldestPending().isEmpty(), "the queue has nothing for a deleted run");
    }

    @Test
    void givenAMethodThatTheRouteDoesNotHave_whenCalled_thenItIs405WithTheAllowedMethods() {
        completedModule();

        Response put = authed().put(BASE);
        Errors.assertError(put, 405, "method.not_allowed");
        assertEquals("GET, POST", put.header("Allow"));
        Response delete = authed().delete(BASE);
        assertEquals(405, delete.statusCode());
        assertEquals("GET, POST", delete.header("Allow"));
        Response post = authed().post(BASE + "/preview");
        Errors.assertError(post, 405, "method.not_allowed");
        assertEquals("GET", post.header("Allow"));
    }
}
