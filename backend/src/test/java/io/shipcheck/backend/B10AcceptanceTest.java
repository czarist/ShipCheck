package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.input_sequence.SampleRecordings;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * B10, as a user sees it (docs/input-sequence.md, section 8): a project, the sample recordings written to a real folder
 * and a real zip, a run started through the API with the real pipeline and the real Input Sequence module, with and
 * without {@code moduleIds}, and the findings, the run's modules and the result document read back through the API.
 * The rules of B11 run in the same module: {@code B11AcceptanceTest} pins what they find in the samples.
 */
@QuarkusTest
@TestProfile(B10AcceptanceTest.WorkerOn.class)
@Tag("acceptance")
class B10AcceptanceTest {

    public static class WorkerOn implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("shipcheck.run.enabled", "true", "shipcheck.run.poll-interval", "50ms");
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Inject
    DataSource dataSource;

    @TempDir
    Path tmp;

    @BeforeEach
    void emptyModel() {
        new Fixtures(dataSource).reset();
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private static String createProject() {
        Response created = authed().contentType("application/json").body("{\"name\":\"Racer\"}").post("/api/v1/projects");
        assertEquals(201, created.statusCode(), created.asString());
        return created.jsonPath().getString("id");
    }

    private static Map<String, byte[]> complete() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(SampleRecordings.COMPLETE_NAME, SampleRecordings.session(SampleRecordings.COMPLETE));
        return files;
    }

