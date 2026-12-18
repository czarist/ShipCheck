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
import io.shipcheck.backend.modules.layout_stress.SampleLayoutExports;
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
 * B28, as a user sees it (docs/layout-stress.md, sections 4 to 6 and 8): a real run of the sample exports with the real
 * pipeline and the real Layout Stress module, the findings and the result read back through the API and compared with what
 * the format document states (8.3, 8.4), the module list, then the AI summary through the three generic operations with
 * only the AI client faked. The expected findings are written from the document, not copied from the output of the code.
 */
@QuarkusTest
@TestProfile(B28AcceptanceTest.WorkersOn.class)
@Tag("acceptance")
class B28AcceptanceTest {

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
    private static final String FILE = SampleLayoutExports.NAME;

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

    private JsonNode runOf(byte[] export) throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("menus"));
        Files.write(folder.resolve(FILE), export);
        return B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);
    }

    private static JsonNode findings(JsonNode run) {
        Response response = authed().get(
                "/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=layout_stress&sort=path&limit=200");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "FindingList");
        return Contract.json(response.asString()).get("items");
    }

    private static JsonNode result(JsonNode run) {
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/layout_stress/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        return Contract.json(response.asString());
    }

    private static JsonNode golden(String name) throws IOException {
        try (InputStream in = B28AcceptanceTest.class.getResourceAsStream("/golden/" + name)) {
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

    private static Map<String, Object> at(String screen, int width, int height, String element, Object... more) {
        Map<String, Object> params = new TreeMap<>();
        params.put("screenId", screen);
        params.put("viewportWidthPx", (long) width);
        params.put("viewportHeightPx", (long) height);
        params.put("elementId", element);
        for (int i = 0; i < more.length; i += 2) {
            params.put((String) more[i], more[i + 1]);
        }
        return params;
    }

    private static String aiPath(JsonNode run) {
        return "/api/v1/runs/" + run.get("id").asString() + "/modules/layout_stress/ai-report";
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

    // ---- the rules, on the samples of the format document ---------------------------------------------------------

    @Test
    void givenTheCompleteSample_whenARunIsMade_thenThereIsNoFindingAndTheResultIsTheDocumentOfSection83() throws Exception {
        JsonNode run = runOf(SampleLayoutExports.complete());

        assertEquals("completed", run.get("status").asString());
        assertEquals(0, findings(run).size());
        JsonNode result = result(run);
        assertEquals("0.1.0", result.get("moduleVersion").asString());
        assertEquals("layout_stress.summary/1", result.get("schema").asString());
        assertEquals(golden("layout-stress-complete.summary.json"), result.get("document"));
        JsonNode entry = result.get("document").get("exports").get(0);
        assertEquals(0, entry.get("failingElements").asInt());
        assertEquals(3, entry.get("layouts").size());
    }

    @Test
    void givenTheBrokenSample_whenARunIsMade_thenItHasTheTenFindingsOfSection84WithTheirExactParams() throws Exception {
        JsonNode run = runOf(SampleLayoutExports.broken());

        JsonNode actual = findings(run);

        List<String> expected = new ArrayList<>(List.of(
                line("layout_stress.element_clipped", "high", at("inventory", 3440, 1440, "use_button", "clippedPermille", 1000L)),
                line("layout_stress.element_offscreen", "high", at("inventory", 1280, 720, "use_button")),
                line("layout_stress.element_outside_safe_area", "medium",
                        at("hud", 1280, 720, "health_text", "outsideSafeAreaPermille", 120L)),
                line("layout_stress.element_outside_viewport", "medium",
                        at("inventory", 3440, 1440, "item_icon", "outsideViewportPermille", 208L)),
                line("layout_stress.element_outside_viewport", "high",
                        at("inventory", 3440, 1440, "use_button", "outsideViewportPermille", 777L)),
                line("layout_stress.interactive_covered", "high",
                        at("hud", 1280, 720, "shop_button", "coveringElementId", "shop_popup_button")),
                line("layout_stress.interactive_overlap", "medium",
                        at("hud", 1280, 720, "heal_button", "otherElementId", "buff_button", "overlapPermille", 400L)),
                line("layout_stress.target_too_small", "medium",
                        at("hud", 1280, 720, "menu_button", "widthPx", 80L, "heightPx", 20L, "requiredPx", 24L)),
                line("layout_stress.target_too_small", "high",
                        at("hud", 1280, 720, "mute_button", "widthPx", 10L, "heightPx", 10L, "requiredPx", 24L)),
                line("layout_stress.text_overflow", "medium", at("inventory", 3440, 1440, "title"))));
        expected.sort(String::compareTo);
        assertEquals(expected, lines(actual));
        for (JsonNode finding : actual) {
            assertTrue(finding.get("location").get("line").isNull(), "an export has no line to point at");
        }
        assertEquals(golden("layout-stress-broken.summary.json"), result(run).get("document"));
    }

    @Test
    void givenTheBrokenSampleAsTheOnlyModule_whenARunIsMade_thenTheSameFindingsComeWithModuleIds() throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("only"));
        Files.write(folder.resolve(FILE), SampleLayoutExports.broken());
        String project = B8AcceptanceTest.createProject();
        Response accepted = authed()
                .contentType("application/json")
                .body("{\"input\":{\"kind\":\"folder\",\"path\":" + JSON.writeValueAsString(folder.toString())
                        + "},\"moduleIds\":[\"layout_stress\"]}")
                .post("/api/v1/projects/" + project + "/runs");
        assertEquals(202, accepted.statusCode(), accepted.asString());
        JsonNode run = null;
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < end) {
            run = Contract.json(authed().get(accepted.header("Location")).asString());
            if (run.get("status").asString().equals("completed") || run.get("status").asString().equals("failed")) {
                break;
            }
            Thread.sleep(50);
        }

        assertEquals("completed", run.get("status").asString());
        assertEquals(10, findings(run).size());
    }

    @Test
    void givenTheModuleList_whenRead_thenLayoutStressIsReadyWithTwelveCodesAndAnAiReport() {
        Response response = authed().get("/api/v1/modules");

        assertEquals(200, response.statusCode());
        Contract.assertConforms(response, "ModuleList");
        for (JsonNode item : Contract.json(response.asString()).get("items")) {
            if (item.get("id").asString().equals("layout_stress")) {
                assertEquals("ready", item.get("state").asString());
                assertTrue(item.get("aiReport").asBoolean());
                assertEquals(12, item.get("findingCodes").size());
                return;
            }
        }
        throw new AssertionError("layout_stress is not in the list: " + response.asString());
    }

    // ---- the AI summary ------------------------------------------------------------------------------------

    @Test
    void givenTheBrokenSample_whenTheUserPreviewsAndRequestsTheSummary_thenThePreviewedTextIsTheSentTextAndTheFindingsDoNotChange()
            throws Exception {
        String answer = "The Use button leaves the screen at the widest ratio. Hypothesis to check in the game: a fixed offset.";
        ScriptedChatClient.WIRE.answer(answer);
        AiSettings.enable("en");
        JsonNode run = runOf(SampleLayoutExports.broken());
        JsonNode before = findings(run);

        Response previewResponse = authed().get(aiPath(run) + "/preview");
        assertEquals(200, previewResponse.statusCode(), previewResponse.asString());
        Contract.assertConforms(previewResponse, "AiReportPreview");
        JsonNode preview = Contract.json(previewResponse.asString());
        assertEquals("layout_stress.report/1", preview.get("instructionId").asString());
        assertFalse(preview.get("truncated").asBoolean());
        // input, files, thresholds, omitted, 8 items and 10 findings
        assertEquals(4 + 8 + 10, preview.get("facts").size());
        List<String> labels = new ArrayList<>();
        preview.get("facts").forEach(fact -> labels.add(fact.get("label").asString()));
        assertEquals(List.of("input", "files", "thresholds", "omitted", "item1"), labels.subList(0, 5));
        assertEquals("finding10", labels.get(labels.size() - 1));

        try (LogCapture log = new LogCapture()) {
            Response accepted = authed().post(aiPath(run));
            assertEquals(202, accepted.statusCode(), accepted.asString());
            Contract.assertConforms(accepted, "AiReport");

            JsonNode report = awaitEnd(aiPath(run));

            assertEquals("ready", report.get("status").asString());
            assertEquals(answer, report.get("text").asString());
            assertEquals("layout_stress.report/1", report.get("instructionId").asString());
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

            // findings and counts, never a file: the codes, the ids and the boxes are there, the machine's path is not
            String facts = preview.get("facts").toString();
            assertTrue(facts.contains("layout_stress.interactive_covered"), facts);
            assertTrue(facts.contains("id=use_button"), facts);
            assertTrue(facts.contains("box=3400,1040,180,56"), facts);
            assertFalse(facts.contains(tmp.toString()), "no absolute path of the machine is sent");
            assertFalse(sent.user().contains("shipcheck.layout-stress"), "no text of an export is sent");
            assertFalse(sent.user().contains("\"formatVersion\""), "no member of an export is sent");

            assertEquals(before, findings(run), "the answer is text beside the findings");
            assertFalse(log.contains(AiSettings.KEY), log.lines().toString());
            assertFalse(log.contains(answer), log.lines().toString());
            assertFalse(log.contains(tmp.toString()), log.lines().toString());
            assertFalse(accepted.asString().contains(AiSettings.KEY));
        }
    }

    @Test
    void givenAiOff_whenTheSummaryIsRequested_thenItIsConflictNoCallIsMadeAndThePreviewAndTheRulesStillWork() throws Exception {
        JsonNode run = runOf(SampleLayoutExports.broken());

        Errors.assertError(authed().post(aiPath(run)), 409, "ai.not_available", Map.of("reason", "disabled"));

        assertEquals(200, authed().get(aiPath(run) + "/preview").statusCode(), "a preview needs no AI");
        assertEquals(10, findings(run).size(), "the rules do not need the AI");
        assertEquals(0, ScriptedChatClient.WIRE.calls().size());
    }

    @Test
    void givenTheCompleteSample_whenTheSummaryIsPreviewed_thenThereIsNoItemNorFindingFact() throws Exception {
        JsonNode run = runOf(SampleLayoutExports.complete());

        JsonNode preview = Contract.json(authed().get(aiPath(run) + "/preview").asString());

        assertEquals("layout_stress.report/1", preview.get("instructionId").asString());
        assertEquals(4, preview.get("facts").size());
        assertEquals("findings=0 items=0", preview.get("facts").get(3).get("value").asString());
    }
}
