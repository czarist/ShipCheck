package io.shipcheck.backend.embedded;

import io.shipcheck.backend.embedded.ServerIdentity.Verdict;
import io.shipcheck.backend.embedded.ToolRunner.ToolResult;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The PostgreSQL server of the {@code desktop} profile, from the binaries that ship with the app
 * ({@code DECISIONS.md} #15, #25 point 7, #27, #29).
 *
 * <p><b>The cluster</b> is built once by {@code initdb} in {@code <SHIPCHECK_DATA_DIR>/postgres/data}: encoding UTF8
 * with the built-in {@code C.UTF-8} locale (no operating system locale is needed, and the order of text is the same
 * on every system) and {@code scram-sha-256} for every connection. It is built beside the final folder and moved into
 * place at the end, so an interrupted build never leaves a half-made cluster. Its superuser, {@code shipcheck_admin},
 * is internal: the first start uses it to create the role {@code shipcheck}, which owns the database {@code shipcheck}
 * and has no other power (no superuser, no role or database creation, no replication), and the application and Flyway
 * connect as that role alone. Both passwords are generated for the cluster, kept in owner-only files and given to
 * {@code initdb} as a file name: they are in no argument and no environment variable.
 *
 * <p><b>The server</b> is started at every start by {@code pg_ctl} on a free port of {@code 127.0.0.1} and nothing
 * else ({@code listen_addresses}, and no Unix socket), with the settings in {@code shipcheck.conf} (written at
 * every start, included from {@code postgresql.conf}). The log keeps no value of the data ({@link #writeConfig}).
 *
 * <p><b>A server left by an earlier run</b> that was killed (its {@code postmaster.pid} names a live process) is
 * stopped only when {@link ServerIdentity} proves it is the server of this folder; a process that is provably
 * something else is left alone and the stale file is removed; one that may be ours but cannot be told is left alone
 * and the start is refused. A lock file held during the start keeps two backends from building or starting the same
 * cluster at once.
 *
 * <p><b>A stop request never waits for the start</b>: {@link #cancel()} ends the tool that runs and the start throws
 * {@link StartCancelledException}; {@link #stop()} uses locks the start does not hold.
 *
 * <p>Every failure is a {@link DatabaseStartException} (exit 69). No message holds a password.
 */
public final class EmbeddedPostgres implements EmbeddedDatabase {

    /** The only major version this build runs ({@code DECISIONS.md} #27); the data folder format depends on it. */
    static final int SUPPORTED_MAJOR = 19;

    private static final Duration INITDB_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration START_TIMEOUT = Duration.ofSeconds(60);
    private static final int START_WAIT_SECONDS = 45;
    private static final int START_ATTEMPTS = 3;

    /** Stopping fits in {@link DesktopLauncher#DATABASE_STOP_BUDGET} when the server answers; the numbers are the worst case otherwise. */
    static final int FAST_STOP_SECONDS = 2;

    static final int IMMEDIATE_STOP_SECONDS = 1;
    private static final Duration AFTER_FAST = Duration.ofMillis(500);
    private static final Duration AFTER_IMMEDIATE = Duration.ofSeconds(1);

    /** How long a stop waits for a start that was cancelled to finish its own clean-up. */
    private static final Duration START_UNWIND = Duration.ofSeconds(3);

    /** The server log is cut when it grows past this; the last part is kept as {@code postgres.log.1}. */
    static final long LOG_CAP_BYTES = 2L * 1024 * 1024;

    /** What {@code postgresql.conf} gets once: the settings of ShipCheck come after the defaults. */
    private static final String INCLUDE = "include_if_exists = 'shipcheck.conf'";

    private final EmbeddedSettings settings;
    private final ToolRunner tools;
    private final ProcessTable processes;
    private final PortSource ports;
    private final PrivateFolder folders;
    private final Probe probe;
    private final Bootstrap bootstrap;
    private final SecureRandom random = new SecureRandom();
    private final List<String> notes = new CopyOnWriteArrayList<>();

    private final Object stopLock = new Object();
    private final CountDownLatch startFinished = new CountDownLatch(1);
    private volatile boolean startBegan;
    private volatile boolean cancelled;
    private volatile PostmasterPid ours;
    private boolean stopped;

    /** Set when a stop request ended {@code pg_ctl start}: a server it forked may still be writing its pid file. */
    private final java.util.concurrent.atomic.AtomicBoolean startInterrupted = new java.util.concurrent.atomic.AtomicBoolean();

    /** How long the clean-up of such a start waits for the pid file of a server that may be coming. */
    private static final Duration LATE_SERVER_WINDOW = Duration.ofMillis(1500);

    /** Where a free port comes from (a seam: tests choose one). */
    interface PortSource {
        int free() throws IOException;
    }

    /** What the server says about itself when the application connects to it. */
    record ServerInfo(int versionNumber, String version, String encoding) {}

    /** Connects as the application will and asks the server about itself (a seam: tests answer without a server). */
    interface Probe {
        ServerInfo ask(String jdbcUrl, Properties properties) throws SQLException;
    }

    /** Makes the role and the database of the application as the administrator (a seam: tests record the call). */
    interface Bootstrap {
        void run(String adminJdbcUrl, Properties adminProperties, String applicationPassword) throws SQLException;
    }

    public EmbeddedPostgres(EmbeddedSettings settings) {
        this(
                settings,
                null,
                ProcessTable.SYSTEM,
                EmbeddedPostgres::freeLoopbackPort,
                new PrivateFolder(),
                EmbeddedPostgres::askJdbc,
                EmbeddedPostgres::bootstrapJdbc);
    }

    EmbeddedPostgres(
            EmbeddedSettings settings,
            ToolRunner tools,
            ProcessTable processes,
            PortSource ports,
            PrivateFolder folders,
            Probe probe,
            Bootstrap bootstrap) {
        this.settings = settings;
        this.tools = tools != null ? tools : new ProcessToolRunner(settings.toolOutput());
        this.processes = processes;
        this.ports = ports;
        this.folders = folders;
        this.probe = probe;
        this.bootstrap = bootstrap;
    }

    /** The driver is used directly: in the packaged jar it is not visible to {@code DriverManager}'s class loader. */
    private static ServerInfo askJdbc(String url, Properties properties) throws SQLException {
        try (Connection connection = new org.postgresql.Driver().connect(url, properties);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(
                        "SELECT current_setting('server_version_num'), current_setting('server_version'), "
                                + "current_setting('server_encoding')")) {
            rs.next();
            return new ServerInfo(Integer.parseInt(rs.getString(1)), rs.getString(2), rs.getString(3));
        }
    }

    /**
     * The first start's work as the administrator: the role of the application (login, nothing else, no inherited
     * membership), its database, and nobody else's right to connect to it. Safe to run again: it only repairs.
     */
    private static void bootstrapJdbc(String url, Properties properties, String applicationPassword) throws SQLException {
        if (!applicationPassword.matches("[A-Za-z0-9_-]{16,128}")) {
            throw new SQLException("the generated password has an unexpected shape", "28000");
        }
        try (Connection connection = new org.postgresql.Driver().connect(url, properties);
                Statement statement = connection.createStatement()) {
            // The password reaches the server as a bound value of a constant statement and is spliced into the
            // DDL by the server's own format('%L'): no SQL text of this program holds it.
            try (PreparedStatement keep = connection.prepareStatement(KEEP_PASSWORD)) {
                keep.setString(1, applicationPassword);
                keep.execute();
            }
            statement.execute(CREATE_OR_REPAIR_ROLE);
            statement.execute(FORGET_PASSWORD);
            boolean exists;
            try (ResultSet rs = statement.executeQuery(DATABASE_EXISTS)) {
                exists = rs.next();
            }
            if (!exists) {
                statement.execute(CREATE_DATABASE);
            }
            statement.execute(REVOKE_OF_DATABASE);
            statement.execute(REVOKE_OF_ADMIN_DATABASE);
        }
    }

    // Constant statements only (the names are the constants of EmbeddedSettings, folded by the compiler).
    private static final String KEEP_PASSWORD = "SELECT set_config('shipcheck.bootstrap_password', ?, false)";
    private static final String FORGET_PASSWORD = "SELECT set_config('shipcheck.bootstrap_password', '', false)";
    private static final String CREATE_OR_REPAIR_ROLE = "DO $do$ BEGIN "
            + "IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + EmbeddedSettings.USER + "') "
            + "THEN CREATE ROLE " + EmbeddedSettings.USER + " LOGIN; END IF; "
            + "EXECUTE format('ALTER ROLE " + EmbeddedSettings.USER
            + " WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT PASSWORD %L', "
            + "current_setting('shipcheck.bootstrap_password')); END $do$";
    private static final String DATABASE_EXISTS = "SELECT 1 FROM pg_database WHERE datname = '" + EmbeddedSettings.DATABASE + "'";
    private static final String CREATE_DATABASE =
            "CREATE DATABASE " + EmbeddedSettings.DATABASE + " OWNER " + EmbeddedSettings.USER + " ENCODING 'UTF8'";
    private static final String REVOKE_OF_DATABASE = "REVOKE ALL ON DATABASE " + EmbeddedSettings.DATABASE + " FROM PUBLIC";
    private static final String REVOKE_OF_ADMIN_DATABASE = "REVOKE ALL ON DATABASE " + EmbeddedSettings.ADMIN_DATABASE + " FROM PUBLIC";

    private static int freeLoopbackPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    @Override
    public DatabaseConnection start() {
        startBegan = true;
        try {
            checkNotCancelled();
            requireBinaries();
            folders.ensure(settings.postgresDir());
            try (FileChannel channel = folders.openLockFile(settings.lockFile())) {
                FileLock lock = tryLock(channel);
                try {
                    return startLocked();
                } finally {
                    lock.release();
                }
            }
        } catch (StartCancelledException e) {
            stopWhatThisStartLeft();
            throw e;
        } catch (IOException e) {
            throw new DatabaseStartException(
                    "the embedded database could not be prepared (" + e.getClass().getSimpleName() + ")", e);
        } finally {
            startFinished.countDown();
        }
    }

    private DatabaseConnection startLocked() throws IOException {
        stopLeftoverServer("that an earlier run left on this data folder");
        checkNotCancelled();
        boolean built = false;
        if (!Files.exists(settings.clusterDir().resolve("PG_VERSION"), LinkOption.NOFOLLOW_LINKS)) {
            buildCluster();
            built = true;
        }
        checkNotCancelled();
        String password = folders.readSecret(settings.passwordFile(), "password");
        DatabaseConnection connection = startServer(password);
        if (built) {
            notes.add("built a new database cluster (UTF8, " + settings.clusterDir().getFileName() + ")");
        }
        return connection;
    }

    /** At most one backend starts the database of a data folder at a time. */
    private static FileLock tryLock(FileChannel channel) throws IOException {
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException e) {
            lock = null;
        }
        if (lock == null) {
            throw new DatabaseStartException("another ShipCheck is starting the database of this data folder");
        }
        return lock;
    }

    private void checkNotCancelled() {
        if (cancelled) {
            throw new StartCancelledException();
        }
    }

    @Override
    public void cancel() {
        cancelled = true;
        tools.cancel();
    }

    @Override
    public void stop() {
        cancel();
        if (startBegan) {
            try {
                startFinished.await(START_UNWIND.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (stopLock) {
            if (stopped) {
                return;
            }
            stopped = true;
            try {
                PostmasterPid recorded = ours;
                if (recorded != null) {
                    stopRecorded(recorded);
                } else {
                    stopWhatTheFolderHolds();
                }
            } catch (IOException | RuntimeException e) {
                System.err.println("WARN the embedded database could not be stopped cleanly (" + e.getClass().getSimpleName()
                        + "); the next start stops it");
            }
        }
    }

    /** Our own server: stopped unless the process with its number has become something else. */
    private void stopRecorded(PostmasterPid recorded) throws IOException {
        if (processes.isAlive(recorded.pid()) && judge(recorded) != Verdict.NOT_OURS) {
            stopServer(recorded);
        }
    }

    /** A start that did not finish (cancelled, or refused after the server came up): what it left, if provably ours. */
    private void stopWhatTheFolderHolds() throws IOException {
        // When pg_ctl was ended while it started the server, the server may be forked but not yet written its pid
        // file (or not yet show its program and folder): wait a little for it instead of concluding there is none.
        long deadline = System.nanoTime() + (startInterrupted.getAndSet(false) ? LATE_SERVER_WINDOW.toNanos() : 0);
        while (true) {
            Optional<PostmasterPid> file = PostmasterPid.read(settings.pidFile());
            if (file.isPresent()) {
                if (!processes.isAlive(file.get().pid())) {
                    return;
                }
                Verdict verdict = judge(file.get());
                if (verdict == Verdict.OURS) {
                    stopServer(file.get());
                    return;
                }
                if (verdict == Verdict.NOT_OURS) {
                    return;
                }
            }
            if (System.nanoTime() >= deadline) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void stopWhatThisStartLeft() {
        synchronized (stopLock) {
            try {
                PostmasterPid recorded = ours;
                if (recorded != null) {
                    stopRecorded(recorded);
                } else {
                    stopWhatTheFolderHolds();
                }
            } catch (IOException | RuntimeException e) {
                // the next start stops what is left
            }
        }
    }

    @Override
    public long postmasterPid() {
        PostmasterPid recorded = ours;
        return recorded == null ? 0 : recorded.pid();
    }

    @Override
    public List<String> notes() {
        return List.copyOf(notes);
    }

    /** The cap of the server log: it is written by the server through a redirection of {@code pg_ctl}, so it is cut in place. */
    @Override
    public void maintain() {
        Path log = settings.logFile();
        try {
            if (Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS) && Files.size(log) > LOG_CAP_BYTES) {
                Files.copy(log, log.resolveSibling("postgres.log.1"), StandardCopyOption.REPLACE_EXISTING);
                try (FileChannel channel = FileChannel.open(log, StandardOpenOption.WRITE)) {
                    channel.truncate(0);
                }
            }
        } catch (IOException | RuntimeException e) {
            // a log that cannot be cut is not a reason to stop the database
        }
    }

    // ---- the binaries ------------------------------------------------------------------------------------------

    private void requireBinaries() {
        for (String name : List.of("initdb", "pg_ctl", "postgres")) {
            Path tool = settings.tool(name);
            if (!Files.isRegularFile(tool) || !Files.isExecutable(tool)) {
                throw new DatabaseStartException("the PostgreSQL binary " + tool.getFileName() + " is missing or not executable in "
                        + settings.binDir() + " (property " + EmbeddedSettings.BIN_DIR_PROPERTY + ")");
            }
        }
    }

    // ---- a server that an earlier run left ------------------------------------------------------------------

    private Verdict judge(PostmasterPid file) {
        Optional<ProcessTable.Details> process = processes.isAlive(file.pid()) ? processes.details(file.pid()) : Optional.empty();
        return ServerIdentity.judge(file, settings.clusterDir(), process);
    }

    private void stopLeftoverServer(String origin) throws IOException {
        Path pidFile = settings.pidFile();
        if (!Files.exists(pidFile, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Optional<PostmasterPid> leftover = PostmasterPid.read(pidFile);
        if (leftover.isPresent()) {
            PostmasterPid file = leftover.get();
            Verdict verdict = judge(file);
            if (verdict == Verdict.UNPROVEN) {
                throw new DatabaseStartException("a PostgreSQL server (pid " + file.pid()
                        + ") may hold the data folder and could not be identified as ours: it was left alone, the start is refused ("
                        + ServerIdentity.describe(file, processes.details(file.pid())) + ")");
            }
            if (verdict == Verdict.OURS) {
                notes.add("stopped a PostgreSQL server (pid " + file.pid() + ") " + origin);
                if (!stopServer(file)) {
                    throw new DatabaseStartException("a PostgreSQL server (pid " + file.pid()
                            + ") still holds the data folder and could not be stopped");
                }
            }
        }
        // what is left names no process of ours: a leftover of a crash, a recycled number, or a copied folder
        Files.deleteIfExists(pidFile);
    }

    /** Fast, then immediate; true when the process is gone. The immediate stop leaves a crash recovery for the next start. */
    private boolean stopServer(PostmasterPid target) throws IOException {
        Path pgCtl = settings.tool("pg_ctl");
        String cluster = settings.clusterDir().toString();
        tools.runCleanup(
                List.of(pgCtl.toString(), "stop", "-D", cluster, "-m", "fast", "-w", "-t", Integer.toString(FAST_STOP_SECONDS)),
                Duration.ofSeconds(FAST_STOP_SECONDS + 1L));
        if (waitUntilGone(target.pid(), AFTER_FAST)) {
            return true;
        }
        if (judge(target) == Verdict.NOT_OURS) {
            return true; // the number belongs to another program now: never signal it
        }
        tools.runCleanup(
                List.of(pgCtl.toString(), "stop", "-D", cluster, "-m", "immediate", "-w", "-t",
                        Integer.toString(IMMEDIATE_STOP_SECONDS)),
                Duration.ofSeconds(IMMEDIATE_STOP_SECONDS + 1L));
        return waitUntilGone(target.pid(), AFTER_IMMEDIATE);
    }

    private boolean waitUntilGone(long target, Duration limit) {
        long deadline = System.nanoTime() + limit.toNanos();
        while (processes.isAlive(target)) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return !processes.isAlive(target);
            }
        }
        return true;
    }

    // ---- the cluster -----------------------------------------------------------------------------------------------

    private void buildCluster() throws IOException {
        Path fresh = settings.newClusterDir();
        deleteTree(fresh);
        Path cluster = settings.clusterDir();
        if (Files.exists(cluster, LinkOption.NOFOLLOW_LINKS)) {
            // a folder with no PG_VERSION is not a cluster: only an empty one is ours to replace
            try {
                Files.delete(cluster);
            } catch (IOException e) {
                throw new DatabaseStartException("the data folder exists and is not a PostgreSQL cluster", e);
            }
        }
        folders.writeFile(settings.passwordFile(), newPassword());
        folders.writeFile(settings.adminPasswordFile(), newPassword());
        ToolResult result = tools.run(
                List.of(
                        settings.tool("initdb").toString(),
                        "-D", fresh.toString(),
                        "-U", EmbeddedSettings.ADMIN_USER,
                        "--encoding=UTF8",
                        "--locale=C",
                        "--locale-provider=builtin",
                        "--builtin-locale=C.UTF-8",
                        "--auth-local=scram-sha-256",
                        "--auth-host=scram-sha-256",
                        "--pwfile=" + settings.adminPasswordFile(),
                        "--no-instructions"),
                INITDB_TIMEOUT);
        if (result.cancelled() || cancelled) {
            deleteTree(fresh);
            throw new StartCancelledException();
        }
        if (!result.ok()) {
            deleteTree(fresh);
            throw new DatabaseStartException(
                    "initdb failed (" + (result.timedOut() ? "timeout" : "exit " + result.exitCode()) + ")", result.output(), null);
        }
        Files.writeString(
                fresh.resolve("postgresql.conf"),
                System.lineSeparator() + INCLUDE + System.lineSeparator(),
                StandardCharsets.UTF_8,
                StandardOpenOption.APPEND);
        Files.move(fresh, cluster, StandardCopyOption.ATOMIC_MOVE);
    }

    private byte[] newPassword() {
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw).getBytes(StandardCharsets.US_ASCII);
    }

    // ---- the server ----------------------------------------------------------------------------------------------------

    private DatabaseConnection startServer(String password) throws IOException {
        rotateLog();
        ToolResult last = null;
        for (int attempt = 1; attempt <= START_ATTEMPTS; attempt++) {
            checkNotCancelled();
            int port = ports.free();
            writeConfig(port);
            last = tools.run(
                    List.of(
                            settings.tool("pg_ctl").toString(),
                            "start",
                            "-D", settings.clusterDir().toString(),
                            "-w",
                            "-t", Integer.toString(START_WAIT_SECONDS),
                            "-l", settings.logFile().toString()),
                    START_TIMEOUT);
            if (last.cancelled() || cancelled) {
                startInterrupted.set(true);
                throw new StartCancelledException();
            }
            if (last.ok()) {
                return connect(port, password);
            }
            // a failed or slow start may have left a server behind: it must not keep the folder
            stopLeftoverServer("that did not finish starting");
        }
        throw new DatabaseStartException(
                "PostgreSQL did not start (" + (last.timedOut() ? "timeout" : "exit " + last.exitCode()) + ")",
                last.output() + System.lineSeparator() + logTail(),
                null);
    }

    private void rotateLog() throws IOException {
        Path log = settings.logFile();
        if (Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS) && Files.size(log) > LOG_CAP_BYTES) {
            Files.move(log, log.resolveSibling("postgres.log.1"), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String logTail() {
        try {
            byte[] all = Files.readAllBytes(settings.logFile());
            int from = Math.max(0, all.length - 2048);
            return new String(all, from, all.length - from, StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * The settings of ShipCheck, read after the defaults: the loopback address only, the port of this start, and a log
     * that holds no data. {@code log_min_messages = log} keeps the messages of the server itself (start, recovery,
     * fatal and panic) and drops every ERROR, which is where a failing statement would say its values; the other
     * settings keep the statement, its parameters, the DETAIL and the connections out of the log.
     */
    private void writeConfig(int port) throws IOException {
        StringBuilder text = new StringBuilder("# Written by ShipCheck at every start. Do not edit.\n");
        text.append("listen_addresses = '127.0.0.1'\n");
        text.append("port = ").append(port).append('\n');
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            // no Unix socket at all: the only way in is TCP on the loopback address
            text.append("unix_socket_directories = ''\n");
        }
        text.append("password_encryption = 'scram-sha-256'\n");
        text.append("max_connections = 40\n");
        text.append("jit = off\n");
        text.append("log_line_prefix = '%m [%p] '\n");
        text.append("log_min_messages = log\n");
        text.append("log_min_error_statement = panic\n");
        text.append("log_error_verbosity = terse\n");
        text.append("log_statement = none\n");
        text.append("log_min_duration_statement = -1\n");
        text.append("log_parameter_max_length = 0\n");
        text.append("log_parameter_max_length_on_error = 0\n");
        text.append("log_connections = off\n");
        text.append("log_disconnections = off\n");
        text.append("log_checkpoints = off\n");
        folders.writeFile(settings.configFile(), text.toString().getBytes(StandardCharsets.UTF_8));
    }

    private DatabaseConnection connect(int port, String password) throws IOException {
        // from here on the server is ours to stop, whatever happens to the start
        ours = PostmasterPid.read(settings.pidFile()).orElse(null);
        String url = url(port, EmbeddedSettings.DATABASE);
        Properties properties = credentials(EmbeddedSettings.USER, password);
        ServerInfo info;
        try {
            info = askOrBootstrap(port, url, properties, password);
        } catch (SQLException e) {
            stopQuietly();
            // the message of a driver error never holds the password, but it is not needed either
            throw new DatabaseStartException("the embedded database started but did not accept the connection (SQLState "
                    + e.getSQLState() + ")", e);
        }
        if (info.versionNumber() / 10000 != SUPPORTED_MAJOR || !"UTF8".equals(info.encoding())) {
            stopQuietly();
            throw new DatabaseStartException("the database is PostgreSQL " + info.version() + " with encoding "
                    + info.encoding() + ", this build needs PostgreSQL " + SUPPORTED_MAJOR + " with encoding UTF8");
        }
        // a stop request that came while the application connected: the server is stopped by the start's clean-up
        checkNotCancelled();
        return new DatabaseConnection(url, EmbeddedSettings.USER, password, port, info.version());
    }

    /** The first start has no role and no database yet: the refusal that says so makes the administrator create them. */
    private ServerInfo askOrBootstrap(int port, String url, Properties properties, String password) throws SQLException, IOException {
        try {
            return probe.ask(url, properties);
        } catch (SQLException e) {
            String state = e.getSQLState();
            boolean missing = state != null && (state.startsWith("28") || state.equals("3D000"));
            if (!missing || !Files.exists(settings.adminPasswordFile(), LinkOption.NOFOLLOW_LINKS)) {
                throw e;
            }
            String adminPassword = folders.readSecret(settings.adminPasswordFile(), "administrator password");
            bootstrap.run(url(port, EmbeddedSettings.ADMIN_DATABASE), credentials(EmbeddedSettings.ADMIN_USER, adminPassword), password);
            return probe.ask(url, properties);
        }
    }

    private static String url(int port, String database) {
        return "jdbc:postgresql://127.0.0.1:" + port + "/" + database + "?sslmode=disable&gssEncMode=disable";
    }

    private static Properties credentials(String user, String password) {
        Properties properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("connectTimeout", "10");
        properties.setProperty("socketTimeout", "60");
        return properties;
    }

    private void stopQuietly() {
        try {
            PostmasterPid recorded = ours;
            if (recorded != null) {
                stopRecorded(recorded);
            }
        } catch (IOException | RuntimeException e) {
            // the start already failed; the next start stops what is left
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                if (error != null) {
                    throw error;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
