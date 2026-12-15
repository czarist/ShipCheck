package io.shipcheck.backend.api;

import static io.shipcheck.backend.support.Api.token;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.LogCapture;
import io.shipcheck.backend.support.RawHttp;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Requests that a hostile or broken client can send, written byte for byte over a socket (a normal client would
 * encode or refuse them): the answer is always one of the documented ones (400, or the 404 of the resource the path
 * names) and never a 500, a stack trace in the log, or a statement that the database ran for the client.
 */
@QuarkusTest
@Tag("functional")
class HostileInputTest {

    private static final String P1 = "018f0000-0000-7000-8000-000000000001";
    private static final String R1 = "018f0000-0000-7000-8000-000000000010";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Inject
    DataSource dataSource;

    private Fixtures fixtures;
    private LogCapture log;

    @BeforeEach
    void model() {
        fixtures = new Fixtures(dataSource);
        fixtures.reset();
        UUID project = fixtures.project(UUID.fromString(P1), "Starfall", "2026-12-15T14:03:22.418Z");
        fixtures.run(UUID.fromString(R1), project, "completed", "2026-12-15T14:04:00.000Z");
        fixtures.artifact(UUID.fromString(R1), "Data/level1.bin", 10);
        fixtures.artifact(UUID.fromString(R1), "it's/50%_done.bin", 20);
        fixtures.finding(UUID.fromString(R1), "core", "core.entry_skipped", "low", "{\"skipReason\":\"symlink\"}", "Data/level1.bin", 3, null);
        log = new LogCapture();
    }

    @AfterEach
    void clean() {
        log.close();
        fixtures.reset();
    }

    // ---- the wire ------------------------------------------------------------------------------

    private record Answer(int status, JsonNode body, java.util.Map<String, List<String>> headers) {

        String code() {
            return body.path("code").asString();
        }
    }

