package io.shipcheck.backend.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.support.ThrowawayDatabase;
import java.io.IOException;
import java.io.OutputStream;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The run worker in the packaged application, as a user of the desktop shell meets it: the backend is stopped with a
 * run in progress (SIGTERM, within the grace of {@code docs/desktop.md}), and the next start finds what the last one
 * left ({@code docs/api.md}, "Run lifecycle": every {@code queued} or {@code running} run becomes {@code failed} with
 * {@code core.run_failed} and the cause {@code interrupted}).
 *
 * <p>The process runs in the {@code dev} profile (text log, standard input ignored, the work folder set by a system
 * property), because that profile needs no shell around it; the stop and the recovery are the application's
 * {@code ShutdownEvent} and {@code StartupEvent}, which are the same in every profile. The desktop profile's own
 * stop request (end of file on standard input, B12) is not exercised here. SIGTERM to exit is measured and must be
 * within the 10 s of {@code STOP_GRACE_MS}.
 *
 * <p>Each test has a database of its own, so the recovery of one never touches a run of another. The "in progress" is
 * not a race against the clock: the test holds a share lock on the {@code artifact} table, so the ingestion of the run
 * is blocked in its first insert (the test sees the lock wait in PostgreSQL) while SIGTERM arrives, and it lets go only
 * after the backend logged that the worker is stopping.
 */
