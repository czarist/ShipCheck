package io.shipcheck.backend.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.embedded.DatabaseConnection;
import io.shipcheck.backend.embedded.RealPostgres;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * B12 at process level, on the packaged jar and the real PostgreSQL 19 binaries of the test image: the {@code desktop}
 * profile starts its own database in the data folder ({@code SHIPCHECK_DATA_DIR}), serves on loopback only without a
 * secret in a log or an argument list, ends it with the backend (stdin end of file, SIGTERM), keeps the data across
 * restarts, takes over or refuses a server that an earlier run left, and exits 69 when the database fails
 * (docs/desktop.md 2.8, DECISIONS.md #25 point 7).
 */
@Tag("acceptance")
class B12AcceptanceIT {

    /** docs/desktop.md START_TIMEOUT_MS and STOP_GRACE_MS. */
    private static final Duration START_TIMEOUT = Duration.ofSeconds(60);

    private static final Duration STOP_GRACE = Duration.ofSeconds(10);

    /** Only the longest a wait takes, so that a failure carries the output. */
    private static final Duration POLL_LIMIT = Duration.ofSeconds(90);

    private static final Duration FAILURE_EXIT = Duration.ofSeconds(60);

    private static final String LOOPBACK_HEX = "0100007F";

    @BeforeAll
    static void binariesAreThere() {
        RealPostgres.requireBinaries();
    }

    // ---- a new data folder ------------------------------------------------------------------------------------

    @Test
    void freshDataFolder_startsItsOwnDatabase_utf8_migrated_loopbackOnly_withoutASecretInSight() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        int port = Integer.parseInt(env.get(BackendProcess.PORT));
        String token = env.get(BackendProcess.TOKEN);
        try (BackendProcess backend = BackendProcess.start(env)) {
            Duration elapsed = backend.awaitHealthy(port, token, POLL_LIMIT);
            assertTrue(elapsed.compareTo(START_TIMEOUT) <= 0,
                    "CP5: the first 200, with a new database, must arrive within START_TIMEOUT_MS, it took " + elapsed);

            String password = backend.databasePassword();
            int databasePort = backend.serverPort();
            DatabaseConnection connection = connection(databasePort, password);

            // initdb UTF8 (DECISIONS #27 on PostgreSQL 19)
            assertEquals("UTF8", RealPostgres.scalar(connection, "show server_encoding"));
            assertEquals("UTF8", RealPostgres.scalar(connection,
                    "select pg_encoding_to_char(encoding) from pg_database where datname = current_database()"));
            assertTrue(RealPostgres.scalar(connection, "show server_version").startsWith("19."));
            assertEquals("scram-sha-256", RealPostgres.scalar(connection, "show password_encryption"));

            // the application is no superuser, and Flyway made its tables as that role
            assertEquals("off", RealPostgres.scalar(connection, "show is_superuser"));
            assertEquals("shipcheck", RealPostgres.scalar(connection, "select current_user"));
            assertEquals("shipcheck", RealPostgres.scalar(connection, "select current_database()"));
            assertEquals("shipcheck", RealPostgres.scalar(connection,
                    "select tableowner from pg_tables where tablename = 'flyway_schema_history'"));
            assertEquals("42501", assertThrows(java.sql.SQLException.class, () -> RealPostgres.execute(connection,
                    "copy (select 1) to program 'true'")).getSQLState(), "the role that runs the application's SQL cannot run a program");

            // migrations on a fresh data folder: every one applied
            assertEquals("0", RealPostgres.scalar(connection, "select count(*) from flyway_schema_history where not success"));
            assertTrue(Integer.parseInt(RealPostgres.scalar(connection, "select count(*) from flyway_schema_history")) > 0);

            // loopback only: nothing listens on another address, and there is no unix socket
            List<String> listeners = RealPostgres.listeners(databasePort);
            assertFalse(listeners.isEmpty(), "the database listens");
            for (String listener : listeners) {
                assertTrue(listener.startsWith("/proc/net/tcp ") && listener.endsWith(LOOPBACK_HEX),
                        "PostgreSQL listens on 127.0.0.1 only, it listens on " + listener);
            }
            try (java.util.stream.Stream<Path> files = Files.walk(backend.dataDir())) {
                assertTrue(files.noneMatch(path -> path.getFileName().toString().startsWith(".s.PGSQL")),
                        "no unix socket in the data folder");
            }
            assertFalse(listensOnAnotherAddress(databasePort), "a connection to a non-loopback address of this container is refused");

            // owner only
            assertEquals(PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(backend.dataDir().resolve("postgres/password")));
            assertEquals(PosixFilePermissions.fromString("rwx------"),
                    Files.getPosixFilePermissions(backend.dataDir().resolve("postgres")));
            assertEquals(PosixFilePermissions.fromString("rwx------"),
                    Files.getPosixFilePermissions(backend.dataDir().resolve("postgres/data")));

            // the credentials are in no log and in no argument list or environment of this container
            String stdout = backend.stdout();
            assertTrue(stdout.contains("embedded PostgreSQL 19"), "the log says which database it started:\n" + stdout);
            assertTrue(stdout.contains("built a new database cluster (UTF8"), "the log says it built the cluster");
            for (String line : stdout.split("\n")) {
                if (!line.isBlank()) {
                    assertTrue(line.startsWith("{") && line.endsWith("}"), "CP13: every line on stdout is a JSON object: " + line);
                }
            }
            List<String> logs = List.of(
                    stdout,
                    backend.stderr(),
                    readIfThere(backend.dataDir().resolve("postgres/postgres.log")),
                    readIfThere(backend.dataDir().resolve("postgres/tool.out")));
            String adminPassword = Files.readString(backend.dataDir().resolve("postgres/admin-password")).strip();
            assertTrue(adminPassword.length() > 20 && !adminPassword.equals(password));
            for (String log : logs) {
                assertFalse(log.contains(password), "the database password is in no log");
                assertFalse(log.contains(adminPassword), "the administrator password is in no log");
                assertFalse(log.contains(token), "the session token is in no log");
            }
            for (String secret : List.of(password, adminPassword)) {
                RealPostgres.Scan scan = RealPostgres.processesHolding(secret);
                assertTrue(scan.visible() > 0, "the scan looked at processes");
                assertEquals(List.of(), scan.holders(), "a database password is in no command line and no environment");
            }
            assertEquals(PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(backend.dataDir().resolve("postgres/admin-password")));
        }
    }

    // ---- ending: the backend and the database go together ---------------------------------------------------

    @Test
    void stdinEndOfFile_stopsTheBackendAndTheDatabase() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        try (BackendProcess backend = BackendProcess.start(env)) {
            backend.awaitHealthy(port(env), env.get(BackendProcess.TOKEN), POLL_LIMIT);
            long server = backend.serverPid();
            int databasePort = backend.serverPort();
            assertTrue(isAlive(server));

            backend.closeStdin();

            assertEquals(0, backend.waitForExit(STOP_GRACE), "the backend stops within STOP_GRACE_MS with 0");
            assertFalse(isAlive(server), "the database stopped with it");
            assertFalse(Files.exists(backend.dataDir().resolve("postgres/data/postmaster.pid")), "a clean stop leaves no pid file");
            assertNothingListens(databasePort);
        }
    }

    @Test
    void sigterm_stopsTheBackendWithinTheGrace_andTheDatabaseWithIt() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        try (BackendProcess backend = BackendProcess.start(env)) {
            backend.awaitHealthy(port(env), env.get(BackendProcess.TOKEN), POLL_LIMIT);
            long server = backend.serverPid();

            backend.terminate();

            Integer code = backend.waitForExit(STOP_GRACE);
            assertNotNull(code, "the backend stops within STOP_GRACE_MS of SIGTERM");
            // CP9: any exit code (the JVM answers SIGTERM with 143); a stop that was asked for is never a database failure
            assertTrue(code != 69 && code != 78, "SIGTERM is not a configuration or database failure, the exit code was " + code);
            assertFalse(isAlive(server), "the database stopped with it");
            assertFalse(Files.exists(backend.dataDir().resolve("postgres/data/postmaster.pid")));
        }
    }

    // ---- the same data folder again -------------------------------------------------------------------------

    @Test
    void restartOnTheSameDataFolder_keepsTheData_andDoesNotMigrateAgain() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        String password;
        String history;
        try (BackendProcess first = BackendProcess.start(env)) {
            first.awaitHealthy(port(env), env.get(BackendProcess.TOKEN), POLL_LIMIT);
            password = first.databasePassword();
            DatabaseConnection connection = connection(first.serverPort(), password);
            RealPostgres.execute(connection, "create table probe(id int primary key, note text)");
            RealPostgres.execute(connection, "insert into probe values (1, 'Ação-€-✓')");
            history = RealPostgres.scalar(connection,
                    "select count(*) || ':' || max(installed_rank) from flyway_schema_history");
            first.closeStdin();
            assertEquals(0, first.waitForExit(STOP_GRACE));
        }

        env.put(BackendProcess.PORT, Integer.toString(BackendProcess.freePort()));
        try (BackendProcess second = BackendProcess.start(env)) {
            Duration elapsed = second.awaitHealthy(port(env), env.get(BackendProcess.TOKEN), POLL_LIMIT);
            assertTrue(elapsed.compareTo(START_TIMEOUT) <= 0, "an existing database starts within START_TIMEOUT_MS, it took " + elapsed);
            assertEquals(password, second.databasePassword(), "the same cluster keeps its credentials");
            DatabaseConnection connection = connection(second.serverPort(), password);
            assertEquals("Ação-€-✓", RealPostgres.scalar(connection, "select note from probe where id = 1"), "the data is still there");
            assertEquals(history, RealPostgres.scalar(connection,
                    "select count(*) || ':' || max(installed_rank) from flyway_schema_history"), "no migration ran again");
            assertFalse(second.stdout().contains("built a new database cluster"), "the second start builds nothing");
            assertFalse(second.stdout().contains("stopped a PostgreSQL server"), "a clean stop left nothing to stop");
        }
    }

    @Test
    void aBackendThatWasKilled_leavesItsServer_thatTheNextStartStops() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        long orphan;
        try (BackendProcess first = BackendProcess.start(env)) {
            first.awaitHealthy(port(env), env.get(BackendProcess.TOKEN), POLL_LIMIT);
            orphan = first.serverPid();
            first.kill();
            assertTrue(isAlive(orphan), "kill -9 of the backend leaves its PostgreSQL running");
        }
        assertTrue(isAlive(orphan), "the orphan is still alive when the next backend starts");

        env.put(BackendProcess.PORT, Integer.toString(BackendProcess.freePort()));
        try (BackendProcess second = BackendProcess.start(env)) {
            second.awaitHealthy(port(env), env.get(BackendProcess.TOKEN), POLL_LIMIT);
            assertFalse(isAlive(orphan), "the orphan was stopped, never ignored");
            assertNotEquals(orphan, second.serverPid());
            assertTrue(second.stdout().contains("stopped a PostgreSQL server (pid " + orphan + ")"),
                    "the log says that it stopped the orphan:\n" + second.stdout());
        }
    }

    @Test
    void aSecondBackendOnTheSameDataFolder_takesTheDatabaseOver_andTheFirstOneExitsWith69() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        try (BackendProcess first = BackendProcess.start(env)) {
            first.awaitHealthy(port(env), env.get(BackendProcess.TOKEN), POLL_LIMIT);
            long firstServer = first.serverPid();

            Map<String, String> other = new LinkedHashMap<>(env);
            other.put(BackendProcess.PORT, Integer.toString(BackendProcess.freePort()));
            other.put(BackendProcess.TOKEN, BackendProcess.newToken());
            try (BackendProcess second = BackendProcess.start(other)) {
                second.awaitHealthy(port(other), other.get(BackendProcess.TOKEN), POLL_LIMIT);
                assertFalse(isAlive(firstServer), "the first server was stopped: one folder, one server");
                assertNotEquals(firstServer, second.serverPid());
                assertEquals(69, first.waitForExit(FAILURE_EXIT), "the backend that lost its database exits with 69");
                assertTrue(isAlive(second.serverPid()), "the loser did not stop the winner's database");
                assertEquals("1", RealPostgres.scalar(connection(second.serverPort(), second.databasePassword()), "select 1"));
            }
        }
    }

    // ---- failures: exit 69 -----------------------------------------------------------------------------------

    @Test
    void theServerDiesWhileTheBackendRuns_theBackendExitsWith69() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        try (BackendProcess backend = BackendProcess.start(env)) {
            backend.awaitHealthy(port(env), env.get(BackendProcess.TOKEN), POLL_LIMIT);
            long server = backend.serverPid();
            ProcessHandle.of(server).orElseThrow().destroyForcibly();

            assertEquals(69, backend.waitForExit(FAILURE_EXIT), "no database, no backend: exit 69, not a silent half-life");
            assertTrue(backend.stderr().contains("embedded database stopped"), "stderr names the reason:\n" + backend.stderr());
        }
    }

    @Test
    void aMigrationThatFailsOnAnExistingDataFolder_exitsWith69_andLeavesNoServer() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        try (BackendProcess first = BackendProcess.start(env)) {
            first.awaitHealthy(port(env), env.get(BackendProcess.TOKEN), POLL_LIMIT);
            // a history that no longer matches the migrations of this jar: Flyway refuses it
            RealPostgres.execute(connection(first.serverPort(), first.databasePassword()),
                    "update flyway_schema_history set checksum = 7 where installed_rank = (select min(installed_rank) from flyway_schema_history)");
            first.closeStdin();
            assertEquals(0, first.waitForExit(STOP_GRACE));
        }

        env.put(BackendProcess.PORT, Integer.toString(BackendProcess.freePort()));
        try (BackendProcess second = BackendProcess.start(env)) {
            assertEquals(69, exitWhileNothingServes(second, port(env), FAILURE_EXIT), "a database that cannot be migrated is a database failure");
            Path pidFile = second.dataDir().resolve("postgres/data/postmaster.pid");
            assertFalse(Files.exists(pidFile), "the server that was started for it was stopped");
            assertFalse(second.stdout().contains(env.get(BackendProcess.TOKEN)));
        }
    }

    @Test
    void missingBinaries_exitWith69_beforeServingAnything() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        try (BackendProcess backend = BackendProcess.start(env, List.of("-Dshipcheck.pg.bin-dir=/nonexistent/postgres/bin"))) {
            assertEquals(69, exitWhileNothingServes(backend, port(env), FAILURE_EXIT));
            assertFalse(Files.exists(backend.dataDir().resolve("postgres/data")), "nothing was built without binaries");
        }
    }

    @Test
    void noDataFolder_exitsWith78_beforeServingAnything() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        env.remove(BackendProcess.DATA_DIR);
        try (BackendProcess backend = BackendProcess.start(env, List.of("-Dshipcheck.pg.bin-dir=" + BackendProcess.PG_BIN_DIR))) {
            assertEquals(78, exitWhileNothingServes(backend, port(env), Duration.ofSeconds(10)), "a configuration that cannot work exits with 78");
            assertFalse(backend.stdout().contains("embedded PostgreSQL"), "no database was started");
        }
    }

    @Test
    void aRelativeDataFolder_exitsWith78() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        env.put(BackendProcess.DATA_DIR, "relative/data");
        try (BackendProcess backend = BackendProcess.start(env)) {
            assertEquals(78, exitWhileNothingServes(backend, port(env), Duration.ofSeconds(10)));
        }
    }

    // ---- a stop request while the database is still being built ----------------------------------------------------

    @Test
    void stdinEndOfFileWhileInitdbRuns_exitsWith0WithinTheGrace_andLeavesNoChild() throws Exception {
        Path bin = slowInitdb("117");
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        try (BackendProcess backend = BackendProcess.start(env, List.of("-Dshipcheck.pg.bin-dir=" + bin))) {
            awaitFile(bin.resolve("initdb.started"));
            assertTrue(someProcessRuns("117"), "initdb is running, and the start waits for it");

            long begin = System.nanoTime();
            backend.closeStdin();
            Integer code = backend.waitForExit(STOP_GRACE);

            assertNotNull(code, "the stop request did not wait for initdb (it would take 117 s)");
            assertEquals(0, code, "a stop that was asked for is not a failure");
            assertTrue(Duration.ofNanos(System.nanoTime() - begin).compareTo(Duration.ofSeconds(8)) < 0);
            assertFalse(someProcessRuns("117"), "the tool that was running was killed with the backend");
            assertFalse(Files.exists(backend.dataDir().resolve("postgres/data")), "no half-built cluster");
            assertFalse(Files.exists(backend.dataDir().resolve("postgres/data.new")));
            assertNothingListens(port(env));
        }
    }

    @Test
    void sigtermWhileInitdbRuns_exitsWithinTheGrace_andLeavesNoChild() throws Exception {
        Path bin = slowInitdb("116");
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        try (BackendProcess backend = BackendProcess.start(env, List.of("-Dshipcheck.pg.bin-dir=" + bin))) {
            awaitFile(bin.resolve("initdb.started"));

            backend.terminate();
            Integer code = backend.waitForExit(STOP_GRACE);

            assertNotNull(code, "SIGTERM did not wait for initdb (it would take 116 s)");
            assertTrue(code != 69 && code != 78, "exit code " + code);
            assertFalse(someProcessRuns("116"), "the tool that was running was killed with the backend");
            assertFalse(Files.exists(backend.dataDir().resolve("postgres/data")));
        }
    }

    /** Repeated: the window is a race between the stop and the fork of the server (regression: orphan server, CI of 7ab6af4). */
    @org.junit.jupiter.api.RepeatedTest(10)
    void stdinEndOfFileWhilePgCtlWaitsForTheServer_exitsWithinTheGrace_andNoServerSurvives() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("desktop");
        try (BackendProcess backend = BackendProcess.start(env)) {
            // the cluster is built (about a second on tmpfs), then the server starts: end the start somewhere in there
            Path folder = backend.dataDir().resolve("postgres");
            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (!Files.exists(folder.resolve("data/PG_VERSION")) && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            backend.closeStdin();
            Integer code = backend.waitForExit(STOP_GRACE);

            assertNotNull(code, "the stop request ended the start within the grace");
            assertTrue(code != 78, "the stop is not a configuration failure, exit code " + code);
            Path pidFile = folder.resolve("data/postmaster.pid");
            if (Files.exists(pidFile)) {
                // a server that was killed in the middle of its start leaves its pid file, never a live process
                long pid = Long.parseLong(Files.readAllLines(pidFile).get(0).strip());
                assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "no server survives the stop");
            }
        }
    }

    @Test
    void theDevProfileStillHasNoEmbeddedDatabase() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment(null);
        try (BackendProcess backend = BackendProcess.start(env)) {
            backend.awaitHealthy(port(env), env.get(BackendProcess.TOKEN), POLL_LIMIT);
            assertFalse(backend.stdout().contains("embedded PostgreSQL"), "dev and test use the Compose database");
            backend.terminate();
            assertNotNull(backend.waitForExit(STOP_GRACE));
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private static int port(Map<String, String> env) {
        return Integer.parseInt(env.get(BackendProcess.PORT));
    }

    /** As the application connects: its own role, its own database. */
    private static DatabaseConnection connection(int databasePort, String password) {
        return new DatabaseConnection(
                "jdbc:postgresql://127.0.0.1:" + databasePort + "/shipcheck?sslmode=disable&gssEncMode=disable",
                "shipcheck",
                password,
                databasePort,
                "19");
    }

    /**
     * Waits for the exit and, all the time until then, requires that nothing answers on the port of the backend: an
     * exit of 69 or 78 must come before anything is served, not after a window in which something was.
     */
    private static int exitWhileNothingServes(BackendProcess backend, int port, Duration limit) throws Exception {
        long deadline = System.nanoTime() + limit.toNanos();
        int polls = 0;
        while (System.nanoTime() < deadline) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 100);
                throw new AssertionError("something answered on port " + port + " before the backend exited");
            } catch (IOException refused) {
                polls++;
            }
            Integer code = backend.waitForExit(Duration.ofMillis(100));
            if (code != null) {
                assertTrue(polls >= 1, "the port was looked at at least once");
                return code;
            }
        }
        throw new AssertionError("the backend did not exit within " + limit + "\n" + backend.stdout() + backend.stderr());
    }

    /** A folder of binaries whose {@code initdb} takes minutes: the real {@code pg_ctl} and {@code postgres} beside a script. */
    private static Path slowInitdb(String sleepSeconds) throws IOException {
        Path bin = Files.createTempDirectory("shipcheck-it-slow-bin-");
        for (String tool : List.of("pg_ctl", "postgres")) {
            Files.createSymbolicLink(bin.resolve(tool), Path.of(BackendProcess.PG_BIN_DIR).resolve(tool));
        }
        Path initdb = bin.resolve("initdb");
        Files.writeString(initdb, "#!/bin/sh\ntouch \"$0.started\"\nexec sleep " + sleepSeconds + "\n");
        Files.setPosixFilePermissions(initdb, PosixFilePermissions.fromString("rwxr-xr-x"));
        return bin;
    }

    private static void awaitFile(Path file) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!Files.exists(file) && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertTrue(Files.exists(file), "never happened: " + file);
    }

    private static boolean someProcessRuns(String sleepSeconds) throws IOException {
        return !RealPostgres.processesHolding("sleep\0" + sleepSeconds).holders().isEmpty();
    }

    private static String readIfThere(Path file) throws IOException {
        return Files.isRegularFile(file) ? Files.readString(file) : "";
    }

    private static boolean isAlive(long pid) {
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private static void assertNotEquals(long unexpected, long actual) {
        assertTrue(unexpected != actual, "expected a different process than " + unexpected);
    }

    /** Nothing accepts a connection on the loopback port (after a stop or a refusal). */
    private static void assertNothingListens(int port) throws IOException {
        try (Socket socket = new Socket()) {
            assertThrows(IOException.class,
                    () -> socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1000),
                    "nothing listens on " + port);
        }
    }

    /** True if a non-loopback address of this container accepts connections on the database port. */
    private static boolean listensOnAnotherAddress(int databasePort) throws IOException {
        for (java.net.NetworkInterface network : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
            for (InetAddress address : java.util.Collections.list(network.getInetAddresses())) {
                if (address.isLoopbackAddress()) {
                    continue;
                }
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(address, databasePort), 1000);
                    return true;
                } catch (IOException e) {
                    // refused or unreachable: what is expected
                }
            }
        }
        return false;
    }
}