    /** The request line as written (bytes outside ASCII are sent as they are, not encoded), with the token. */
    private static Answer send(String method, String target, String contentType, byte[] body) throws IOException {
        StringBuilder head = new StringBuilder(method + " " + target + " HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer " + token() + "\r\n");
        if (contentType != null) {
            head.append("Content-Type: ").append(contentType).append("\r\n");
        }
        head.append("Content-Length: ").append(body.length).append("\r\nConnection: close\r\n\r\n");
        byte[] headBytes = head.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] request = new byte[headBytes.length + body.length];
        System.arraycopy(headBytes, 0, request, 0, headBytes.length);
        System.arraycopy(body, 0, request, headBytes.length, body.length);
        RawHttp.Response response = RawHttp.send(request);
        return new Answer(response.status(), response.body().isEmpty() ? JSON.createObjectNode() : JSON.readTree(response.body()), response.headers());
    }

    private static Answer get(String target) throws IOException {
        return send("GET", target, null, new byte[0]);
    }

    /** Nothing of this was unexpected: no 500 was answered or logged, and no stack trace is in the log. */
    private void assertNothingUnexpected(String what) {
        assertFalse(log.contains("Unexpected failure"), what + ": " + log.linesWith("Unexpected failure"));
        assertFalse(log.contains("\n\tat "), what + ": a stack trace is in the log");
    }

    private void assertAnswer(String target, Answer answer, int status, String... codes) {
        assertTrue(answer.status() != 500, target + " answered 500 " + answer.body());
        assertEquals(status, answer.status(), target + " " + answer.body());
        if (codes.length > 0) {
            assertTrue(List.of(codes).contains(answer.code()), target + " answered " + answer.code() + ", expected one of " + List.of(codes));
            assertErrorFormat(target, answer);
        }
        assertNothingUnexpected(target);
    }

    /** The single error format of docs/api.md: JSON with exactly code and params, and no-store like every response. */
    private static void assertErrorFormat(String target, Answer answer) {
        assertEquals(List.of("no-store"), answer.headers().get("cache-control"), target);
        assertEquals(List.of("application/json"), answer.headers().get("content-type"), target);
        assertEquals(2, answer.body().size(), target + " " + answer.body());
        assertTrue(answer.body().has("code") && answer.body().has("params"), target + " " + answer.body());
    }

    // ---- query strings --------------------------------------------------------------------------

    static Stream<Arguments> brokenQueries() {
        String runs = "/api/v1/runs/" + R1;
        return Stream.of(
                Arguments.of("/api/v1/projects?offset=%00"),
                Arguments.of("/api/v1/projects?sort=%ff%fe"),
                Arguments.of("/api/v1/projects?sort=name%00"),
                Arguments.of(runs + "/findings?severity=%ff"),
                Arguments.of(runs + "/findings?moduleId=%00"),
                Arguments.of(runs + "/findings?code=%c0%af"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenQueries")
    void givenAQueryStringThatIsNotValid_whenTheListIsRequested_thenItIs400AndNeverA500(String target) throws IOException {
        Answer answer = get(target);

        assertAnswer(target, answer, 400, "validation.failed", "request.malformed");
    }

    /**
     * An invalid percent-encoding ({@code %zz}, a lone {@code %}) is refused by the HTTP server itself, before the
     * application is reached: a 400 with an empty body (not the error format, and without the headers the gate adds).
     * That is as far as the application can see it; what matters here is that it is a 400, not a 500, that it
     * carries nothing, and that nothing is logged as a failure.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        "/api/v1/projects?limit=%zz",
        "/api/v1/projects?limit=%",
        "/api/v1/projects?limit=%1",
        "/api/v1/projects?%zz=1",
        "/api/v1/projects?limit=1&limit=%zz",
        "/api/v1/runs/018f0000-0000-7000-8000-000000000010/artifacts?limit=%zz",
        "/api/v1/runs/018f0000-0000-7000-8000-000000000010/findings?pathPrefix=%zz",
        "/api/v1/projects/%zz",
        "/api/v1/projects/%",
        "/api/v1/runs/%zz/findings",
    })
    void givenAnInvalidPercentEncoding_whenAnythingIsRequested_thenTheServerAnswersABare400AndTheApplicationLogsNothing(String target)
            throws IOException {
        Answer answer = get(target);

        assertEquals(400, answer.status(), target);
        assertEquals(0, answer.body().size(), "no body: " + answer.body());
        assertEquals(List.of("0"), answer.headers().get("content-length"), target);
        assertNothingUnexpected(target);
        assertEquals(1, count("project"), "nothing was deleted");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"%ff%fe", "%c3%28", "%e2%82", "%f0%9f%98", "%ed%a0%80"})
    void givenAPathPrefixOfInvalidUtf8_whenArtifactsAndFindingsAreListed_thenTheAnswerIsAnEmptyPageOr400AndNeverA500(String prefix) throws IOException {
        for (String list : new String[] {"artifacts", "findings"}) {
            String target = "/api/v1/runs/" + R1 + "/" + list + "?pathPrefix=" + prefix;
            Answer answer = get(target);

            assertTrue(answer.status() == 200 || answer.status() == 400, target + " answered " + answer.status());
            if (answer.status() == 200) {
                assertEquals(0, answer.body().get("total").asInt(), target + ": no path starts with the bytes of a broken character");
            } else {
                assertTrue(List.of("validation.failed", "request.malformed").contains(answer.code()), answer.body().toString());
            }
            assertNothingUnexpected(target);
        }
    }

    @Test
    void givenAPathPrefixWithANul_whenArtifactsAndFindingsAreListed_thenNothingMatchesAndTheDatabaseIsNotAsked() throws IOException {
        for (String list : new String[] {"artifacts", "findings"}) {
            Answer all = get("/api/v1/runs/" + R1 + "/" + list);
            Answer nul = get("/api/v1/runs/" + R1 + "/" + list + "?pathPrefix=%00");
            Answer nulInside = get("/api/v1/runs/" + R1 + "/" + list + "?pathPrefix=Data/%00");

            assertTrue(all.body().get("total").asInt() > 0, list + " has rows, so an empty answer is the work of the NUL");
            assertEquals(200, nul.status());
            assertEquals(0, nul.body().get("total").asInt(), list);
            assertEquals(0, nul.body().get("items").size(), list);
            assertEquals(50, nul.body().get("limit").asInt(), list);
            assertEquals(0, nulInside.body().get("total").asInt(), list);
        }
        assertNothingUnexpected("a NUL in pathPrefix");
    }

    // ---- ids in the path ------------------------------------------------------------------------

    static Stream<Arguments> hostileIds() {
        String id = P1;
        return Stream.of(
                Arguments.of(id + "%2F"),
                Arguments.of(id + "%2f"),
                Arguments.of(id + ";x=1"),
                Arguments.of(id + ";"),
                Arguments.of(id + "%00"),
                Arguments.of(id + "%20"),
                Arguments.of(id.toUpperCase()),
                Arguments.of(id.replace("-", "%2D")),
                Arguments.of(id.replace("-", "%252D")),
                Arguments.of(id.replace("-", "")),
                Arguments.of("%2e%2e"),
                Arguments.of("%2E%2E"),
                Arguments.of(".."),
                Arguments.of("."),
                Arguments.of("%ff"),
                Arguments.of("018f0000-0000-7000-8000-00000000000%c3"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("hostileIds")
    void givenAnIdThatIsNotTheCanonicalOne_whenAProjectOrARunIsRequested_thenItIsTheNotFoundOfItsResourceOr400(String id) throws IOException {
        for (String[] resource : new String[][] {
            {"/api/v1/projects/", "project.not_found"},
            {"/api/v1/projects/", "project.not_found", "/runs"},
            {"/api/v1/runs/", "run.not_found"},
            {"/api/v1/runs/", "run.not_found", "/findings"},
            {"/api/v1/runs/", "run.not_found", "/artifacts"},
        }) {
            String target = resource[0] + id + (resource.length > 2 ? resource[2] : "");
            Answer answer = get(target);

            assertTrue(answer.status() != 500, target + " answered 500");
            if (target.equals("/api/v1/projects/.")) {
                // "." is a dot segment (RFC 3986): the path is the collection itself, which is not a project
                assertEquals(200, answer.status());
                assertTrue(answer.body().has("items"), answer.body().toString());
            } else {
                assertTrue(answer.status() == 404 || answer.status() == 400, target + " answered " + answer.status() + " " + answer.body());
                assertTrue(
                        List.of(resource[1], "resource.not_found", "request.malformed").contains(answer.code()),
                        target + " answered " + answer.code());
                assertErrorFormat(target, answer);
            }
            // a delete with such an id deletes nothing
            Answer delete = send("DELETE", resource[0] + id, null, new byte[0]);
            assertTrue(delete.status() == 404 || delete.status() == 400 || delete.status() == 405, resource[0] + id + " answered " + delete.status());
        }
        assertNothingUnexpected(id);
        assertEquals(1, count("project"), "nothing was deleted");
        assertEquals(1, count("analysis_run"), "nothing was deleted");
    }

    @Test
    void givenATrailingSlash_whenAResourceIsRequested_thenItIsNotTheResource() throws IOException {
        for (String target : List.of("/api/v1/projects/" + P1 + "/", "/api/v1/runs/" + R1 + "/", "/api/v1/projects/", "/api/v1/runs/" + R1 + "/findings/")) {
            Answer answer = get(target);

            assertTrue(answer.status() == 404 || answer.status() == 400, target + " answered " + answer.status() + " " + answer.body());
            assertTrue(
                    List.of("project.not_found", "run.not_found", "resource.not_found", "request.malformed").contains(answer.code()),
                    target + " answered " + answer.code());
        }
        assertNothingUnexpected("trailing slashes");
    }

    private long count(String table) {
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            rows.next();
            return rows.getLong(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- bodies ---------------------------------------------------------------------------------

    @Test
    void givenABodyNestedThousandsOfLevelsDeepAndUnder64KiB_whenAProjectIsCreated_thenItIs400RequestMalformedAndNeverA500() throws IOException {
        for (String[] shape : new String[][] {{"[", "]", "20000"}, {"{\"a\":", "}", "10000"}}) {
            int depth = Integer.parseInt(shape[2]);
            byte[] body = (shape[0].repeat(depth) + shape[1].repeat(depth)).getBytes(StandardCharsets.UTF_8);
            assertTrue(body.length < 64 * 1024, "the body is within the size limit: " + body.length);

            Answer answer = send("POST", "/api/v1/projects", "application/json", body);

            assertAnswer("nested " + shape[0], answer, 400, "request.malformed");
        }
        assertEquals(1, count("project"), "no project was created");
    }

    @Test
    void givenABodyThatIsTruncatedOrBinary_whenAProjectIsCreated_thenItIs400RequestMalformed() throws IOException {
        for (byte[] body : new byte[][] {
            "{\"name\":\"abc".getBytes(StandardCharsets.UTF_8),
            "{\"name\":\"a\\ud800\"}".getBytes(StandardCharsets.UTF_8),
            new byte[] {(byte) 0xff, (byte) 0xfe, 0x00, 0x7b},
            "{\"name\":\"\u0000\"".getBytes(StandardCharsets.UTF_8),
        }) {
            Answer answer = send("POST", "/api/v1/projects", "application/json", body);

            assertTrue(answer.status() == 400, new String(body, StandardCharsets.ISO_8859_1) + " answered " + answer.status() + " " + answer.body());
            assertTrue(List.of("request.malformed", "validation.failed").contains(answer.code()), answer.body().toString());
        }
        assertNothingUnexpected("broken bodies");
        assertEquals(1, count("project"), "no project was created");
    }

    // ---- statements that are text for the database ----------------------------------------------

    @Test
    void givenSqlInTheNameOfAProject_whenItIsCreatedAndReadBack_thenItIsStoredAndReturnedLiterally() throws IOException {
        String name = "Robert'); DROP TABLE project; --";

        Answer created = send("POST", "/api/v1/projects", "application/json", JSON.writeValueAsBytes(java.util.Map.of("name", name)));
        assertEquals(201, created.status(), created.body().toString());
        String id = created.body().get("id").asString();

        assertEquals(name, created.body().get("name").asString());
        assertEquals(name, get("/api/v1/projects/" + id).body().get("name").asString());
        JsonNode list = get("/api/v1/projects?sort=name").body();
        assertTrue(java.util.stream.StreamSupport.stream(list.get("items").spliterator(), false).anyMatch(item -> item.get("name").asString().equals(name)));
        assertEquals(2, count("project"), "the table is still there, with both projects");
        assertNothingUnexpected("a project named like a statement");
    }

    static Stream<Arguments> statementsInTheQuery() {
        String run = "/api/v1/runs/" + R1;
        return Stream.of(
                Arguments.of("/api/v1/projects?sort=name%3BDROP%20TABLE%20project"),
                Arguments.of("/api/v1/projects?sort=name,(select%201)"),
                Arguments.of("/api/v1/projects?sort=-createdAt%20--"),
                Arguments.of("/api/v1/projects?sort=%27"),
                Arguments.of(run + "/findings?sort=code%3BDROP%20TABLE%20finding"),
                Arguments.of(run + "/findings?sort=code,(select%201)"),
                Arguments.of(run + "/findings?code=core.x%27%20OR%20%271%27=%271"),
                Arguments.of(run + "/findings?code=core.x%3B--"),
                Arguments.of(run + "/findings?code=%27"),
                Arguments.of(run + "/findings?moduleId=core%27%20OR%20%271%27=%271"),
                Arguments.of(run + "/findings?moduleId=core%3BDROP%20TABLE%20finding"),
                Arguments.of(run + "/findings?severity=high%27%20OR%20%271%27=%271"),
                Arguments.of(run + "/artifacts?sort=path%3BDROP%20TABLE%20artifact"),
                Arguments.of(run + "/artifacts?sort=path,(select%201)"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("statementsInTheQuery")
    void givenSqlInASortOrAFilterThatIsNotAValue_whenTheListIsRequested_thenItIs400BecauseTheValueIsNotInTheClosedSetOrThePattern(String target)
            throws IOException {
        Answer answer = get(target);

        assertAnswer(target, answer, 400, "validation.failed");
        assertEquals(1, count("project"));
        assertEquals(1, count("finding"));
        assertEquals(2, count("artifact"));
    }

    @Test
    void givenSqlInAPathPrefix_whenArtifactsAndFindingsAreListed_thenItIsAFixedStringThatMatchesOnlyWhatStartsWithIt() throws IOException {
        String run = "/api/v1/runs/" + R1;

        // an open string is data: quotes, semicolons, comments and the wildcards of LIKE mean themselves
        for (String prefix : new String[] {"%27%20OR%20%271%27%3D%271", "%27%3B%20DROP%20TABLE%20artifact%3B%20--", "%25", "_", "%5C", "Data%27", "D%25"}) {
            Answer artifacts = get(run + "/artifacts?pathPrefix=" + prefix);
            Answer findings = get(run + "/findings?pathPrefix=" + prefix);

            assertEquals(200, artifacts.status(), prefix);
            assertEquals(0, artifacts.body().get("total").asInt(), "pathPrefix=" + prefix);
            assertEquals(200, findings.status(), prefix);
            assertEquals(0, findings.body().get("total").asInt(), "pathPrefix=" + prefix);
        }
        // and the same characters do match a path that really starts with them
        Answer quote = get(run + "/artifacts?pathPrefix=it%27s");
        assertEquals(1, quote.body().get("total").asInt());
        assertEquals("it's/50%_done.bin", quote.body().get("items").get(0).get("path").asString());
        assertEquals(1, get(run + "/artifacts?pathPrefix=it%27s/50%25_").body().get("total").asInt());
        assertEquals(0, get(run + "/artifacts?pathPrefix=it%27s/50%25x").body().get("total").asInt());

        assertEquals(2, count("artifact"));
        assertEquals(1, count("finding"));
        assertNothingUnexpected("statements in a path prefix");
    }
}