@Tag("integration")
class RunWorkerProcessIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration START = Duration.ofSeconds(90);
    private static final Duration STEP = Duration.ofSeconds(60);
    /** The longest this test waits for the process to exit at all. */
    private static final Duration STOP_GRACE = Duration.ofSeconds(30);
    /** STOP_GRACE_MS of docs/desktop.md: what the shell gives the backend between SIGTERM and SIGKILL. */
    private static final Duration DESKTOP_STOP_GRACE = Duration.ofSeconds(10);

    @TempDir
    Path temp;

    @FunctionalInterface
    private interface Check {
        boolean ok() throws Exception;
    }

    private static void await(String what, Duration limit, BackendProcess process, Check check) throws Exception {
        long deadline = System.nanoTime() + limit.toNanos();
        while (System.nanoTime() < deadline) {
            if (check.ok()) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("timed out waiting for " + what + "\n" + process.stdout() + process.stderr());
    }

    private Map<String, String> environment(ThrowawayDatabase db, Path work) throws IOException {
        Map<String, String> env = BackendProcess.validEnvironment("dev");
        env.put("QUARKUS_DATASOURCE_JDBC_URL", db.jdbcUrl());
        env.put("QUARKUS_DATASOURCE_USERNAME", db.user());
        env.put(BackendProcess.PASSWORD, db.password());
        // the dev profile keeps the work folders on the Compose volume at /work; this process has a folder of its own.
        // shipcheck.work-dir is a property, set as the README says (a system property), not an environment variable
        env.put("JAVA_TOOL_OPTIONS", "-Dshipcheck.work-dir=" + work);
        return env;
    }

    private static HttpResponse<String> post(int port, String token, String path, String body) throws Exception {
        HttpRequest request = BackendProcess.request(port, path, token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return BackendProcess.client().send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode get(int port, String token, String path) throws Exception {
        HttpResponse<String> response = BackendProcess.client()
                .send(BackendProcess.request(port, path, token).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private static String startRun(int port, String token, UUID project, String kind, Path input) throws Exception {
        String body = JSON.writeValueAsString(Map.of("input", Map.of("kind", kind, "path", input.toString())));
        HttpResponse<String> response = post(port, token, "/api/v1/projects/" + project + "/runs", body);
        assertEquals(202, response.statusCode(), response.body());
        JsonNode run = JSON.readTree(response.body());
        assertEquals("queued", run.get("status").asString());
        assertEquals("/api/v1/runs/" + run.get("id").asString(), response.headers().firstValue("Location").orElseThrow());
        return run.get("id").asString();
    }

    private static void zip(Path target, Map<String, String> entries) throws IOException {
        try (OutputStream out = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    private static List<String> findings(ThrowawayDatabase db, String runId) throws SQLException {
        return db.column(
                "SELECT module_id || '|' || code || '|' || params::text FROM finding WHERE run_id = ? ORDER BY code",
                UUID.fromString(runId));
    }

    @Test
    void givenARunBlockedInItsIngestion_whenTheBackendReceivesSigterm_thenItStopsWithinTheGraceAndTheRunEndsInterruptedWithItsWorkFolderGone()
            throws Exception {
        Path work = Files.createDirectory(temp.resolve("work"));
        Path archive = temp.resolve("build.zip");
        zip(archive, Map.of("Game/readme.txt", "hello", "Game/data/a.bin", "0123456789", "Game/data/b.bin", "abcdef"));
        try (ThrowawayDatabase db = ThrowawayDatabase.createEmpty()) {
            Map<String, String> env = environment(db, work);
            int port = Integer.parseInt(env.get(BackendProcess.PORT));
            String token = env.get(BackendProcess.TOKEN);
            try (BackendProcess process = BackendProcess.start(env)) {
                process.awaitHealthy(port, token, START);
                UUID project = db.fixtures().project("Moonlit Courier", "2026-12-15T09:00:00.000Z");
                String runId;
                long terminated;
                try (Connection lock = db.dataSource().getConnection();
                        Statement statement = lock.createStatement()) {
                    lock.setAutoCommit(false);
                    // SHARE blocks every insert and lets the reads through (the view of a run counts its artifacts)
                    statement.execute("LOCK TABLE artifact IN SHARE MODE");

                    runId = startRun(port, token, project, "zip", archive);
                    Path extracted = work.resolve("runs").resolve(runId);
                    await("the ingestion to wait for the lock", STEP, process, () -> db.count(
                                    "SELECT count(*) FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid"
                                            + " WHERE NOT l.granted AND a.datname = current_database()")
                            > 0);
                    assertEquals("running", db.scalar("SELECT status FROM analysis_run WHERE id = ?", UUID.fromString(runId)));
                    assertTrue(Files.isDirectory(extracted), "the archive is extracted into the work folder of the run");

                    terminated = System.nanoTime();
                    process.terminate();
                    await("the worker to be asked to stop", STEP, process, () -> process.stdout().contains("The run worker is stopping"));
                    lock.rollback();
                }

                Integer exit = process.waitForExit(STOP_GRACE);
                Duration stopped = Duration.ofNanos(System.nanoTime() - terminated);

                assertNotNull(exit, "the backend must exit within the grace after SIGTERM\n" + process.stdout());
                assertTrue(
                        stopped.compareTo(DESKTOP_STOP_GRACE) <= 0,
                        "SIGTERM to exit took " + stopped + ", the grace of docs/desktop.md (STOP_GRACE_MS) is " + DESKTOP_STOP_GRACE);
                assertTrue(process.stdout().contains("stopped in"), process.stdout());
                assertFalse(process.stdout().contains("did not stop within its grace period"), process.stdout());
                UUID id = UUID.fromString(runId);
                assertEquals("failed", db.scalar("SELECT status FROM analysis_run WHERE id = ?", id), process.stdout());
                assertEquals(List.of("core|core.run_failed|{\"cause\": \"interrupted\"}"), findings(db, runId));
                assertFalse(Files.exists(work.resolve("runs").resolve(runId)), "the extracted files are deleted");
                try (var children = Files.list(work.resolve("runs"))) {
                    assertEquals(0, children.count(), "no work folder is left");
                }
            }
        }
    }

    @Test
    void givenRunsTheLastProcessLeft_whenTheBackendStarts_thenTheyAreFailedAsInterruptedAndANewRunStillCompletes()
            throws Exception {
        Path work = Files.createDirectory(temp.resolve("work"));
        Path folder = Files.createDirectory(temp.resolve("build"));
        Files.writeString(folder.resolve("a.txt"), "a");
        Files.createDirectory(folder.resolve("data"));
        Files.writeString(folder.resolve("data/b.bin"), "bb");
        Files.writeString(folder.resolve("data/c.bin"), "ccc");
        try (ThrowawayDatabase db = ThrowawayDatabase.createEmpty()) {
            db.flyway().migrate();
            UUID project = db.fixtures().project("Moonlit Courier", "2026-12-15T09:00:00.000Z");
            UUID queued = db.fixtures().run(project, "queued", "2026-12-15T10:00:00.000Z");
            UUID running = db.fixtures().run(project, "running", "2026-12-15T10:01:00.000Z");
            UUID completed = db.fixtures().run(project, "completed", "2026-12-15T09:30:00.000Z");
            Map<String, String> env = environment(db, work);
            int port = Integer.parseInt(env.get(BackendProcess.PORT));
            String token = env.get(BackendProcess.TOKEN);
            try (BackendProcess process = BackendProcess.start(env)) {
                process.awaitHealthy(port, token, START);

                String fresh = startRun(port, token, project, "folder", folder);
                await("the new run to complete", STEP, process,
                        () -> "completed".equals(get(port, token, "/api/v1/runs/" + fresh).get("status").asString()));

                for (UUID left : List.of(queued, running)) {
                    JsonNode run = get(port, token, "/api/v1/runs/" + left);
                    assertEquals("failed", run.get("status").asString(), run.toString());
                    assertEquals(
                            List.of("core|core.run_failed|{\"cause\": \"interrupted\"}"), findings(db, left.toString()));
                }
                assertEquals("completed", get(port, token, "/api/v1/runs/" + completed).get("status").asString());
                assertEquals(List.of(), findings(db, completed.toString()));
                assertTrue(
                        process.stdout().contains("2 runs that the last process left were marked failed (interrupted)"),
                        process.stdout());
                assertEquals(3, db.count("SELECT count(*) FROM artifact WHERE run_id = ?", UUID.fromString(fresh)));
                assertEquals(0, db.count(
                        "SELECT count(*) FROM finding WHERE run_id = ? AND code = 'core.run_failed'", UUID.fromString(fresh)));

                process.terminate();
                assertNotNull(process.waitForExit(STOP_GRACE), process.stdout());
            }
        }
    }
}
