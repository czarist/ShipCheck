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
import io.shipcheck.backend.modules.input_sequence.SampleRecordings;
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
import java.util.LinkedHashMap;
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
 * B11, as a user sees it (docs/input-sequence.md, sections 4 to 6 and 8): a real run of the sample recordings with the
 * real pipeline and the real Input Sequence module, the findings and the result read back through the API and compared
 * with the findings that the format document states (8.4), then the AI summary through the three generic operations
 * (preview, request, poll) with only the AI client faked. The expected findings below are written from the contract text,
 * not copied from the output of the code.
 */
@QuarkusTest
@TestProfile(B11AcceptanceTest.WorkersOn.class)
@Tag("acceptance")
class B11AcceptanceTest {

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
    private static final String A = SampleRecordings.A_NAME;
    private static final String B = SampleRecordings.B_NAME;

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

    private JsonNode runOf(Map<String, byte[]> files) throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("racer"));
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            Files.write(folder.resolve(file.getKey()), file.getValue());
        }
        return B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);
    }

    private static Map<String, byte[]> complete() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(SampleRecordings.COMPLETE_NAME, SampleRecordings.session(SampleRecordings.COMPLETE));
        return files;
    }

    private static Map<String, byte[]> broken() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(A, SampleRecordings.session(SampleRecordings.A));
        files.put(B, SampleRecordings.session(SampleRecordings.B));
        return files;
    }

    private static JsonNode findings(JsonNode run) {
        Response response =
                authed().get("/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=input_sequence&sort=path&limit=200");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "FindingList");
        return Contract.json(response.asString()).get("items");
    }

    private static JsonNode result(JsonNode run) {
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/input_sequence/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        return Contract.json(response.asString());
    }

    private static JsonNode golden(String name) throws IOException {
        try (InputStream in = B11AcceptanceTest.class.getResourceAsStream("/golden/" + name)) {
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** {@code code|severity|path|name=value ...}: a finding in a form that does not depend on the order of its members. */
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
            // the API says where in `location`, the golden file of the module test at the top of the finding
            JsonNode where = finding.has("location") ? finding.get("location") : finding;
            lines.add(line(finding.get("code").asString(), finding.get("severity").asString(), where.get("path").asString(), params));
        }
        lines.sort(String::compareTo);
        return lines;
    }

    private static String aiPath(JsonNode run) {
        return "/api/v1/runs/" + run.get("id").asString() + "/modules/input_sequence/ai-report";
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

    // ---- the rules, on the samples of the format document ------------------------------------------------

    @Test
    void givenTheCompleteSample_whenARunIsMade_thenThereIsNoFindingAndTheResultIsTheDocumentOfSection8() throws Exception {
        JsonNode run = runOf(complete());

        assertEquals("completed", run.get("status").asString());
        assertEquals(0, findings(run).size());
        JsonNode result = result(run);
        assertEquals("input_sequence.summary/1", result.get("schema").asString());
        assertEquals(golden("input-sequence-complete.summary.json"), result.get("document"));
        JsonNode left = result.get("document").get("sequences").get(0).get("controls").get(0);
        assertEquals("left_x", left.get("control").asString());
        assertEquals(100, left.get("deadZonePermille").asInt());
        assertEquals(16, left.get("curve").size());
    }

    @Test
    void givenTheBrokenSample_whenARunIsMade_thenItHasTheEightFindingsOfSection8WithTheirExactParams() throws Exception {
        JsonNode run = runOf(broken());

        assertEquals("completed", run.get("status").asString());
        List<String> expected = new ArrayList<>();
        // session A, "aggressive dead zone": the dead zone of the x axis is 200, the y axis 100, the reach of y is 700
        expected.add(line("input_sequence.axes_dead_zone_mismatch", "medium", A,
                Map.of("deviceId", "pad", "stickName", "left", "xDeadZonePermille", 200L, "yDeadZonePermille", 100L, "maxDeadZoneGapPermille", 50L)));
        expected.add(line("input_sequence.axes_range_mismatch", "low", A,
                Map.of("deviceId", "pad", "stickName", "left", "xReachPermille", 1000L, "yReachPermille", 700L, "maxAxisGapPermille", 150L)));
        expected.add(line("input_sequence.axis_asymmetric", "low", A,
                Map.of("deviceId", "pad", "controlName", "left_x", "reachPositivePermille", 1000L, "reachNegativePermille", 800L,
                        "maxAsymmetryPermille", 100L)));
        expected.add(line("input_sequence.dead_zone_large", "medium", A,
                Map.of("deviceId", "pad", "controlName", "left_x", "deadZonePermille", 200L, "maxDeadZonePermille", 150L)));
        // session B, "zero dead zone, laggy button": both axes leak at 50, the button is slow and misses 2 presses of 8
        expected.add(line("input_sequence.dead_zone_small", "medium", B,
                Map.of("deviceId", "pad", "controlName", "left_x", "leakPermille", 50L, "restNoisePermille", 50L)));
        expected.add(line("input_sequence.dead_zone_small", "medium", B,
                Map.of("deviceId", "pad", "controlName", "left_y", "leakPermille", 50L, "restNoisePermille", 50L)));
        expected.add(line("input_sequence.input_ignored", "high", B,
                Map.of("deviceId", "pad", "controlName", "button_a", "onsets", 8L, "unansweredOnsets", 2L, "maxUnansweredPermille", 200L)));
        expected.add(line("input_sequence.response_slow", "medium", B,
                Map.of("deviceId", "pad", "controlName", "button_a", "responseP95Ms", 130L, "maxResponseMs", 100L)));
        expected.sort(String::compareTo);

        JsonNode actual = findings(run);

        assertEquals(expected, lines(actual));
        // the same findings that the golden file of the module test holds
        List<String> golden = lines(golden("input-sequence-broken.json"));
        assertEquals(golden, lines(actual));
        JsonNode result = result(run);
        assertEquals(golden("input-sequence-broken.summary.json"), result.get("document"));
        for (JsonNode finding : actual) {
            assertTrue(finding.get("location").get("line").isNull(), "a recording has no line to point at");
        }
    }

    // ---- the AI summary ------------------------------------------------------------------------------------

    @Test
    void givenTheBrokenSample_whenTheUserPreviewsAndRequestsTheSummary_thenThePreviewedTextIsTheSentTextAndTheFindingsDoNotChange()
            throws Exception {
        String answer = "The controls are not ready to ship. Lower the dead zone of the left stick and speed up button A.";
        ScriptedChatClient.WIRE.answer(answer);
        AiSettings.enable("en");
        JsonNode run = runOf(broken());
        JsonNode before = findings(run);

        Response previewResponse = authed().get(aiPath(run) + "/preview");
        assertEquals(200, previewResponse.statusCode(), previewResponse.asString());
        Contract.assertConforms(previewResponse, "AiReportPreview");
        JsonNode preview = Contract.json(previewResponse.asString());
        assertEquals("input_sequence.report/1", preview.get("instructionId").asString());
        assertFalse(preview.get("truncated").asBoolean());
        // 3 fixed facts, 8 controls and 8 findings
        assertEquals(3 + 8 + 8, preview.get("facts").size());
        List<String> labels = new ArrayList<>();
        preview.get("facts").forEach(fact -> labels.add(fact.get("label").asString()));
        assertEquals("input", labels.get(0));
        assertEquals("thresholds", labels.get(1));
        assertEquals("omitted", labels.get(2));
        assertEquals("finding8", labels.get(labels.size() - 1));

        try (LogCapture log = new LogCapture()) {
            Response accepted = authed().post(aiPath(run));
            assertEquals(202, accepted.statusCode(), accepted.asString());
            Contract.assertConforms(accepted, "AiReport");

            JsonNode report = awaitEnd(aiPath(run));

            assertEquals("ready", report.get("status").asString());
            assertEquals(answer, report.get("text").asString());
            assertEquals("input_sequence.report/1", report.get("instructionId").asString());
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

            // findings and counts, never a file: the codes and the names of the recordings are there, the machine's path is not
            String facts = preview.get("facts").toString();
            assertTrue(facts.contains("input_sequence.dead_zone_large"), facts);
            assertTrue(facts.contains("input_sequence.input_ignored"), facts);
            assertTrue(facts.contains("responseP95Ms=130"), facts);
            assertFalse(facts.contains(tmp.toString()), "no absolute path of the machine is sent");
            assertFalse(sent.user().contains("shipcheck.input-sequence"), "no text of a recording is sent");

            assertEquals(before, findings(run), "the answer is text beside the findings");
            assertFalse(log.contains(AiSettings.KEY), log.lines().toString());
            assertFalse(log.contains(answer), log.lines().toString());
            assertFalse(log.contains(tmp.toString()), log.lines().toString());
            assertFalse(accepted.asString().contains(AiSettings.KEY));
        }
    }

    @Test
    void givenAiOff_whenTheSummaryIsRequested_thenItIsConflictNoCallIsMadeAndThePreviewAndTheRulesStillWork() throws Exception {
        JsonNode run = runOf(broken());

        Errors.assertError(authed().post(aiPath(run)), 409, "ai.not_available", Map.of("reason", "disabled"));

        assertEquals(200, authed().get(aiPath(run) + "/preview").statusCode(), "a preview needs no AI");
        assertEquals(8, findings(run).size(), "the rules do not need the AI");
        assertEquals(0, ScriptedChatClient.WIRE.calls().size());
    }

    @Test
    void givenTheCompleteSample_whenTheSummaryIsPreviewed_thenThereIsNoFindingFactAndTheControlsAreDescribed() throws Exception {
        JsonNode run = runOf(complete());

        JsonNode preview = Contract.json(authed().get(aiPath(run) + "/preview").asString());

        assertEquals("input_sequence.report/1", preview.get("instructionId").asString());
        assertEquals(3 + 4, preview.get("facts").size());
        assertEquals("findings=0 controls=0", preview.get("facts").get(2).get("value").asString());
    }
}
