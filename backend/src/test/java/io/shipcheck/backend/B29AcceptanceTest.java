package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.session_stability.SampleSessions;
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
 * B29, as a user sees it (docs/session-stability.md, section 8): a project, the sample logs written to a real folder and a
 * real zip, a run started through the API with the real pipeline and the real Session Stability module, with and without
 * {@code moduleIds}, and the findings, the run's modules and the result document read back through the API. B29 delivered the
 * format and its structure (the three codes and the file-level members of the result, the rule statistics null); the rules,
 * their findings and the statistics come with B30.
 */
@QuarkusTest
@TestProfile(B29AcceptanceTest.WorkerOn.class)
@Tag("acceptance")
class B29AcceptanceTest {

    public static class WorkerOn implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("shipcheck.run.enabled", "true", "shipcheck.run.poll-interval", "50ms");
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String H = "\"format\":\"shipcheck.session-stability\",\"formatVersion\":1";

    @Inject
    DataSource dataSource;

    @TempDir
    Path tmp;

    @BeforeEach
    void emptyModel() {
        new Fixtures(dataSource).reset();
    }

    private static String createProject() {
        Response created = authed().contentType("application/json").body("{\"name\":\"Menu\"}").post("/api/v1/projects");
        assertEquals(201, created.statusCode(), created.asString());
        return created.jsonPath().getString("id");
    }

