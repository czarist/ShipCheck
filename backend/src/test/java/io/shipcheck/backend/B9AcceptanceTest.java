package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.ai.AiResult;
import io.shipcheck.backend.ai.AiResult.Cause;
import io.shipcheck.backend.ai.AiResult.Status;
import io.shipcheck.backend.ai.FakeWire;
import io.shipcheck.backend.ai.ScriptedChatClient;
import io.shipcheck.backend.modules.build_integrity.SampleBuilds;
import io.shipcheck.backend.support.AiSettings;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.LogCapture;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * B9, as a user sees it (docs/manifest.md section 6, docs/api.md "AI report"): a real run of the broken sample build with
 * the real pipeline, then the preview, the request and the poll through the API, the worker on, and only the AI client
 * faked. The text that the preview showed is the text that was sent; the answer is plain text and changes no finding;
 * reports are written one at a time; a delete cancels a pending report; and nothing secret reaches an answer or the log.
 */
@QuarkusTest
@TestProfile(B9AcceptanceTest.WorkersOn.class)
@Tag("acceptance")
class B9AcceptanceTest {

    public static class WorkersOn implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "shipcheck.run.enabled", "true",
                    "shipcheck.run.poll-interval", "50ms",
                    "shipcheck.ai-report.enabled", "true",
                    "shipcheck.ai-report.poll-interval", "50ms");
        }
    }

    private static final Pattern NONCE = Pattern.compile("BEGIN-([0-9a-f]{32})");

    @Inject
    DataSource dataSource;

    @ConfigProperty(name = "shipcheck.secrets-dir")
    String secretsDir;

    @TempDir
    Path tmp;

    Fixtures fixtures;

    @BeforeEach
    void aFreshInstall() throws IOException {
        fixtures = new Fixtures(dataSource);
        fixtures.reset();
        AiSettings.reset(fixtures, secretsDir);
        ScriptedChatClient.WIRE.reset();
    }

    @AfterEach
    void leaveAFreshInstall() throws IOException {
        fixtures.reset();
        AiSettings.reset(fixtures, secretsDir);
        ScriptedChatClient.WIRE.reset();
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private JsonNode brokenRun(String subfolder) throws Exception {
        Path folder = Files.createDirectories(tmp.resolve(subfolder));
        return B8AcceptanceTest.run(B8AcceptanceTest.createProject(), B8AcceptanceTest.folder(folder, SampleBuilds.broken()));
    }

    private static String path(JsonNode run) {
        return "/api/v1/runs/" + run.get("id").asString() + "/modules/build_integrity/ai-report";
    }

    /** Polls the report the way the UI does, until it is not pending any more. */
    private static JsonNode awaitEnd(String path) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < end) {
            Response response = authed().get(path);
            assertEquals(200, response.statusCode(), response.asString());
            Contract.assertConforms(response, "AiReport");
            JsonNode report = Contract.json(response.asString());
            if (!"pending".equals(report.get("status").asString())) {
                return report;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("the report did not end in time");
    }

    private static void awaitTrue(java.util.function.BooleanSupplier condition, String what) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError(what);
            }
            Thread.sleep(10);
        }
    }

    // ---- the tests ----------------------------------------------------------------------------------------

    @Test
    void givenTheBrokenBuild_whenTheUserPreviewsAndRequestsAReport_thenThePreviewedTextIsTheSentTextAndTheAnswerChangesNoFinding()
            throws Exception {
        String answer = "The build is not ready to ship. Restore the missing theme file first, then check the shader.";
        ScriptedChatClient.WIRE.answer(answer);
        AiSettings.enable("pt-BR");
        JsonNode run = brokenRun("build");
        JsonNode findingsBefore = B8AcceptanceTest.findings(run);
        Response previewResponse = authed().get(path(run) + "/preview");
        assertEquals(200, previewResponse.statusCode(), previewResponse.asString());
        Contract.assertConforms(previewResponse, "AiReportPreview");
        JsonNode preview = Contract.json(previewResponse.asString());
        try (LogCapture log = new LogCapture()) {
            Response accepted = authed().post(path(run));
            assertEquals(202, accepted.statusCode(), accepted.asString());
            assertEquals(path(run), accepted.header("Location"));
            Contract.assertConforms(accepted, "AiReport");

            JsonNode report = awaitEnd(path(run));

            assertEquals("ready", report.get("status").asString());
            assertEquals(answer, report.get("text").asString());
            assertTrue(report.get("failure").isNull());
            assertEquals("pt-BR", report.get("language").asString());
            assertEquals("build_integrity.report/1", report.get("instructionId").asString());
            assertEquals(preview.get("facts").size(), report.get("facts").get("sent").asInt());
            assertEquals(preview.get("truncated").asBoolean(), report.get("facts").get("truncated").asBoolean());

            // exactly one call, with what the user configured, and the text that the preview showed
            List<FakeWire.Sent> calls = ScriptedChatClient.WIRE.calls();
            assertEquals(1, calls.size());
            FakeWire.Sent sent = calls.get(0);
            assertEquals(AiSettings.MODEL, sent.model());
            assertEquals(AiSettings.BASE_URL, sent.baseUrl());
            assertEquals(AiSettings.KEY, sent.key());
            Matcher nonce = NONCE.matcher(sent.system());
            assertTrue(nonce.find(), "the system message names the delimiters of the data");
            assertEquals(preview.get("systemMessage").asString(), sent.system().replace(nonce.group(1), "<nonce>"));
            assertTrue(sent.user().startsWith("Task:\n" + preview.get("instruction").asString() + "\n"), "the instruction is the task");
            String begin = "BEGIN-" + nonce.group(1) + "\n";
            String data = sent.user().substring(sent.user().indexOf(begin) + begin.length(), sent.user().lastIndexOf("\nEND-" + nonce.group(1)));
            JsonNode sentData = Contract.json(data);
            assertEquals(preview.get("facts"), sentData.get("facts"), "the facts that were sent are the facts that were previewed");
            assertEquals(preview.get("truncated"), sentData.get("truncated"));
            assertTrue(sent.system().contains("pt-BR"), "the answer is asked in the UI language");

            // the question is made of the findings of the run, never of the files
            String facts = preview.get("facts").toString();
            assertTrue(facts.contains("broken_reference"), facts);
            assertTrue(facts.contains("file_hash_mismatch"), facts);
            assertFalse(facts.contains(tmp.toString()), "no absolute path of the machine is sent");

            // the answer is text beside the findings: they are exactly what they were
            assertEquals(findingsBefore, B8AcceptanceTest.findings(run));
            assertEquals(B8AcceptanceTest.severities(findingsBefore), B8AcceptanceTest.severities(B8AcceptanceTest.findings(run)));

            // nothing secret in the log: no key, no answer, no path of the build, no prompt text
            assertFalse(log.contains(AiSettings.KEY), log.lines().toString());
            assertFalse(log.contains(answer), log.lines().toString());
            assertFalse(log.contains(tmp.toString()), log.lines().toString());
            assertFalse(log.contains("Starfall"), "no text of the build in the log");
            assertFalse(accepted.asString().contains(AiSettings.KEY));
        }
        assertTrue(ScriptedChatClient.WIRE.calls().size() == 1, "the poll and the preview made no call");
    }

    @Test
    void givenAiOffOrWithoutAKey_whenAReportIsRequested_thenItIsConflictNoCallIsMadeAndThePreviewStillWorks() throws Exception {
        JsonNode run = brokenRun("build");

        Errors.assertError(authed().post(path(run)), 409, "ai.not_available", Map.of("reason", "disabled"));
        assertEquals(200, authed().get(path(run) + "/preview").statusCode(), "a preview needs no AI");

        AiSettings.enable("en");
        AiSettings.removeKeyStore(secretsDir);
        Errors.assertError(authed().post(path(run)), 409, "ai.not_available", Map.of("reason", "not_configured"));

        Errors.assertError(authed().get(path(run)), 404, "ai_report.not_found", Map.of());
        assertEquals(0, ScriptedChatClient.WIRE.calls().size());
    }

    @Test
    void givenAServerThatFails_whenAReportIsRequested_thenItFailsWithItsStableCodesAndANewRequestReplacesIt() throws Exception {
        AiSettings.enable("en");
        JsonNode run = brokenRun("build");
        ScriptedChatClient.WIRE.answer(AiResult.of(Status.TIMEOUT, Cause.TOTAL_TIMEOUT));

        assertEquals(202, authed().post(path(run)).statusCode());
        JsonNode failed = awaitEnd(path(run));

        assertEquals("failed", failed.get("status").asString());
        assertEquals("timeout", failed.get("failure").get("status").asString());
        assertEquals("total_timeout", failed.get("failure").get("cause").asString());
        assertTrue(failed.get("text").isNull());
        assertFalse(failed.get("finishedAt").isNull());

        ScriptedChatClient.WIRE.answer("Second try works.");
        assertEquals(202, authed().post(path(run)).statusCode());
        JsonNode ready = awaitEnd(path(run));
        assertEquals("ready", ready.get("status").asString());
        assertEquals("Second try works.", ready.get("text").asString());
        assertTrue(ready.get("failure").isNull());
        assertEquals(2, ScriptedChatClient.WIRE.calls().size());
    }

    @Test
    void givenTwoReportsRequestedTogether_whenTheyAreWritten_thenTheyAreCalledOneAtATimeInTheOrderRequested() throws Exception {
        AiSettings.enable("en");
        JsonNode first = brokenRun("one");
        JsonNode second = brokenRun("two");
        List<String> order = new CopyOnWriteArrayList<>();
        ScriptedChatClient.WIRE.script(sent -> {
            order.add(sent.user());
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return AiResult.ok("Answer number " + order.size() + ".");
        });

        assertEquals(202, authed().post(path(first)).statusCode());
        assertEquals(202, authed().post(path(second)).statusCode());
        assertEquals("pending", authed().get(path(second)).jsonPath().getString("status"), "the second one waits for its turn");

        JsonNode firstEnd = awaitEnd(path(first));
        JsonNode secondEnd = awaitEnd(path(second));

        assertEquals("ready", firstEnd.get("status").asString());
        assertEquals("ready", secondEnd.get("status").asString());
        assertEquals("Answer number 1.", firstEnd.get("text").asString());
        assertEquals("Answer number 2.", secondEnd.get("text").asString());
        assertEquals(1, ScriptedChatClient.WIRE.mostActive(), "never two calls at once, so no report fails busy");
        assertTrue(firstEnd.get("finishedAt").asString().compareTo(secondEnd.get("finishedAt").asString()) <= 0);
    }

    @Test
    void givenALanguageChangedWhileAReportWaits_whenItsTurnComes_thenTheReportRecordsTheLanguageOfTheRequestAndTheCallUsesTheCurrentOne()
            throws Exception {
        AiSettings.enable("en");
        JsonNode first = brokenRun("one");
        JsonNode second = brokenRun("two");
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        ScriptedChatClient.WIRE.script(sent -> {
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return AiResult.ok("Answer.");
        });
        assertEquals(202, authed().post(path(first)).statusCode());
        awaitTrue(() -> ScriptedChatClient.WIRE.calls().size() == 1, "the first call did not start");
        assertEquals(202, authed().post(path(second)).statusCode());

        AiSettings.language("pt-BR");
        release.countDown();
        awaitEnd(path(first));
        JsonNode report = awaitEnd(path(second));

        assertEquals("ready", report.get("status").asString());
        assertEquals("en", report.get("language").asString(), "the report records the language of its request");
        List<FakeWire.Sent> calls = ScriptedChatClient.WIRE.calls();
        assertEquals(2, calls.size());
        assertFalse(calls.get(0).system().contains("pt-BR"));
        assertTrue(calls.get(1).system().contains("pt-BR"), "the call reads the settings when its turn comes");
    }

    @Test
    void givenAReportBeingWritten_whenTheRunIsDeleted_thenTheCallIsToldToStopTheAnswerIsDroppedAndTheNextReportIsWritten() throws Exception {
        AiSettings.enable("en");
        JsonNode doomed = brokenRun("one");
        JsonNode other = brokenRun("two");
        AtomicBoolean toldToStop = new AtomicBoolean();
        ScriptedChatClient.WIRE.script(sent -> {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!sent.cancelled().getAsBoolean() && System.nanoTime() < end) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            toldToStop.set(sent.cancelled().getAsBoolean());
            return AiResult.of(Status.UNAVAILABLE, Cause.CANCELLED);
        });
        assertEquals(202, authed().post(path(doomed)).statusCode());
        awaitTrue(() -> ScriptedChatClient.WIRE.calls().size() == 1, "the call did not start");

        Response deleted = authed().delete("/api/v1/runs/" + doomed.get("id").asString());

        assertEquals(204, deleted.statusCode(), deleted.asString());
        awaitTrue(toldToStop::get, "the call was not told to stop after the delete");
        Errors.assertError(authed().get(path(doomed)), 404, "run.not_found", Map.of());

        // the queue goes on: the worker is free for the next report
        ScriptedChatClient.WIRE.answer("The other build is fine.");
        assertEquals(202, authed().post(path(other)).statusCode());
        JsonNode ready = awaitEnd(path(other));
        assertEquals("ready", ready.get("status").asString());
        assertEquals("The other build is fine.", ready.get("text").asString());
        assertEquals(1, ScriptedChatClient.WIRE.mostActive());
    }

    @Test
    void givenAModuleThatCannotWriteAReport_whenOneIsAskedOrRead_thenItIsTheModuleRunThatIsNotFound() throws Exception {
        AiSettings.enable("en");
        JsonNode run = brokenRun("build");
        List<String> codes = new ArrayList<>();

        codes.add(authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/nope/ai-report").jsonPath().getString("code"));
        codes.add(authed().post("/api/v1/runs/" + run.get("id").asString() + "/modules/core/ai-report").jsonPath().getString("code"));

        assertEquals(List.of("module_run.not_found", "module_run.not_found"), codes);
        assertEquals(0, ScriptedChatClient.WIRE.calls().size());
    }
}
