package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.layout_stress.SampleLayoutExports;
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
 * B27, as a user sees it (docs/layout-stress.md, section 8): a project, the sample exports written to a real folder and a
 * real zip, a run started through the API with the real pipeline and the real Layout Stress module, with and without
 * {@code moduleIds}, and the findings, the run's modules and the result document read back through the API. B27 delivered the
 * format and its structure (the three codes and the file-level members of the result); the rules, their findings and the
 * statistics came with B28 and are proved by {@code B28AcceptanceTest}.
 */
@QuarkusTest
@TestProfile(B27AcceptanceTest.WorkerOn.class)
@Tag("acceptance")
class B27AcceptanceTest {

    public static class WorkerOn implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("shipcheck.run.enabled", "true", "shipcheck.run.poll-interval", "50ms");
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String H = "\"format\":\"shipcheck.layout-stress\",\"formatVersion\":1";
    private static final String V = "\"viewport\":{\"width\":1280,\"height\":720}";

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
        Path zip = tmp.resolve("layout-wrapped.zip");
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
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/layout_stress/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        JsonNode body = Contract.json(response.asString());
        assertEquals("layout_stress", body.get("moduleId").asString());
        assertEquals("0.1.0", body.get("moduleVersion").asString());
        assertEquals("layout_stress.summary/1", body.get("schema").asString());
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
        JsonNode run = run(createProject(), "folder", folder(Map.of(SampleLayoutExports.NAME, SampleLayoutExports.complete())), null);

        assertEquals("completed", run.get("status").asString());
        assertEquals("completed", row(run, "layout_stress").get("status").asString());
        assertTrue(row(run, "layout_stress").get("hasResult").asBoolean());
        assertEquals(List.of(), codes(findings(run, "layout_stress")));
        JsonNode document = result(run);
        assertEquals(1, document.get("exportsTotal").asInt());
        assertEquals(1, document.get("exportsAnalyzed").asInt());
        assertEquals("AA", document.get("thresholds").get("level").asString());
        JsonNode export = document.get("exports").get(0);
        assertEquals("layouts.layout-stress.json", export.get("path").asString());
        assertEquals("ok", export.get("state").asString());
        assertEquals("Inventory and HUD", export.get("export").get("name").asString());
        assertEquals(3, export.get("layoutsTotal").asInt());
        assertEquals(19, export.get("elementsTotal").asInt());
        assertEquals(14, export.get("judgedElements").asInt());
        assertEquals(5, export.get("interactiveElements").asInt());
        assertEquals(2, export.get("decorElements").asInt());
        assertEquals(0, export.get("failingElements").asInt());
        assertEquals(0, export.get("byRule").get("offscreen").asInt());
        assertEquals(3, export.get("layouts").size());
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenARunIsStartedForThisModuleOnly_thenTheWrapperIsInThePathAndTheOthersAreSkipped()
            throws Exception {
        JsonNode run = run(
                createProject(),
                "zip",
                zip(Map.of(SampleLayoutExports.NAME, SampleLayoutExports.broken())),
                "[\"layout_stress\"]");

        assertEquals("completed", run.get("status").asString());
        assertEquals("skipped", row(run, "build_integrity").get("status").asString());
        assertEquals("skipped", row(run, "ui_contrast").get("status").asString());
        JsonNode export = result(run).get("exports").get(0);
        assertEquals("Menu-0.4/layouts.layout-stress.json", export.get("path").asString());
        assertEquals("Inventory and HUD, stressed", export.get("export").get("name").asString());
        assertEquals(4, export.get("layoutsTotal").asInt());
        assertEquals(21, export.get("elementsTotal").asInt());
        assertEquals(16, export.get("judgedElements").asInt());
        assertEquals(11, export.get("interactiveElements").asInt());
        assertEquals(10, codes(findings(run, "layout_stress")).size(), "the findings of docs/layout-stress.md 8.4");
    }

    @Test
    void givenExportsWithProblems_whenARunIsStarted_thenTheFindingsAreTheStructureOnesWithTheirParams() throws Exception {
        Map<String, byte[]> files = Map.of(
                "a-bad.layout-stress.json", "{\n  \"format\": x\n}".getBytes(StandardCharsets.UTF_8),
                "b-empty.layout-stress.json",
                        ("{" + H + ",\"layouts\":[{\"screen\":\"a\"," + V + ",\"elements\":[]}]}").getBytes(StandardCharsets.UTF_8),
                "c-reference.layout-stress.json",
                        ("{" + H + ",\"layouts\":[{\"screen\":\"a\"," + V + ",\"elements\":["
                                + "{\"id\":\"b\",\"kind\":\"button\",\"interactive\":true,\"x\":0,\"y\":0,\"w\":10,\"h\":10,\"parent\":\"nobody\"}]}]}")
                                .getBytes(StandardCharsets.UTF_8));

        JsonNode run = run(createProject(), "folder", folder(files), null);

        JsonNode found = findings(run, "layout_stress");
        assertEquals(
                List.of("layout_stress.export_invalid", "layout_stress.export_empty", "layout_stress.export_invalid"), codes(found));
        assertEquals("syntax", found.get(0).get("params").get("layoutProblem").asString());
        assertEquals(2, found.get(0).get("location").get("line").asInt());
        assertEquals("invalid_reference", found.get(2).get("params").get("layoutProblem").asString());
        assertEquals("/layouts/0/elements/0/parent", found.get(2).get("params").get("layoutPointer").asString());
        assertEquals("invalid", result(run).get("exports").get(0).get("state").asString());
        assertEquals("empty", result(run).get("exports").get(1).get("state").asString());
        assertEquals("invalid", result(run).get("exports").get(2).get("state").asString());
    }

    @Test
    void givenMoreExportsThanAreJudged_whenARunIsStarted_thenTheFifthIsCountedInOneFinding() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int i = 1; i <= 5; i++) {
            files.put("s" + i + ".layout-stress.json", SampleLayoutExports.complete());
        }

        JsonNode run = run(createProject(), "folder", folder(files), null);

        JsonNode found = findings(run, "layout_stress");
        assertEquals(List.of("layout_stress.exports_not_analyzed"), codes(found));
        assertEquals(4, found.get(0).get("params").get("maxExports").asInt());
        assertEquals(5, found.get(0).get("params").get("exportsTotal").asInt());
        assertEquals(4, result(run).get("exports").size());
    }

    @Test
    void givenAFolderWithoutExport_whenARunIsStarted_thenTheModuleIsSkippedAndHasNoResult() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(Map.of("readme.txt", new byte[] {1})), null);

        assertEquals("skipped", row(run, "layout_stress").get("status").asString());
        assertFalse(row(run, "layout_stress").get("hasResult").asBoolean());
        assertEquals(List.of(), codes(findings(run, "layout_stress")));
    }
}
