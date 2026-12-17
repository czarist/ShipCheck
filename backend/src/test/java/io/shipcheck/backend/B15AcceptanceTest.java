package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.ai.FakeWire;
import io.shipcheck.backend.ai.ScriptedChatClient;
import io.shipcheck.backend.modules.performance_budget.SampleCaptures;
import io.shipcheck.backend.support.AiSettings;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.LogCapture;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * B15, as a user sees it (docs/performance-budget.md, sections 4 to 6 and 8): a real run of the sample captures with the real
 * pipeline and the real Performance Budget module, the findings and the result read back through the API and compared with
 * what the format document states (8.3, 8.4), the module list, then the AI summary through the three generic operations with
 * only the AI client faked. The expected findings are written from the document, not copied from the output of the code.
 */
@QuarkusTest
@TestProfile(B15AcceptanceTest.WorkersOn.class)
@Tag("acceptance")
class B15AcceptanceTest {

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

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern NONCE = Pattern.compile("BEGIN-([0-9a-f]{32})");
    private static final String FILE = SampleCaptures.NAME;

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

    private JsonNode runOf(byte[] capture) throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("racer"));
        Files.write(folder.resolve(FILE), capture);
        return B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);
    }

    private static JsonNode findings(JsonNode run) {
        Response response = authed().get(
                "/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=performance_budget&sort=path&limit=200");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "FindingList");
        return Contract.json(response.asString()).get("items");
    }

    private static JsonNode result(JsonNode run) {
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/performance_budget/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        return Contract.json(response.asString());
    }

    private static JsonNode golden(String name) throws IOException {
        try (InputStream in = B15AcceptanceTest.class.getResourceAsStream("/golden/" + name)) {
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static String line(String code, String severity, String path, Map<String, ?> params) {
        return code + "|" + severity + "|" + path + "|" + new TreeMap<>(params);
    }

    private static String line(String code, String severity, Map<String, ?> params) {
        return line(code, severity, FILE, params);
    }

    private static List<String> lines(JsonNode findings) {
        List<String> lines = new ArrayList<>();
        for (JsonNode finding : findings) {
            Map<String, Object> params = new TreeMap<>();
            finding.get("params").properties().forEach(entry -> params.put(entry.getKey(), entry.getValue().isNumber()
                    ? (Object) entry.getValue().asLong()
                    : entry.getValue().asString()));
            JsonNode where = finding.has("location") ? finding.get("location") : finding;
            lines.add(line(finding.get("code").asString(), finding.get("severity").asString(), where.get("path").asString(), params));
        }
        lines.sort(String::compareTo);
        return lines;
    }

    private static String aiPath(JsonNode run) {
        return "/api/v1/runs/" + run.get("id").asString() + "/modules/performance_budget/ai-report";
    }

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

    // ---- the rules, on the samples of the format document -------------------------------------------------

    @Test
    void givenTheCompleteSample_whenARunIsMade_thenThereIsNoFindingAndTheResultIsTheDocumentOfSection83() throws Exception {
        JsonNode run = runOf(SampleCaptures.complete());

        assertEquals("completed", run.get("status").asString());
        assertEquals(0, findings(run).size());
        JsonNode result = result(run);
        assertEquals("performance_budget.summary/1", result.get("schema").asString());
        assertEquals(golden("performance-budget-complete.summary.json"), result.get("document"));
        JsonNode forest = result.get("document").get("captures").get(0).get("scenes").get(1);
        assertEquals("forest", forest.get("id").asString());
        assertEquals(20_000, forest.get("frameTimeUs").get("max").asInt());
        assertTrue(forest.get("lowFps").isNull());
        assertTrue(forest.get("memory").get("growthBytesPerMinute").isNull());
    }

    @Test
    void givenTheBrokenSample_whenARunIsMade_thenItHasTheFiveFindingsOfSection84WithTheirExactParams() throws Exception {
        JsonNode run = runOf(SampleCaptures.broken());

        assertEquals("completed", run.get("status").asString());
        List<String> expected = new ArrayList<>();
        expected.add(line("performance_budget.capture_gap", "medium",
                Map.of("sceneId", "boss_arena", "gaps", 1L, "longestGapMs", 1000L, "firstFrameIndex", 3051L, "startMs", 65280L)));
        expected.add(line("performance_budget.draw_calls_over", "medium",
                Map.of("sceneId", "boss_arena", "maxDrawCalls", 3000L, "drawCallsP95", 3400L, "peakDrawCalls", 3400L,
                        "firstFrameIndex", 2630L, "startMs", 52860L)));
        expected.add(line("performance_budget.frame_spikes", "medium",
                Map.of("sceneId", "forest", "spikeMs", 100L, "maxSpikes", 0L, "spikeFrames", 2L, "worstFrameMs", 150L,
                        "firstFrameIndex", 300L, "startMs", 6000L)));
        expected.add(line("performance_budget.low_fps_sustained", "medium",
                Map.of("sceneId", "boss_arena", "minFps", 45L, "sustainMs", 2000L, "lowFpsRuns", 1L, "longestLowFpsMs", 6320L,
                        "lowestFps", 25L, "firstFrameIndex", 2652L, "startMs", 53340L)));
        expected.add(line("performance_budget.memory_growth", "medium",
                Map.of("sceneId", "forest", "maxGrowthBytesPerMinute", 62_914_560L, "growthBytesPerMinute", 157_286_400L,
                        "memoryStartBytes", 633_339_904L, "memoryEndBytes", 727_711_744L, "firstFrameIndex", 250L,
                        "startMs", 5000L)));
        expected.sort(String::compareTo);

        JsonNode actual = findings(run);

        assertEquals(expected, lines(actual));
        assertEquals(lines(golden("performance-budget-broken.json")), lines(actual));
        assertEquals(golden("performance-budget-broken.summary.json"), result(run).get("document"));
        for (JsonNode finding : actual) {
            assertTrue(finding.get("location").get("line").isNull(), "a capture has no line to point at");
        }
    }

    @Test
    void givenTheModuleList_whenRead_thenPerformanceBudgetIsReadyWithElevenCodesAndAnAiReport() {
        Response response = authed().get("/api/v1/modules");

        assertEquals(200, response.statusCode());
        Contract.assertConforms(response, "ModuleList");
        for (JsonNode item : Contract.json(response.asString()).get("items")) {
            if (item.get("id").asString().equals("performance_budget")) {
                assertEquals("ready", item.get("state").asString());
                assertTrue(item.get("aiReport").asBoolean());
                assertEquals(11, item.get("findingCodes").size());
                return;
            }
        }
        throw new AssertionError("performance_budget is not in the list: " + response.asString());
    }

    // ---- the AI summary ------------------------------------------------------------------------------------

    @Test
    void givenTheBrokenSample_whenTheUserPreviewsAndRequestsTheSummary_thenThePreviewedTextIsTheSentTextAndTheFindingsDoNotChange()
            throws Exception {
        String answer = "The boss arena drops to 25 FPS after the draw calls rise. Hypothesis to check with a profiler: batching.";
        ScriptedChatClient.WIRE.answer(answer);
        AiSettings.enable("en");
        JsonNode run = runOf(SampleCaptures.broken());
        JsonNode before = findings(run);

        Response previewResponse = authed().get(aiPath(run) + "/preview");
        assertEquals(200, previewResponse.statusCode(), previewResponse.asString());
        Contract.assertConforms(previewResponse, "AiReportPreview");
        JsonNode preview = Contract.json(previewResponse.asString());
        assertEquals("performance_budget.report/1", preview.get("instructionId").asString());
        assertFalse(preview.get("truncated").asBoolean());
        // 3 fixed facts, 3 scenes and 5 findings
        assertEquals(3 + 3 + 5, preview.get("facts").size());
        List<String> labels = new ArrayList<>();
        preview.get("facts").forEach(fact -> labels.add(fact.get("label").asString()));
        assertEquals("input", labels.get(0));
        assertEquals("thresholds", labels.get(1));
        assertEquals("omitted", labels.get(2));
        assertEquals("scene1", labels.get(3));
        assertEquals("finding5", labels.get(labels.size() - 1));

        try (LogCapture log = new LogCapture()) {
            Response accepted = authed().post(aiPath(run));
            assertEquals(202, accepted.statusCode(), accepted.asString());
            Contract.assertConforms(accepted, "AiReport");

            JsonNode report = awaitEnd(aiPath(run));

            assertEquals("ready", report.get("status").asString());
            assertEquals(answer, report.get("text").asString());
            assertEquals("performance_budget.report/1", report.get("instructionId").asString());
            assertEquals(preview.get("facts").size(), report.get("facts").get("sent").asInt());

            List<FakeWire.Sent> calls = ScriptedChatClient.WIRE.calls();
            assertEquals(1, calls.size());
            FakeWire.Sent sent = calls.get(0);
            Matcher nonce = NONCE.matcher(sent.system());
            assertTrue(nonce.find(), "the system message names the delimiters of the data");
            assertTrue(sent.user().startsWith("Task:\n" + preview.get("instruction").asString() + "\n"), "the instruction is the task");
            String begin = "BEGIN-" + nonce.group(1) + "\n";
            String data = sent.user().substring(sent.user().indexOf(begin) + begin.length(), sent.user().lastIndexOf("\nEND-" + nonce.group(1)));
            assertEquals(preview.get("facts"), JSON.readTree(data).get("facts"), "the facts that were sent are the facts that were previewed");

            // findings and counts, never a file: the codes and the name of the capture are there, the machine's path is not
            String facts = preview.get("facts").toString();
            assertTrue(facts.contains("performance_budget.low_fps_sustained"), facts);
            assertTrue(facts.contains("lowestFps=25"), facts);
            assertTrue(facts.contains("scene=boss_arena"), facts);
            assertFalse(facts.contains(tmp.toString()), "no absolute path of the machine is sent");
            assertFalse(sent.user().contains("shipcheck.perf-capture"), "no text of a capture is sent");
            assertFalse(sent.user().contains("[1000000,"), "no row of frames is sent");

            assertEquals(before, findings(run), "the answer is text beside the findings");
            assertFalse(log.contains(AiSettings.KEY), log.lines().toString());
            assertFalse(log.contains(answer), log.lines().toString());
            assertFalse(log.contains(tmp.toString()), log.lines().toString());
            assertFalse(accepted.asString().contains(AiSettings.KEY));
        }
    }

    @Test
    void givenAiOff_whenTheSummaryIsRequested_thenItIsConflictNoCallIsMadeAndThePreviewAndTheRulesStillWork() throws Exception {
        JsonNode run = runOf(SampleCaptures.broken());

        Errors.assertError(authed().post(aiPath(run)), 409, "ai.not_available", Map.of("reason", "disabled"));

        assertEquals(200, authed().get(aiPath(run) + "/preview").statusCode(), "a preview needs no AI");
        assertEquals(5, findings(run).size(), "the rules do not need the AI");
        assertEquals(0, ScriptedChatClient.WIRE.calls().size());
    }

    @Test
    void givenTheCompleteSample_whenTheSummaryIsPreviewed_thenThereIsNoFindingFactAndTheScenesAreDescribed() throws Exception {
        JsonNode run = runOf(SampleCaptures.complete());

        JsonNode preview = Contract.json(authed().get(aiPath(run) + "/preview").asString());

        assertEquals("performance_budget.report/1", preview.get("instructionId").asString());
        assertEquals(3 + 3, preview.get("facts").size());
        assertEquals("findings=0 scenes=0", preview.get("facts").get(2).get("value").asString());
    }
}
