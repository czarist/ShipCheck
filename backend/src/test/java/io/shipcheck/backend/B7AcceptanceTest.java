package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.build_integrity.SampleBuilds;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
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
 * B7, as a user sees it (docs/manifest.md, section 8): a project, the sample builds written to a real folder and a real
 * zip, a run started through the API with the real pipeline and the real Build Integrity module, and the findings, the
 * run's {@code hasResult} and the result document read back through the API.
 */
@QuarkusTest
@TestProfile(B7AcceptanceTest.WorkerOn.class)
@Tag("acceptance")
class B7AcceptanceTest {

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
        Response created = authed().contentType("application/json").body("{\"name\":\"Starfall\"}").post("/api/v1/projects");
        assertEquals(201, created.statusCode(), created.asString());
        return created.jsonPath().getString("id");
    }

    private Path folder(Map<String, byte[]> contents) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("starfall"));
        for (Map.Entry<String, byte[]> file : contents.entrySet()) {
            Path target = root.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, file.getValue());
        }
        return root;
    }

    private Path zip(Map<String, byte[]> contents) throws IOException {
        Path zip = tmp.resolve("starfall.zip");
        try (OutputStream file = Files.newOutputStream(zip);
                ZipOutputStream out = new ZipOutputStream(file)) {
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return zip;
    }

    /** Starts a run of the input and polls it the way the UI does; returns the ended run. */
    private static JsonNode run(String project, String kind, Path path) throws Exception {
        String body = "{\"input\":{\"kind\":\"" + kind + "\",\"path\":" + JSON.writeValueAsString(path.toString()) + "}}";
        Response accepted = authed().contentType("application/json").body(body).post("/api/v1/projects/" + project + "/runs");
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
        findings.forEach(finding -> codes.add(finding.get("code").asString().substring("build_integrity.".length())));
        return codes;
    }

    private static List<String> paths(JsonNode findings) {
        List<String> paths = new ArrayList<>();
        findings.forEach(finding -> paths.add(finding.get("location").get("path").asString()));
        return paths;
    }

    private static JsonNode result(JsonNode run) {
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/build_integrity/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        JsonNode body = Contract.json(response.asString());
        assertEquals("build_integrity", body.get("moduleId").asString());
        assertEquals("0.1.0", body.get("moduleVersion").asString());
        assertEquals("build_integrity.summary/1", body.get("schema").asString());
        assertEquals(run.get("id").asString(), body.get("runId").asString());
        return body.get("document");
    }

    private static boolean hasResult(JsonNode run, String module) {
        for (JsonNode item : run.get("modules")) {
            if (item.get("moduleId").asString().equals(module)) {
                return item.get("hasResult").asBoolean();
            }
        }
        throw new AssertionError("the run has no row for " + module);
    }

    private static String moduleStatus(JsonNode run, String module) {
        for (JsonNode item : run.get("modules")) {
            if (item.get("moduleId").asString().equals(module)) {
                return item.get("status").asString();
            }
        }
        throw new AssertionError("the run has no row for " + module);
    }

    // ---- the sample builds ---------------------------------------------------------------------------

    @Test
    void givenTheCompleteBuildInAFolder_whenARunIsStarted_thenThereIsNoFindingAndSevenFilesAreOk() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(SampleBuilds.complete()));

        assertEquals("completed", run.get("status").asString());
        assertEquals("completed", moduleStatus(run, "build_integrity"));
        assertTrue(hasResult(run, "build_integrity"));
        assertFalse(hasResult(run, "core"));
        assertEquals(0, run.get("summary").get("findings").asInt());
        JsonNode document = result(run);
        assertEquals("ok", document.get("manifestState").asString());
        assertEquals(7, document.get("expected").asInt());
        assertEquals(7, document.get("statuses").get("ok").asInt());
        assertEquals(0, document.get("statuses").get("unverified").asInt());
        assertEquals(182, document.get("hashedBytes").asInt());
        assertEquals(0, document.get("unexpected").asInt());
        assertEquals("Starfall", document.get("manifest").get("build").get("name").asString());
        assertEquals(5, document.get("groups").size());
        assertTrue(Files.exists(tmp.resolve("starfall/Starfall.exe")), "the build is never modified");
    }

    @Test
    void givenTheBrokenBuildInAFolder_whenARunIsStarted_thenTheSevenFindingsOfTheDocumentComeInTheCanonicalOrder() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(SampleBuilds.broken()));

        JsonNode findings = findings(run, "build_integrity");
        assertEquals(
                List.of(
                        "file_case_mismatch", "file_missing", "broken_reference", "broken_reference", "file_hash_mismatch",
                        "file_size_mismatch", "unexpected_file"),
                codes(findings));
        assertEquals(
                List.of(
                        "Starfall_Data/audio/sfx_jump.ogg", "Starfall_Data/audio/theme.ogg", "Starfall_Data/level0",
                        "Starfall_Data/level0", "Starfall_Data/shaders/lit.shader", "Starfall_Data/textures/hero.png", "Thumbs.db"),
                paths(findings));
        assertEquals(
                Map.of("fileGroup", "audio", "foundPath", "Starfall_Data/audio/Sfx_Jump.ogg"),
                Map.of(
                        "fileGroup", findings.get(0).get("params").get("fileGroup").asString(),
                        "foundPath", findings.get(0).get("params").get("foundPath").asString()));
        assertEquals("high", findings.get(1).get("severity").asString());
        assertEquals(19, findings.get(5).get("params").get("expectedBytes").asInt());
        assertEquals(9, findings.get(5).get("params").get("actualBytes").asInt());
        assertEquals("low", findings.get(6).get("severity").asString());
        assertEquals(7, run.get("summary").get("findings").asInt());
        JsonNode statuses = result(run).get("statuses");
        assertEquals(2, statuses.get("ok").asInt());
        assertEquals(1, statuses.get("hash_mismatch").asInt());
        assertEquals(0, statuses.get("unverified").asInt());
        assertEquals(2, result(run).get("brokenReferences").asInt());
        assertEquals(119, result(run).get("hashedBytes").asInt());
        assertEquals(1, statuses.get("missing").asInt());
        assertEquals(1, statuses.get("optional_missing").asInt());
        assertEquals(1, statuses.get("size_mismatch").asInt());
        assertEquals(1, statuses.get("case_mismatch").asInt());
        assertEquals(1, result(run).get("unexpected").asInt());
    }

    @Test
    void givenTheBrokenBuildInAZipWithAWrapperFolder_whenARunIsStarted_thenEveryPathCarriesTheWrapperAndTheMacosEntryIsIgnored() throws Exception {
        JsonNode run = run(createProject(), "zip", zip(SampleBuilds.wrapped()));

        JsonNode findings = findings(run, "build_integrity");
        assertEquals(
                List.of(
                        "file_case_mismatch", "file_missing", "broken_reference", "broken_reference", "file_hash_mismatch",
                        "file_size_mismatch", "unexpected_file"),
                codes(findings));
        assertTrue(paths(findings).stream().allMatch(path -> path.startsWith("Starfall-0.3.1/")), paths(findings).toString());
        assertEquals(
                "Starfall-0.3.1/Starfall_Data/audio/Sfx_Jump.ogg", findings.get(0).get("params").get("foundPath").asString());
        JsonNode document = result(run);
        assertEquals("Starfall-0.3.1/shipcheck.manifest.json", document.get("manifest").get("path").asString());
        assertEquals(1, document.get("unexpected").asInt());
    }

    // ---- the manifest is missing, ambiguous or invalid ------------------------------------------------

    @Test
    void givenABuildWithoutAManifest_whenARunIsStarted_thenTheOneFindingIsManifestMissingAndTheDocumentSaysMissing() throws Exception {
        Map<String, byte[]> build = SampleBuilds.broken();
        build.remove(SampleBuilds.MANIFEST_PATH);

        JsonNode run = run(createProject(), "folder", folder(build));

        JsonNode findings = findings(run, "build_integrity");
        assertEquals(List.of("manifest_missing"), codes(findings));
        assertTrue(findings.get(0).get("location").get("path").isNull());
        assertEquals("high", findings.get(0).get("severity").asString());
        JsonNode document = result(run);
        assertEquals("missing", document.get("manifestState").asString());
        assertTrue(document.get("manifest").isNull());
    }

    @Test
    void givenABuildWithTwoManifests_whenARunIsStarted_thenTheFindingIsAmbiguousAndNoFileIsJudged() throws Exception {
        Map<String, byte[]> build = SampleBuilds.complete();
        build.put("old/shipcheck.manifest.json", build.get(SampleBuilds.MANIFEST_PATH));

        JsonNode run = run(createProject(), "folder", folder(build));

        JsonNode findings = findings(run, "build_integrity");
        assertEquals(List.of("manifest_ambiguous"), codes(findings));
        assertEquals(2, findings.get(0).get("params").get("candidatesTotal").asInt());
        assertEquals("old/shipcheck.manifest.json", findings.get(0).get("params").get("candidates").get(0).asString());
        assertEquals("shipcheck.manifest.json", findings.get(0).get("params").get("candidates").get(1).asString());
        assertEquals("ambiguous", result(run).get("manifestState").asString());
    }

    @Test
    void givenAnInvalidManifest_whenARunIsStarted_thenEveryProblemIsAFindingOnTheManifestAndTheDocumentSaysInvalid() throws Exception {
        Map<String, byte[]> build = SampleBuilds.complete();
        build.put(
                SampleBuilds.MANIFEST_PATH,
                ("{ \"format\": \"shipcheck.manifest\", \"formatVersion\": 1,\n"
                                + "  \"files\": [ { \"path\": \"Starfall.exe\", \"size\": \"23\" }, { \"path\": \"../etc/passwd\" }, { \"path\": \"a.txt\", \"sise\": 1 } ] }")
                        .getBytes(StandardCharsets.UTF_8));

        JsonNode run = run(createProject(), "folder", folder(build));

        JsonNode findings = findings(run, "build_integrity");
        assertEquals(List.of("manifest_invalid", "manifest_invalid", "manifest_invalid"), codes(findings));
        List<String> problems = new ArrayList<>();
        findings.forEach(finding -> problems.add(
                finding.get("params").get("manifestPointer").asString() + " " + finding.get("params").get("manifestProblem").asString()));
        assertEquals(
                List.of("/files/0/size wrong_type", "/files/1/path invalid_path", "/files/2/sise unknown_member"),
                problems.stream().sorted().toList(),
                "all three, whichever order the list is sorted in");
        assertEquals(List.of("shipcheck.manifest.json", "shipcheck.manifest.json", "shipcheck.manifest.json"), paths(findings));
        JsonNode document = result(run);
        assertEquals("invalid", document.get("manifestState").asString());
        assertTrue(document.get("manifest").get("formatVersion").isNull());
    }

    // ---- what the ingestion skipped ----------------------------------------------------------------------

    @Test
    void givenAListedFileThatIsALink_whenARunIsStarted_thenItIsFileSkippedWithTheReasonOfTheCore() throws Exception {
        Map<String, byte[]> build = new java.util.LinkedHashMap<>();
        build.put("a.txt", "alpha".getBytes(StandardCharsets.UTF_8));
        build.put(
                SampleBuilds.MANIFEST_PATH,
                "{\"format\":\"shipcheck.manifest\",\"formatVersion\":1,\"files\":[{\"path\":\"a.txt\"},{\"path\":\"link.bin\",\"critical\":true}]}"
                        .getBytes(StandardCharsets.UTF_8));
        Path root = folder(build);
        Files.createSymbolicLink(root.resolve("link.bin"), Path.of("a.txt"));

        JsonNode run = run(createProject(), "folder", root);

        JsonNode findings = findings(run, "build_integrity");
        assertEquals(List.of("file_skipped"), codes(findings));
        assertEquals("critical", findings.get(0).get("severity").asString());
        assertEquals("symlink", findings.get(0).get("params").get("skipReason").asString());
        assertEquals("link.bin", findings.get(0).get("location").get("path").asString());
        assertEquals(List.of("core.entry_skipped"), List.of(findings(run, "core").get(0).get("code").asString()));
        assertEquals(1, result(run).get("statuses").get("skipped").asInt());
    }

    // ---- the other parts of the contract ----------------------------------------------------------------------

    @Test
    void givenACompletedRun_whenTheResultOfCoreOrAnUnknownModuleIsAsked_thenThereIsNothingToShow() throws Exception {
        JsonNode run = run(createProject(), "folder", folder(SampleBuilds.complete()));
        String base = "/api/v1/runs/" + run.get("id").asString() + "/modules/";

        Errors.assertError(authed().get(base + "core/result"), 404, "module_run.not_found", Map.of());
        Errors.assertError(authed().get(base + "unknown/result"), 404, "module_run.not_found", Map.of());
        Errors.assertError(authed().post(base + "build_integrity/result"), 405, "method.not_allowed", Map.of("allowed", List.of("GET")));
    }

    @Test
    void givenTheRegisteredModules_whenTheyAreListed_thenBuildIntegrityIsThereWithItsCodesAndAnAiReport() {
        Response response = authed().get("/api/v1/modules");

        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleList");
        JsonNode items = Contract.json(response.asString()).get("items");
        JsonNode module = null;
        for (JsonNode item : items) {
            if (item.get("id").asString().equals("build_integrity")) {
                module = item;
            }
        }
        assertEquals("0.1.0", module.get("version").asString());
        assertEquals("ready", module.get("state").asString());
        assertTrue(module.get("aiReport").asBoolean(), "Build Integrity implements the enrichment SPI (B9)");
        assertEquals(13, module.get("findingCodes").size());
        for (JsonNode item : items) {
            if (item.get("id").asString().equals("core")) {
                assertFalse(item.get("aiReport").asBoolean(), "core has no AI report");
            }
        }
    }
}
