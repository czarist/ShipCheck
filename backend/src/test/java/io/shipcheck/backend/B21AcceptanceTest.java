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
import io.shipcheck.backend.modules.audio_cues.SampleAudioLogs;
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
 * B21, as a user sees it (docs/audio-cues.md, sections 4 to 6 and 8): a real run of the sample logs with the real pipeline
 * and the real Audio Cues module, the findings and the result read back through the API and compared with what the format
 * document states (8.3, 8.4), the module list, then the AI summary through the three generic operations with only the AI
 * client faked. The expected findings are written from the document, not copied from the output of the code.
 */
@QuarkusTest
@TestProfile(B21AcceptanceTest.WorkersOn.class)
@Tag("acceptance")
class B21AcceptanceTest {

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
    private static final String FILE = SampleAudioLogs.NAME;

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
        Path folder = Files.createDirectories(tmp.resolve("dungeon"));
        Files.write(folder.resolve(FILE), log);
        return B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);
    }

    private static JsonNode findings(JsonNode run) {
        Response response = authed().get(
                "/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=audio_cues&sort=path&limit=200");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "FindingList");
        return Contract.json(response.asString()).get("items");
    }

    private static JsonNode result(JsonNode run) {
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/audio_cues/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        return Contract.json(response.asString());
    }

    private static JsonNode golden(String name) throws IOException {
        try (InputStream in = B21AcceptanceTest.class.getResourceAsStream("/golden/" + name)) {
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static String line(String code, String severity, Map<String, ?> params) {
        return code + "|" + severity + "|" + FILE + "|" + new TreeMap<>(params);
    }

    private static List<String> lines(JsonNode findings) {
        List<String> lines = new ArrayList<>();
        for (JsonNode finding : findings) {
            Map<String, Object> params = new TreeMap<>();
            finding.get("params").properties().forEach(entry -> params.put(entry.getKey(), entry.getValue().isNumber()
                    ? (Object) entry.getValue().asLong()
                    : entry.getValue().asString()));
            JsonNode where = finding.has("location") ? finding.get("location") : finding;
            lines.add(finding.get("code").asString() + "|" + finding.get("severity").asString() + "|"
                    + where.get("path").asString() + "|" + params);
        }
        lines.sort(String::compareTo);
        return lines;
    }

    private static String aiPath(JsonNode run) {
        return "/api/v1/runs/" + run.get("id").asString() + "/modules/audio_cues/ai-report";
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
        JsonNode run = runOf(SampleAudioLogs.complete());

        assertEquals("completed", run.get("status").asString());
        assertEquals(0, findings(run).size());
        JsonNode result = result(run);
        assertEquals("audio_cues.summary/1", result.get("schema").asString());
        assertEquals(golden("audio-cues-complete.summary.json"), result.get("document"));
        JsonNode door = result.get("document").get("logs").get(0).get("cues").get(2);
        assertEquals("door_open", door.get("id").asString());
        assertEquals(500, door.get("windowMs").asInt());
        assertEquals(2, door.get("covered").asInt());
    }

    @Test
    void givenTheBrokenSample_whenARunIsMade_thenItHasTheSixFindingsOfSection84WithTheirExactParams() throws Exception {
        JsonNode run = runOf(SampleAudioLogs.broken());

        assertEquals("completed", run.get("status").asString());
        List<String> expected = new ArrayList<>();
        expected.add(line("audio_cues.cue_direction_lost", "medium",
                Map.of("cueId", "enemy_footstep_near", "directionLost", 2L, "firstOccurrenceIndex", 5L, "firstOccurrenceMs", 20000L,
                        "maxUncoveredPermille", 0L, "occurrences", 6L, "windowMs", 200L)));
        expected.add(line("audio_cues.cue_never_covered", "high",
                Map.of("cueId", "timer_expired", "firstOccurrenceIndex", 18L, "firstOccurrenceMs", 55000L, "occurrences", 1L,
                        "windowMs", 200L)));
        expected.add(line("audio_cues.cue_not_exercised", "low", Map.of("cueId", "boss_roar")));
        expected.add(line("audio_cues.cue_sometimes_missed", "medium",
                Map.of("cueId", "enemy_footstep_near", "firstOccurrenceIndex", 12L, "firstOccurrenceMs", 40000L,
                        "maxUncoveredPermille", 0L, "missed", 1L, "occurrences", 6L, "windowMs", 200L)));
        expected.add(line("audio_cues.cue_sometimes_missed", "high",
                Map.of("cueId", "objective_complete", "firstOccurrenceIndex", 14L, "firstOccurrenceMs", 45000L,
                        "maxUncoveredPermille", 0L, "missed", 2L, "occurrences", 3L, "windowMs", 200L)));
        expected.add(line("audio_cues.cue_without_alternative", "high", Map.of("cueId", "low_health_beep", "occurrences", 4L)));
        expected.sort(String::compareTo);

        JsonNode actual = findings(run);

        assertEquals(expected, lines(actual));
        assertEquals(lines(golden("audio-cues-broken.json")), lines(actual));
        assertEquals(golden("audio-cues-broken.summary.json"), result(run).get("document"));
        for (JsonNode finding : actual) {
            assertTrue(finding.get("location").get("line").isNull(), "a log has no line to point at");
        }
    }

    @Test
    void givenTheModuleList_whenRead_thenAudioCuesIsReadyWithEightCodesAndAnAiReport() {
        Response response = authed().get("/api/v1/modules");

        assertEquals(200, response.statusCode());
        Contract.assertConforms(response, "ModuleList");
        for (JsonNode item : Contract.json(response.asString()).get("items")) {
            if (item.get("id").asString().equals("audio_cues")) {
                assertEquals("ready", item.get("state").asString());
                assertTrue(item.get("aiReport").asBoolean());
                assertEquals(8, item.get("findingCodes").size());
                return;
            }
        }
        throw new AssertionError("audio_cues is not in the list: " + response.asString());
    }

    // ---- the AI summary ------------------------------------------------------------------------------------

    @Test
    void givenTheBrokenSample_whenTheUserPreviewsAndRequestsTheSummary_thenThePreviewedTextIsTheSentTextAndTheFindingsDoNotChange()
            throws Exception {
        String answer = "The footsteps lose their direction on the left. Hypothesis to check in the game: the radar ping.";
        ScriptedChatClient.WIRE.answer(answer);
        AiSettings.enable("en");
        JsonNode run = runOf(SampleAudioLogs.broken());
        JsonNode before = findings(run);

        Response previewResponse = authed().get(aiPath(run) + "/preview");
        assertEquals(200, previewResponse.statusCode(), previewResponse.asString());
        Contract.assertConforms(previewResponse, "AiReportPreview");
        JsonNode preview = Contract.json(previewResponse.asString());
        assertEquals("audio_cues.report/1", preview.get("instructionId").asString());
        assertFalse(preview.get("truncated").asBoolean());
        // input, thresholds, omitted, shape, 6 cues and 6 findings
        assertEquals(4 + 6 + 6, preview.get("facts").size());
        List<String> labels = new ArrayList<>();
        preview.get("facts").forEach(fact -> labels.add(fact.get("label").asString()));
        assertEquals(List.of("input", "thresholds", "omitted", "shape", "cue1"), labels.subList(0, 5));
        assertEquals("finding6", labels.get(labels.size() - 1));

        try (LogCapture log = new LogCapture()) {
            Response accepted = authed().post(aiPath(run));
            assertEquals(202, accepted.statusCode(), accepted.asString());
            Contract.assertConforms(accepted, "AiReport");

            JsonNode report = awaitEnd(aiPath(run));

            assertEquals("ready", report.get("status").asString());
            assertEquals(answer, report.get("text").asString());
            assertEquals("audio_cues.report/1", report.get("instructionId").asString());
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

            // findings and counts, never a file: the codes and the name of the log are there, the machine's path is not
            String facts = preview.get("facts").toString();
            assertTrue(facts.contains("audio_cues.cue_direction_lost"), facts);
            assertTrue(facts.contains("cue=enemy_footstep_near"), facts);
            assertTrue(facts.contains("uncoveredMs=20000,30000,40000"), facts);
            assertFalse(facts.contains(tmp.toString()), "no absolute path of the machine is sent");
            assertFalse(sent.user().contains("shipcheck.audio-cues"), "no text of a log is sent");
            assertFalse(sent.user().contains("[48000,"), "no row of events is sent");

            assertEquals(before, findings(run), "the answer is text beside the findings");
            assertFalse(log.contains(AiSettings.KEY), log.lines().toString());
            assertFalse(log.contains(answer), log.lines().toString());
            assertFalse(log.contains(tmp.toString()), log.lines().toString());
            assertFalse(accepted.asString().contains(AiSettings.KEY));
        }
    }

    @Test
    void givenAiOff_whenTheSummaryIsRequested_thenItIsConflictNoCallIsMadeAndThePreviewAndTheRulesStillWork() throws Exception {
        JsonNode run = runOf(SampleAudioLogs.broken());

        Errors.assertError(authed().post(aiPath(run)), 409, "ai.not_available", Map.of("reason", "disabled"));

        assertEquals(200, authed().get(aiPath(run) + "/preview").statusCode(), "a preview needs no AI");
        assertEquals(6, findings(run).size(), "the rules do not need the AI");
        assertEquals(0, ScriptedChatClient.WIRE.calls().size());
    }

    @Test
    void givenTheCompleteSample_whenTheSummaryIsPreviewed_thenThereIsNoFindingFactAndTheCuesAreDescribed() throws Exception {
        JsonNode run = runOf(SampleAudioLogs.complete());

        JsonNode preview = Contract.json(authed().get(aiPath(run) + "/preview").asString());

        assertEquals("audio_cues.report/1", preview.get("instructionId").asString());
        assertEquals(4 + 4, preview.get("facts").size());
        assertEquals("findings=0 cues=0", preview.get("facts").get(2).get("value").asString());
    }
}
