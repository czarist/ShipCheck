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
import io.shipcheck.backend.modules.session_stability.SampleSessions;
import io.shipcheck.backend.support.AiSettings;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.LogCapture;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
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
 * B30, as a user sees it (docs/session-stability.md, sections 4 to 6 and 8): a real run of the sample logs with the real
 * pipeline and the real Session Stability module, the findings and the result read back through the API and compared with
 * what the format document states (8.3, 8.4, 8.5), the module list, then the AI summary through the three generic operations
 * with only the AI client faked. The expected findings are written from the document, not copied from the output of the code.
 */
@QuarkusTest
@TestProfile(B30AcceptanceTest.WorkersOn.class)
@Tag("acceptance")
class B30AcceptanceTest {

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
    private static final String FILE = SampleSessions.NAME;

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

    private JsonNode runOf(byte[] log) throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("soak"));
        Files.write(folder.resolve(FILE), log);
        return B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);
    }

    private static JsonNode findings(JsonNode run) {
        Response response = authed().get(
                "/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=session_stability&sort=path&limit=200");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "FindingList");
        return Contract.json(response.asString()).get("items");
    }

    private static JsonNode result(JsonNode run) {
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/session_stability/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        return Contract.json(response.asString());
    }

    private static JsonNode golden(String name) throws IOException {
        try (InputStream in = B30AcceptanceTest.class.getResourceAsStream("/golden/" + name)) {
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static String line(String code, String severity, String path, Map<String, ?> params) {
        return code + "|" + severity + "|" + path + "|" + new TreeMap<>(params);
    }

    private static List<String> lines(JsonNode findings) {
        List<String> lines = new ArrayList<>();
        for (JsonNode finding : findings) {
            Map<String, Object> params = new TreeMap<>();
            finding.get("params").properties().forEach(entry -> params.put(entry.getKey(), entry.getValue().isNumber()
                    ? (Object) entry.getValue().asLong()
                    : entry.getValue().asString()));
            lines.add(finding.get("code").asString() + "|" + finding.get("severity").asString() + "|"
                    + finding.get("location").get("path").asString() + "|" + params);
        }
        lines.sort(String::compareTo);
        return lines;
    }

    /** The four findings of docs/session-stability.md 8.4, written from the document, with the path of the log. */
    private static List<String> expected(String path) {
        List<String> expected = new ArrayList<>(List.of(
                line("session_stability.bytes_leak_suspected", "medium", path, Map.of(
                        "analyzedMs", 3_300_000L, "endBytes", 1_558_183_936L, "maxTrendBytesPerMinute", 5_242_880L,
                        "resourceId", "process_memory", "resourceKind", "memory", "startBytes", 838_860_800L,
                        "trendBytesPerMinute", 15_733_657L)),
                line("session_stability.bytes_step_up", "low", path, Map.of(
                        "minStepBytes", 52_428_800L, "resourceId", "gpu_memory", "resourceKind", "gpu_memory",
                        "stepBytes", 536_870_912L, "stepMs", 1_898_437L)),
                line("session_stability.resource_not_judged", "low", path, Map.of(
                        "analyzedMs", 420_000L, "binsFilled", 32L, "minAnalyzedMs", 900_000L, "minBins", 24L, "minSamples", 64L,
                        "notJudgedReason", "too_short", "resourceId", "scene_objects", "windowSamples", 43L)),
                line("session_stability.series_gap", "low", path, Map.of(
                        "firstGapMs", 2_690_000L, "longestSampleGapMs", 200_000L, "maxGapMs", 60_000L,
                        "resourceId", "open_handles", "sampleGaps", 1L))));
        expected.sort(String::compareTo);
        return expected;
    }

    private static String aiPath(JsonNode run) {
        return "/api/v1/runs/" + run.get("id").asString() + "/modules/session_stability/ai-report";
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

    private static JsonNode runWith(String project, Path path, String kind, String moduleIds) throws Exception {
        Response accepted = authed()
                .contentType("application/json")
                .body("{\"input\":{\"kind\":\"" + kind + "\",\"path\":" + JSON.writeValueAsString(path.toString()) + "}"
                        + (moduleIds == null ? "" : ",\"moduleIds\":" + moduleIds) + "}")
                .post("/api/v1/projects/" + project + "/runs");
        assertEquals(202, accepted.statusCode(), accepted.asString());
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < end) {
            JsonNode run = Contract.json(authed().get(accepted.header("Location")).asString());
            if (run.get("status").asString().equals("completed") || run.get("status").asString().equals("failed")) {
                return run;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the run did not end in time");
    }

    // ---- the rules, on the samples of the format document ---------------------------------------------------------

    @Test
    void givenTheCompleteSample_whenARunIsMade_thenThereIsNoFindingAndTheResultIsTheDocumentOfSection83() throws Exception {
        JsonNode run = runOf(SampleSessions.complete());

        assertEquals("completed", run.get("status").asString());
        assertEquals(0, findings(run).size());
        JsonNode result = result(run);
        assertEquals("0.1.0", result.get("moduleVersion").asString());
        assertEquals("session_stability.summary/1", result.get("schema").asString());
        assertEquals(golden("session-stability-complete.summary.json"), result.get("document"));
        for (JsonNode resource : result.get("document").get("logs").get(0).get("resources")) {
            assertEquals("stable", resource.get("trend").asString());
            assertEquals(0, resource.get("ratePerMinute").asInt());
        }
    }

    @Test
    void givenTheBrokenSample_whenARunIsMade_thenItHasTheFourFindingsOfSection84WithTheirExactParams() throws Exception {
        JsonNode run = runOf(SampleSessions.broken());

        JsonNode actual = findings(run);

        assertEquals(expected(FILE), lines(actual));
        for (JsonNode finding : actual) {
            assertTrue(finding.get("location").get("line").isNull(), "a series file has no line to point at");
        }
        assertEquals(golden("session-stability-broken.summary.json"), result(run).get("document"));
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenARunIsMade_thenTheFindingsAreThoseOfSection84WithTheWrapperInThePath()
            throws Exception {
        Path zip = tmp.resolve("soak-wrapped.zip");
        try (OutputStream file = Files.newOutputStream(zip);
                ZipOutputStream out = new ZipOutputStream(file)) {
            out.putNextEntry(new ZipEntry("Soak-0.3/" + FILE));
            out.write(SampleSessions.broken());
            out.closeEntry();
            out.putNextEntry(new ZipEntry("__MACOSX/Soak-0.3/._" + FILE));
            out.write(new byte[] {1, 2, 3});
            out.closeEntry();
        }

        JsonNode run = runWith(B8AcceptanceTest.createProject(), zip, "zip", "[\"session_stability\"]");

        assertEquals("completed", run.get("status").asString());
        assertEquals(expected("Soak-0.3/" + FILE), lines(findings(run)));
        assertEquals("Soak-0.3/" + FILE, result(run).get("document").get("logs").get(0).get("path").asString());
    }

    @Test
    void givenTheBrokenSampleAsTheOnlyModule_whenARunIsMade_thenTheSameFindingsComeWithModuleIds() throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("only"));
        Files.write(folder.resolve(FILE), SampleSessions.broken());

        JsonNode run = runWith(B8AcceptanceTest.createProject(), folder, "folder", "[\"session_stability\"]");

        assertEquals("completed", run.get("status").asString());
        assertEquals(expected(FILE), lines(findings(run)));
    }

    @Test
    void givenTheModuleList_whenRead_thenSessionStabilityIsReadyWithNineCodesAndAnAiReport() {
        Response response = authed().get("/api/v1/modules");

        assertEquals(200, response.statusCode());
        Contract.assertConforms(response, "ModuleList");
        for (JsonNode item : Contract.json(response.asString()).get("items")) {
            if (item.get("id").asString().equals("session_stability")) {
                assertEquals("ready", item.get("state").asString());
                assertTrue(item.get("aiReport").asBoolean());
                assertEquals(9, item.get("findingCodes").size());
                return;
            }
        }
        throw new AssertionError("session_stability is not in the list: " + response.asString());
    }

    // ---- the AI summary ------------------------------------------------------------------------------------

    @Test
    void givenTheBrokenSample_whenTheUserPreviewsAndRequestsTheSummary_thenThePreviewedTextIsTheSentTextAndTheFindingsDoNotChange()
            throws Exception {
        String answer = "The process memory keeps growing. Hypothesis to check in the game: objects that are never released.";
        ScriptedChatClient.WIRE.answer(answer);
        AiSettings.enable("en");
        JsonNode run = runOf(SampleSessions.broken());
        JsonNode before = findings(run);

        Response previewResponse = authed().get(aiPath(run) + "/preview");
        assertEquals(200, previewResponse.statusCode(), previewResponse.asString());
        Contract.assertConforms(previewResponse, "AiReportPreview");
        JsonNode preview = Contract.json(previewResponse.asString());
        assertEquals("session_stability.report/1", preview.get("instructionId").asString());
        assertFalse(preview.get("truncated").asBoolean());
        // input, thresholds, omitted, 5 resources and 4 findings
        assertEquals(3 + 5 + 4, preview.get("facts").size());
        List<String> labels = new ArrayList<>();
        preview.get("facts").forEach(fact -> labels.add(fact.get("label").asString()));
        assertEquals(List.of("input", "thresholds", "omitted", "resource1"), labels.subList(0, 4));
        assertEquals("finding4", labels.get(labels.size() - 1));

        try (LogCapture log = new LogCapture()) {
            Response accepted = authed().post(aiPath(run));
            assertEquals(202, accepted.statusCode(), accepted.asString());
            Contract.assertConforms(accepted, "AiReport");

            JsonNode report = awaitEnd(aiPath(run));

            assertEquals("ready", report.get("status").asString());
            assertEquals(answer, report.get("text").asString());
            assertEquals("session_stability.report/1", report.get("instructionId").asString());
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

            // findings and counts, never a file: the codes, the ids and the rates are there, the machine's path and the samples are not
            String facts = preview.get("facts").toString();
            assertTrue(facts.contains("session_stability.bytes_leak_suspected"), facts);
            assertTrue(facts.contains("res=process_memory"), facts);
            assertTrue(facts.contains("rate=15733657"), facts);
            assertTrue(facts.contains("step=536870912@1898437"), facts);
            assertFalse(facts.contains(tmp.toString()), "no absolute path of the machine is sent");
            assertFalse(sent.user().contains("shipcheck.session-stability\""), "no text of a series file is sent");
            assertFalse(sent.user().contains("\"formatVersion\""), "no member of a series file is sent");
            assertFalse(sent.user().contains("7200000"), "no sample of a series file is sent");

            assertEquals(before, findings(run), "the answer is text beside the findings");
            assertFalse(log.contains(AiSettings.KEY), log.lines().toString());
            assertFalse(log.contains(answer), log.lines().toString());
            assertFalse(log.contains(tmp.toString()), log.lines().toString());
            assertFalse(accepted.asString().contains(AiSettings.KEY));
        }
    }

    @Test
    void givenAiOff_whenTheSummaryIsRequested_thenItIsConflictNoCallIsMadeAndThePreviewAndTheRulesStillWork() throws Exception {
        JsonNode run = runOf(SampleSessions.broken());

        Errors.assertError(authed().post(aiPath(run)), 409, "ai.not_available", Map.of("reason", "disabled"));

        assertEquals(200, authed().get(aiPath(run) + "/preview").statusCode(), "a preview needs no AI");
        assertEquals(expected(FILE), lines(findings(run)), "the rules do not need the AI");
        assertEquals(0, ScriptedChatClient.WIRE.calls().size());
    }

    @Test
    void givenTheCompleteSample_whenTheSummaryIsPreviewed_thenThereAreOnlyTheCountsAndTheThreeStableResources() throws Exception {
        JsonNode run = runOf(SampleSessions.complete());

        JsonNode preview = Contract.json(authed().get(aiPath(run) + "/preview").asString());

        assertEquals("session_stability.report/1", preview.get("instructionId").asString());
        assertEquals(3 + 3, preview.get("facts").size());
        assertEquals("findings=0 resources=0", preview.get("facts").get(2).get("value").asString());
    }
}