    private static Map<String, byte[]> broken() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(SampleRecordings.A_NAME, SampleRecordings.session(SampleRecordings.A));
        files.put(SampleRecordings.B_NAME, SampleRecordings.session(SampleRecordings.B));
        return files;
    }

    private Path folder(Map<String, byte[]> contents) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("racer"));
        for (Map.Entry<String, byte[]> file : contents.entrySet()) {
            Path target = root.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, file.getValue());
        }
        return root;
    }

    private Path zip(Map<String, byte[]> contents) throws IOException {
        Path zip = tmp.resolve("racer-wrapped.zip");
        try (OutputStream file = Files.newOutputStream(zip);
                ZipOutputStream out = new ZipOutputStream(file)) {
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                out.putNextEntry(new ZipEntry("Racer-0.2/" + entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return zip;
    }

    private static Response start(String project, String kind, Path path, String moduleIds) {
        String body = "{\"input\":{\"kind\":\"" + kind + "\",\"path\":" + JSON.writeValueAsString(path.toString()) + "}"
                + (moduleIds == null ? "" : ",\"moduleIds\":" + moduleIds) + "}";
        return authed().contentType("application/json").body(body).post("/api/v1/projects/" + project + "/runs");
    }

    /** Starts a run of the input and polls it the way the UI does; returns the ended run. */
    private static JsonNode run(String project, String kind, Path path, String moduleIds) throws Exception {
        Response accepted = start(project, kind, path, moduleIds);
        assertEquals(202, accepted.statusCode(), accepted.asString());
        String location = accepted.header("Location");
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < end) {
            Response response = authed().get(location);
            assertEquals(200, response.statusCode(), response.asString());
            JsonNode run = Contract.json(response.asString());
            String status = run.get("status").asString();
            if (status.equals("completed") || status.equals("failed")) {
                Contract.assertConforms(response, "Run");
                return run;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the run did not end in time");
    }

    private static JsonNode findings(JsonNode run, String module) {
        Response response =
                authed().get("/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=" + module + "&sort=path&limit=200");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "FindingList");
        return Contract.json(response.asString()).get("items");
    }

    private static List<String> codes(JsonNode findings) {
        List<String> codes = new ArrayList<>();
        findings.forEach(finding -> codes.add(finding.get("code").asString()));
        return codes;
    }

    private static JsonNode result(JsonNode run) {
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/input_sequence/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        JsonNode body = Contract.json(response.asString());
        assertEquals("input_sequence", body.get("moduleId").asString());
        assertEquals("0.1.0", body.get("moduleVersion").asString());
        assertEquals("input_sequence.summary/1", body.get("schema").asString());
        assertEquals(run.get("id").asString(), body.get("runId").asString());
        return body.get("document");
    }

    private static JsonNode row(JsonNode run, String module) {
        for (JsonNode item : run.get("modules")) {
            if (item.get("moduleId").asString().equals(module)) {
                return item;
            }
        }
        throw new AssertionError("the run has no row for " + module);
    }

    private static String moduleStatus(JsonNode run, String module) {
        return row(run, module).get("status").asString();
    }

    // ---- the sample recordings -----------------------------------------------------------------------

    @Test
    void givenTheCompleteSampleInAFolder_whenARunIsStarted_thenInputSequenceHasNoFindingAndItsResultIsTheDocumentOfB10() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(complete()), null);

        assertEquals("completed", run.get("status").asString());
        assertEquals("completed", moduleStatus(run, "input_sequence"));
        assertTrue(row(run, "input_sequence").get("hasResult").asBoolean());
        assertEquals(List.of(), codes(findings(run, "input_sequence")));
        JsonNode document = result(run);
        assertEquals(1, document.get("sequencesTotal").asInt());
        assertEquals(1, document.get("sequencesAnalyzed").asInt());
        assertEquals(150, document.get("thresholds").get("maxDeadZonePermille").asInt());
        JsonNode sequence = document.get("sequences").get(0);
        assertEquals("session1.input-sequence.json", sequence.get("path").asString());
        assertEquals("ok", sequence.get("state").asString());
        assertEquals(228, sequence.get("events").asInt());
        assertEquals(180, sequence.get("applied").asInt());
        assertEquals(67732, sequence.get("durationMs").asInt());
        assertEquals(100, sequence.get("controls").get(0).get("deadZonePermille").asInt());
    }

    @Test
    void givenARunWithoutModuleIds_whenTheFolderHasNoManifest_thenBuildIntegrityStillSaysManifestMissing() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(complete()), null);

        assertEquals(List.of("build_integrity.manifest_missing"), codes(findings(run, "build_integrity")));
        assertEquals("completed", moduleStatus(run, "build_integrity"));
    }

    @Test
    void givenARunForInputSequenceOnly_whenTheFolderHasNoManifest_thenBuildIntegrityIsSkippedAndThereIsNoFindingAtAll() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(complete()), "[\"input_sequence\"]");

        assertEquals("completed", run.get("status").asString());
        assertEquals("skipped", moduleStatus(run, "build_integrity"));
        assertFalse(row(run, "build_integrity").get("hasResult").asBoolean());
        assertEquals("completed", moduleStatus(run, "input_sequence"));
        assertEquals("completed", moduleStatus(run, "core"));
        assertEquals(0, run.get("summary").get("findings").asInt());
        assertFalse(run.has("moduleIds"), "the run does not echo the list");
    }

    @Test
    void givenARunForBuildIntegrityOnly_whenTheFolderHasRecordings_thenInputSequenceIsSkippedWithNoResult() throws Exception {
        String project = createProject();
        JsonNode run = run(project, "folder", folder(complete()), "[\"build_integrity\"]");

        assertEquals("skipped", moduleStatus(run, "input_sequence"));
        assertFalse(row(run, "input_sequence").get("hasResult").asBoolean());
        Response none = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/input_sequence/result");
        assertEquals(404, none.statusCode());
        assertEquals("module_run.not_found", none.jsonPath().getString("code"));
    }

    @Test
    void givenARunForInputSequenceOnly_whenTheFolderHasNoRecording_thenTheModuleIsSkippedAndTheRunCompletes() throws Exception {
        Map<String, byte[]> readme = new LinkedHashMap<>();
        readme.put("readme.txt", "no recording here".getBytes(StandardCharsets.UTF_8));

        JsonNode run = run(createProject(), "folder", folder(readme), "[\"input_sequence\"]");

        assertEquals("completed", run.get("status").asString());
        assertEquals("skipped", moduleStatus(run, "input_sequence"));
        assertEquals("skipped", moduleStatus(run, "build_integrity"));
        assertEquals(0, run.get("summary").get("findings").asInt());
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenARunIsStarted_thenEveryPathCarriesTheWrapper() throws Exception {
        JsonNode run = run(createProject(), "zip", zip(broken()), "[\"input_sequence\"]");

        assertEquals("completed", moduleStatus(run, "input_sequence"));
        // the rules of B11 judge the broken sample (B11AcceptanceTest pins the eight findings): B10 made it readable
        assertEquals(8, findings(run, "input_sequence").size());
        JsonNode sequences = result(run).get("sequences");
        assertEquals("Racer-0.2/session-a.input-sequence.json", sequences.get(0).get("path").asString());
        assertEquals("Racer-0.2/session-b.input-sequence.json", sequences.get(1).get("path").asString());
        assertEquals(196, sequences.get(0).get("events").asInt());
        assertEquals(224, sequences.get(1).get("applied").asInt());
    }

    @Test
    void givenAZipWithSkippedRecordingsWhoseNamesHaveEmptySegments_whenARunIsStarted_thenTheValidRecordingIsJudgedAndTheModuleCompletes()
            throws Exception {
        // regression: a skipped a//x.input-sequence.json stayed a candidate, its unreadable finding had a path that the run
        // refuses, and the refusal failed the module (and the valid recording with it)
        Path zip = tmp.resolve("empty-segments.zip");
        try (OutputStream file = Files.newOutputStream(zip);
                ZipOutputStream out = new ZipOutputStream(file)) {
            for (String name : List.of(
                    "ok.input-sequence.json",
                    "a//x.input-sequence.json",
                    "b\\\\y.input-sequence.json")) {
                out.putNextEntry(new ZipEntry(name));
                out.write(SampleRecordings.session(SampleRecordings.COMPLETE));
                out.closeEntry();
            }
        }

        JsonNode run = run(createProject(), "zip", zip, "[\"input_sequence\"]");

        assertEquals("completed", run.get("status").asString());
        assertEquals("completed", moduleStatus(run, "input_sequence"));
        assertEquals(List.of(), codes(findings(run, "input_sequence")));
        JsonNode document = result(run);
        assertEquals(1, document.get("sequencesTotal").asInt());
        assertEquals("ok.input-sequence.json", document.get("sequences").get(0).get("path").asString());
        assertEquals("ok", document.get("sequences").get(0).get("state").asString());
        assertEquals(
                List.of("core.entry_skipped", "core.entry_skipped"), codes(findings(run, "core")), "the core says what it skipped");
    }

    @Test
    void givenARecordingThatIsNotValid_whenARunIsStarted_thenTheFindingIsHighAtTheFileWithTheLineAndTheProblemAsCode() throws Exception {
        Map<String, byte[]> bad = new LinkedHashMap<>();
        bad.put("bad.input-sequence.json", "{\n  \"format\": x\n}".getBytes(StandardCharsets.UTF_8));
        bad.put("empty.input-sequence.json", ("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,"
                        + "\"devices\":[{\"id\":\"kb\",\"kind\":\"keyboard\",\"controls\":[{\"name\":\"a\",\"type\":\"button\"}]}],\"events\":[]}")
                .getBytes(StandardCharsets.UTF_8));

        JsonNode run = run(createProject(), "folder", folder(bad), "[\"input_sequence\"]");

        JsonNode items = findings(run, "input_sequence");
        assertEquals(List.of("input_sequence.sequence_invalid", "input_sequence.sequence_empty"), codes(items));
        JsonNode invalid = items.get(0);
        assertEquals("high", invalid.get("severity").asString());
        assertEquals("bad.input-sequence.json", invalid.get("location").get("path").asString());
        assertEquals(2, invalid.get("location").get("line").asInt());
        assertEquals("syntax", invalid.get("params").get("sequenceProblem").asString());
        assertEquals("", invalid.get("params").get("sequencePointer").asString());
        assertEquals("medium", items.get(1).get("severity").asString());
        JsonNode states = result(run).get("sequences");
        assertEquals("invalid", states.get(0).get("state").asString());
        assertEquals("empty", states.get(1).get("state").asString());
    }

    @Test
    void givenSevenRecordings_whenARunIsStarted_thenSixAreJudgedAndTheSeventhIsOneFindingWithoutPath() throws Exception {
        Map<String, byte[]> many = new LinkedHashMap<>();
        for (int i = 1; i <= 7; i++) {
            many.put("s" + i + ".input-sequence.json", SampleRecordings.session(SampleRecordings.COMPLETE));
        }

        JsonNode run = run(createProject(), "folder", folder(many), "[\"input_sequence\"]");

        JsonNode items = findings(run, "input_sequence");
        assertEquals(List.of("input_sequence.sequences_not_analyzed"), codes(items));
        assertEquals(6, items.get(0).get("params").get("maxSequences").asInt());
        assertEquals(7, items.get(0).get("params").get("sequencesTotal").asInt());
        assertTrue(items.get(0).get("location").get("path").isNull());
        assertEquals(6, result(run).get("sequencesAnalyzed").asInt());
    }

    // ---- moduleIds on the request ------------------------------------------------------------------------

    @Test
    void givenModuleIdsThatTheContractRefuses_whenARunIsStarted_thenTheAnswerIs400WithTheViolationAtTheItem() throws Exception {
        String project = createProject();
        Path folder = folder(complete());

        Response unknown = start(project, "folder", folder, "[\"nobody\"]");
        Response core = start(project, "folder", folder, "[\"core\"]");
        Response empty = start(project, "folder", folder, "[]");
        Response notArray = start(project, "folder", folder, "\"input_sequence\"");
        Response repeated = start(project, "folder", folder, "[\"input_sequence\",\"input_sequence\"]");

        for (Response response : List.of(unknown, core, empty, notArray, repeated)) {
            assertEquals(400, response.statusCode(), response.asString());
            assertEquals("validation.failed", response.jsonPath().getString("code"));
            Contract.assertConforms(response, "Error");
        }
        assertEquals("/moduleIds/0", unknown.jsonPath().getString("params.violations[0].field"));
        assertEquals("validation.invalid_value", unknown.jsonPath().getString("params.violations[0].code"));
        assertEquals("/moduleIds/0", core.jsonPath().getString("params.violations[0].field"));
        assertEquals("validation.empty", empty.jsonPath().getString("params.violations[0].code"));
        assertEquals("array", notArray.jsonPath().getString("params.violations[0].params.expected"));
        assertEquals("/moduleIds/1", repeated.jsonPath().getString("params.violations[0].field"));
        Response runs = authed().get("/api/v1/projects/" + project + "/runs");
        assertEquals(0, Contract.json(runs.asString()).get("items").size(), "a refused request starts no run");
    }

    @Test
    void givenTheModulesOfTheApplication_whenListed_thenInputSequenceIsThereWithItsTenCodesAndItsAiSummary() {
        Response response = authed().get("/api/v1/modules");

        assertEquals(200, response.statusCode(), response.asString());
        JsonNode items = Contract.json(response.asString()).get("items");
        JsonNode module = null;
        for (JsonNode item : items) {
            if (item.get("id").asString().equals("input_sequence")) {
                module = item;
            }
        }
        assertTrue(module != null, response.asString());
        assertEquals("ready", module.get("state").asString());
        assertEquals("0.1.0", module.get("version").asString());
        assertTrue(module.get("aiReport").asBoolean(), "B11 wrote the AI summary");
        assertEquals(
                List.of(
                        "input_sequence.axes_dead_zone_mismatch",
                        "input_sequence.axes_range_mismatch",
                        "input_sequence.axis_asymmetric",
                        "input_sequence.dead_zone_large",
                        "input_sequence.dead_zone_small",
                        "input_sequence.input_ignored",
                        "input_sequence.response_slow",
                        "input_sequence.sequence_empty",
                        "input_sequence.sequence_invalid",
                        "input_sequence.sequences_not_analyzed"),
                sorted(module.get("findingCodes")));
    }

    private static List<String> sorted(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asString()));
        values.sort(String::compareTo);
        return values;
    }
}
