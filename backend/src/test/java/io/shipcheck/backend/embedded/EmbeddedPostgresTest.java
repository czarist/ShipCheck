package io.shipcheck.backend.embedded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.embedded.EmbeddedPostgres.ServerInfo;
import io.shipcheck.backend.embedded.ToolRunner.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The decisions of {@link EmbeddedPostgres} without a server: which tools run, with which arguments, in which order,
 * and what it does with a server that an earlier run left, a failing tool, a server that is not what it should be and
 * a password that must reach no argument. The real server is {@code EmbeddedPostgresIntegrationTest}.
 */
@Tag("unit")
class EmbeddedPostgresTest {

    @TempDir
    Path root;

    FakeServer server;
    EmbeddedSettings settings;
    SQLException probeFailure;

    @BeforeEach
    void aDataFolderAndBinaries() throws IOException {
        server = new FakeServer();
        Path bin = Files.createDirectories(root.resolve("bin"));
        for (String tool : List.of("initdb", "pg_ctl", "postgres")) {
            Path file = Files.writeString(bin.resolve(tool), "#!/bin/sh\n");
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        Path data = Files.createDirectories(root.resolve("data"));
        settings = new EmbeddedSettings(data, bin);
    }

    EmbeddedPostgres database() {
        return database(settings, (url, properties) -> {
            if (probeFailure != null) {
                throw probeFailure;
            }
            return server.ask(url, properties);
        });
    }

    EmbeddedPostgres database(EmbeddedSettings of, EmbeddedPostgres.Probe probe) {
        return new EmbeddedPostgres(
                of, server, server, () -> server.ports.removeFirst(), new PrivateFolder(), probe, server::bootstrap);
    }

    private String adminPassword() throws IOException {
        return Files.readString(settings.adminPasswordFile()).strip();
    }

    /** The folder of the database as the start leaves it: there already, owner-only. */
    private Path privateFolder() throws IOException {
        Files.createDirectories(settings.postgresDir());
        Files.setPosixFilePermissions(settings.postgresDir(), PosixFilePermissions.fromString("rwx------"));
        return settings.postgresDir();
    }

    private String password() throws IOException {
        return Files.readString(settings.passwordFile()).strip();
    }

    private static String describe(List<String> command) {
        return String.join(" ", command);
    }

    // ---- a first start ---------------------------------------------------------------------------------

    @Test
    void givenNoCluster_whenStarted_thenInitdbBuildsItInUtf8AndTheServerStartsOnALoopbackPort() throws IOException {
        EmbeddedPostgres database = database();

        DatabaseConnection connection = database.start();

        assertEquals(List.of("initdb", "pg_ctl"), server.commands.stream().map(c -> Path.of(c.get(0)).getFileName().toString()).toList());
        List<String> initdb = server.commands.get(0);
        assertTrue(initdb.contains("--encoding=UTF8"), describe(initdb));
        assertTrue(initdb.contains("--locale=C"));
        assertTrue(initdb.contains("--locale-provider=builtin"));
        assertTrue(initdb.contains("--builtin-locale=C.UTF-8"));
        assertTrue(initdb.contains("--auth-local=scram-sha-256"));
        assertTrue(initdb.contains("--auth-host=scram-sha-256"));
        assertEquals(EmbeddedSettings.ADMIN_USER, initdb.get(initdb.indexOf("-U") + 1), "the superuser is the internal one");
        assertEquals(settings.newClusterDir().toString(), initdb.get(initdb.indexOf("-D") + 1));
        assertTrue(initdb.contains("--pwfile=" + settings.adminPasswordFile()));
        assertEquals("start", server.commands.get(1).get(1));
        assertEquals(settings.clusterDir().toString(), server.commands.get(1).get(server.commands.get(1).indexOf("-D") + 1));
        assertTrue(server.commands.get(1).contains("-w"));
        assertEquals("jdbc:postgresql://127.0.0.1:41001/shipcheck?sslmode=disable&gssEncMode=disable", connection.jdbcUrl());
        assertEquals("shipcheck", connection.username(), "the application connects as its own role, never as the administrator");
        assertEquals(
                List.of("shipcheck_admin jdbc:postgresql://127.0.0.1:41001/postgres?sslmode=disable&gssEncMode=disable"),
                server.bootstraps,
                "the administrator made the role and the database, once");
        assertEquals(41001, connection.port());
        assertEquals("19.0", connection.serverVersion());
        assertEquals(password(), connection.password());
        assertTrue(database.postmasterPid() > 0);
        assertEquals(List.of("built a new database cluster (UTF8, data)"), database.notes());
        assertFalse(Files.exists(settings.newClusterDir()), "the cluster was moved into place");
        assertTrue(Files.exists(settings.clusterDir().resolve("PG_VERSION")));
    }

    @Test
    void givenAFirstStart_whenTheCredentialsAreChecked_thenThePasswordIsGeneratedOwnerOnlyAndInNoCommand() throws IOException {
        DatabaseConnection connection = database().start();

        String password = password();
        String admin = adminPassword();
        assertEquals(43, password.length(), "256 bits as base64url without padding");
        assertTrue(password.matches("[A-Za-z0-9_-]{43}"));
        assertTrue(admin.matches("[A-Za-z0-9_-]{43}"));
        assertNotEquals(password, admin, "the administrator and the application do not share a password");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(settings.passwordFile())));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(settings.adminPasswordFile())));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(settings.postgresDir())));
        for (List<String> command : server.commands) {
            assertFalse(describe(command).contains(password), "the password is in an argument: " + command.get(0));
            assertFalse(describe(command).contains(admin), "the administrator password is in an argument: " + command.get(0));
        }
        assertFalse(connection.toString().contains(password));
        assertTrue(connection.toString().contains("<hidden>"));
    }

    @Test
    void givenAFirstStart_whenTheSettingsAreRead_thenTheServerListensOnTheLoopbackAddressAloneWithNoUnixSocket() throws IOException {
        database().start();

        List<String> conf = Files.readAllLines(settings.configFile());
        assertTrue(conf.contains("listen_addresses = '127.0.0.1'"), conf.toString());
        assertTrue(conf.contains("port = 41001"));
        assertTrue(conf.contains("unix_socket_directories = ''"));
        assertTrue(conf.contains("password_encryption = 'scram-sha-256'"));
        assertTrue(conf.contains("jit = off"));
        // the log keeps no value of the data: no ERROR, no statement, no parameter, no DETAIL, no connection
        assertTrue(conf.contains("log_min_messages = log"), conf.toString());
        assertTrue(conf.contains("log_min_error_statement = panic"));
        assertTrue(conf.contains("log_error_verbosity = terse"));
        assertTrue(conf.contains("log_statement = none"));
        assertTrue(conf.contains("log_parameter_max_length = 0"));
        assertTrue(conf.contains("log_parameter_max_length_on_error = 0"));
        assertTrue(conf.contains("log_connections = off"));
        assertTrue(Files.readString(settings.clusterDir().resolve("postgresql.conf")).contains("include_if_exists = 'shipcheck.conf'"));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(settings.configFile())));
    }

    @Test
    void givenACluster_whenStartedAgain_thenItIsNotBuiltAgainAndTheSamePasswordIsUsed() throws IOException {
        DatabaseConnection first = database().start();
        server.alive.clear();
        Files.deleteIfExists(settings.pidFile());
        server.commands.clear();

        EmbeddedPostgres again = database();
        DatabaseConnection second = again.start();

        assertEquals(List.of("start:"), server.subcommands("pg_ctl"));
        assertEquals(List.of(), server.subcommands("initdb"));
        assertEquals(first.password(), second.password());
        assertEquals(41002, second.port(), "a new free port at every start");
        assertEquals(List.of(), again.notes());
        assertEquals(1, server.bootstraps.size(), "the role and the database exist: the administrator is not needed again");
    }

    @Test
    void givenACluster_whenStartedAgain_thenTheAdministratorPasswordIsNotEvenRead() throws IOException {
        database().start();
        server.alive.clear();
        Files.deleteIfExists(settings.pidFile());
        Files.delete(settings.adminPasswordFile());

        DatabaseConnection second = database().start();

        assertEquals(41002, second.port());
    }

    @Test
    void givenARoleThatDoesNotExistAndNoAdministratorPassword_whenStarted_thenTheRefusalOfTheServerIsTheFailure() throws IOException {
        database().start();
        server.alive.clear();
        Files.deleteIfExists(settings.pidFile());
        Files.delete(settings.adminPasswordFile());
        server.bootstrapped = false;
        server.bootstraps.clear();

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertEquals("the embedded database started but did not accept the connection (SQLState 28P01)", failure.getMessage());
        assertEquals(List.of(), server.bootstraps);
    }

    @Test
    void givenADatabaseThatIsMissing_whenStarted_thenTheAdministratorMakesItAgain() throws IOException {
        database().start();
        server.alive.clear();
        Files.deleteIfExists(settings.pidFile());
        server.bootstrapped = false;
        server.bootstraps.clear();

        database().start();

        assertEquals(1, server.bootstraps.size());
    }

    // ---- what is missing or wrong --------------------------------------------------------------------------

    @Test
    void givenABinaryThatIsMissing_whenStarted_thenItIsRefusedBeforeAnythingRuns() throws IOException {
        Files.delete(settings.binDir().resolve("pg_ctl"));

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("pg_ctl"), failure.getMessage());
        assertTrue(failure.getMessage().contains("shipcheck.pg.bin-dir"));
        assertEquals(List.of(), server.commands);
        assertFalse(Files.exists(settings.postgresDir()), "nothing was created");
    }

    @Test
    void givenABinaryThatIsNotExecutable_whenStarted_thenItIsRefused() throws IOException {
        Files.setPosixFilePermissions(settings.binDir().resolve("initdb"), PosixFilePermissions.fromString("rw-r--r--"));

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("initdb"), failure.getMessage());
    }

    @Test
    void givenInitdbThatFails_whenStarted_thenItIsAFailureWithTheOutputAndNoClusterIsLeft() {
        server.override = command -> command.get(0).endsWith("initdb") ? new ToolResult(1, false, "initdb: error: no space left") : null;

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertEquals("initdb failed (exit 1)", failure.getMessage());
        assertEquals("initdb: error: no space left", failure.details());
        assertFalse(Files.exists(settings.clusterDir()));
        assertFalse(Files.exists(settings.newClusterDir()));
    }

    @Test
    void givenInitdbThatTimesOut_whenStarted_thenTheFailureSaysTimeout() {
        server.override = command -> command.get(0).endsWith("initdb") ? new ToolResult(-1, true, "") : null;

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertEquals("initdb failed (timeout)", failure.getMessage());
    }

    @Test
    void givenTheLeftoverOfAnInterruptedInitdb_whenStarted_thenItIsRemovedAndTheClusterIsBuilt() throws IOException {
        privateFolder();
        Files.createDirectories(settings.newClusterDir().resolve("base"));
        Files.writeString(settings.newClusterDir().resolve("base/file"), "half");

        database().start();

        assertFalse(Files.exists(settings.newClusterDir()));
        assertTrue(Files.exists(settings.clusterDir().resolve("PG_VERSION")));
    }

    @Test
    void givenAnEmptyDataFolderWithNoVersion_whenStarted_thenItIsReplacedByTheCluster() throws IOException {
        privateFolder();
        Files.createDirectories(settings.clusterDir());

        database().start();

        assertTrue(Files.exists(settings.clusterDir().resolve("PG_VERSION")));
    }

    @Test
    void givenAFolderThatIsNotACluster_whenStarted_thenItIsRefusedAndNotTouched() throws IOException {
        privateFolder();
        Files.createDirectories(settings.clusterDir());
        Files.writeString(settings.clusterDir().resolve("something-of-the-user"), "keep");

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("not a PostgreSQL cluster"), failure.getMessage());
        assertEquals("keep", Files.readString(settings.clusterDir().resolve("something-of-the-user")));
        assertEquals(List.of(), server.subcommands("initdb"));
    }

    @Test
    void givenAClusterWithoutItsPassword_whenStarted_thenItIsRefusedBecauseNoOneCanConnect() throws IOException {
        privateFolder();
        server.leftBehind(settings.clusterDir(), 1);
        server.alive.clear();
        Files.delete(settings.pidFile());

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("password of the database is missing"), failure.getMessage());
        assertEquals(List.of(), server.subcommands("pg_ctl"));
    }

    @Test
    void givenAnEmptyPasswordFile_whenStarted_thenItIsRefused() throws IOException {
        database().start();
        server.alive.clear();
        Files.deleteIfExists(settings.pidFile());
        Files.writeString(settings.passwordFile(), "\n");
        Files.setPosixFilePermissions(settings.passwordFile(), PosixFilePermissions.fromString("rw-------"));

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("empty"), failure.getMessage());
    }

    @Test
    void givenAPasswordFileThatOthersCanRead_whenStarted_thenItIsRefusedAndNoServerStarts() throws IOException {
        database().start();
        server.alive.clear();
        Files.deleteIfExists(settings.pidFile());
        server.commands.clear();
        Files.setPosixFilePermissions(settings.passwordFile(), PosixFilePermissions.fromString("rw-r--r--"));

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("can be read by others"), failure.getMessage());
        assertFalse(failure.getMessage().contains(password()));
        assertEquals(List.of(), server.subcommands("pg_ctl"));
    }

    @Test
    void givenAPasswordFileThatIsALink_whenStarted_thenItIsRefused() throws IOException {
        database().start();
        server.alive.clear();
        Files.deleteIfExists(settings.pidFile());
        Path elsewhere = Files.writeString(root.resolve("elsewhere"), "a-password-that-is-not-ours\n");
        Files.setPosixFilePermissions(elsewhere, PosixFilePermissions.fromString("rw-------"));
        Files.delete(settings.passwordFile());
        Files.createSymbolicLink(settings.passwordFile(), elsewhere);

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("a link or not a regular file"), failure.getMessage());
    }

    @Test
    void givenABigFileInPlaceOfThePassword_whenStarted_thenItIsRefused() throws IOException {
        database().start();
        server.alive.clear();
        Files.deleteIfExists(settings.pidFile());
        Files.write(settings.passwordFile(), new byte[5000]);
        Files.setPosixFilePermissions(settings.passwordFile(), PosixFilePermissions.fromString("rw-------"));

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("too big"), failure.getMessage());
    }

    // ---- one backend at a time on a data folder -----------------------------------------------------------

    @Test
    void givenAnotherBackendThatIsStarting_whenStarted_thenItIsRefusedAndNothingRuns() throws Exception {
        privateFolder();
        try (java.nio.channels.FileChannel channel = new PrivateFolder().openLockFile(settings.lockFile());
                java.nio.channels.FileLock held = channel.tryLock()) {
            assertNotNull(held);

            DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

            assertEquals("another ShipCheck is starting the database of this data folder", failure.getMessage());
            assertEquals(List.of(), server.commands, "not even an orphan check");
        }

        assertNotNull(database().start(), "the lock is released when the other one is done");
    }

    @Test
    void givenAStartThatEnded_whenAnotherStarts_thenTheLockWasReleased() throws IOException {
        database().start();
        server.alive.clear();
        Files.deleteIfExists(settings.pidFile());

        assertNotNull(database().start());
    }

    @Test
    void givenALockFileThatIsALink_whenStarted_thenItIsRefused() throws IOException {
        privateFolder();
        Files.createSymbolicLink(settings.lockFile(), root.resolve("somewhere"));

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("lock file"), failure.getMessage());
    }

    @Test
    void givenADataFolderThatIsALink_whenStarted_thenItIsRefused() throws IOException {
        Path real = Files.createDirectories(root.resolve("real"));
        Files.createDirectories(settings.postgresDir().getParent());
        Files.createSymbolicLink(settings.postgresDir(), real);

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("link"), failure.getMessage());
        assertEquals(List.of(), server.commands);
    }

    // ---- the server does not start / is not what it should be ------------------------------------------------

    @Test
    void givenAServerThatDoesNotStartThreeTimes_whenStarted_thenItIsAFailureWithTheOutputAndTheLogAndEveryAttemptHadItsOwnPort()
            throws IOException {
        privateFolder();
        Files.writeString(settings.logFile(), "FATAL:  could not bind IPv4 address\n");
        server.override = command ->
                command.size() > 1 && command.get(1).equals("start") ? new ToolResult(1, false, "pg_ctl: could not start server") : null;

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertEquals("PostgreSQL did not start (exit 1)", failure.getMessage());
        assertTrue(failure.details().contains("pg_ctl: could not start server"));
        assertTrue(failure.details().contains("could not bind IPv4 address"), "the tail of the server log: " + failure.details());
        assertEquals(List.of("start:", "start:", "start:"), server.subcommands("pg_ctl"));
        List<String> ports = Files.readAllLines(settings.configFile()).stream().filter(l -> l.startsWith("port")).toList();
        assertEquals(List.of("port = 41003"), ports, "the last attempt used the third port");
    }

    @Test
    void givenAPortThatIsTakenOnTheFirstAttempt_whenStarted_thenTheSecondAttemptUsesAnotherPort() {
        int[] attempts = {0};
        server.override = command -> {
            if (command.size() > 1 && command.get(1).equals("start") && attempts[0]++ == 0) {
                return new ToolResult(1, false, "could not bind");
            }
            return null;
        };

        DatabaseConnection connection = database().start();

        assertEquals(41002, connection.port());
    }

    @Test
    void givenAServerThatStartedTooSlowlyAndStaysUp_whenTheStartFails_thenItIsStoppedBeforeTheNextAttempt() throws IOException {
        int[] attempts = {0};
        server.override = command -> {
            if (command.size() > 1 && command.get(1).equals("start") && attempts[0]++ == 0) {
                try {
                    // the postmaster exists (it is still starting) although pg_ctl gave up waiting
                    FakeServer.writePid(settings.pidFile(), 9001, settings.clusterDir().toString(), 41001);
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
                server.alive.add(9001L);
                server.details.put(9001L, FakeServer.postgresOn(settings.clusterDir()));
                return new ToolResult(1, true, "");
            }
            return null;
        };

        DatabaseConnection connection = database().start();

        assertFalse(server.alive.contains(9001L), "the slow server did not keep the folder");
        assertEquals(List.of("start:", "stop:fast", "start:"), server.subcommands("pg_ctl"));
        assertEquals(41002, connection.port());
    }

    @Test
    void givenAServerThatRefusesTheConnection_whenStarted_thenItIsStoppedAndTheFailureHoldsNoPassword() throws IOException {
        probeFailure = new SQLException("FATAL: password authentication failed", "28P01");

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertEquals("the embedded database started but did not accept the connection (SQLState 28P01)", failure.getMessage());
        assertFalse(failure.getMessage().contains(password()));
        assertTrue(server.alive.isEmpty(), "the server that nobody can use was stopped");
    }

    @Test
    void givenAServerOfAnotherMajorVersion_whenStarted_thenItIsRefusedAndStopped() {
        server.info = new ServerInfo(180004, "18.4", "UTF8");

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertEquals("the database is PostgreSQL 18.4 with encoding UTF8, this build needs PostgreSQL 19 with encoding UTF8", failure.getMessage());
        assertTrue(server.alive.isEmpty());
    }

    @Test
    void givenAServerThatIsNotUtf8_whenStarted_thenItIsRefusedAndStopped() {
        server.info = new ServerInfo(190000, "19.0", "SQL_ASCII");

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("SQL_ASCII"), failure.getMessage());
        assertTrue(server.alive.isEmpty());
    }

    // ---- a server that an earlier run left ------------------------------------------------------------------

    @Test
    void givenALivePostgresOfThisDataFolder_whenStarted_thenItIsStoppedFastBeforeAnythingElseAndTheStartGoesOn() throws IOException {
        database().start();
        server.alive.clear();
        long orphan = server.leftBehind(settings.clusterDir(), 41999);
        server.commands.clear();

        EmbeddedPostgres next = database();
        DatabaseConnection connection = next.start();

        assertEquals(List.of("stop:fast", "start:"), server.subcommands("pg_ctl"));
        assertFalse(server.alive.contains(orphan));
        assertTrue(next.notes().get(0).startsWith("stopped a PostgreSQL server (pid " + orphan + ") that an earlier run left"), next.notes().toString());
        assertEquals(41002, connection.port(), "the next port of the fake source");
    }

    @Test
    void givenALivePostgresThatIgnoresTheFastStop_whenStarted_thenItIsStoppedImmediately() throws IOException {
        database().start();
        server.alive.clear();
        long orphan = server.leftBehind(settings.clusterDir(), 41999);
        server.fastStopWorks = false;
        server.commands.clear();

        database().start();

        assertEquals(List.of("stop:fast", "stop:immediate", "start:"), server.subcommands("pg_ctl"));
        assertFalse(server.alive.contains(orphan));
    }

    @Test
    void givenALivePostgresThatCannotBeStopped_whenStarted_thenTheStartIsRefusedAndNothingStartsOnTheFolder() throws IOException {
        database().start();
        server.alive.clear();
        long orphan = server.leftBehind(settings.clusterDir(), 41999);
        server.stopsWork = false;
        server.commands.clear();

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertEquals("a PostgreSQL server (pid " + orphan + ") still holds the data folder and could not be stopped", failure.getMessage());
        assertEquals(List.of("stop:fast", "stop:immediate"), server.subcommands("pg_ctl"));
        assertTrue(server.alive.contains(orphan));
    }

    @Test
    void givenAPidFileOfAProcessThatIsNotPostgres_whenStarted_thenNothingIsStoppedAndTheFileIsRemoved() throws IOException {
        database().start();
        server.alive.clear();
        long unrelated = 7777;
        server.alive.add(unrelated); // alive, but not a PostgreSQL: the pid was reused after a reboot
        FakeServer.writePid(settings.pidFile(), unrelated, settings.clusterDir().toString(), 41999);
        server.commands.clear();

        database().start();

        assertEquals(List.of("start:"), server.subcommands("pg_ctl"));
        assertTrue(server.alive.contains(unrelated), "a process of the user that is not ours is never stopped");
    }

    @Test
    void givenAPidFileOfAPostgresOfAnotherDataFolder_whenStarted_thenThatServerIsNotStopped() throws IOException {
        database().start();
        server.alive.clear();
        long other = server.leftBehind(root.resolve("other-cluster"), 41999);
        FakeServer.writePid(settings.pidFile(), other, root.resolve("other-cluster").toString(), 41999);
        server.commands.clear();

        database().start();

        assertEquals(List.of("start:"), server.subcommands("pg_ctl"));
        assertTrue(server.alive.contains(other), "a copied data folder never stops the server of another one");
    }

    @Test
    void givenAPidFileOfAProcessThatIsGone_whenStarted_thenTheStaleFileIsRemovedAndNothingIsStopped() throws IOException {
        database().start();
        server.alive.clear();
        FakeServer.writePid(settings.pidFile(), 5555, settings.clusterDir().toString(), 41999);
        server.commands.clear();

        database().start();

        assertEquals(List.of("start:"), server.subcommands("pg_ctl"));
    }

    @Test
    void givenAMalformedPidFile_whenStarted_thenItIsRemoved() throws IOException {
        database().start();
        server.alive.clear();
        Files.writeString(settings.pidFile(), "not a pid file\n");
        server.commands.clear();

        database().start();

        assertEquals(List.of("start:"), server.subcommands("pg_ctl"));
    }

    // ---- stopping ------------------------------------------------------------------------------------------------------

    @Test
    void givenARunningServer_whenStopped_thenItIsStoppedFastOnceAndAgainIsANoOp() {
        EmbeddedPostgres database = database();
        database.start();
        server.commands.clear();

        database.stop();
        database.stop();

        assertEquals(List.of("stop:fast"), server.subcommands("pg_ctl"));
        assertTrue(server.alive.isEmpty());
    }

    @Test
    void givenAServerThatDidNotStart_whenStopped_thenNothingRuns() {
        EmbeddedPostgres database = database();

        database.stop();

        assertEquals(List.of(), server.commands);
    }

    @Test
    void givenAServerThatIsAlreadyGone_whenStopped_thenNothingRuns() {
        EmbeddedPostgres database = database();
        database.start();
        server.alive.clear();
        server.commands.clear();

        database.stop();

        assertEquals(List.of(), server.commands);
    }

    @Test
    void givenAToolThatFailsToRun_whenStopped_thenItNeverThrowsAndTheNextStartStopsWhatIsLeft() {
        EmbeddedPostgres database = database();
        database.start();
        server.override = command -> {
            throw new IllegalStateException("cannot run");
        };

        database.stop();

        assertTrue(database.postmasterPid() > 0);
    }

    // ---- the server log -----------------------------------------------------------------------------------------------

    @Test
    void givenABigServerLog_whenStarted_thenItIsMovedAsideAndAFreshOneIsStarted() throws IOException {
        privateFolder();
        Files.write(settings.logFile(), new byte[2 * 1024 * 1024 + 1]);

        database().start();

        assertTrue(Files.exists(settings.postgresDir().resolve("postgres.log.1")));
        assertFalse(Files.exists(settings.logFile()), "the fake server writes no log");
    }

    @Test
    void givenASmallServerLog_whenStarted_thenItStays() throws IOException {
        privateFolder();
        Files.writeString(settings.logFile(), "old line\n", StandardCharsets.UTF_8);

        database().start();

        assertEquals("old line\n", Files.readString(settings.logFile()));
        assertFalse(Files.exists(settings.postgresDir().resolve("postgres.log.1")));
    }

    @Test
    void givenTwoStarts_whenThePasswordsAreCompared_thenEveryClusterHasItsOwn() throws Exception {
        database().start();
        String first = password();
        Path other = Files.createDirectories(root.resolve("data2"));
        EmbeddedSettings second = new EmbeddedSettings(other, settings.binDir());

        database(second, server::ask).start();

        assertNotEquals(first, Files.readString(second.passwordFile()).strip());
        assertNotEquals(adminPassword(), Files.readString(second.adminPasswordFile()).strip());
    }

    @Test
    void givenALogThatGrewPastTheCap_whenMaintained_thenItIsCutInPlaceAndTheEndIsKept() throws IOException {
        privateFolder();
        byte[] big = new byte[(int) EmbeddedPostgres.LOG_CAP_BYTES + 10];
        java.util.Arrays.fill(big, (byte) 'x');
        Files.write(settings.logFile(), big);

        database().maintain();

        assertEquals(0, Files.size(settings.logFile()), "cut in place: the server keeps writing to the same file");
        assertEquals(big.length, Files.size(settings.postgresDir().resolve("postgres.log.1")));
    }

    @Test
    void givenALogUnderTheCapOrNone_whenMaintained_thenNothingHappens() throws IOException {
        privateFolder();
        database().maintain();
        Files.writeString(settings.logFile(), "short\n");

        database().maintain();

        assertEquals("short\n", Files.readString(settings.logFile()));
        assertFalse(Files.exists(settings.postgresDir().resolve("postgres.log.1")));
    }

    // ---- who is the server that a pid file names (a number is not an identity) -------------------------------------

    @Test
    void givenAPostgresOfAnotherClusterWhoseNumberIsInOurPidFileWithOurFolderLine_whenStarted_thenItIsNeverStopped()
            throws IOException {
        database().start();
        server.alive.clear();
        Path other = root.resolve("other-cluster");
        long foreign = server.leftBehind(other, 41999);
        // the pid file of this folder says: that number, this folder
        FakeServer.writePid(settings.pidFile(), foreign, settings.clusterDir().toString(), 41999);
        server.commands.clear();

        DatabaseConnection connection = database().start();

        assertEquals(List.of("start:"), server.subcommands("pg_ctl"), "no pg_ctl stop: it would signal that number");
        assertTrue(server.alive.contains(foreign), "the server of another cluster is untouched");
        assertEquals(41002, connection.port());
    }

    @Test
    void givenAPostgresOfThisFolderThatStartedAtAnotherTime_whenStarted_thenItIsLeftAloneAndTheStartIsRefused() throws IOException {
        database().start();
        server.alive.clear();
        long stranger = server.process(
                "/usr/lib/postgresql/19/bin/postgres",
                List.of("-D", settings.clusterDir().toString()),
                java.util.Optional.of(java.time.Instant.ofEpochSecond(FakeServer.STARTED_AT + 3600)),
                java.util.Optional.of(settings.clusterDir()));
        FakeServer.writePid(settings.pidFile(), stranger, settings.clusterDir().toString(), 41999);
        server.commands.clear();

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("could not be identified as ours"), failure.getMessage());
        assertEquals(List.of(), server.commands, "nothing ran: no stop, no start");
        assertTrue(server.alive.contains(stranger));
        assertTrue(Files.exists(settings.pidFile()), "the file of a server that may be ours stays");
    }

    @Test
    void givenAPostgresThatTheSystemSaysNothingAbout_whenStarted_thenItIsLeftAloneAndTheStartIsRefused() throws IOException {
        database().start();
        server.alive.clear();
        long mute = server.process(
                "/usr/lib/postgresql/19/bin/postgres", List.of(), java.util.Optional.empty(), java.util.Optional.empty());
        FakeServer.writePid(settings.pidFile(), mute, settings.clusterDir().toString(), 41999);
        server.commands.clear();

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> database().start());

        assertTrue(failure.getMessage().contains("could not be identified as ours"), failure.getMessage());
        assertEquals(List.of(), server.commands);
    }

    @Test
    void givenAServerOfThisFolderWithTheStartTimeOfTheFileToTheSecond_whenStarted_thenItIsOursAndStopped() throws IOException {
        database().start();
        server.alive.clear();
        long ours = server.process(
                "/usr/lib/postgresql/19/bin/postgres",
                List.of("-D", settings.clusterDir().toString()),
                java.util.Optional.of(java.time.Instant.ofEpochSecond(FakeServer.STARTED_AT + 2)),
                java.util.Optional.empty());
        FakeServer.writePid(settings.pidFile(), ours, settings.clusterDir().toString(), 41999);
        server.commands.clear();

        database().start();

        assertEquals(List.of("stop:fast", "start:"), server.subcommands("pg_ctl"));
        assertFalse(server.alive.contains(ours));
    }

    @Test
    void givenANumberThatBecameAnotherProgramWhileTheFastStopRan_whenStarted_thenTheImmediateStopIsNotSent() throws IOException {
        database().start();
        server.alive.clear();
        long orphan = server.leftBehind(settings.clusterDir(), 41999);
        server.fastStopWorks = false;
        server.override = command -> {
            if (command.size() > 3 && command.get(1).equals("stop")) {
                // the server ends and its number is taken by another program before the check
                server.details.put(orphan, new ProcessTable.Details("/usr/bin/firefox", List.of(), java.util.Optional.empty(), java.util.Optional.empty()));
            }
            return null;
        };
        server.commands.clear();

        database().start();

        assertEquals(List.of("stop:fast", "start:"), server.subcommands("pg_ctl"));
        assertTrue(server.alive.contains(orphan), "the other program is alive and was not signalled again");
    }

    // ---- a stop request never waits behind the start ---------------------------------------------------------------

    private java.util.concurrent.Future<DatabaseConnection> startInAThread(EmbeddedPostgres database) {
        return java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "the-start");
            thread.setDaemon(true);
            return thread;
        }).submit(database::start);
    }

    private void awaitCommand(String tool, String subcommand) throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (server.subcommands(tool).stream().anyMatch(command -> command.startsWith(subcommand) || subcommand.isEmpty())) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("the command never ran: " + tool + " " + subcommand);
    }

    @Test
    void givenAStopRequestWhileInitdbRuns_whenStopped_thenTheStopReturnsAtOnceTheStartEndsCancelledAndNothingIsLeft() throws Exception {
        server.override = command -> command.get(0).endsWith("initdb") ? server.blockUntilCancelled() : null;
        EmbeddedPostgres database = database();
        java.util.concurrent.Future<DatabaseConnection> start = startInAThread(database);
        awaitCommand("initdb", "");

        long begin = System.nanoTime();
        database.stop();
        long took = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);

        assertTrue(took < 2500, "the stop did not wait for the start: " + took + " ms");
        java.util.concurrent.ExecutionException ended = assertThrows(java.util.concurrent.ExecutionException.class, () -> start.get(10, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(ended.getCause() instanceof StartCancelledException, String.valueOf(ended.getCause()));
        assertFalse(Files.exists(settings.newClusterDir()), "the half-built cluster was removed");
        assertFalse(Files.exists(settings.clusterDir()));
        assertEquals(List.of(), server.subcommands("pg_ctl"), "nothing else was started");
        assertTrue(server.servers().isEmpty());
    }

    @Test
    void givenAStopRequestWhilePgCtlStarts_whenStopped_thenTheStopReturnsAtOnceAndNoServerRuns() throws Exception {
        server.override = command -> command.size() > 1 && command.get(1).equals("start") ? server.blockUntilCancelled() : null;
        EmbeddedPostgres database = database();
        java.util.concurrent.Future<DatabaseConnection> start = startInAThread(database);
        awaitCommand("pg_ctl", "start");

        long begin = System.nanoTime();
        database.stop();
        long took = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);

        assertTrue(took < 2500, "the stop did not wait for the start: " + took + " ms");
        assertThrows(java.util.concurrent.ExecutionException.class, () -> start.get(10, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(List.of("start:"), server.subcommands("pg_ctl"), "no second attempt after the stop request");
        assertTrue(server.servers().isEmpty());
    }

    /** Regression: a stop that ended pg_ctl before its server wrote the pid file left a live server (CI of 7ab6af4). */
    @Test
    void stopDuringPgCtlStart_serverWritesItsPidFileLate_isStillStopped_orphanServerRegression() throws Exception {
        Path cluster = settings.clusterDir();
        java.util.concurrent.CountDownLatch lateServerCame = new java.util.concurrent.CountDownLatch(1);
        server.override = command -> {
            if (command.size() > 1 && command.get(1).equals("start")) {
                Thread late = new Thread(() -> {
                    try {
                        Thread.sleep(400);
                        long pid = server.process("/usr/lib/postgresql/19/bin/postgres", List.of("-D", cluster.toString()),
                                java.util.Optional.of(java.time.Instant.ofEpochSecond(FakeServer.STARTED_AT)),
                                java.util.Optional.of(cluster));
                        FakeServer.writePid(settings.pidFile(), pid, cluster.toString(), 41001);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    } finally {
                        lateServerCame.countDown();
                    }
                });
                late.setDaemon(true);
                late.start();
                return server.blockUntilCancelled();
            }
            return null;
        };
        EmbeddedPostgres database = database();
        java.util.concurrent.Future<DatabaseConnection> start = startInAThread(database);
        awaitCommand("pg_ctl", "start");

        database.stop();

        assertThrows(java.util.concurrent.ExecutionException.class, () -> start.get(10, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(lateServerCame.await(10, java.util.concurrent.TimeUnit.SECONDS), "the late server was simulated");
        assertTrue(server.servers().isEmpty(), "the server that came up after the stop request was stopped: " + server.servers());
    }

    @Test
    void givenAStopRequestBeforeTheStart_whenStarted_thenNothingRuns() {
        EmbeddedPostgres database = database();
        database.cancel();

        assertThrows(StartCancelledException.class, database::start);

        assertEquals(List.of(), server.commands);
    }

    @Test
    void givenAStopRequestWhileTheApplicationConnects_whenTheStartEnds_thenTheServerThatCameUpIsStopped() {
        EmbeddedPostgres[] holder = new EmbeddedPostgres[1];
        holder[0] = database(settings, (url, properties) -> {
            holder[0].cancel();
            return server.ask(url, properties);
        });
        server.bootstrapped = true;

        assertThrows(StartCancelledException.class, () -> holder[0].start());

        assertTrue(server.servers().isEmpty(), "the server that nobody will use was stopped by the start itself");
    }

    @Test
    void givenAServerThatIsUpAndAStartThatIsNotFinished_whenStopped_thenItStopsTheServerOfThisRun() throws Exception {
        server.bootstrapped = true;
        EmbeddedPostgres[] holder = new EmbeddedPostgres[1];
        java.util.concurrent.CountDownLatch inProbe = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        holder[0] = database(settings, (url, properties) -> {
            inProbe.countDown();
            try {
                release.await(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return server.ask(url, properties);
        });
        java.util.concurrent.Future<DatabaseConnection> start = startInAThread(holder[0]);
        assertTrue(inProbe.await(10, java.util.concurrent.TimeUnit.SECONDS));

        long begin = System.nanoTime();
        holder[0].stop();
        long took = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);

        assertTrue(took < 5000, "the stop waits a few seconds at most for a start that is stuck: " + took + " ms");
        assertTrue(server.servers().isEmpty(), "the server of this run was stopped although the start never finished");
        release.countDown();
        assertThrows(java.util.concurrent.ExecutionException.class, () -> start.get(10, java.util.concurrent.TimeUnit.SECONDS));
    }
}
