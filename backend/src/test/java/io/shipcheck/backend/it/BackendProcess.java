package io.shipcheck.backend.it;

import io.shipcheck.backend.support.ThrowawayDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The packaged application ({@code target/quarkus-app/quarkus-run.jar}) as a child process with an
 * environment that the test controls completely, like the one Electron builds (docs/desktop.md 2.6).
 * Standard output and error go to files, so a full pipe never blocks the child.
 */
final class BackendProcess implements AutoCloseable {

    static {
        // The tests send a foreign Host header on purpose.
        System.setProperty("jdk.httpclient.allowRestrictedHeaders", "host");
    }

    static final String TOKEN = "SHIPCHECK_SESSION_TOKEN";
    static final String PORT = "SHIPCHECK_PORT";
    static final String ORIGINS = "SHIPCHECK_ALLOWED_ORIGINS";
    static final String PROFILE = "QUARKUS_PROFILE";

    static final String PASSWORD = "QUARKUS_DATASOURCE_PASSWORD";

    private static ThrowawayDatabase database;

    /**
     * An empty database of its own on the Compose PostgreSQL for every process this JVM starts (the application
     * migrates it at start), dropped when the JVM ends: the packaged application never runs on the development
     * database.
     */
    private static synchronized ThrowawayDatabase database() {
        if (database == null) {
            database = ThrowawayDatabase.createEmpty();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> database.close()));
        }
        return database;
    }

    private final Process process;
    private final Path out;
    private final Path err;
    private final long spawnedAt;
    private final Path dataDir;

    private BackendProcess(Process process, Path out, Path err, long spawnedAt, Path dataDir) {
        this.process = process;
        this.out = out;
        this.err = err;
        this.spawnedAt = spawnedAt;
        this.dataDir = dataDir;
    }

    /** The data folder of this process (desktop profile), or null. */
    Path dataDir() {
        return dataDir;
    }

    /** The process id of the backend. */
    long pid() {
        return process.pid();
    }

    /** The generated password of the embedded database: the file of the data folder. */
    String databasePassword() throws IOException {
        return Files.readString(dataDir.resolve("postgres/password")).strip();
    }

    /** The process id of the embedded server, from its pid file. */
    long serverPid() throws IOException {
        return Long.parseLong(Files.readAllLines(dataDir.resolve("postgres/data/postmaster.pid")).get(0).strip());
    }

    /** The port of the embedded server, from its pid file. */
    int serverPort() throws IOException {
        return Integer.parseInt(Files.readAllLines(dataDir.resolve("postgres/data/postmaster.pid")).get(3).strip());
    }

    static final String DATA_DIR = "SHIPCHECK_DATA_DIR";

    /** The PostgreSQL 19 binaries of the test image (backend/Dockerfile, stage test-tools). */
    static final String PG_BIN_DIR = System.getProperty("shipcheck.it.pg-bin-dir", "/usr/lib/postgresql/19/bin");

    /**
     * A valid environment for the given profile: random token, a free port, the app origin and a database. The
     * {@code desktop} profile has an embedded database of its own in a new data folder (the application starts and
     * builds it: no database variable); every other profile uses the test database of the Compose PostgreSQL.
     */
    static Map<String, String> validEnvironment(String profile) throws IOException {
        Map<String, String> env = new LinkedHashMap<>();
        env.put(TOKEN, newToken());
        env.put(PORT, Integer.toString(freePort()));
        env.put(ORIGINS, "app://shipcheck");
        if (profile != null) {
            env.put(PROFILE, profile);
        }
        if ("desktop".equals(profile)) {
            env.put(DATA_DIR, newDataDir().toString());
            return env;
        }
        ThrowawayDatabase own = database();
        env.put("QUARKUS_DATASOURCE_JDBC_URL", own.jdbcUrl());
        env.put("QUARKUS_DATASOURCE_USERNAME", own.user());
        env.put(PASSWORD, own.password());
        return env;
    }

    private static final java.util.List<Path> DATA_DIRS = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** A new, empty data folder; removed when the JVM ends, after the servers that still run on it were stopped. */
    static synchronized Path newDataDir() throws IOException {
        if (DATA_DIRS.isEmpty()) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> DATA_DIRS.forEach(dir -> {
                killServerOf(dir);
                deleteTree(dir);
            })));
        }
        Path dir = Files.createTempDirectory("shipcheck-it-data-");
        DATA_DIRS.add(dir);
        return dir;
    }

    /** Ends the PostgreSQL server of the data folder, if one is left (a test that killed the backend leaves it). */
    static void killServerOf(Path dataDir) {
        Path pidFile = dataDir.resolve("postgres/data/postmaster.pid");
        try {
            if (Files.isRegularFile(pidFile)) {
                long pid = Long.parseLong(Files.readAllLines(pidFile).get(0).strip());
                ProcessHandle.of(pid).ifPresent(handle -> {
                    handle.destroyForcibly();
                    try {
                        handle.onExit().get(10, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Exception e) {
                        // it is gone or cannot be waited for; the folder is removed anyway
                    }
                });
            }
        } catch (IOException | RuntimeException e) {
            // nothing to end
        }
    }

    private static void deleteTree(Path root) {
        try (java.util.stream.Stream<Path> tree = Files.walk(root)) {
            for (Path path : tree.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            // a temporary folder that stays behind is harmless
        }
    }

    /** Starts the jar with exactly this environment (plus PATH and a C locale); the desktop profile gets the binaries of the image. */
    static BackendProcess start(Map<String, String> env) throws IOException {
        List<String> arguments = "desktop".equals(env.get(PROFILE))
                ? List.of("-Dshipcheck.pg.bin-dir=" + PG_BIN_DIR)
                : List.of();
        return start(env, arguments);
    }

    /** Starts the jar with exactly this environment (plus PATH and a C locale) and these arguments for the JVM. */
    static BackendProcess start(Map<String, String> env, List<String> jvmArguments) throws IOException {
        String jar = System.getProperty("shipcheck.it.app-jar");
        if (jar == null || !Files.isRegularFile(Path.of(jar))) {
            throw new IllegalStateException("shipcheck.it.app-jar must point to the built quarkus-run.jar: " + jar);
        }
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path out = Files.createTempFile("shipcheck-it-out", ".log");
        Path err = Files.createTempFile("shipcheck-it-err", ".log");
        List<String> command = new java.util.ArrayList<>();
        command.add(java.toString());
        command.addAll(jvmArguments);
        command.add("-jar");
        command.add(jar);
        ProcessBuilder builder = new ProcessBuilder(command);
        Map<String, String> child = builder.environment();
        child.clear();
        child.put("PATH", System.getenv().getOrDefault("PATH", "/usr/bin:/bin"));
        child.put("LC_ALL", "C");
        child.putAll(env);
        builder.redirectOutput(out.toFile());
        builder.redirectError(err.toFile());
        long spawnedAt = System.nanoTime();
        String data = env.get(DATA_DIR);
        return new BackendProcess(builder.start(), out, err, spawnedAt, data == null ? null : Path.of(data));
    }

    static String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    static HttpClient client() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(2))
                .build();
    }

    boolean isAlive() {
        return process.isAlive();
    }

    /** The exit code, or null when the process is still running after the timeout. */
    Integer waitForExit(Duration timeout) throws InterruptedException {
        return process.waitFor(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS) ? process.exitValue() : null;
    }

    /** SIGTERM on Linux; the process shuts down through its hooks. */
    void terminate() {
        process.destroy();
    }

    /** SIGKILL: no hook runs, nothing is cleaned up. */
    void kill() throws InterruptedException {
        keepServer = true;
        process.destroyForcibly();
        process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** True once {@link #kill()} left the database on purpose: {@link #close()} must not end it. */
    private boolean keepServer;

    /** The write end of the child's standard input is closed: end of file for the child. */
    void closeStdin() throws IOException {
        process.getOutputStream().close();
    }

    byte[] stdoutBytes() throws IOException {
        return Files.readAllBytes(out);
    }

    byte[] stderrBytes() throws IOException {
        return Files.readAllBytes(err);
    }

    String stdout() throws IOException {
        return new String(stdoutBytes(), StandardCharsets.UTF_8);
    }

    String stderr() throws IOException {
        return new String(stderrBytes(), StandardCharsets.UTF_8);
    }

    /**
     * Polls health with the token until it answers 200; fails fast if the process dies first.
     *
     * @param timeout only the longest the poll waits, so a failure carries the output
     * @return the time from the spawn of the process to the first 200
     */
    Duration awaitHealthy(int port, String token, Duration timeout) throws Exception {
        HttpClient client = client();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new IllegalStateException("the backend exited with " + process.exitValue() + " before it was healthy\n"
                        + stdout() + stderr());
            }
            try {
                HttpResponse<String> response = client.send(
                        request(port, "/api/v1/health", token).build(), HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return Duration.ofNanos(System.nanoTime() - spawnedAt);
                }
            } catch (IOException e) {
                // not listening yet
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException("the backend was not healthy in " + timeout + "\n" + stdout() + stderr());
    }

    static HttpRequest.Builder request(int port, String path, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder;
    }

    @Override
    public void close() {
        if (process.isAlive()) {
            process.destroyForcibly();
        }
        try {
            process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (dataDir != null && !keepServer) {
            // a backend that was killed leaves its PostgreSQL behind (that is what the next start is for)
            killServerOf(dataDir);
        }
        try {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        } catch (IOException e) {
            // a temporary log file that stays behind is harmless
        }
    }
}
