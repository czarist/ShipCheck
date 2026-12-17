package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.performance_budget.SampleCaptures;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * B14, as a user sees it (docs/performance-budget.md, section 8): a project, the sample captures written to a real
 * folder and a real zip, a run started through the API with the real pipeline and the real Performance Budget module,
 * with and without {@code moduleIds}, and the findings, the run's modules and the result document read back through the
 * API. B15 adds the rules (B15AcceptanceTest); here the complete sample gives no finding.
 */
@QuarkusTest
@TestProfile(B14AcceptanceTest.WorkerOn.class)
@Tag("acceptance")
class B14AcceptanceTest {

    public static class WorkerOn implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("shipcheck.run.enabled", "true", "shipcheck.run.poll-interval", "50ms");
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String H = "\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1";

    @Inject
    DataSource dataSource;

    @TempDir
    Path tmp;

    @BeforeEach
    void emptyModel() {
        new Fixtures(dataSource).reset();
    }

    private static String createProject() {
        Response created = authed().contentType("application/json").body("{\"name\":\"Racer\"}").post("/api/v1/projects");
        assertEquals(201, created.statusCode(), created.asString());
        return created.jsonPath().getString("id");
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
        Path zip = tmp.resolve("perf-wrapped.zip");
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
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/performance_budget/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        JsonNode body = Contract.json(response.asString());
        assertEquals("performance_budget", body.get("moduleId").asString());
        assertEquals("0.1.0", body.get("moduleVersion").asString());
        assertEquals("performance_budget.summary/1", body.get("schema").asString());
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

    @Test
    void givenTheCompleteSampleInAFolder_whenARunIsStarted_thenThereIsNoFindingAndTheResultIsTheFileLevelDocument() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(Map.of(SampleCaptures.NAME, SampleCaptures.complete())), null);

        assertEquals("completed", run.get("status").asString());
        assertEquals("completed", row(run, "performance_budget").get("status").asString());
        assertTrue(row(run, "performance_budget").get("hasResult").asBoolean());
        assertEquals(List.of(), codes(findings(run, "performance_budget")));
        JsonNode document = result(run);
        assertEquals(1, document.get("capturesTotal").asInt());
        assertEquals(30, document.get("thresholds").get("minFps").asInt());
        JsonNode capture = document.get("captures").get(0);
        assertEquals("playtest.perf-capture.json", capture.get("path").asString());
        assertEquals("ok", capture.get("state").asString());
        assertEquals(3250, capture.get("frames").asInt());
        assertEquals(3, capture.get("markers").asInt());
        assertEquals(65000, capture.get("durationMs").asInt());
        assertEquals("Racer playtest", capture.get("capture").get("name").asString());
        assertEquals(3, capture.get("scenes").size());
        assertEquals(40000, capture.get("scenes").get(1).get("durationMs").asInt());
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenARunIsStartedForThisModuleOnly_thenTheWrapperIsInThePathAndTheOthersAreSkipped()
            throws Exception {
        JsonNode run = run(
                createProject(), "zip", zip(Map.of(SampleCaptures.NAME, SampleCaptures.broken())), "[\"performance_budget\"]");

        assertEquals("completed", run.get("status").asString());
        assertEquals("skipped", row(run, "build_integrity").get("status").asString());
        assertEquals("skipped", row(run, "input_sequence").get("status").asString());
        JsonNode capture = result(run).get("captures").get(0);
        assertEquals("Racer-0.2/playtest.perf-capture.json", capture.get("path").asString());
        assertEquals(69260, capture.get("durationMs").asInt());
    }

    @Test
    void givenCapturesWithProblems_whenARunIsStarted_thenTheFindingsAreTheStructureOnesWithTheirParams() throws Exception {
        Map<String, byte[]> files = Map.of(
                "a-bad.perf-capture.json", "{\n  \"format\": x\n}".getBytes(StandardCharsets.UTF_8),
                "b-empty.perf-capture.json", ("{" + H + ",\"scenes\":[\"a\"],\"frames\":[]}").getBytes(StandardCharsets.UTF_8),
                "c-unscoped.perf-capture.json",
                        ("{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[250000,1]],\"frames\":[[0,10000],[100000,10000],[250000,10000]]}")
                                .getBytes(StandardCharsets.UTF_8));

        JsonNode run = run(createProject(), "folder", folder(files), null);

        JsonNode found = findings(run, "performance_budget");
        assertEquals(
                List.of(
                        "performance_budget.capture_invalid",
                        "performance_budget.capture_empty",
                        "performance_budget.frames_without_scene",
                        "performance_budget.scene_not_captured"),
                codes(found));
        assertEquals("syntax", found.get(0).get("params").get("captureProblem").asString());
        assertEquals(2, found.get(0).get("location").get("line").asInt());
        assertEquals(2, found.get(2).get("params").get("unscopedFrames").asInt());
        assertEquals("invalid", result(run).get("captures").get(0).get("state").asString());
    }

    @Test
    void givenAFolderWithoutCapture_whenARunIsStarted_thenTheModuleIsSkippedAndHasNoResult() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(Map.of("readme.txt", new byte[] {1})), null);

        assertEquals("skipped", row(run, "performance_budget").get("status").asString());
        assertFalse(row(run, "performance_budget").get("hasResult").asBoolean());
        assertEquals(List.of(), codes(findings(run, "performance_budget")));
    }
}
