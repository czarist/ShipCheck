package io.shipcheck.backend.api;

import static io.restassured.RestAssured.given;
import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.LogCapture;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 * {@code POST /projects/{projectId}/runs} (docs/api.md): the order of the checks (body, then project, then the stat of the
 * path), every 400 and 422 of the contract against the examples of the YAML, hostile bodies and paths, and that a
 * rejected request creates nothing. The worker is off in these tests, so an accepted run stays {@code queued}.
 */
@QuarkusTest
@Tag("functional")
class StartRunApiTest {

    private static final String P1 = "018f0000-0000-7000-8000-000000000001";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String OPERATION = "/projects/{projectId}/runs";

    @Inject
    DataSource dataSource;

    @TempDir
    Path tmp;

    Fixtures fixtures;
    Path folder;
    Path zip;

    @BeforeEach
    void projectAndInputs() throws IOException {
        fixtures = new Fixtures(dataSource);
        fixtures.reset();
        fixtures.project(UUID.fromString(P1), "Starfall", "2026-12-15T14:03:22.418Z");
        folder = Files.createDirectories(tmp.resolve("game"));
        Files.writeString(folder.resolve("a.txt"), "a");
        zip = tmp.resolve("game.zip");
        try (OutputStream file = Files.newOutputStream(zip);
                ZipOutputStream out = new ZipOutputStream(file)) {
            out.putNextEntry(new ZipEntry("a.txt"));
            out.write("a".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    // ---- helpers -------------------------------------------------------------------------------

    private static String body(String kind, String path) {
        return JSON.writeValueAsString(Map.of("input", Map.of("kind", kind, "path", path)));
    }

    private static Response post(String project, String json) {
        return authed().contentType("application/json").body(json).post("/api/v1/projects/" + project + "/runs");
    }

    private static Response post(String json) {
        return post(P1, json);
    }

    private long runs() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT count(*) FROM analysis_run");
                ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private static void assumeNotRoot() {
        assumeTrue(!"root".equals(System.getProperty("user.name")), "permissions do not stop root");
    }

    // ---- accepted --------------------------------------------------------------------------------

    @Test
    void givenAFolder_whenARunIsStarted_thenItIs202WithTheQueuedRunAndItsLocation() throws Exception {
        Response response = post(body("folder", folder.toString()));

        assertEquals(202, response.statusCode(), response.asString());
        Contract.assertConforms(response, "Run");
        JsonNode run = Contract.json(response.asString());
        assertEquals("queued", run.get("status").asString());
        assertTrue(run.get("phase").isNull());
        assertTrue(run.get("engine").isNull());
        assertTrue(run.get("startedAt").isNull());
        assertTrue(run.get("finishedAt").isNull());
        assertEquals(P1, run.get("projectId").asString());
        assertEquals("folder", run.get("input").get("kind").asString());
        assertEquals(folder.toString(), run.get("input").get("path").asString());
        assertEquals(0, run.get("modules").size());
        assertEquals(0, run.get("summary").get("artifacts").asInt());
        assertEquals("/api/v1/runs/" + run.get("id").asString(), response.header("Location"));
        assertEquals(1, runs());

        Response read = authed().get(response.header("Location"));
        assertEquals(200, read.statusCode());
        assertEquals(run, Contract.json(read.asString()), "the run that was returned is the run that is stored");
    }

    @Test
    void givenAZip_whenARunIsStarted_thenItIs202() throws Exception {
        Response response = post(body("zip", zip.toString()));

        assertEquals(202, response.statusCode(), response.asString());
        assertEquals("zip", response.jsonPath().getString("input.kind"));
        assertEquals("queued", response.jsonPath().getString("status"));
    }

    @Test
    void givenAPathWithDotsAndRepeatedSeparators_whenARunIsStarted_thenTheNormalizedPathIsStoredAndEchoed() throws Exception {
        String written = folder.getParent() + "//./" + folder.getFileName() + "///";

        Response response = post(body("folder", written));

        assertEquals(202, response.statusCode(), response.asString());
        assertEquals(folder.toString(), response.jsonPath().getString("input.path"));
        assertEquals(folder.toString(), Contract.json(authed().get(response.header("Location")).asString()).get("input").get("path").asString());
    }

    @Test
    void givenASymbolicLinkAtTheRootOrInTheMiddle_whenARunIsStarted_thenItIsFollowedAndTheLinkIsStoredAsWritten() throws Exception {
        Files.createDirectories(folder.resolve("sub"));
        Path link = Files.createSymbolicLink(tmp.resolve("link"), folder);
        Path zipLink = Files.createSymbolicLink(tmp.resolve("zip-link.zip"), zip);

        Response viaFolderLink = post(body("folder", link.toString()));
        Response viaMiddle = post(body("folder", link + "/sub"));
        Response viaZipLink = post(body("zip", zipLink.toString()));

        assertEquals(202, viaFolderLink.statusCode(), viaFolderLink.asString());
        assertEquals(link.toString(), viaFolderLink.jsonPath().getString("input.path"));
        assertEquals(202, viaMiddle.statusCode(), viaMiddle.asString());
        assertEquals(link + "/sub", viaMiddle.jsonPath().getString("input.path"));
        assertEquals(202, viaZipLink.statusCode(), viaZipLink.asString());
    }

    @Test
    void givenTwoRequestsAtTheSameTime_whenRunsAreStarted_thenBothAreQueuedWithDifferentIds() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier together = new CyclicBarrier(2);
            Callable<Response> start = () -> {
                together.await();
                return post(body("folder", folder.toString()));
            };
            Future<Response> first = pool.submit(start);
            Future<Response> second = pool.submit(start);

            Response a = first.get(60, TimeUnit.SECONDS);
            Response b = second.get(60, TimeUnit.SECONDS);

            assertEquals(202, a.statusCode());
            assertEquals(202, b.statusCode());
            assertNotEquals(a.jsonPath().getString("id"), b.jsonPath().getString("id"));
            assertEquals(2, runs());
            assertEquals(2, authed().get("/api/v1/projects/" + P1 + "/runs").jsonPath().getInt("total"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void givenTheOriginsOfTheTwoFrontends_whenARunIsStarted_thenThePreflightAndTheRequestAreAllowed() {
        for (String origin : List.of("http://localhost:4200", "app://shipcheck")) {
            Response preflight = given().header("Origin", origin)
                    .header("Access-Control-Request-Method", "POST")
                    .options("/api/v1/projects/" + P1 + "/runs");
            Response response = authed().header("Origin", origin)
                    .contentType("application/json")
                    .body(body("folder", folder.toString()))
                    .post("/api/v1/projects/" + P1 + "/runs");

            assertEquals(204, preflight.statusCode(), origin);
            assertEquals(origin, preflight.header("Access-Control-Allow-Origin"));
            assertTrue(preflight.header("Access-Control-Allow-Methods").contains("POST"));
            assertEquals(202, response.statusCode(), origin);
            assertEquals(origin, response.header("Access-Control-Allow-Origin"));
        }
    }

    // ---- the order of the checks ----------------------------------------------------------------------

    @Test
    void givenAnInvalidBodyAndAnUnknownProject_whenARunIsStarted_thenTheBodyIsCheckedFirst() throws Exception {
        String unknown = "018f0000-0000-7000-8000-0000000000ff";

        Errors.assertError(post(unknown, "{}"), 400, "validation.failed");
        Errors.assertError(authed().contentType("application/json").post("/api/v1/projects/" + unknown + "/runs"), 400, "request.malformed");
        Errors.assertError(post("not-a-project-id", "{}"), 400, "validation.failed");
        assertEquals(0, runs());
    }

    @Test
    void givenAValidBodyAndAnUnknownProject_whenARunIsStarted_thenItIs404EvenIfThePathDoesNotExist() throws Exception {
        for (String project : List.of("018f0000-0000-7000-8000-0000000000ff", "not-a-project-id", "018F0000-0000-7000-8000-000000000001", "%30")) {
            Errors.assertError(post(project, body("folder", folder.toString())), 404, "project.not_found", Map.of());
            Errors.assertError(post(project, body("folder", tmp.resolve("missing").toString())), 404, "project.not_found", Map.of());
        }
        assertEquals(0, runs());
    }

    @Test
    void givenAProjectAndAMissingPath_whenARunIsStarted_thenItIs422AndNothingIsCreated() throws Exception {
        Response response = post(body("folder", tmp.resolve("missing").toString()));

        Contract.assertIsExample(response, Contract.operationExample(OPERATION, "post", "422", "notFound"), "Error");
        assertEquals(422, response.statusCode());
        assertEquals(0, runs());
    }

    // ---- 400: every violation of the contract ------------------------------------------------------------

    @Test
    void givenTheBodiesOfTheContractExamples_whenARunIsStarted_thenTheAnswersAreTheExamples() throws Exception {
        assertExample("inputRequired", "{}");
        assertExample("inputNotObject", "{\"input\":null}");
        assertExample("kindInvalid", "{\"input\":{\"kind\":\"tar\",\"path\":\"/x\"}}");
        assertExample("pathNotAbsolute", "{\"input\":{\"kind\":\"folder\",\"path\":\"relative/path\"}}");
        assertExample("pathTooLong", "{\"input\":{\"kind\":\"folder\",\"path\":\"/" + "a".repeat(4096) + "\"}}");
        assertExample("severalViolations", "{\"input\":{\"kind\":3,\"extra\":true}}");
        assertEquals(0, runs());
    }

    private void assertExample(String name, String json) {
        Response response = post(json);

        assertEquals(400, response.statusCode(), name + " " + response.asString());
        Contract.assertIsExample(response, Contract.operationExample(OPERATION, "post", "400", name), "Error");
    }

    @Test
    void givenNoBodyOrABodyThatIsNotJson_whenARunIsStarted_thenItIs400Malformed() throws Exception {
        Response none = authed().contentType("application/json").post("/api/v1/projects/" + P1 + "/runs");
        Response notJson = post("{\"input\":");
        Response text = post("this is not json");
        Response invalidUtf8 = authed().contentType("application/json")
                .body(new byte[] {'{', '"', 'i', 'n', 'p', 'u', 't', '"', ':', (byte) 0xff, (byte) 0xfe, '}'})
                .post("/api/v1/projects/" + P1 + "/runs");

        Contract.assertIsExample(none, Contract.operationExample(OPERATION, "post", "400", "malformed"), "Error");
        Errors.assertError(notJson, 400, "request.malformed", Map.of());
        Errors.assertError(text, 400, "request.malformed", Map.of());
        Errors.assertError(invalidUtf8, 400, "request.malformed", Map.of());
        assertEquals(0, runs());
    }

    @Test
    void givenABodyThatIsNotAnObject_whenARunIsStarted_thenTheViolationIsAtTheRoot() throws Exception {
        for (String body : List.of("[]", "\"x\"", "7", "null", "true")) {
            Response response = post(body);

            Errors.assertError(response, 400, "validation.failed");
            assertEquals(
                    List.of(Map.of("field", "", "code", "validation.invalid_type", "params", Map.of("expected", "object"))),
                    response.jsonPath().getList("params.violations"),
                    body);
        }
    }

    @Test
    void givenABodyNestedWithoutEnd_whenARunIsStarted_thenItIs400AndNeverA500() throws Exception {
        String deep = "[".repeat(5000);
        String nestedInput = "{\"input\":" + "{\"a\":".repeat(3000) + "1" + "}".repeat(3000) + "}";

        Errors.assertError(post(deep), 400, "request.malformed", Map.of());
        Response nested = post(nestedInput);
        assertTrue(nested.statusCode() == 400, nested.asString());
        assertEquals(0, runs());
    }

    @Test
    void givenAPathAndKindOfTheWrongTypes_whenARunIsStarted_thenBothAreReportedAtOnce() throws Exception {
        Response response = post("{\"input\":{\"kind\":[\"folder\"],\"path\":{\"a\":1}}}");

        Errors.assertError(response, 400, "validation.failed");
        assertEquals(
                List.of(
                        Map.of("field", "/input/kind", "code", "validation.invalid_type", "params", Map.of("expected", "string")),
                        Map.of("field", "/input/path", "code", "validation.invalid_type", "params", Map.of("expected", "string"))),
                response.jsonPath().getList("params.violations"));
    }

    @Test
    void givenUnknownMembersWithAwkwardNames_whenARunIsStarted_thenTheirNamesAreEchoedCleanedAndTruncated() throws Exception {
        String longName = "n".repeat(300);

        Response response = post("{\"input\":{\"kind\":\"folder\",\"path\":\"/a\",\"a/b~c\":1},\"" + longName + "\":2,\"x\\u0000y\":3}");

        Errors.assertError(response, 400, "validation.failed");
        List<String> fields = response.jsonPath().getList("params.violations.field");
        assertEquals("/input/a~1b~0c", fields.get(0));
        assertEquals("/" + "n".repeat(128), fields.get(1));
        assertEquals("/x\ufffdy", fields.get(2));
    }

    @Test
    void givenPathsThatBreakTheGrammar_whenARunIsStarted_thenEachIsInvalidPathAndNothingIsStatted() throws Exception {
        List<String> paths = List.of(
                "relative/path", "./relative", "../up", "~/home", "C:\\Builds\\a.zip", "C:/Builds", "C:rel\\a", "\\\\server\\share", "//server/share",
                "\\\\?\\C:\\a", "//./pipe/x", "/a/../b", "/..", "/a/b/../..", "/a\u0000b", "/a\nb", "/a\tb", "/a\u007fb", "file:///etc/passwd", " /a");

        for (String path : paths) {
            Response response = post(body("folder", path));

            Errors.assertError(response, 400, "validation.failed");
            assertEquals(
                    List.of(Map.of("field", "/input/path", "code", "validation.invalid_path", "params", Map.of())),
                    response.jsonPath().getList("params.violations"),
                    path.replace("\u0000", "<NUL>"));
        }
        assertEquals(0, runs());
    }

    @Test
    void givenAPathWithAnUnpairedSurrogate_whenARunIsStarted_thenItIsInvalidPath() throws Exception {
        Response response = post("{\"input\":{\"kind\":\"folder\",\"path\":\"/a\\ud800\"}}");

        // docs/api.md 0.2.2: the parser hands the escape on and the path grammar refuses it
        assertEquals(400, response.statusCode(), response.asString());
        assertEquals("validation.failed", response.jsonPath().getString("code"), response.asString());
        assertEquals("validation.invalid_path", response.jsonPath().getString("params.violations[0].code"), response.asString());
        assertEquals(0, runs());
    }

    @Test
    void givenAnEmptyAndAnOverlongPath_whenARunIsStarted_thenTheyAreEmptyAndTooLong() throws Exception {
        Response empty = post(body("folder", ""));
        Response overlong = post(body("folder", "/" + "a".repeat(4096)));
        Response exact = post(body("folder", "/" + "a".repeat(4095)));

        assertEquals(
                List.of(Map.of("field", "/input/path", "code", "validation.empty", "params", Map.of())),
                empty.jsonPath().getList("params.violations"));
        assertEquals(
                List.of(Map.of("field", "/input/path", "code", "validation.too_long", "params", Map.of("max", 4096))),
                overlong.jsonPath().getList("params.violations"));
        // exactly the limit passes the body checks and then names nothing on this file system
        Errors.assertError(exact, 422, "input.not_found", Map.of());
    }

    @Test
    void givenABodyOverTheLimit_whenARunIsStarted_thenItIs413BeforeAnythingIsParsed() throws Exception {
        Response large = post("{\"input\":{\"kind\":\"folder\",\"path\":\"/" + "a".repeat(70_000) + "\"}}");

        Errors.assertError(large, 413, "request.too_large", Map.of("max", 65536));
        assertEquals(0, runs());
    }

    @Test
    void givenABodyThatIsNotJsonByMediaType_whenARunIsStarted_thenItIs415() throws Exception {
        Response text = authed().contentType("text/plain").body(body("folder", folder.toString())).post("/api/v1/projects/" + P1 + "/runs");
        Response noType = authed().body(body("folder", folder.toString())).post("/api/v1/projects/" + P1 + "/runs");

        Errors.assertError(text, 415, "request.unsupported_media_type");
        Errors.assertError(noType, 415, "request.unsupported_media_type");
        assertEquals(0, runs());
    }

    @Test
    void givenNoToken_whenARunIsStarted_thenItIs401AndNothingIsStatted() throws Exception {
        Response response = given().contentType("application/json").body(body("folder", folder.toString())).post("/api/v1/projects/" + P1 + "/runs");

        Errors.assertError(response, 401, "auth.token_missing");
        assertEquals(0, runs());
    }

    // ---- 422: the stat of the path --------------------------------------------------------------------

    @Test
    void givenADanglingLinkOrAPathBelowAFile_whenARunIsStarted_thenItIsNotFound() throws Exception {
        Path dangling = Files.createSymbolicLink(tmp.resolve("dangling"), tmp.resolve("nowhere"));
        Path file = Files.writeString(tmp.resolve("file.txt"), "x");

        Errors.assertError(post(body("folder", dangling.toString())), 422, "input.not_found", Map.of());
        Errors.assertError(post(body("zip", dangling.toString())), 422, "input.not_found", Map.of());
        Errors.assertError(post(body("folder", file + "/below")), 422, "input.not_found", Map.of());
        assertEquals(0, runs());
    }

    @Test
    void givenAFolderOrAFileTheBackendMayNotRead_whenARunIsStarted_thenItIsNotReadable() throws Exception {
        assumeNotRoot();
        Path locked = Files.createDirectories(tmp.resolve("locked"));
        Path lockedZip = Files.copy(zip, tmp.resolve("locked.zip"));
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));
        Files.setPosixFilePermissions(lockedZip, PosixFilePermissions.fromString("---------"));
        try {
            Contract.assertIsExample(
                    post(body("folder", locked.toString())),
                    Contract.operationExample(OPERATION, "post", "422", "notReadable"),
                    "Error");
            Errors.assertError(post(body("zip", lockedZip.toString())), 422, "input.not_readable", Map.of());
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"));
            Files.setPosixFilePermissions(lockedZip, PosixFilePermissions.fromString("rw-------"));
        }
        assertEquals(0, runs());
    }

    @Test
    void givenAPathOfAnotherKind_whenARunIsStarted_thenTheKindMismatchSaysWhatItIs() throws Exception {
        Contract.assertIsExample(
                post(body("zip", folder.toString())),
                Contract.operationExample(OPERATION, "post", "422", "kindMismatch"),
                "Error");
        Errors.assertError(post(body("folder", zip.toString())), 422, "input.kind_mismatch", Map.of("actualKind", "file"));
        assumeTrue(Files.exists(Path.of("/dev/null")));
        Errors.assertError(post(body("folder", "/dev/null")), 422, "input.kind_mismatch", Map.of("actualKind", "other"));
        Errors.assertError(post(body("zip", "/dev/null")), 422, "input.kind_mismatch", Map.of("actualKind", "other"));
        assertEquals(0, runs());
    }

    @Test
    void givenANamedPipe_whenARunIsStartedAsAZip_thenItIsOtherAndTheRequestDoesNotBlock() throws Exception {
        Path pipe = tmp.resolve("pipe");
        boolean made;
        try {
            made = new ProcessBuilder("mkfifo", pipe.toString()).redirectErrorStream(true).start().waitFor() == 0;
        } catch (IOException noMkfifo) {
            made = false;
        }
        assumeTrue(made, "mkfifo is not available");

        Response response = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> post(body("zip", pipe.toString())));

        Errors.assertError(response, 422, "input.kind_mismatch", Map.of("actualKind", "other"));
        assertEquals(0, runs());
    }

    @Test
    void givenAnEmptyFileOrAFileThatIsNotAZip_whenARunIsStartedAsAZip_thenTheArchiveIsUnreadable() throws Exception {
        Path empty = Files.createFile(tmp.resolve("empty.zip"));
        Path text = Files.writeString(tmp.resolve("notes.zip"), "not an archive");
        byte[] whole = Files.readAllBytes(zip);
        Path cut = tmp.resolve("cut.zip");
        Files.write(cut, java.util.Arrays.copyOf(whole, whole.length - 10));

        Contract.assertIsExample(
                post(body("zip", empty.toString())),
                Contract.operationExample(OPERATION, "post", "422", "archiveUnreadable"),
                "Error");
        Errors.assertError(post(body("zip", text.toString())), 422, "input.archive_unreadable", Map.of());
        Errors.assertError(post(body("zip", cut.toString())), 422, "input.archive_unreadable", Map.of());
        assertEquals(0, runs());
    }

    // ---- the log -------------------------------------------------------------------------------------

    @Test
    void givenRequestsThatAreAcceptedAndRefused_whenTheyAreHandled_thenThePathIsNeverInTheLog() throws Exception {
        Path secret = Files.createDirectories(tmp.resolve("xyzzy-secret-game"));
        Path secretZip = Files.copy(zip, tmp.resolve("xyzzy-secret.zip"));
        try (LogCapture log = new LogCapture()) {
            post(body("folder", secret.toString()));
            post(body("zip", secretZip.toString()));
            post(body("zip", secret.toString()));
            post(body("folder", tmp.resolve("xyzzy-secret-missing").toString()));
            post(body("folder", "xyzzy-secret-relative/../path"));
            post("{\"input\":{\"kind\":\"folder\",\"path\":\"/xyzzy-secret-\\u0000\"}}");

            assertFalse(log.contains("xyzzy-secret"), String.valueOf(log.linesWith("xyzzy-secret")));
        }
        assertEquals(2, runs());
    }

    @Test
    void givenAnAcceptedRun_whenItIsDeletedWhileQueued_thenItIsCancelledAndNeverStarts() throws Exception {
        Response accepted = post(body("folder", folder.toString()));
        String location = accepted.header("Location");

        Response deleted = authed().delete(location);

        assertEquals(204, deleted.statusCode());
        Errors.assertError(authed().get(location), 404, "run.not_found", Map.of());
        assertEquals(0, runs());
    }
}
