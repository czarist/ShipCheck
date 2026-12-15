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
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * F8: the router chooses a route by the normalized path ({@code /projects/A/../B} is the route of {@code B}), while
 * a resource reads its id from the raw path so that only the canonical spelling names it. A request whose raw path
 * has a dot segment must therefore never act on the id that stands before the dot segment: it is
 * {@code resource.not_found}, nothing is deleted, and no other resource's data is answered.
 */
@QuarkusTest
@Tag("functional")
class PathNormalisationTest {

    private static final String P1 = "018f0000-0000-7000-8000-000000000001";
    private static final String P2 = "018f0000-0000-7000-8000-000000000002";
    private static final String R1 = "018f0000-0000-7000-8000-000000000010";
    private static final String R2 = "018f0000-0000-7000-8000-000000000020";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Inject
    DataSource dataSource;

    private Fixtures fixtures;
    private LogCapture log;

    @BeforeEach
    void twoProjectsWithOneRunEach() {
        fixtures = new Fixtures(dataSource);
        fixtures.reset();
        fixtures.run(UUID.fromString(R1), fixtures.project(UUID.fromString(P1), "Alpha", "2026-12-15T14:03:22.418Z"), "completed", "2026-12-15T14:04:00.000Z");
        fixtures.run(UUID.fromString(R2), fixtures.project(UUID.fromString(P2), "Beta", "2026-12-15T14:03:23.418Z"), "completed", "2026-12-15T14:05:00.000Z");
        fixtures.artifact(UUID.fromString(R2), "beta-only.bin", 5);
        log = new LogCapture();
    }

    @AfterEach
    void clean() {
        log.close();
        fixtures.reset();
    }

    private record Answer(int status, JsonNode body) {

        String code() {
            return body.path("code").asString();
        }
    }

    private static Answer send(String method, String target) throws IOException {
        String request = method + " " + target + " HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer " + token()
                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
        RawHttp.Response response = RawHttp.send(request.getBytes(StandardCharsets.ISO_8859_1));
        return new Answer(response.status(), response.body().isEmpty() ? JSON.createObjectNode() : JSON.readTree(response.body()));
    }

    private long count(String table) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT count(*) FROM " + table);
                ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private void assertNothingHappened(String what) throws SQLException {
        assertEquals(2, count("project"), what + ": a project was deleted");
        assertEquals(2, count("analysis_run"), what + ": a run was deleted");
        assertFalse(log.contains("Unexpected failure"), what);
    }

    @Test
    void givenADeleteThatNamesOneProjectBeforeADotSegmentAndAnotherAfterIt_whenItIsSent_thenNeitherIsDeleted() throws Exception {
        for (String target : List.of(
                "/api/v1/projects/" + P1 + "/../" + P2,
                "/api/v1/projects/" + P2 + "/../" + P1,
                "/api/v1/projects/" + P1 + "/%2e%2e/" + P2,
                "/api/v1/projects/" + P1 + "/%2E%2E/" + P2,
                "/api/v1/projects/./" + P1,
                "/api/v1/projects/%2e/" + P1,
                "/api/v1/projects/" + P1 + "/.",
                "/api/v1/projects/" + P1 + "/./.",
                "/api/v1/runs/" + R1 + "/../" + R2,
                "/api/v1/runs/%2e/" + R1)) {
            Answer answer = send("DELETE", target);

            assertEquals(404, answer.status(), target + " " + answer.body());
            assertEquals("resource.not_found", answer.code(), target);
            assertNothingHappened(target);
        }
    }

    @Test
    void givenAGetThatNamesOneResourceBeforeADotSegmentAndAnotherAfterIt_whenItIsSent_thenNoDataOfEitherIsAnswered() throws Exception {
        for (String target : List.of(
                "/api/v1/projects/" + P1 + "/../" + P2,
                "/api/v1/projects/./" + P2,
                "/api/v1/projects/" + P1 + "/../" + P2 + "/runs",
                "/api/v1/projects/" + P1 + "/./runs",
                "/api/v1/runs/" + R1 + "/../" + R2,
                "/api/v1/runs/" + R1 + "/../" + R2 + "/findings",
                "/api/v1/runs/" + R1 + "/%2e%2e/" + R2 + "/artifacts",
                "/api/v1/runs/" + R1 + "/./findings",
                "/api/v1/runs/%2e/" + R2)) {
            Answer answer = send("GET", target);

            assertEquals(404, answer.status(), target + " " + answer.body());
            assertEquals("resource.not_found", answer.code(), target);
            assertFalse(answer.body().toString().contains("beta-only"), target);
            assertFalse(answer.body().toString().contains("Beta"), target);
        }
        assertNothingHappened("the GETs");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        "/api/v1/projects//" + P1, "/api/v1/projects/" + P1 + "//runs", "//api/v1/projects/" + P1, "/api/v1//projects/" + P1,
        "/api/v1/runs//" + R1, "/api/v1/runs/" + R1 + "//findings"
    })
    void givenEmptySegmentsInThePath_whenAResourceIsRequestedOrDeleted_thenItIsNeverFoundOrDeletedByAGuess(String target) throws Exception {
        Answer get = send("GET", target);
        Answer delete = send("DELETE", target);

        assertTrue(get.status() == 404 || get.status() == 400, target + " " + get.status() + " " + get.body());
        assertTrue(delete.status() == 404 || delete.status() == 400 || delete.status() == 405, target + " " + delete.status());
        assertNothingHappened(target);
    }

    @Test
    void givenTheCanonicalPaths_whenTheyAreSent_thenTheyStillWork() throws Exception {
        assertEquals(200, send("GET", "/api/v1/projects/" + P2).status());
        assertEquals(200, send("GET", "/api/v1/runs/" + R2 + "/artifacts").status());
        assertEquals(204, send("DELETE", "/api/v1/projects/" + P1).status());
        assertEquals(1, count("project"));
        assertEquals(404, send("GET", "/api/v1/projects/" + P1).status());
    }
}
