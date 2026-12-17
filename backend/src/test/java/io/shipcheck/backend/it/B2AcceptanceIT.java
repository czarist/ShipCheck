package io.shipcheck.backend.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * B2 at process level, on the packaged jar (docs/desktop.md 2.6 to 2.8, DECISIONS.md #25 point 7): an
 * invalid configuration exits with 78 before anything is served; a valid one listens on the loopback
 * interface only, logs without a secret, and stops on SIGTERM within the grace. The child runs under
 * {@code LC_ALL=C}, like a machine whose locale is not UTF-8.
 */
@Tag("acceptance")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class B2AcceptanceIT {

    /** docs/desktop.md CONFIG_EXIT_MS and STOP_GRACE_MS. */
    private static final Duration CONFIG_EXIT = Duration.ofSeconds(10);

    private static final Duration STOP_GRACE = Duration.ofSeconds(10);

    /** docs/desktop.md START_TIMEOUT_MS (CP5): the first 200 arrives within this time of the spawn. */
    private static final Duration START_TIMEOUT = Duration.ofSeconds(60);

    /** The longest a poll waits, only so that a failure carries the output; the assertion is START_TIMEOUT. */
    private static final Duration POLL_LIMIT = Duration.ofSeconds(90);

    /** Non-ASCII text that the real log handler must write as UTF-8 even though the child runs under LC_ALL=C. */
    private static final String MARKER = "Ação-€-✓";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private Map<String, String> desktopEnv;
    private BackendProcess desktop;
    private Path extraConfig;
    private int port;
    private String token;
    private String password;

    @BeforeAll
    void startDesktop() throws Exception {
        desktopEnv = BackendProcess.validEnvironment("desktop");
        port = Integer.parseInt(desktopEnv.get(BackendProcess.PORT));
        token = desktopEnv.get(BackendProcess.TOKEN);

        // An additional field on every JSON event of the real log handler, written with \\u escapes so
        // the file is plain ASCII: the bytes on stdout then show which charset the handler writes.
        extraConfig = Files.createTempFile("shipcheck-it-extra", ".properties");
        Files.writeString(
                extraConfig,
                "quarkus.log.console.json.additional-field.marker.value=A\\u00e7\\u00e3o-\\u20ac-\\u2713\n",
                StandardCharsets.US_ASCII);
        desktopEnv.put("QUARKUS_CONFIG_LOCATIONS", extraConfig.toString());

        desktop = BackendProcess.start(desktopEnv);
        Duration elapsed = desktop.awaitHealthy(port, token, POLL_LIMIT);
        assertTrue(
                elapsed.compareTo(START_TIMEOUT) <= 0,
                "CP5: the first 200 must arrive within START_TIMEOUT_MS (" + START_TIMEOUT + ") of the spawn, it took " + elapsed);
        // the desktop profile's database is the embedded one (B12): its password is generated, here is where it is kept
        password = desktop.databasePassword();
        assertTrue(password.length() > 3, "the password is long enough to be searched for");
    }

    @AfterAll
    void stopDesktop() throws IOException {
        if (desktop != null) {
            desktop.close();
        }
        if (extraConfig != null) {
            Files.deleteIfExists(extraConfig);
        }
    }

    // ---- invalid configuration: exit 78 before serving ------------------------------------------

    private record Mutation(String label, Consumer<Map<String, String>> apply) {
        @Override
        public String toString() {
            return label;
        }
    }

    static Stream<Arguments> invalidConfigurations() {
        List<Mutation> mutations = List.of(
                new Mutation("token missing", env -> env.remove(BackendProcess.TOKEN)),
                new Mutation("token empty", env -> env.put(BackendProcess.TOKEN, "")),
                new Mutation("token too short", env -> env.put(BackendProcess.TOKEN, "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCd")),
                new Mutation("token with a space", env -> env.put(BackendProcess.TOKEN, "has space AbCdEfGhIjKlMnOpQrStUvWxYz012345")),
                new Mutation("token with base64 padding", env -> env.put(BackendProcess.TOKEN, "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789+/AbCdEfG==")),
                new Mutation("port missing", env -> env.remove(BackendProcess.PORT)),
                new Mutation("port empty", env -> env.put(BackendProcess.PORT, "")),
                new Mutation("port not a number", env -> env.put(BackendProcess.PORT, "abc")),
                new Mutation("port zero", env -> env.put(BackendProcess.PORT, "0")),
                new Mutation("port below the range", env -> env.put(BackendProcess.PORT, "1023")),
                new Mutation("port above the range", env -> env.put(BackendProcess.PORT, "65536")),
                new Mutation("port with a leading zero", env -> env.put(BackendProcess.PORT, "08080")),
                new Mutation("origins missing", env -> env.remove(BackendProcess.ORIGINS)),
                new Mutation("origins empty", env -> env.put(BackendProcess.ORIGINS, "")),
                new Mutation("origins wildcard", env -> env.put(BackendProcess.ORIGINS, "*")),
                new Mutation("origins with a wildcard in the list", env -> env.put(BackendProcess.ORIGINS, "app://shipcheck,*")),
                new Mutation("origins null", env -> env.put(BackendProcess.ORIGINS, "null")),
                new Mutation("origins with a path", env -> env.put(BackendProcess.ORIGINS, "http://localhost:4200/app")));
        return Stream.of("desktop", "prod").flatMap(profile -> mutations.stream().map(mutation -> Arguments.of(profile, mutation)));
    }

    /**
     * "Nothing is served before the configuration is validated", proved by three pieces of evidence:
     * (1) a poll of the ports the process could serve on, from the spawn until it exits, is refused
     * every time; (2) the exit code is 78 within CONFIG_EXIT_MS and the output never says "Listening
     * on"; (3) the application start is never called for an invalid value, which is
     * {@code startup/BootstrapTest} (same values), because Quarkus cannot listen if it never starts.
     */
    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("invalidConfigurations")
    void givenAnInvalidConfiguration_whenTheBackendStarts_thenItExits78AndNeverServes(String profile, Mutation mutation)
            throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("prod".equals(profile) ? null : profile);
        Set<Integer> watched = new LinkedHashSet<>();
        watched.add(Integer.parseInt(env.get(BackendProcess.PORT)));
        mutation.apply().accept(env);
        String rawPort = env.get(BackendProcess.PORT);
        if (rawPort != null && rawPort.matches("\\d{1,5}") && Integer.parseInt(rawPort) >= 1 && Integer.parseInt(rawPort) <= 65535) {
            watched.add(Integer.parseInt(rawPort));
        }

        try (BackendProcess backend = BackendProcess.start(env)) {
            int attempts = 0;
            long deadline = System.nanoTime() + CONFIG_EXIT.toNanos();
            while (backend.isAlive() && System.nanoTime() < deadline) {
                for (int watchedPort : watched) {
                    attempts++;
                    try {
                        connect(InetAddress.getLoopbackAddress(), watchedPort);
                        fail("a connection was accepted on port " + watchedPort + " while the configuration was invalid");
                    } catch (IOException refused) {
                        // nothing listens: as it must be
                    }
                }
                Thread.sleep(10);
            }
            assertTrue(attempts > 0, "the poll ran while the process was alive");

            Integer exit = backend.waitForExit(CONFIG_EXIT);

            assertNotNull(exit, "the backend must exit within CONFIG_EXIT_MS");
            assertEquals(78, exit, backend.stdout() + backend.stderr());
            assertTrue(backend.stderr().contains("ERROR invalid configuration"), backend.stderr());
            String output = backend.stdout() + backend.stderr();
            assertFalse(output.contains("Listening on"), "nothing was served");
            for (String value : env.values()) {
                if (value.length() >= 8) {
                    assertFalse(output.contains(value), "a configured value was echoed");
                }
            }
        }
    }

    // ---- a valid desktop configuration ------------------------------------------------------------

    @Test
    @Order(1)
    void givenAValidDesktopConfiguration_whenTheBackendRuns_thenItServesTheContractWithTheToken() throws Exception {
        HttpClient client = BackendProcess.client();

        HttpResponse<String> noToken = client.send(
                BackendProcess.request(port, "/api/v1/health", null).build(), HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> withToken = client.send(
                BackendProcess.request(port, "/api/v1/health", token).build(), HttpResponse.BodyHandlers.ofString());

        assertEquals(401, noToken.statusCode());
        assertEquals("Bearer", noToken.headers().firstValue("WWW-Authenticate").orElse(""));
        assertEquals("no-store", noToken.headers().firstValue("Cache-Control").orElse(""));
        assertEquals("auth.token_missing", JSON.readTree(noToken.body()).get("code").asString());
        assertEquals(200, withToken.statusCode());
        assertEquals("UP", JSON.readTree(withToken.body()).get("status").asString());
    }

    /**
     * Covered: on Linux, in the desktop profile, the one listening socket of this network namespace on
     * the port is bound to IPv4 127.0.0.1 only (read from /proc/net/tcp and tcp6, so it does not
     * depend on which interfaces the machine has; the JVM may hold it as a dual-stack socket bound to
     * the IPv4-mapped address ::ffff:127.0.0.1, which is the same address and never answers on ::1 or
     * a global IPv6 address), every non-loopback IPv4 and IPv6 address of the interfaces is refused,
     * loopback answers, and the log says 127.0.0.1.
     * Not covered: the {@code dev} profile, which binds 0.0.0.0 on purpose inside Docker (Compose
     * publishes it on 127.0.0.1 only), and Windows, where the listener table is not readable this way.
     */
    @Test
    @Order(2)
    void givenTheDesktopProfileOnLinux_whenTheBackendRuns_thenOnlyTheIpv4LoopbackSocketListensAndNoOtherAddressAnswers()
            throws Exception {
        assertTrue(
                desktop.stdout().contains("http://127.0.0.1:" + port),
                "the log says where it listens: " + desktop.stdout());
        assertFalse(desktop.stdout().contains("0.0.0.0"));

        List<String> sockets = listeners(port);
        assertEquals(1, sockets.size(), "exactly one listening socket: " + sockets);
        assertTrue(
                sockets.get(0).equals("/proc/net/tcp 0100007F")
                        || sockets.get(0).equals("/proc/net/tcp6 0000000000000000FFFF00000100007F"),
                "bound to 127.0.0.1 (plain or IPv4-mapped) and to nothing else: " + sockets);

        List<InetAddress> ipv4 = new ArrayList<>();
        List<InetAddress> ipv6 = new ArrayList<>();
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            for (InetAddress address : Collections.list(network.getInetAddresses())) {
                if (address.isLoopbackAddress()) {
                    continue;
                }
                if (address instanceof Inet4Address) {
                    ipv4.add(address);
                } else if (address instanceof Inet6Address) {
                    ipv6.add(address);
                }
            }
        }
        assertFalse(ipv4.isEmpty(), "the container has a non-loopback IPv4 address to try, or the check proves nothing");
        for (InetAddress address : ipv4) {
            assertThrows(IOException.class, () -> connect(address, port), "reachable on " + address.getHostAddress());
        }
        for (InetAddress address : ipv6) {
            assertThrows(IOException.class, () -> connect(address, port), "reachable on " + address.getHostAddress());
        }
        connect(InetAddress.getLoopbackAddress(), port);
    }

    @Test
    @Order(3)
    void givenAValidDesktopConfiguration_whenRequestsCarryOtherHostsOrOrigins_thenTheGateAnswersAsDocumented() throws Exception {
        HttpClient client = BackendProcess.client();

        HttpResponse<String> foreignHost = client.send(
                BackendProcess.request(port, "/api/v1/health", token).header("Host", "evil.example").build(),
                HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> appOrigin = client.send(preflight("app://shipcheck"), HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> nullOrigin = client.send(preflight("null"), HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> devOrigin = client.send(preflight("http://localhost:4200"), HttpResponse.BodyHandlers.ofString());

        assertEquals(403, foreignHost.statusCode());
        assertEquals("request.host_not_allowed", JSON.readTree(foreignHost.body()).get("code").asString());
        assertEquals(204, appOrigin.statusCode());
        assertEquals("app://shipcheck", appOrigin.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        assertEquals(403, nullOrigin.statusCode());
        assertTrue(nullOrigin.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
        assertEquals(403, devOrigin.statusCode(), "only the configured origins are allowed");
        assertTrue(devOrigin.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
    }

    /**
     * CP13 on the real log of the desktop profile, run under LC_ALL=C: every line of stdout is one JSON
     * object, the bytes are strict UTF-8 (the additional field of {@link #MARKER} holds non-ASCII text,
     * so a handler that wrote the locale's charset would fail here), there is no ANSI escape, and
     * neither the token nor the database password appears on stdout or stderr.
     */
    @Test
    @Order(4)
    void givenARunningDesktopBackend_whenRequestsWithAndWithoutTokensWereMade_thenTheLogHoldsOneUtf8JsonEventPerLineAndNoSecret()
            throws Exception {
        sendRequestsWithAndWithoutTokens(port, token);

        byte[] stdout = desktop.stdoutBytes();
        byte[] stderr = desktop.stderrBytes();

        String text = strictUtf8(stdout);
        assertFalse(text.isBlank(), "the backend logs");
        assertFalse(text.indexOf('\u001b') >= 0, "no ANSI escape in the log");
        assertFalse(strictUtf8(stderr).indexOf('\u001b') >= 0);
        assertTrue(
                indexOf(stdout, MARKER.getBytes(StandardCharsets.UTF_8)) >= 0,
                "the non-ASCII marker is on stdout as UTF-8 bytes even under LC_ALL=C, the first bytes are: "
                        + new String(stdout, 0, Math.min(stdout.length, 1500), StandardCharsets.ISO_8859_1));
        for (String line : text.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode event = JSON.readTree(line);
            assertTrue(event.isObject(), "one JSON object per line: " + line);
            assertTrue(event.has("message"), "an event has a message: " + line);
            assertEquals(MARKER, event.get("marker").asString(), "the additional field reaches every event: " + line);
        }
        assertNoSecrets("desktop stdout", text, token, password);
        assertNoSecrets("desktop stderr", strictUtf8(stderr), token, password);
    }

    @Test
    @Order(5)
    void givenARunningDesktopBackend_whenItReceivesSigterm_thenItStopsWithinTheGraceAndLogsTheStop() throws Exception {
        desktop.terminate();

        Integer exit = desktop.waitForExit(STOP_GRACE);

        assertNotNull(exit, "the backend must exit within STOP_GRACE_MS of SIGTERM");
        assertTrue(desktop.stdout().contains("stopped in"), "the shutdown ran (exit " + exit + "): " + desktop.stdout() + "\nSTDERR:\n" + desktop.stderr());
        assertThrows(IOException.class, () -> connect(InetAddress.getLoopbackAddress(), port));
        assertNoSecrets("desktop stdout after the stop", desktop.stdout(), token, password);
        assertNoSecrets("desktop stderr after the stop", desktop.stderr(), token, password);
    }

    // ---- the profiles that log text (Docker development and a plain jar run) ----------------------

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"dev", "prod"})
    void givenARunningTextProfile_whenRequestsWithAndWithoutTokensWereMade_thenNeitherTheTokenNorThePasswordIsLogged(
            String profile) throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("prod".equals(profile) ? null : profile);
        int profilePort = Integer.parseInt(env.get(BackendProcess.PORT));
        String profileToken = env.get(BackendProcess.TOKEN);
        String profilePassword = env.get(BackendProcess.PASSWORD);
        assertNotNull(profilePassword, "the test needs QUARKUS_DATASOURCE_PASSWORD");
        assertTrue(profilePassword.length() > 3, "the password is long enough to be searched for");

        try (BackendProcess backend = BackendProcess.start(env)) {
            backend.awaitHealthy(profilePort, profileToken, POLL_LIMIT);
            sendRequestsWithAndWithoutTokens(profilePort, profileToken);
            backend.terminate();
            assertNotNull(backend.waitForExit(STOP_GRACE), "the backend must stop on SIGTERM");

            String stdout = strictUtf8(backend.stdoutBytes());
            String stderr = strictUtf8(backend.stderrBytes());
            assertTrue(stdout.contains("Listening on"), "the log was captured, so the scan is not vacuous: " + stdout);
            assertFalse(stdout.indexOf('\u001b') >= 0, "no ANSI escape in the log");
            assertFalse(stderr.indexOf('\u001b') >= 0);
            assertNoSecrets(profile + " stdout", stdout, profileToken, profilePassword);
            assertNoSecrets(profile + " stderr", stderr, profileToken, profilePassword);
        }
    }

    // ---- the dev profile (Docker development) -----------------------------------------------------

    @Test
    void givenTheDevProfile_whenStandardInputIsClosed_thenTheBackendKeepsRunning() throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("dev");
        int devPort = Integer.parseInt(env.get(BackendProcess.PORT));
        String devToken = env.get(BackendProcess.TOKEN);

        try (BackendProcess dev = BackendProcess.start(env)) {
            dev.closeStdin();
            dev.awaitHealthy(devPort, devToken, POLL_LIMIT);
            Thread.sleep(3_000);

            assertTrue(dev.isAlive(), "end of file on standard input is not a stop request outside the desktop profile");
            dev.awaitHealthy(devPort, devToken, Duration.ofSeconds(10));
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private static void sendRequestsWithAndWithoutTokens(int targetPort, String targetToken) throws Exception {
        HttpClient client = BackendProcess.client();
        client.send(BackendProcess.request(targetPort, "/api/v1/health", null).build(), HttpResponse.BodyHandlers.ofString());
        client.send(
                BackendProcess.request(targetPort, "/api/v1/health", "wrong-" + targetToken).build(),
                HttpResponse.BodyHandlers.ofString());
        client.send(
                BackendProcess.request(targetPort, "/api/v1/nothing", targetToken).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertNoSecrets(String where, String output, String token, String password) {
        assertFalse(output.contains(token), where + ": the session token is never logged");
        assertFalse(output.contains("wrong-" + token), where + ": a rejected token is never logged");
        assertFalse(output.contains(password), where + ": the database password is never logged");
        assertFalse(output.toLowerCase().contains("authorization"), where + ": the Authorization header is never logged");
        assertFalse(output.contains("Bearer"), where + ": no bearer value is logged");
        assertFalse(output.contains(BackendProcess.TOKEN), where + ": the name of the token variable is never logged");
    }

    /**
     * The listening TCP sockets of this network namespace on the given port, as
     * {@code "<file> <little-endian hex address>"}: state 0A of /proc/net/tcp and /proc/net/tcp6.
     */
    private static List<String> listeners(int listeningPort) throws IOException {
        assertTrue(Files.isReadable(Path.of("/proc/net/tcp")), "/proc/net/tcp is readable on Linux");
        List<String> found = new ArrayList<>();
        for (String file : List.of("/proc/net/tcp", "/proc/net/tcp6")) {
            Path path = Path.of(file);
            if (!Files.isReadable(path)) {
                continue; // IPv6 is not available in this namespace: there is no IPv6 socket either
            }
            for (String line : Files.readAllLines(path)) {
                String[] fields = line.trim().split("\\s+");
                if (fields.length > 3 && fields[3].equals("0A")) {
                    String[] local = fields[1].split(":");
                    if (Integer.parseInt(local[1], 16) == listeningPort) {
                        found.add(file + " " + local[0]);
                    }
                }
            }
        }
        return found;
    }

    private HttpRequest preflight(String origin) {
        return BackendProcess.request(port, "/api/v1/settings", null)
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", origin)
                .header("Access-Control-Request-Method", "PATCH")
                .header("Access-Control-Request-Headers", "authorization,content-type")
                .build();
    }

    private static void connect(InetAddress address, int port) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, port), 1_000);
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static String strictUtf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
    }
}
