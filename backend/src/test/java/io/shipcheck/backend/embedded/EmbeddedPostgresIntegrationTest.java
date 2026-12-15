package io.shipcheck.backend.embedded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link EmbeddedPostgres} against the real PostgreSQL 19 of the test image: the cluster that {@code initdb} builds,
 * where the server listens, what the processes of the machine can see, what an earlier run leaves and how it ends.
 */
@Tag("integration")
class EmbeddedPostgresIntegrationTest {

    @TempDir
    Path root;

    private final List<EmbeddedPostgres> started = new ArrayList<>();

    @BeforeAll
    static void thePostgresBinariesAreInTheImage() {
        RealPostgres.requireBinaries();
    }

    @AfterEach
    void noServerIsLeftRunning() {
        started.forEach(EmbeddedPostgres::stop);
    }

    private EmbeddedSettings settings(String name) throws IOException {
        return new EmbeddedSettings(Files.createDirectories(root.resolve(name)), RealPostgres.BIN_DIR);
    }

    private EmbeddedPostgres database(EmbeddedSettings settings) {
        EmbeddedPostgres database = new EmbeddedPostgres(settings);
        started.add(database);
        return database;
    }

    private static void assertRefused(InetAddress address, int port) {
        assertThrows(IOException.class, () -> {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(address, port), 1000);
            }
        }, "the database answers on " + address.getHostAddress());
    }

    private static void assertAnswers(int port) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2000);
        }
    }

    /** The internal superuser, for the checks that only it can make (the application never has it). */
    private static DatabaseConnection admin(EmbeddedSettings settings, DatabaseConnection application) throws IOException {
        return new DatabaseConnection(
                "jdbc:postgresql://127.0.0.1:" + application.port() + "/postgres?sslmode=disable&gssEncMode=disable",
                EmbeddedSettings.ADMIN_USER,
                Files.readString(settings.adminPasswordFile()).strip(),
                application.port(),
                application.serverVersion());
    }

    private static SQLException refusedWith(DatabaseConnection connection, String sql) {
        return assertThrows(SQLException.class, () -> RealPostgres.execute(connection, sql), sql);
    }

    // ---- what the application's role can and cannot do ----------------------------------------------------------

    @Test
    void givenTheApplicationsRole_whenItsPowersAreRead_thenItOwnsItsDatabaseAndIsNoSuperuserAndCannotReplicateOrCreateRoles() throws Exception {
        EmbeddedSettings settings = settings("role");
        DatabaseConnection connection = database(settings).start();
        DatabaseConnection admin = admin(settings, connection);

        assertEquals(
                "f,f,f,f,f,t",
                RealPostgres.scalar(admin, "SELECT rolsuper || ',' || rolcreaterole || ',' || rolcreatedb || ',' || rolreplication || ',' || rolbypassrls || ',' || rolcanlogin "
                                + "FROM pg_roles WHERE rolname = 'shipcheck'").replace("true", "t").replace("false", "f"));
        assertEquals("shipcheck", RealPostgres.scalar(admin, "SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname = 'shipcheck'"));
        assertEquals("true", RealPostgres.scalar(admin, "SELECT rolsuper::text FROM pg_roles WHERE rolname = 'shipcheck_admin'"));
        assertEquals("0", RealPostgres.scalar(admin, "SELECT count(*) FROM pg_auth_members WHERE member = (SELECT oid FROM pg_roles WHERE rolname = 'shipcheck')"),
                "the role is a member of no other role (no pg_execute_server_program, no pg_read_server_files)");
        assertEquals("shipcheck", RealPostgres.scalar(connection, "SELECT current_user"));
        assertEquals("off", RealPostgres.scalar(connection, "SHOW is_superuser"));
    }

    @Test
    void givenTheApplicationsRole_whenItAsksForWhatOnlyASuperuserCanDo_thenEveryOneIsRefused() throws Exception {
        EmbeddedSettings settings = settings("powers");
        DatabaseConnection connection = database(settings).start();
        Path marker = root.resolve("copy-program-was-run");

        assertEquals("42501", refusedWith(connection, "COPY (SELECT 1) TO PROGRAM 'touch " + marker + "'").getSQLState());
        assertFalse(Files.exists(marker), "no program of the server ran");
        assertEquals("42501", refusedWith(connection, "ALTER SYSTEM SET work_mem = '64MB'").getSQLState());
        assertEquals("42501", refusedWith(connection, "COPY (SELECT 1) TO '" + root.resolve("copy-to-file") + "'").getSQLState());
        assertEquals("42501", refusedWith(connection, "SELECT pg_read_file('/etc/passwd')").getSQLState());
        assertEquals("42501", refusedWith(connection, "CREATE ROLE intruder LOGIN SUPERUSER").getSQLState());
        assertEquals("42501", refusedWith(connection, "CREATE DATABASE elsewhere").getSQLState());
        assertEquals("42501", refusedWith(connection, "SET ROLE shipcheck_admin").getSQLState());
        assertEquals("42501", refusedWith(connection, "SELECT pg_ls_dir('/')").getSQLState());
        assertEquals("42501", refusedWith(connection, "ALTER ROLE shipcheck SUPERUSER").getSQLState());
    }

    @Test
    void givenTheApplicationsRole_whenItWorksInItsOwnDatabase_thenTablesIndexesAndSequencesAreItsToMake() throws Exception {
        DatabaseConnection connection = database(settings("work")).start();

        RealPostgres.execute(connection,
                "CREATE TABLE project (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, name text NOT NULL CHECK (length(name) < 200))");
        RealPostgres.execute(connection, "CREATE INDEX project_name ON project (name text_pattern_ops)");
        RealPostgres.execute(connection, "INSERT INTO project (name) VALUES ('x')");

        assertEquals("1", RealPostgres.scalar(connection, "SELECT count(*) FROM project"));
    }

    @Test
    void givenTheApplicationsRole_whenItConnectsToAnotherDatabaseOfTheCluster_thenItIsRefusedAndSoIsAWrongPassword() throws Exception {
        DatabaseConnection connection = database(settings("others")).start();
        DatabaseConnection elsewhere = new DatabaseConnection(
                connection.jdbcUrl().replace("/shipcheck?", "/postgres?"), connection.username(), connection.password(), connection.port(), "");
        DatabaseConnection wrong = new DatabaseConnection(connection.jdbcUrl(), connection.username(), "not-the-password", connection.port(), "");

        assertEquals("42501", assertThrows(SQLException.class, () -> RealPostgres.scalar(elsewhere, "SELECT 1")).getSQLState());
        assertEquals("28P01", assertThrows(SQLException.class, () -> RealPostgres.scalar(wrong, "SELECT 1")).getSQLState());
    }

    // ---- what the log keeps -----------------------------------------------------------------------------------------------

    @Test
    void givenStatementsThatFail_whenTheServerLogIsRead_thenNoValueOfTheDataAndNoStatementIsInIt() throws Exception {
        EmbeddedSettings settings = settings("log");
        DatabaseConnection connection = database(settings).start();
        String secret = "MARKER-" + System.nanoTime() + "-private-note";
        RealPostgres.execute(connection, "CREATE TABLE notes (id int PRIMARY KEY, body text NOT NULL UNIQUE, size int CHECK (size < 10))");
        RealPostgres.execute(connection, "INSERT INTO notes VALUES (1, '" + secret + "', 1)");

        assertThrows(SQLException.class, () -> RealPostgres.execute(connection, "INSERT INTO notes VALUES (2, '" + secret + "', 1)"));
        assertThrows(SQLException.class, () -> RealPostgres.execute(connection, "INSERT INTO notes VALUES (3, 'other-" + secret + "', 99)"));
        assertThrows(SQLException.class, () -> RealPostgres.execute(connection, "INSERT INTO notes VALUES (4, '" + secret + "-4', NULL::int, 7)"));
        assertThrows(SQLException.class, () -> RealPostgres.execute(connection, "INSERT INTO notes VALUES ('" + secret + "', 'x', 1)"));
        DatabaseConnection wrong = new DatabaseConnection(connection.jdbcUrl(), connection.username(), "wrong-" + secret, connection.port(), "");
        assertThrows(SQLException.class, () -> RealPostgres.scalar(wrong, "SELECT 1"));

        String log = Files.readString(settings.logFile());
        assertFalse(log.contains(secret), "a value of the data is in the server log:\n" + log);
        assertFalse(log.contains("INSERT"), "a statement is in the server log:\n" + log);
        assertFalse(log.contains("DETAIL"), "the detail of an error is in the server log:\n" + log);
        assertFalse(log.contains(connection.password()));
        assertFalse(log.contains(Files.readString(settings.adminPasswordFile()).trim()), "the superuser's password is in the server log");
        assertFalse(log.contains("ALTER ROLE") || log.contains("bootstrap_password"), "the bootstrap statements are in the server log:\n" + log);
        // the bound password lived in the bootstrap session only: no other session knows the setting
        assertEquals("42704", assertThrows(SQLException.class, () -> RealPostgres.scalar(connection, "SHOW shipcheck.bootstrap_password")).getSQLState());
        assertTrue(log.contains("database system is ready to accept connections"), "the log is written, and keeps what the server says:\n" + log);
        assertEquals("log", RealPostgres.scalar(connection, "SHOW log_min_messages"));
        assertEquals("panic", RealPostgres.scalar(connection, "SHOW log_min_error_statement"));
        assertEquals("terse", RealPostgres.scalar(connection, "SHOW log_error_verbosity"));
    }

    // ---- what initdb builds ------------------------------------------------------------------------------------

    @Test
    void givenNoCluster_whenStarted_thenTheDatabaseIsUtf8WithTheBuiltInLocaleAndScramForEveryone() throws Exception {
        EmbeddedSettings settings = settings("fresh");
        DatabaseConnection connection = database(settings).start();

        DatabaseConnection admin = admin(settings, connection);

        assertEquals("shipcheck", RealPostgres.scalar(connection, "SELECT current_database()"));
        assertEquals("UTF8", RealPostgres.scalar(connection, "SHOW server_encoding"));
        assertEquals("UTF8", RealPostgres.scalar(connection, "SELECT pg_encoding_to_char(encoding) FROM pg_database WHERE datname = 'shipcheck'"));
        assertEquals("b", RealPostgres.scalar(connection, "SELECT datlocprovider FROM pg_database WHERE datname = 'shipcheck'"));
        assertEquals("C.UTF-8", RealPostgres.scalar(connection, "SELECT datlocale FROM pg_database WHERE datname = 'shipcheck'"));
        assertEquals("C", RealPostgres.scalar(connection, "SELECT datcollate FROM pg_database WHERE datname = 'shipcheck'"));
        assertEquals("scram-sha-256", RealPostgres.scalar(connection, "SHOW password_encryption"));
        assertEquals("0", RealPostgres.scalar(admin, "SELECT count(*) FROM pg_hba_file_rules WHERE auth_method <> 'scram-sha-256'"));
        assertTrue(RealPostgres.scalar(admin, "SELECT rolpassword FROM pg_authid WHERE rolname = 'shipcheck'").startsWith("SCRAM-SHA-256$"));
        assertTrue(RealPostgres.scalar(admin, "SELECT rolpassword FROM pg_authid WHERE rolname = 'shipcheck_admin'").startsWith("SCRAM-SHA-256$"));
        assertTrue(connection.serverVersion().startsWith("19."), connection.serverVersion());
        assertEquals("shipcheck", connection.username());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(settings.passwordFile())));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(settings.adminPasswordFile())));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(settings.postgresDir())));
        assertEquals(
                "rwx------",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(settings.clusterDir())),
                "the data folder PostgreSQL itself insists on");
    }

    @Test
    void givenTheDatabase_whenTextIsStoredAndSorted_thenAnyCharacterRoundTripsAndTheOrderIsByCodePoint() throws Exception {
        DatabaseConnection connection = database(settings("text")).start();
        RealPostgres.execute(connection, "CREATE TABLE words (w text)");
        RealPostgres.execute(connection, "INSERT INTO words VALUES ('é'), ('z'), ('Z'), ('€'), ('日本語'), ('a')");

        assertEquals("Z,a,z,é,€,日本語", RealPostgres.scalar(connection, "SELECT string_agg(w, ',' ORDER BY w) FROM words"));
        assertEquals("日本語", RealPostgres.scalar(connection, "SELECT w FROM words WHERE w = '日本語'"));
    }

    // ---- where it listens -------------------------------------------------------------------------------------------

    @Test
    void givenARunningDatabase_whenTheNetworkIsLookedAt_thenItListensOnTheIpv4LoopbackAloneAndHasNoUnixSocket() throws Exception {
        EmbeddedSettings settings = settings("net");
        DatabaseConnection connection = database(settings).start();
        DatabaseConnection admin = admin(settings, connection);
        int port = connection.port();

        assertEquals("127.0.0.1", RealPostgres.scalar(connection, "SHOW listen_addresses"));
        assertEquals("", RealPostgres.scalar(admin, "SHOW unix_socket_directories"), "the application role may not even look at it");
        assertTrue(connection.jdbcUrl().startsWith("jdbc:postgresql://127.0.0.1:" + port + "/"), connection.jdbcUrl());
        List<String> listeners = RealPostgres.listeners(port);
        assertEquals(1, listeners.size(), "one listening socket: " + listeners);
        assertEquals("/proc/net/tcp 0100007F", listeners.get(0), "127.0.0.1 and nothing else");
        List<InetAddress> others = new ArrayList<>();
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            for (InetAddress address : Collections.list(network.getInetAddresses())) {
                if (!address.isLoopbackAddress()) {
                    others.add(address);
                }
            }
        }
        assertTrue(others.stream().anyMatch(a -> a instanceof Inet4Address), "the container has an address to try, or the check proves nothing");
        for (InetAddress address : others) {
            assertRefused(address, port);
        }
        assertAnswers(port);
        assertFalse(Files.exists(Path.of("/tmp/.s.PGSQL." + port)), "no Unix socket in the default place");
        assertFalse(Files.exists(Path.of("/var/run/postgresql/.s.PGSQL." + port)));
        try (var children = Files.list(settings("net").postgresDir().resolve("data"))) {
            assertTrue(children.noneMatch(p -> p.getFileName().toString().startsWith(".s.PGSQL")), "no socket in the data folder");
        }
    }

    @Test
    void givenARunningDatabase_whenTheProcessesAreScanned_thenThePasswordIsInNoCommandLineAndNoEnvironment() throws Exception {
        EmbeddedSettings settings = settings("argv");
        DatabaseConnection connection = database(settings).start();

        RealPostgres.Scan scan = RealPostgres.processesHolding(connection.password());
        RealPostgres.Scan control = RealPostgres.processesHolding(settings.clusterDir().toString());

        assertEquals(List.of(), scan.holders(), "ps or /proc would show the password");
        assertTrue(scan.visible() > 10, "the scan looked at the processes of the container: " + scan.visible());
        assertFalse(control.holders().isEmpty(), "the scan can see the server's own command line, so an empty answer means something");
    }

    // ---- stopping and starting again ----------------------------------------------------------------------------

    @Test
    void givenARunningDatabase_whenStopped_thenNoServerIsLeftNoPidFileAndThePortIsClosed() throws Exception {
        EmbeddedSettings settings = settings("stop");
        EmbeddedPostgres database = database(settings);
        DatabaseConnection connection = database.start();
        long pid = database.postmasterPid();
        assertTrue(ProcessTable.SYSTEM.isPostgres(pid));

        database.stop();

        assertFalse(ProcessTable.SYSTEM.isAlive(pid));
        assertFalse(Files.exists(settings.pidFile()), "a clean stop removes postmaster.pid");
        assertRefused(InetAddress.getLoopbackAddress(), connection.port());
        assertThrows(SQLException.class, () -> RealPostgres.scalar(connection, "SELECT 1"));
    }

    @Test
    void givenAStoppedDatabase_whenStartedAgain_thenTheDataAndThePasswordAreThereAndNothingIsBuiltAgain() throws Exception {
        EmbeddedSettings settings = settings("restart");
        EmbeddedPostgres first = database(settings);
        DatabaseConnection one = first.start();
        RealPostgres.execute(one, "CREATE TABLE kept (id int PRIMARY KEY, note text)");
        RealPostgres.execute(one, "INSERT INTO kept VALUES (1, 'ação')");
        first.stop();

        EmbeddedPostgres second = database(settings);
        DatabaseConnection two = second.start();

        assertEquals("ação", RealPostgres.scalar(two, "SELECT note FROM kept WHERE id = 1"));
        assertEquals(one.password(), two.password());
        assertEquals(List.of(), second.notes(), "no cluster was built, no server was left");
    }

    @Test
    void givenAServerThatNobodyStopped_whenStartedAgainOnTheSameFolder_thenTheOldOneIsStoppedAndTheDataSurvives() throws Exception {
        EmbeddedSettings settings = settings("orphan");
        EmbeddedPostgres abandoned = database(settings);
        DatabaseConnection one = abandoned.start();
        RealPostgres.execute(one, "CREATE TABLE kept (id int)");
        RealPostgres.execute(one, "INSERT INTO kept VALUES (42)");
        long orphan = abandoned.postmasterPid();
        assertTrue(ProcessTable.SYSTEM.isPostgres(orphan), "the first server is alive, as after a kill of the backend");

        EmbeddedPostgres next = database(settings);
        DatabaseConnection two = next.start();

        assertFalse(ProcessTable.SYSTEM.isAlive(orphan), "the server left behind was stopped");
        assertTrue(next.notes().get(0).startsWith("stopped a PostgreSQL server (pid " + orphan + ")"), next.notes().toString());
        assertNotEquals(orphan, next.postmasterPid());
        assertEquals("42", RealPostgres.scalar(two, "SELECT id FROM kept"));
        assertThrows(SQLException.class, () -> RealPostgres.scalar(one, "SELECT 1"), "the old server no longer answers");
    }

    @Test
    void givenAServerThatWasKilledHard_whenStartedAgain_thenTheLeftoverFileIsHandledAndTheCommittedDataSurvives() throws Exception {
        EmbeddedSettings settings = settings("crash");
        EmbeddedPostgres crashed = database(settings);
        DatabaseConnection one = crashed.start();
        RealPostgres.execute(one, "CREATE TABLE kept (id int)");
        RealPostgres.execute(one, "INSERT INTO kept VALUES (7)");
        long pid = crashed.postmasterPid();
        ProcessHandle.of(pid).orElseThrow().destroyForcibly();
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (ProcessTable.SYSTEM.isAlive(pid) && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertFalse(ProcessTable.SYSTEM.isAlive(pid));
        assertTrue(Files.exists(settings.pidFile()), "a killed postmaster leaves its pid file");

        DatabaseConnection two = database(settings).start();

        assertEquals("7", RealPostgres.scalar(two, "SELECT id FROM kept"), "crash recovery kept the committed row");
    }

    @Test
    void givenTwoDataFolders_whenBothStart_thenEachHasItsOwnPortAndPasswordAndNeitherStopsTheOther() throws Exception {
        EmbeddedSettings a = settings("two-a");
        EmbeddedSettings b = settings("two-b");
        EmbeddedPostgres first = database(a);
        DatabaseConnection one = first.start();
        EmbeddedPostgres second = database(b);

        DatabaseConnection two = second.start();

        assertNotEquals(one.port(), two.port());
        assertNotEquals(one.password(), two.password());
        assertEquals("1", RealPostgres.scalar(one, "SELECT 1"));
        assertEquals("1", RealPostgres.scalar(two, "SELECT 1"));
    }

    @Test
    void givenACopiedDataFolderWhosePidFileNamesAnotherLiveServer_whenStarted_thenThatServerIsNotStopped() throws Exception {
        EmbeddedSettings a = settings("copy-a");
        EmbeddedPostgres first = database(a);
        first.start();
        EmbeddedSettings b = settings("copy-b");
        EmbeddedPostgres seed = database(b);
        seed.start();
        seed.stop();
        // b's folder now holds a pid file that names the live server of a (as if the folder was copied while it ran)
        Files.copy(a.pidFile(), b.pidFile());

        database(b).start();

        assertTrue(ProcessTable.SYSTEM.isPostgres(first.postmasterPid()), "the server of another folder was left alone");
    }

    @Test
    void givenARealServerOfThisFolder_whenTheSystemIsAsked_thenItProvesItIsOursFromItsStartTimeItsArgumentsAndItsFolder() throws Exception {
        EmbeddedSettings settings = settings("identity");
        EmbeddedPostgres database = database(settings);
        database.start();
        PostmasterPid file = PostmasterPid.read(settings.pidFile()).orElseThrow();
        ProcessTable.Details details = ProcessTable.SYSTEM.details(file.pid()).orElseThrow();

        assertEquals("postgres", details.program());
        assertTrue(details.arguments().contains(settings.clusterDir().toString()), "the arguments hold -D <folder>: " + details.arguments());
        assertTrue(details.startedAt().isPresent());
        assertEquals(settings.clusterDir().toRealPath(), details.workingDirectory().orElseThrow().toRealPath());
        assertEquals(ServerIdentity.Verdict.OURS, ServerIdentity.judge(file, settings.clusterDir(), details), "start " + details.startedAt() + " file " + file.startEpoch());
        // the same file, the same number, but another folder's pid file line: not ours
        PostmasterPid copied = new PostmasterPid(file.pid(), root.resolve("elsewhere").toString(), file.port(), file.startEpoch());
        assertEquals(ServerIdentity.Verdict.NOT_OURS, ServerIdentity.judge(copied, settings.clusterDir(), details));
    }

    @Test
    void givenAPidFileThatNamesThisFolderAndTheNumberOfAnotherClustersLiveServer_whenStarted_thenThatServerIsNeverStopped()
            throws Exception {
        EmbeddedSettings a = settings("other-a");
        EmbeddedPostgres other = database(a);
        DatabaseConnection otherConnection = other.start();
        PostmasterPid foreign = PostmasterPid.read(a.pidFile()).orElseThrow();

        EmbeddedSettings b = settings("this-b");
        EmbeddedPostgres seed = database(b);
        seed.start();
        seed.stop();
        // b's pid file: the number and the start time of a's live server, with b's own folder on the second line
        Files.writeString(
                b.pidFile(),
                foreign.pid() + "\n" + b.clusterDir() + "\n" + foreign.startEpoch() + "\n" + foreign.port() + "\n\n127.0.0.1\n   1         4\nready   \n");

        EmbeddedPostgres next = database(b);
        DatabaseConnection started = next.start();

        assertTrue(ProcessTable.SYSTEM.isPostgres(foreign.pid()), "the server of the other cluster was not stopped");
        assertEquals("1", RealPostgres.scalar(otherConnection, "SELECT 1"), "and still answers");
        assertEquals("1", RealPostgres.scalar(started, "SELECT 1"));
        assertNotEquals(foreign.pid(), next.postmasterPid());
        assertEquals(List.of(), next.notes(), "nothing was stopped");
    }

    @Test
    void givenAPidFileOfAProcessThatIsNotPostgres_whenStarted_thenThatProcessIsNeverStopped() throws Exception {
        EmbeddedSettings settings = settings("reused");
        EmbeddedPostgres seed = database(settings);
        seed.start();
        seed.stop();
        Process unrelated = new ProcessBuilder("sleep", "60").start();
        try {
            // the pid of a live process that is not a PostgreSQL, as after a reboot that reused the number
            Files.writeString(
                    settings.pidFile(),
                    unrelated.pid() + "\n" + settings.clusterDir() + "\n1797348575\n54329\n\n127.0.0.1\n   1         4\nready   \n");

            database(settings).start();

            assertTrue(unrelated.isAlive(), "a process that is not ours was left alone");
        } finally {
            unrelated.destroyForcibly();
        }
    }

    // ---- what is missing ---------------------------------------------------------------------------------------------

    @Test
    void givenAFolderWithoutTheBinaries_whenStarted_thenItIsRefusedAndNothingIsCreated() throws Exception {
        EmbeddedSettings settings = new EmbeddedSettings(Files.createDirectories(root.resolve("nobin-data")), root.resolve("nowhere"));

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database(settings).start());

        assertTrue(failure.getMessage().contains("initdb"), failure.getMessage());
        assertFalse(Files.exists(settings.postgresDir()));
    }
}
