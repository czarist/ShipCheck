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

    private BackendProcess(Process process, Path out, Path err, long spawnedAt) {
        this.process = process;
        this.out = out;
        this.err = err;
        this.spawnedAt = spawnedAt;
    }

    /** A valid environment for the given profile: random token, a free port, the app origin, the test database. */
    static Map<String, String> validEnvironment(String profile) throws IOException {
        Map<String, String> env = new LinkedHashMap<>();
        env.put(TOKEN, newToken());
        env.put(PORT, Integer.toString(freePort()));
        env.put(ORIGINS, "app://shipcheck");
        if (profile != null) {
            env.put(PROFILE, profile);
        }
        ThrowawayDatabase own = database();
        env.put("QUARKUS_DATASOURCE_JDBC_URL", own.jdbcUrl());
        env.put("QUARKUS_DATASOURCE_USERNAME", own.user());
        env.put(PASSWORD, own.password());
        return env;
    }

    /** Starts the jar with exactly this environment (plus PATH and a C locale) and no extra arguments. */
    static BackendProcess start(Map<String, String> env) throws IOException {
        String jar = System.getProperty("shipcheck.it.app-jar");
        if (jar == null || !Files.isRegularFile(Path.of(jar))) {
            throw new IllegalStateException("shipcheck.it.app-jar must point to the built quarkus-run.jar: " + jar);
        }
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path out = Files.createTempFile("shipcheck-it-out", ".log");
        Path err = Files.createTempFile("shipcheck-it-err", ".log");
        ProcessBuilder builder = new ProcessBuilder(java.toString(), "-jar", jar);
        Map<String, String> child = builder.environment();
        child.clear();
        child.put("PATH", System.getenv().getOrDefault("PATH", "/usr/bin:/bin"));
        child.put("LC_ALL", "C");
        child.putAll(env);
        builder.redirectOutput(out.toFile());
        builder.redirectError(err.toFile());
        long spawnedAt = System.nanoTime();
        return new BackendProcess(builder.start(), out, err, spawnedAt);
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
        try {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        } catch (IOException e) {
            // a temporary log file that stays behind is harmless
        }
    }
}
