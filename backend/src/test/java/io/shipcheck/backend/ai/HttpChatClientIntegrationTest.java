package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ai.AiResult.Cause;
import io.shipcheck.backend.ai.AiResult.Status;
import io.shipcheck.backend.support.LogCapture;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The real client against a fake server on the loopback: the wire, and what is refused on it. No other network. */
@Tag("integration")
class HttpChatClientIntegrationTest {

    private static final String KEY = "sk-test-secret-0123456789";
    private static final AiSecret SECRET = AiSecret.of(KEY);
    private static final BooleanSupplier NEVER = () -> false;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<ChatMessage> MESSAGES =
            List.of(new ChatMessage("system", "Be brief."), new ChatMessage("user", "Task:\nExplain.\n"));

    private final List<HttpChatClient> opened = new CopyOnWriteArrayList<>();

    @AfterEach
    void closeTheClients() {
        opened.forEach(HttpChatClient::close);
        opened.clear();
    }

    private HttpChatClient track(HttpChatClient client) {
        opened.add(client);
        return client;
    }

    private static TestAiSettings fast() {
        return TestAiSettings.defaults().withRetryDelay(Duration.ofMillis(10));
    }

    private static HttpChatClient.Pause realPause() {
        return (time, cancelled) -> {
            try {
                Thread.sleep(time.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return cancelled.getAsBoolean();
        };
    }

    private HttpChatClient client(TestAiSettings settings) {
        return track(new HttpChatClient(settings, host -> {
            throw new UnknownHostException("the resolver must not be asked for a loopback host");
        }, realPause(), () -> 0.5));
    }

    private HttpChatClient client(TestAiSettings settings, HttpChatClient.Resolver resolver) {
        return track(new HttpChatClient(settings, resolver, (time, cancelled) -> false, () -> 0.5));
    }

    private static AiResult call(HttpChatClient client, URI base) {
        return client.complete(base, SECRET, "test-model", MESSAGES, NEVER);
    }

    private static void assertResult(Status status, Cause cause, AiResult result) {
        assertEquals(status, result.status(), result.toString());
        assertEquals(cause, result.cause(), result.toString());
        assertNull(result.text());
    }

    private static long millisSince(long start) {
        return Duration.ofNanos(System.nanoTime() - start).toMillis();
    }

    // ---- the request -------------------------------------------------------------------------

    @Test
    void theRequestIsOnePostToChatCompletionsWithTheKeyOnlyInTheAuthorizationHeader() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.ok("The texture is missing."))) {
            AiResult result = call(client(fast()), server.base());
            assertTrue(result.isOk(), result.toString());
            assertEquals("The texture is missing.", result.text());
            assertEquals(1, server.requests.size());
            LoopbackServer.Request request = server.requests.get(0);
            assertEquals("POST", request.method());
            assertEquals("/v1/chat/completions", request.path());
            assertNull(request.query());
            assertEquals(1, request.headers().get("Authorization").size());
            assertEquals("Bearer " + KEY, request.header("Authorization"));
            assertEquals("application/json", request.header("Content-Type"));
            assertEquals("application/json", request.header("Accept"));
            assertEquals("identity", request.header("Accept-Encoding"));
            assertEquals("ShipCheck", request.header("User-Agent"));
            assertNull(request.header("Cookie"));
            assertNull(request.header("Proxy-Authorization"));
            // the key is nowhere else
            assertFalse(request.body().contains(KEY));
            request.headers().forEach((name, values) -> {
                if (!name.equalsIgnoreCase("Authorization")) {
                    values.forEach(value -> assertFalse(value.contains(KEY), name));
                }
            });
            JsonNode body = JSON.readTree(request.body());
            assertEquals("test-model", body.path("model").asString());
            assertEquals(800, body.path("max_tokens").asInt());
            assertTrue(body.path("stream").isBoolean());
            assertFalse(body.path("stream").asBoolean());
            assertEquals(2, body.path("messages").size());
            assertEquals("system", body.path("messages").path(0).path("role").asString());
            assertEquals("Task:\nExplain.\n", body.path("messages").path(1).path("content").asString());
            // no tools, no functions, nothing that lets a model act; exactly model, messages, max_tokens, stream
            assertTrue(body.path("tools").isMissingNode());
            assertTrue(body.path("functions").isMissingNode());
            assertEquals(4, body.size());
        }
    }

    @Test
    void aTrailingSlashOfTheBaseUrlMakesNoDifference() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.ok("x"))) {
            assertTrue(call(client(fast()), URI.create(server.base() + "/")).isOk());
            assertEquals("/v1/chat/completions", server.requests.get(0).path());
        }
    }

    @Test
    void theSchemeAndTheHostOfTheBaseUrlAreReadInLowerCase() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.ok("upper"))) {
            AiResult result = call(client(fast()), URI.create("HTTP://127.0.0.1:" + server.port() + "/v1"));
            assertEquals("upper", result.text());
            assertEquals("/v1/chat/completions", server.requests.get(0).path());
        }
    }

    @Test
    void aRequestOverTheCapIsRefusedBeforeAnythingIsSent() throws Exception {
        try (LoopbackServer server = new LoopbackServer()) {
            AiResult result = call(client(fast().withRequestBytes(100)), server.base());
            assertResult(Status.REFUSED, Cause.REQUEST_TOO_LARGE, result);
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test
    void aRequestThatCannotBeBuiltIsInternal() throws Exception {
        try (LoopbackServer server = new LoopbackServer()) {
            AiResult result = client(fast()).complete(server.base(), SECRET, "m", null, NEVER);
            assertResult(Status.UNAVAILABLE, Cause.INTERNAL, result);
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test
    void aCompletionDeliveredInSmallChunksIsRead() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.chunkedCompletion("A chunked answer with \"quotes\"."))) {
            AiResult result = call(client(fast()), server.base());
            assertEquals("A chunked answer with \"quotes\".", result.text());
        }
    }

    // ---- redirects, cookies, proxies ---------------------------------------------------------

    @Test
    void aRedirectIsRefusedAndTheKeyNeverGoesToTheOtherHost() throws Exception {
        try (LoopbackServer elsewhere = new LoopbackServer().then(LoopbackServer.ok("stolen"));
                LoopbackServer server = new LoopbackServer()) {
            for (int status : new int[] {301, 302, 303, 307, 308}) {
                server.then(LoopbackServer.redirect(status, "http://127.0.0.1:" + elsewhere.port() + "/v1/chat/completions"));
                AiResult result = call(client(fast()), server.base());
                assertResult(Status.REFUSED, Cause.REDIRECT, result);
            }
            assertEquals(5, server.requests.size());
            assertTrue(elsewhere.requests.isEmpty(), "the redirect target received a request");
        }
    }

    @Test
    void aCookieOfTheServerIsNeverSentBack() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(
                LoopbackServer.withHeader(429, "application/json", "Set-Cookie", "sid=abc; Path=/", "{}"), LoopbackServer.ok("again"))) {
            assertEquals("again", call(client(fast()), server.base()).text());
            assertEquals(2, server.requests.size());
            assertNull(server.requests.get(1).header("Cookie"));
        }
    }

    @Test
    void theSystemProxyIsNeverUsed() throws Exception {
        List<URI> asked = new CopyOnWriteArrayList<>();
        ProxySelector before = ProxySelector.getDefault();
        try (LoopbackServer proxy = new LoopbackServer();
                LoopbackServer target = new LoopbackServer().then(LoopbackServer.ok("direct"))) {
            ProxySelector.setDefault(new ProxySelector() {
                @Override
                public List<Proxy> select(URI uri) {
                    asked.add(uri);
                    return List.of(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", proxy.port())));
                }

                @Override
                public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {}
            });
            assertEquals("direct", call(client(fast()), target.base()).text());
            assertEquals(1, target.requests.size());
            assertTrue(proxy.requests.isEmpty(), "the key went to the proxy");
            assertTrue(asked.isEmpty(), "the default proxy selector was consulted");
        } finally {
            ProxySelector.setDefault(before);
        }
    }

    // ---- statuses and retry ------------------------------------------------------------------

    @Test
    void aClientErrorIsRefusedWithoutRetry() throws Exception {
        for (int status : new int[] {400, 401, 403, 404, 422}) {
            try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(status, "{\"error\":\"" + KEY + "\"}"))) {
                assertResult(Status.REFUSED, Cause.HTTP_CLIENT_ERROR, call(client(fast()), server.base()));
                assertEquals(1, server.requests.size(), "status " + status);
            }
        }
    }

    @Test
    void aRateLimitedAnswerIsRetriedOnceAndThenSucceeds() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(429, "{}"), LoopbackServer.ok("second try"))) {
            AiResult result = call(client(fast()), server.base());
            assertEquals("second try", result.text());
            assertEquals(2, server.requests.size());
        }
    }

    @Test
    void aServerErrorIsRetriedOnceAndThenSucceeds() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(503, "oops"), LoopbackServer.ok("second try"))) {
            assertEquals("second try", call(client(fast()), server.base()).text());
            assertEquals(2, server.requests.size());
        }
    }

    @Test
    void thereIsNeverMoreThanOneRetry() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(429, "{}"))) {
            assertResult(Status.UNAVAILABLE, Cause.RATE_LIMITED, call(client(fast()), server.base()));
            assertEquals(2, server.requests.size());
        }
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(500, "{}"))) {
            assertResult(Status.UNAVAILABLE, Cause.HTTP_SERVER_ERROR, call(client(fast()), server.base()));
            assertEquals(2, server.requests.size());
        }
    }

    @Test
    void aRetryThatDoesNotFitInTheBudgetIsNotMade() throws Exception {
        TestAiSettings settings = fast().withRetryDelay(Duration.ofSeconds(30)).withTimeouts(Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(5));
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(429, "{}"))) {
            long start = System.nanoTime();
            assertResult(Status.UNAVAILABLE, Cause.RATE_LIMITED, call(client(settings), server.base()));
            assertEquals(1, server.requests.size());
            assertTrue(millisSince(start) < 4000);
        }
    }

    @Test
    void theRetryPauseHasJitterAroundTheConfiguredDelay() throws Exception {
        List<Duration> pauses = new ArrayList<>();
        for (double jitter : new double[] {0.0, 1.0}) {
            HttpChatClient client = track(new HttpChatClient(fast().withRetryDelay(Duration.ofMillis(100)), host -> new InetAddress[0], (time, cancelled) -> {
                pauses.add(time);
                return false;
            }, () -> jitter));
            try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(429, "{}"), LoopbackServer.ok("ok"))) {
                assertTrue(call(client, server.base()).isOk());
            }
        }
        assertEquals(List.of(Duration.ofMillis(50), Duration.ofMillis(150)), pauses);
    }

    @Test
    void aCancelDuringTheRetryPauseEndsTheCall() throws Exception {
        HttpChatClient client = track(new HttpChatClient(fast(), host -> new InetAddress[0], (time, cancelled) -> true, () -> 0.5));
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(503, "{}"))) {
            assertResult(Status.UNAVAILABLE, Cause.CANCELLED, call(client, server.base()));
            assertEquals(1, server.requests.size());
        }
    }

    @Test
    void theRealPauseEndsWhenTheCallerGivesUp() {
        AtomicBoolean cancelled = new AtomicBoolean();
        Thread canceller = new Thread(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {
                // the test ends
            }
            cancelled.set(true);
        });
        canceller.start();
        // the pause before the retry is 5 to 15 seconds here, and the caller gives up after 100 ms
        HttpChatClient client = track(new HttpChatClient(fast().withRetryDelay(Duration.ofSeconds(10))));
        long start = System.nanoTime();
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(503, "{}"))) {
            AiResult result = client.complete(server.base(), SECRET, "m", MESSAGES, cancelled::get);
            assertResult(Status.UNAVAILABLE, Cause.CANCELLED, result);
            assertEquals(1, server.requests.size());
            assertTrue(millisSince(start) < 4000, "the pause was not cut short");
        }
    }

    @Test
    void theRealPauseIsCutShortByAnInterruptAndKeepsTheFlag() {
        Thread.currentThread().interrupt();
        try {
            assertTrue(HttpChatClient.sleep(Duration.ofSeconds(5), NEVER));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertFalse(HttpChatClient.sleep(Duration.ofMillis(20), NEVER));
        assertTrue(HttpChatClient.sleep(Duration.ofSeconds(5), () -> true));
    }

    // ---- time --------------------------------------------------------------------------------

    @Test
    void aServerThatIsSlowToAnswerIsATimeout() throws Exception {
        TestAiSettings settings = fast().withTimeouts(Duration.ofSeconds(2), Duration.ofMillis(300), Duration.ofSeconds(20));
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.slowHeaders(4000))) {
            long start = System.nanoTime();
            assertResult(Status.TIMEOUT, Cause.READ_TIMEOUT, call(client(settings), server.base()));
            assertTrue(millisSince(start) < 3500);
        }
    }

    @Test
    void aBodyThatNeverEndsHitsTheTotalTimeout() throws Exception {
        TestAiSettings settings = fast().withTimeouts(Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofMillis(800));
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.drip(50, 400))) {
            long start = System.nanoTime();
            assertResult(Status.TIMEOUT, Cause.TOTAL_TIMEOUT, call(client(settings), server.base()));
            assertTrue(millisSince(start) < 4000);
        }
    }

    @Test
    void aTotalBudgetThatIsGoneBeforeTheCallIsATimeout() throws Exception {
        TestAiSettings settings = fast().withTimeouts(Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ZERO);
        try (LoopbackServer server = new LoopbackServer()) {
            assertResult(Status.TIMEOUT, Cause.TOTAL_TIMEOUT, call(client(settings), server.base()));
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test
    void aCallThatTheCallerAbandonsEndsInSeconds() throws Exception {
        AtomicInteger polls = new AtomicInteger();
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.slowHeaders(8000))) {
            long start = System.nanoTime();
            // the caller gives up at the seventh look, which is after about 300 ms (the call looks every 50 ms)
            AiResult result = client(fast()).complete(server.base(), SECRET, "m", MESSAGES, () -> polls.incrementAndGet() > 6);
            assertResult(Status.UNAVAILABLE, Cause.CANCELLED, result);
            assertTrue(millisSince(start) < 4000);
        }
    }

    @Test
    void aThreadThatIsInterruptedEndsTheCallAndKeepsTheFlag() throws Exception {
        AtomicReference<AiResult> result = new AtomicReference<>();
        AtomicBoolean flag = new AtomicBoolean();
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.slowHeaders(8000))) {
            HttpChatClient client = client(fast());
            Thread caller = new Thread(() -> {
                result.set(client.complete(server.base(), SECRET, "m", MESSAGES, NEVER));
                flag.set(Thread.currentThread().isInterrupted());
            });
            caller.start();
            Thread.sleep(300);
            caller.interrupt();
            caller.join(5000);
            assertFalse(caller.isAlive());
            assertResult(Status.UNAVAILABLE, Cause.CANCELLED, result.get());
            assertTrue(flag.get());
        }
    }

    @Test
    void aConnectionToNothingIsANetworkFailure() throws Exception {
        URI closed;
        try (LoopbackServer server = new LoopbackServer()) {
            closed = server.base();
        }
        AiResult result = call(client(fast()), closed);
        assertEquals(Status.UNAVAILABLE, result.status());
        assertTrue(result.cause() == Cause.NETWORK || result.cause() == Cause.CONNECT_TIMEOUT, result.toString());
    }

    @Test
    void theKindOfATransferFailureIsTold() {
        assertResult(Status.TIMEOUT, Cause.CONNECT_TIMEOUT, HttpChatClient.classify(new HttpConnectTimeoutException("x"), false));
        assertResult(Status.TIMEOUT, Cause.CONNECT_TIMEOUT, HttpChatClient.classify(new CompletionException(new HttpConnectTimeoutException("x")), true));
        assertResult(Status.TIMEOUT, Cause.READ_TIMEOUT, HttpChatClient.classify(new HttpTimeoutException("x"), false));
        assertResult(Status.TIMEOUT, Cause.TOTAL_TIMEOUT, HttpChatClient.classify(new HttpTimeoutException("x"), true));
        assertResult(Status.UNAVAILABLE, Cause.NETWORK, HttpChatClient.classify(new IOException("x"), false));
        assertResult(Status.UNAVAILABLE, Cause.NETWORK, HttpChatClient.classify(new CompletionException(new IOException("x")), false));
        assertResult(Status.UNAVAILABLE, Cause.INTERNAL, HttpChatClient.classify(new IllegalStateException("x"), false));
        assertResult(Status.UNAVAILABLE, Cause.INTERNAL, HttpChatClient.classify(new CompletionException("x", null), false));
    }

    // ---- the answer --------------------------------------------------------------------------

    @Test
    void anAnswerLongerThanTheCapIsRefusedWhetherAnnouncedOrNot() throws Exception {
        TestAiSettings settings = fast().withResponseBytes(1024);
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(200, completionOf(5000)))) {
            assertResult(Status.UNAVAILABLE, Cause.RESPONSE_TOO_LARGE, call(client(settings), server.base()));
        }
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.chunked(1_000_000))) {
            assertResult(Status.UNAVAILABLE, Cause.RESPONSE_TOO_LARGE, call(client(settings), server.base()));
        }
    }

    @Test
    void anAnswerExactlyAtTheCapIsRead() throws Exception {
        String body = LoopbackServer.completion("fits");
        TestAiSettings settings = fast().withResponseBytes(body.length());
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(200, body))) {
            assertEquals("fits", call(client(settings), server.base()).text());
        }
    }

    private static String completionOf(int characters) {
        return LoopbackServer.completion("x".repeat(characters));
    }

    @Test
    void aContentTypeThatIsNotJsonIsRefused() throws Exception {
        for (String type : new String[] {"text/html", "text/plain", "application/xml", "application/jsonp", ""}) {
            try (LoopbackServer server = new LoopbackServer().then(
                    LoopbackServer.withHeader(200, type.isEmpty() ? null : type, null, null, LoopbackServer.completion("x")))) {
                assertResult(Status.UNAVAILABLE, Cause.BAD_CONTENT_TYPE, call(client(fast()), server.base()));
            }
        }
        try (LoopbackServer server = new LoopbackServer().then(
                LoopbackServer.withHeader(200, "Application/JSON; charset=UTF-8", null, null, LoopbackServer.completion("fine")))) {
            assertEquals("fine", call(client(fast()), server.base()).text());
        }
    }

    @Test
    void aCompressedAnswerIsRefusedAsACourtesy() throws Exception {
        for (String encoding : new String[] {"gzip", "br", "deflate", "zstd"}) {
            try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.withHeader(
                    200, "application/json", "Content-Encoding", encoding, LoopbackServer.completion("x")))) {
                assertResult(Status.UNAVAILABLE, Cause.BAD_ENCODING, call(client(fast()), server.base()));
            }
        }
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.withHeader(
                200, "application/json", "Content-Encoding", "identity", LoopbackServer.completion("plain")))) {
            assertEquals("plain", call(client(fast()), server.base()).text());
        }
    }

    @Test
    void anAnswerThatIsNotAUsableCompletionIsBadJson() throws Exception {
        String deep = "[".repeat(200) + "]".repeat(200);
        for (String body : new String[] {
            "not json", "", "[]", "{}", "{\"choices\":[]}", "{\"choices\":[{}]}", "{\"choices\":[{\"message\":{}}]}",
            "{\"choices\":[{\"message\":{\"content\":null}}]}", "{\"choices\":[{\"message\":{\"content\":42}}]}",
            "{\"choices\":[{\"message\":{\"content\":[\"a\"]}}]}", "{\"choices\":{\"message\":{\"content\":\"x\"}}}",
            "{\"choices\":[{\"message\":{\"content\":\"x\"}}", deep, "{\"a\":" + deep + "}"
        }) {
            try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(200, body))) {
                AiResult result = call(client(fast()), server.base());
                assertResult(Status.UNAVAILABLE, Cause.BAD_JSON, result);
            }
        }
    }

    @Test
    void aNumberOrStringBeyondTheLimitsIsBadJson() throws Exception {
        String longNumber = "1".repeat(100);
        try (LoopbackServer server = new LoopbackServer().then(
                LoopbackServer.json(200, "{\"n\":" + longNumber + ",\"choices\":[{\"message\":{\"content\":\"x\"}}]}"))) {
            assertResult(Status.UNAVAILABLE, Cause.BAD_JSON, call(client(fast()), server.base()));
        }
    }

    @Test
    void anAnswerWithExtraFieldsIsReadForTheFirstChoiceOnly() throws Exception {
        String body = "{\"id\":\"x\",\"usage\":{\"total_tokens\":3},\"choices\":[{\"message\":{\"role\":\"assistant\","
                + "\"content\":\"first\",\"tool_calls\":[{\"function\":{\"name\":\"run\"}}]}},{\"message\":{\"content\":\"second\"}}]}";
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(200, body))) {
            assertEquals("first", call(client(fast()), server.base()).text());
        }
    }

    @Test
    void anUnexpectedStatusIsAFailureOfTheNetwork() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(204, ""))) {
            AiResult result = call(client(fast()), server.base());
            assertEquals(Status.UNAVAILABLE, result.status());
        }
    }

    // ---- a body that is not a completion is not drained --------------------------------------

    @Test
    void anEndlessBodyOfAnErrorAnswerCostsNothing() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.endless(503, "application/json", null, null))) {
            long start = System.nanoTime();
            assertResult(Status.UNAVAILABLE, Cause.HTTP_SERVER_ERROR, call(client(fast()), server.base()));
            assertEquals(2, server.requests.size(), "the retry of a 5xx");
            assertTrue(millisSince(start) < 10_000, "the body was drained");
        }
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.endless(404, "text/html", null, null))) {
            long start = System.nanoTime();
            assertResult(Status.REFUSED, Cause.HTTP_CLIENT_ERROR, call(client(fast()), server.base()));
            assertTrue(millisSince(start) < 10_000, "the body was drained");
        }
    }

    @Test
    void anEndlessBodyOfARedirectCostsNothing() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.endless(307, "text/html", "Location", "http://127.0.0.1:1/x"))) {
            long start = System.nanoTime();
            assertResult(Status.REFUSED, Cause.REDIRECT, call(client(fast()), server.base()));
            assertEquals(1, server.requests.size());
            assertTrue(millisSince(start) < 10_000, "the body was drained");
        }
    }

    @Test
    void anEndlessBodyThatIsNotJsonOrIsCompressedCostsNothing() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.endless(200, "text/html", null, null))) {
            long start = System.nanoTime();
            assertResult(Status.UNAVAILABLE, Cause.BAD_CONTENT_TYPE, call(client(fast()), server.base()));
            assertTrue(millisSince(start) < 10_000, "the body was drained");
        }
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.endless(200, "application/json", "Content-Encoding", "gzip"))) {
            long start = System.nanoTime();
            assertResult(Status.UNAVAILABLE, Cause.BAD_ENCODING, call(client(fast()), server.base()));
            assertTrue(millisSince(start) < 10_000, "the body was drained");
        }
    }

    @Test
    void anEndlessJsonBodyStopsAtTheCap() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.endless(200, "application/json", null, null))) {
            long start = System.nanoTime();
            // the body never ends: only the cap of 100 bytes (about a second at 10 ms per byte) ends the call
            AiResult result = call(client(fast().withResponseBytes(100)), server.base());
            assertEquals(Status.UNAVAILABLE, result.status());
            assertTrue(millisSince(start) < 10_000);
        }
    }

    // ---- what the remote says is never echoed ------------------------------------------------

    @Test
    void whatTheRemoteSaysIsNotInTheResultOrTheLog() throws Exception {
        String echoed = "{\"error\":{\"message\":\"Incorrect API key provided: " + KEY + " REMOTE-TEXT-7f3a\"}}";
        for (int status : new int[] {400, 401, 429, 500}) {
            try (LogCapture log = new LogCapture();
                    LoopbackServer server = new LoopbackServer().then(LoopbackServer.json(status, echoed))) {
                AiResult result = call(client(fast()), server.base());
                assertFalse(result.toString().contains("REMOTE-TEXT"));
                assertFalse(result.toString().contains(KEY));
                assertFalse(log.contains("REMOTE-TEXT"), "status " + status);
                assertFalse(log.contains(KEY), "status " + status);
                assertFalse(log.contains("127.0.0.1"), "status " + status);
            }
        }
    }

    @Test
    void theKeyAndTheAnswerAreNotInTheLogOfASuccessfulCall() throws Exception {
        try (LogCapture log = new LogCapture();
                LoopbackServer server = new LoopbackServer().then(LoopbackServer.ok("an answer with REMOTE-TEXT-9"))) {
            assertTrue(call(client(fast()), server.base()).isOk());
            assertFalse(log.contains(KEY));
            assertFalse(log.contains("REMOTE-TEXT"));
        }
    }

    // ---- the host ----------------------------------------------------------------------------

    private static InetAddress ip(int a, int b, int c, int d) throws UnknownHostException {
        return InetAddress.getByAddress(new byte[] {(byte) a, (byte) b, (byte) c, (byte) d});
    }

    @Test
    void aHostThatResolvesToAMetadataAddressIsRefusedAndNeverConnected() throws Exception {
        List<String> asked = new ArrayList<>();
        HttpChatClient client = client(fast(), host -> {
            asked.add(host);
            return new InetAddress[] {ip(8, 8, 8, 8), ip(169, 254, 169, 254)};
        });
        AiResult result = client.complete(URI.create("https://models.example.test/v1"), SECRET, "m", MESSAGES, NEVER);
        assertResult(Status.REFUSED, Cause.URL_UNSAFE, result);
        assertEquals(List.of("models.example.test"), asked);
    }

    @Test
    void anUppercaseSchemeAndHostAreLookedUpInLowerCase() throws Exception {
        List<String> asked = new ArrayList<>();
        HttpChatClient client = client(fast(), host -> {
            asked.add(host);
            return new InetAddress[] {ip(169, 254, 169, 254)};
        });
        AiResult result = client.complete(URI.create("HTTPS://MODELS.Example.TEST/v1"), SECRET, "m", MESSAGES, NEVER);
        assertResult(Status.REFUSED, Cause.URL_UNSAFE, result);
        assertEquals(List.of("models.example.test"), asked);
    }

    @Test
    void theOtherMetadataAddressesAreRefusedWhenAHostResolvesToThem() throws Exception {
        for (InetAddress address : new InetAddress[] {
            ip(100, 100, 100, 200), ip(168, 63, 129, 16), ip(0, 1, 2, 3), InetAddress.getByName("fd00:ec2::254")
        }) {
            HttpChatClient client = client(fast(), host -> new InetAddress[] {address});
            assertResult(
                    Status.REFUSED,
                    Cause.URL_UNSAFE,
                    client.complete(URI.create("https://models.example.test/v1"), SECRET, "m", MESSAGES, NEVER));
        }
    }

    @Test
    void aHostThatDoesNotResolveIsUnavailable() {
        HttpChatClient client = client(fast(), host -> {
            throw new UnknownHostException(host);
        });
        assertResult(Status.UNAVAILABLE, Cause.DNS, client.complete(URI.create("https://models.example.test/v1"), SECRET, "m", MESSAGES, NEVER));
        HttpChatClient empty = client(fast(), host -> new InetAddress[0]);
        assertResult(Status.UNAVAILABLE, Cause.DNS, empty.complete(URI.create("https://models.example.test/v1"), SECRET, "m", MESSAGES, NEVER));
        HttpChatClient broken = client(fast(), host -> {
            throw new SecurityException("no");
        });
        assertResult(Status.UNAVAILABLE, Cause.DNS, broken.complete(URI.create("https://models.example.test/v1"), SECRET, "m", MESSAGES, NEVER));
    }

    @Test
    void anIpv6LiteralIsHandedToTheResolverWithoutBrackets() throws Exception {
        List<String> asked = new ArrayList<>();
        HttpChatClient client = client(fast(), host -> {
            asked.add(host);
            return new InetAddress[] {InetAddress.getByName("fe80::1")};
        });
        AiResult result = client.complete(URI.create("https://[fe80::1]/v1"), SECRET, "m", MESSAGES, NEVER);
        assertResult(Status.REFUSED, Cause.URL_UNSAFE, result);
        assertEquals(List.of("fe80::1"), asked);
    }

    @Test
    void aHostThatResolvesToAnAcceptableAddressIsCalled() throws Exception {
        // 127.0.0.2 is not spelled as a loopback host, so it goes through the resolver, and the server is there
        try (LoopbackServer server = new LoopbackServer(InetAddress.getByName("127.0.0.2")).then(LoopbackServer.ok("resolved"))) {
            AtomicInteger asked = new AtomicInteger();
            HttpChatClient client = client(fast(), host -> {
                asked.incrementAndGet();
                return InetAddress.getAllByName(host);
            });
            AiResult result = client.complete(URI.create("http://127.0.0.2:" + server.port() + "/v1"), SECRET, "m", MESSAGES, NEVER);
            assertEquals("resolved", result.text());
            assertEquals(1, asked.get());
        }
    }

    @Test
    void theNameLocalhostMustResolveToLoopbackOnly() throws Exception {
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.ok("local"))) {
            URI base = URI.create("http://localhost:" + server.port() + "/v1");
            AiResult refused = client(fast(), host -> new InetAddress[] {ip(10, 0, 0, 5)}).complete(base, SECRET, "m", MESSAGES, NEVER);
            assertResult(Status.REFUSED, Cause.URL_UNSAFE, refused);
            AiResult mixed = client(fast(), host -> new InetAddress[] {ip(127, 0, 0, 1), ip(10, 0, 0, 5)}).complete(base, SECRET, "m", MESSAGES, NEVER);
            assertResult(Status.REFUSED, Cause.URL_UNSAFE, mixed);
            assertTrue(server.requests.isEmpty());
            AiResult fine = client(fast(), host -> new InetAddress[] {ip(127, 0, 0, 1)}).complete(base, SECRET, "m", MESSAGES, NEVER);
            assertEquals("local", fine.text());
        }
    }

    @Test
    void aLookupThatBlocksIsBoundByTheCancellationOfTheCaller() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger polls = new AtomicInteger();
        HttpChatClient client = client(fast(), host -> {
            try {
                release.await();
            } catch (InterruptedException ignored) {
                // abandoned
            }
            return new InetAddress[] {ip(8, 8, 8, 8)};
        });
        try {
            long start = System.nanoTime();
            AiResult result = client.complete(URI.create("https://models.example.test/v1"), SECRET, "m", MESSAGES, () -> polls.incrementAndGet() > 4);
            assertResult(Status.UNAVAILABLE, Cause.CANCELLED, result);
            assertTrue(millisSince(start) < 4000);
        } finally {
            release.countDown();
        }
    }

    @Test
    void aLookupThatBlocksIsBoundByTheTotalTimeout() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpChatClient client = client(fast().withTimeouts(Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofMillis(400)), host -> {
            try {
                release.await();
            } catch (InterruptedException ignored) {
                // abandoned
            }
            return new InetAddress[] {ip(8, 8, 8, 8)};
        });
        try {
            long start = System.nanoTime();
            AiResult result = client.complete(URI.create("https://models.example.test/v1"), SECRET, "m", MESSAGES, NEVER);
            assertResult(Status.TIMEOUT, Cause.TOTAL_TIMEOUT, result);
            assertTrue(millisSince(start) < 4000);
        } finally {
            release.countDown();
        }
    }

    @Test
    void theClientHasTheJdkResolverByDefaultAndCloses() throws Exception {
        HttpChatClient client = track(new HttpChatClient(fast()));
        try (LoopbackServer server = new LoopbackServer().then(LoopbackServer.ok("default"))) {
            assertEquals("default", call(client, server.base()).text());
        }
    }
}
