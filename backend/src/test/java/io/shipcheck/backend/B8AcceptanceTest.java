package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.build_integrity.SampleBuilds;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * B8, as a user sees it (docs/manifest.md, sections 4.4, 4.5 and 8): real folders, a run started through the API with
 * the real pipeline and the real Build Integrity module, and the findings and the result read back through the API. The
 * hashing limits that come from the application's properties are proved by {@link B8HashLimitsAcceptanceTest}.
 */
@QuarkusTest
@TestProfile(B8AcceptanceTest.WorkerOn.class)
@Tag("acceptance")
class B8AcceptanceTest {

    public static class WorkerOn implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("shipcheck.run.enabled", "true", "shipcheck.run.poll-interval", "50ms");
        }
    }

    static final JsonMapper JSON = JsonMapper.builder().build();

    @Inject
    DataSource dataSource;

    @TempDir
    Path tmp;

    @BeforeEach
    void emptyModel() {
        new Fixtures(dataSource).reset();
    }

    // ---- helpers, shared with the limits test ---------------------------------------------------------

    static String sha(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String createProject() {
        Response created = authed().contentType("application/json").body("{\"name\":\"Starfall\"}").post("/api/v1/projects");
        assertEquals(201, created.statusCode(), created.asString());
        return created.jsonPath().getString("id");
    }

    static Path folder(Path tmp, Map<String, byte[]> contents) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("build"));
        for (Map.Entry<String, byte[]> file : contents.entrySet()) {
            Path target = root.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, file.getValue());
        }
        return root;
    }

    /** Starts a run of the folder and polls it the way the UI does; returns the ended run. */
    static JsonNode run(String project, Path path) throws Exception {
        String body = "{\"input\":{\"kind\":\"folder\",\"path\":" + JSON.writeValueAsString(path.toString()) + "}}";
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

    static JsonNode findings(JsonNode run) {
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=build_integrity&sort=path&limit=200");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "FindingList");
        return Contract.json(response.asString()).get("items");
    }

    static JsonNode result(JsonNode run) {
        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/build_integrity/result");
        assertEquals(200, response.statusCode(), response.asString());
        Contract.assertConforms(response, "ModuleResult");
        return Contract.json(response.asString()).get("document");
    }

    static List<String> codes(JsonNode findings) {
        List<String> codes = new ArrayList<>();
        findings.forEach(finding -> codes.add(finding.get("code").asString().substring("build_integrity.".length())));
        return codes;
    }

    static List<String> severities(JsonNode findings) {
        List<String> severities = new ArrayList<>();
        findings.forEach(finding -> severities.add(finding.get("severity").asString()));
        return severities;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    // ---- the tests -------------------------------------------------------------------------------------

    @Test
    void givenATamperedCriticalFileAndBrokenReferences_whenARunIsStarted_thenTheSeveritiesFollowTheCriticalFlagsAndTheSummaryCounts()
            throws Exception {
        String manifest = "{\"format\":\"shipcheck.manifest\",\"formatVersion\":1,\"files\":["
                + "{\"path\":\"Game.exe\",\"sha256\":\"" + sha("exe-v1") + "\",\"critical\":true},"
                + "{\"path\":\"data/level\",\"sha256\":\"" + sha("level") + "\",\"critical\":true,\"references\":[\"tex/hero.png\"]},"
                + "{\"path\":\"data/other\",\"sha256\":\"" + sha("other") + "\",\"references\":[\"data/opt\",\"gone\"]},"
                + "{\"path\":\"data/opt\",\"required\":false}]}";
        Map<String, byte[]> contents = new LinkedHashMap<>();
        contents.put("shipcheck.manifest.json", bytes(manifest));
        contents.put("Game.exe", bytes("exe-TAMPERED"));
        contents.put("data/level", bytes("level"));
        contents.put("data/other", bytes("other"));
        Path root = folder(tmp, contents);

        JsonNode run = run(createProject(), root);

        assertEquals("completed", run.get("status").asString());
        JsonNode findings = findings(run);
        assertEquals(List.of("file_hash_mismatch", "broken_reference", "broken_reference", "broken_reference"), codes(findings));
        assertEquals(List.of("critical", "critical", "medium", "high"), severities(findings));
        assertEquals(sha("exe-v1"), findings.get(0).get("params").get("expectedSha256").asString());
        assertEquals(sha("exe-TAMPERED"), findings.get(0).get("params").get("actualSha256").asString());
        assertEquals("tex/hero.png", findings.get(1).get("params").get("referenceTarget").asString());
        assertEquals("data/opt", findings.get(2).get("params").get("referenceTarget").asString());
        assertEquals("data/other", findings.get(3).get("location").get("path").asString());
        assertEquals(4, run.get("summary").get("findings").asInt());
        JsonNode document = result(run);
        assertEquals(2, document.get("statuses").get("ok").asInt());
        assertEquals(1, document.get("statuses").get("hash_mismatch").asInt());
        assertEquals(1, document.get("statuses").get("optional_missing").asInt());
        assertEquals(0, document.get("statuses").get("unverified").asInt());
        assertEquals(3, document.get("brokenReferences").asInt());
        assertEquals("exe-TAMPERED".length() + "level".length() + "other".length(), document.get("hashedBytes").asInt());
        assertEquals("exe-TAMPERED", Files.readString(root.resolve("Game.exe")), "the build is never modified");
    }

    @Test
    void givenTheCompleteBuild_whenARunIsStartedWithTheDefaultLimits_thenEveryDeclaredHashIsCheckedAndNothingIsLimited() throws Exception {
        JsonNode run = run(createProject(), folder(tmp, SampleBuilds.complete()));

        assertEquals(List.of(), codes(findings(run)));
        JsonNode document = result(run);
        assertEquals(7, document.get("statuses").get("ok").asInt());
        assertEquals(182, document.get("hashedBytes").asInt());
        assertEquals(0, document.get("brokenReferences").asInt());
    }

    @Test
    void givenTheBrokenBuild_whenARunIsStarted_thenTheHashAndTheReferencesAreJudgedAlongsideTheOtherChecks() throws Exception {
        JsonNode run = run(createProject(), folder(tmp, SampleBuilds.broken()));

        JsonNode findings = findings(run);
        assertEquals(
                List.of(
                        "file_case_mismatch", "file_missing", "broken_reference", "broken_reference", "file_hash_mismatch",
                        "file_size_mismatch", "unexpected_file"),
                codes(findings));
        // the data file is not critical, so its broken references are high; the hash mismatch of a non critical required file is high too
        assertEquals(List.of("high", "high", "high", "high", "high", "high", "low"), severities(findings));
        assertEquals(119, result(run).get("hashedBytes").asInt());
    }
}
