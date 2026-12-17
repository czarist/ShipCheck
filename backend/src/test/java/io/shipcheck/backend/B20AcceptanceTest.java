package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.audio_cues.SampleAudioLogs;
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
 * B20, as a user sees it (docs/audio-cues.md, section 8): a project, the sample logs written to a real folder and a real
 * zip, a run started through the API with the real pipeline and the real Audio Cues module, with and without
 * {@code moduleIds}, and the findings, the run's modules and the result document read back through the API. B21 adds the
 * rules; here the samples are valid logs and give no finding.
 */
@QuarkusTest
@TestProfile(B20AcceptanceTest.WorkerOn.class)
@Tag("acceptance")
class B20AcceptanceTest {

    public static class WorkerOn implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("shipcheck.run.enabled", "true", "shipcheck.run.poll-interval", "50ms");
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String H = "\"format\":\"shipcheck.audio-cues\",\"formatVersion\":1";

    @Inject
    DataSource dataSource;

    @TempDir
    Path tmp;

    @BeforeEach
    void emptyModel() {
        new Fixtures(dataSource).reset();
    }

    private static String createProject() {
        Response created = authed().contentType("application/json").body("{\"name\":\"Dungeon\"}").post("/api/v1/projects");
        assertEquals(201, created.statusCode(), created.asString());
        return created.jsonPath().getString("id");
    }

    private Path folder(Map<String, byte[]> contents) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("dungeon"));
        for (Map.Entry<String, byte[]> file : contents.entrySet()) {
            Path target = root.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, file.getValue());
        }
        return root;
    }

    private Path zip(Map<String, byte[]> contents) throws IOException {
        Path zip = tmp.resolve("audio-wrapped.zip");
        try (OutputStream file = Files.newOutputStream(zip);
                ZipOutputStream out = new ZipOutputStream(file)) {
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                out.putNextEntry(new ZipEntry("Dungeon-0.2/" + entry.getKey()));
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
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/audio_cues/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        JsonNode body = Contract.json(response.asString());
        assertEquals("audio_cues", body.get("moduleId").asString());
        assertEquals("0.1.0", body.get("moduleVersion").asString());
        assertEquals("audio_cues.summary/1", body.get("schema").asString());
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
        JsonNode run = run(createProject(), "folder", folder(Map.of(SampleAudioLogs.NAME, SampleAudioLogs.complete())), null);

        assertEquals("completed", run.get("status").asString());
        assertEquals("completed", row(run, "audio_cues").get("status").asString());
        assertTrue(row(run, "audio_cues").get("hasResult").asBoolean());
        assertEquals(List.of(), codes(findings(run, "audio_cues")));
        JsonNode document = result(run);
        assertEquals(1, document.get("logsTotal").asInt());
        assertEquals(200, document.get("thresholds").get("windowMs").asInt());
        JsonNode log = document.get("logs").get(0);
        assertEquals("session.audio-cues.json", log.get("path").asString());
        assertEquals("ok", log.get("state").asString());
        assertEquals(13, log.get("audioEvents").asInt());
        assertEquals(11, log.get("visualEvents").asInt());
        assertEquals(55000, log.get("durationMs").asInt());
        assertEquals("Dungeon run", log.get("log").get("name").asString());
        assertEquals(4, log.get("cues").size());
        assertEquals("enemy_footstep_near", log.get("cues").get(0).get("id").asString());
        assertEquals(4, log.get("cues").get(0).get("covered").asInt());
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenARunIsStartedForThisModuleOnly_thenTheWrapperIsInThePathAndTheOthersAreSkipped()
            throws Exception {
        JsonNode run = run(createProject(), "zip", zip(Map.of(SampleAudioLogs.NAME, SampleAudioLogs.broken())), "[\"audio_cues\"]");

        assertEquals("completed", run.get("status").asString());
        assertEquals("skipped", row(run, "build_integrity").get("status").asString());
        assertEquals("skipped", row(run, "performance_budget").get("status").asString());
        JsonNode log = result(run).get("logs").get(0);
        assertEquals("Dungeon-0.2/session.audio-cues.json", log.get("path").asString());
        assertEquals(58000, log.get("durationMs").asInt());
        assertEquals(6, log.get("cues").size());
    }

    @Test
    void givenLogsWithProblems_whenARunIsStarted_thenTheFindingsAreTheStructureOnesWithTheirParams() throws Exception {
        Map<String, byte[]> files = Map.of(
                "a-bad.audio-cues.json", "{\n  \"format\": x\n}".getBytes(StandardCharsets.UTF_8),
                "b-empty.audio-cues.json",
                        ("{" + H + ",\"cues\":[{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[]}],\"visuals\":[],"
                                        + "\"audioEvents\":[],\"visualEvents\":[]}")
                                .getBytes(StandardCharsets.UTF_8));

        JsonNode run = run(createProject(), "folder", folder(files), null);

        JsonNode found = findings(run, "audio_cues");
        assertEquals(List.of("audio_cues.log_invalid", "audio_cues.log_empty"), codes(found));
        assertEquals("syntax", found.get(0).get("params").get("logProblem").asString());
        assertEquals(2, found.get(0).get("location").get("line").asInt());
        assertEquals("invalid", result(run).get("logs").get(0).get("state").asString());
        assertEquals("empty", result(run).get("logs").get(1).get("state").asString());
    }

    @Test
    void givenAFolderWithoutLog_whenARunIsStarted_thenTheModuleIsSkippedAndHasNoResult() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(Map.of("readme.txt", new byte[] {1})), null);

        assertEquals("skipped", row(run, "audio_cues").get("status").asString());
        assertFalse(row(run, "audio_cues").get("hasResult").asBoolean());
        assertEquals(List.of(), codes(findings(run, "audio_cues")));
    }
}