    private Path folder(Map<String, byte[]> contents) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("menu"));
        for (Map.Entry<String, byte[]> file : contents.entrySet()) {
            Path target = root.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, file.getValue());
        }
        return root;
    }

    private Path zip(Map<String, byte[]> contents) throws IOException {
        Path zip = tmp.resolve("session-wrapped.zip");
        try (OutputStream file = Files.newOutputStream(zip);
                ZipOutputStream out = new ZipOutputStream(file)) {
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                out.putNextEntry(new ZipEntry("Menu-0.4/" + entry.getKey()));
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
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/session_stability/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        JsonNode body = Contract.json(response.asString());
        assertEquals("session_stability", body.get("moduleId").asString());
        assertEquals("0.1.0", body.get("moduleVersion").asString());
        assertEquals("session_stability.summary/1", body.get("schema").asString());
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
    void givenTheCompleteSampleInAFolder_whenARunIsStarted_thenThereIsNoFindingAndTheResultHasTheFileLevelMembers() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(Map.of(SampleSessions.NAME, SampleSessions.complete())), null);

        assertEquals("completed", run.get("status").asString());
        assertEquals("completed", row(run, "session_stability").get("status").asString());
        assertTrue(row(run, "session_stability").get("hasResult").asBoolean());
        assertEquals(List.of(), codes(findings(run, "session_stability")));
        JsonNode document = result(run);
        assertEquals(1, document.get("logsTotal").asInt());
        assertEquals(1, document.get("logsAnalyzed").asInt());
        assertTrue(document.get("thresholds").isNull());
        JsonNode log = document.get("logs").get(0);
        assertEquals("soak.session-stability.json", log.get("path").asString());
        assertEquals("ok", log.get("state").asString());
        assertEquals("Soak test, 60 minutes", log.get("session").get("name").asString());
        assertEquals(3, log.get("declaredResources").asInt());
        assertEquals(1083, log.get("samples").asInt());
        assertEquals(3_600_000L, log.get("durationMs").asLong());
        assertEquals(300_000L, log.get("warmupMs").asLong());
        assertEquals(0, log.get("resourcesOmitted").asInt());
        JsonNode memory = log.get("resources").get(0);
        assertEquals("process_memory", memory.get("id").asString());
        assertEquals(361, memory.get("samples").asInt());
        assertEquals(331, memory.get("windowSamples").asInt());
        assertEquals(32, memory.get("binsFilled").asInt());
        assertTrue(memory.get("trend").isNull(), "the rules are not judged before B30");
        assertTrue(memory.get("series").isNull());
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenARunIsStartedForThisModuleOnly_thenTheWrapperIsInThePathAndTheOthersAreSkipped()
            throws Exception {
        JsonNode run = run(
                createProject(),
                "zip",
                zip(Map.of(SampleSessions.NAME, SampleSessions.broken())),
                "[\"session_stability\"]");

        assertEquals("completed", run.get("status").asString());
        assertEquals("skipped", row(run, "build_integrity").get("status").asString());
        assertEquals("skipped", row(run, "ui_contrast").get("status").asString());
        JsonNode log = result(run).get("logs").get(0);
        assertEquals("Menu-0.4/soak.session-stability.json", log.get("path").asString());
        assertEquals(5, log.get("declaredResources").asInt());
        assertEquals(1498, log.get("samples").asInt());
        JsonNode handles = log.get("resources").get(2);
        assertEquals("open_handles", handles.get("id").asString());
        assertEquals(312, handles.get("windowSamples").asInt());
        assertEquals(31, handles.get("binsFilled").asInt());
        assertEquals(1, handles.get("gaps").asInt());
        assertEquals(200_000L, handles.get("longestGapMs").asLong());
        assertEquals(List.of(), codes(findings(run, "session_stability")), "the rule findings of docs/session-stability.md 8.4 come with B30");
    }

    @Test
    void givenLogsWithProblems_whenARunIsStarted_thenTheFindingsAreTheStructureOnesWithTheirParams() throws Exception {
        Map<String, byte[]> files = Map.of(
                "a-bad.session-stability.json", "{\n  \"format\": x\n}".getBytes(StandardCharsets.UTF_8),
                "b-empty.session-stability.json",
                        ("{" + H + ",\"session\":{},\"resources\":[{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[]}]}")
                                .getBytes(StandardCharsets.UTF_8),
                "c-order.session-stability.json",
                        ("{" + H + ",\"session\":{},\"resources\":[{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\","
                                + "\"samples\":[[10,1],[10,2]]}]}")
                                .getBytes(StandardCharsets.UTF_8));

        JsonNode run = run(createProject(), "folder", folder(files), null);

        JsonNode found = findings(run, "session_stability");
        assertEquals(
                List.of("session_stability.log_invalid", "session_stability.log_empty", "session_stability.log_invalid"), codes(found));
        assertEquals("syntax", found.get(0).get("params").get("sessionProblem").asString());
        assertEquals(2, found.get(0).get("location").get("line").asInt());
        assertEquals("time_order", found.get(2).get("params").get("sessionProblem").asString());
        assertEquals("/resources/0/samples/1/0", found.get(2).get("params").get("sessionPointer").asString());
        assertEquals("invalid", result(run).get("logs").get(0).get("state").asString());
        assertEquals("empty", result(run).get("logs").get(1).get("state").asString());
        assertEquals("invalid", result(run).get("logs").get(2).get("state").asString());
    }

    @Test
    void givenMoreLogsThanAreJudged_whenARunIsStarted_thenTheFourthIsCountedInOneFinding() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int i = 1; i <= 4; i++) {
            files.put("s" + i + ".session-stability.json", SampleSessions.complete());
        }

        JsonNode run = run(createProject(), "folder", folder(files), null);

        JsonNode found = findings(run, "session_stability");
        assertEquals(List.of("session_stability.logs_not_analyzed"), codes(found));
        assertEquals(3, found.get(0).get("params").get("maxSessionLogs").asInt());
        assertEquals(4, found.get(0).get("params").get("sessionLogsTotal").asInt());
        assertEquals(3, result(run).get("logs").size());
    }

    @Test
    void givenAFolderWithoutLog_whenARunIsStarted_thenTheModuleIsSkippedAndHasNoResult() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(Map.of("readme.txt", new byte[] {1})), null);

        assertEquals("skipped", row(run, "session_stability").get("status").asString());
        assertFalse(row(run, "session_stability").get("hasResult").asBoolean());
        assertEquals(List.of(), codes(findings(run, "session_stability")));
    }

    @Test
    void givenTheModuleList_whenRead_thenSessionStabilityIsReadyAtVersion010() {
        Response response = authed().get("/api/v1/modules");

        assertEquals(200, response.statusCode(), response.asString());
        JsonNode entry = null;
        for (JsonNode item : Contract.json(response.asString()).get("items")) {
            if (item.get("id").asString().equals("session_stability")) {
                entry = item;
            }
        }
        assertTrue(entry != null, "the list has session_stability");
        assertEquals("0.1.0", entry.get("version").asString());
        assertEquals("ready", entry.get("state").asString());
    }
}
