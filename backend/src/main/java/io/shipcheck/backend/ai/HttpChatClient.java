package io.shipcheck.backend.ai;

import io.shipcheck.backend.ai.AiResult.Cause;
import io.shipcheck.backend.ai.AiResult.Status;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The OpenAI-compatible chat completions call over the JDK HTTP client: {@code POST <base>/chat/completions}, a JSON
 * body with the model, the messages, {@code max_tokens} and {@code "stream": false}, and the key in the
 * {@code Authorization} header and nowhere else.
 *
 * <p>The JDK client and not a Quarkus REST client: it adds no dependency, and what this call needs is exactly what it
 * gives and a generated client hides: redirects are never followed (a redirect would carry the key to another host),
 * the answer body is read by a subscriber that stops at a byte cap, the request and the whole call have their own
 * deadlines and the call can be abandoned from outside. The user's endpoint is configuration, not an interface to
 * generate a client from.
 *
 * <p>What it never does: follow a redirect, send a cookie, go through a proxy (the client is built with no proxy, so
 * a proxy that the JVM is told to use never sees the key; proxies are not supported), read more than
 * {@code maxResponseBytes} of an answer, wait longer than {@code totalTimeout} (the lookup of the host name and the
 * request are both bound by it and by the cancellation of the caller), retry more than once (a 429 or a 5xx answer,
 * after a jittered pause that fits in the budget), keep or put the text of a remote answer that is not a completion
 * in a result, a log line or an exception, or log the key, the URL or the body. The body of any answer that is not
 * a usable 2xx is not retained: the subscriber cancels the transfer at once, so an endless body costs nothing.
 *
 * <p>{@code Accept-Encoding: identity} is sent and a {@code Content-Encoding} other than identity is refused, as a
 * courtesy to the user whose server is misconfigured: it is not a defence, the cap counts the bytes that come over the
 * wire, and a lie about the encoding gives a body that is not JSON.
 *
 * <p>A thread that is in a lookup of a host name when the call ends is not interrupted (a lookup cannot be): it is
 * abandoned and ends when the resolver returns. The result of an abandoned lookup is dropped.
 *
 * <p>{@link #complete} answers with an {@link AiResult} for every failure it knows. Called directly, it can still
 * throw a {@code RuntimeException} for what it did not foresee ({@link AiAnalysisService} catches those).
 */
@ApplicationScoped
public class HttpChatClient implements ChatClient, AutoCloseable {

    /** The retry jitter: not a secret, but a strong generator costs nothing here and keeps the retries of two runs apart. */
    private static final java.security.SecureRandom JITTER = new java.security.SecureRandom();

    /** Resolution of a host name, as a seam for the tests. */
    @FunctionalInterface
    interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    /** A pause that ends early when the caller gives up; true when it did. */
    @FunctionalInterface
    interface Pause {
        boolean pause(Duration time, BooleanSupplier cancelled);
    }

    /** The call ends here with this result. */
    private static final class Ended extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final transient AiResult result;

        Ended(Status status, Cause cause) {
            super(null, null, false, false);
            this.result = AiResult.of(status, cause);
        }
    }

    private static final long SLICE_NANOS = Duration.ofMillis(50).toNanos();
    private static final JsonMapper REQUEST_JSON = JsonMapper.builder().build();

    private final AiSettings settings;
    private final Resolver resolver;
    private final Pause pause;
    private final DoubleSupplier jitter;
    private final HttpClient http;
    private final ExecutorService lookups = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "shipcheck-ai-lookup");
        thread.setDaemon(true);
        return thread;
    });
    private final JsonMapper responseJson;

    @Inject
    public HttpChatClient(AiSettings settings) {
        this(settings, InetAddress::getAllByName, HttpChatClient::sleep, JITTER::nextDouble);
    }

    HttpChatClient(AiSettings settings, Resolver resolver, Pause pause, DoubleSupplier jitter) {
        this.settings = settings;
        this.resolver = resolver;
        this.pause = pause;
        this.jitter = jitter;
        // HTTP/1.1 only, never a redirect, no cookie handler, no authenticator and no proxy at all
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(ProxySelector.of(null))
                .connectTimeout(settings.connectTimeout())
                .build();
        this.responseJson = JsonMapper.builder(JsonFactory.builder()
                        .streamReadConstraints(StreamReadConstraints.builder()
                                .maxNestingDepth(16)
                                .maxStringLength(settings.maxResponseBytes())
                                .maxNumberLength(40)
                                .maxDocumentLength(settings.maxResponseBytes())
                                .build())
                        .build())
                .build();
    }

    @PreDestroy
    @Override
    public void close() {
        http.shutdownNow();
        lookups.shutdownNow();
    }

    // ---- the call ----------------------------------------------------------------------------

    @Override
    public AiResult complete(URI baseUrl, AiSecret key, String model, List<ChatMessage> messages, BooleanSupplier cancelled) {
        long deadline = System.nanoTime() + settings.totalTimeout().toNanos();
        byte[] body;
        try {
            body = requestBody(model, messages);
        } catch (RuntimeException e) {
            return AiResult.of(Status.UNAVAILABLE, Cause.INTERNAL);
        }
        if (body.length > settings.maxRequestBytes()) {
            return AiResult.of(Status.REFUSED, Cause.REQUEST_TOO_LARGE);
        }
        try {
            checkHost(baseUrl, deadline, cancelled);
            URI endpoint = AiBaseUrl.endpoint(baseUrl);
            for (int attempt = 0; ; attempt++) {
                if (deadline - System.nanoTime() <= 0) {
                    return AiResult.of(Status.TIMEOUT, Cause.TOTAL_TIMEOUT);
                }
                Attempt result = attempt(endpoint, key, body, deadline, cancelled);
                if (!result.retryable() || attempt >= 1) {
                    return result.result();
                }
                long delay = (long) (settings.retryDelay().toNanos() * (0.5 + jitter.getAsDouble()));
                if (delay >= deadline - System.nanoTime()) {
                    return result.result();
                }
                if (pause.pause(Duration.ofNanos(delay), cancelled)) {
                    return AiResult.of(Status.UNAVAILABLE, Cause.CANCELLED);
                }
            }
        } catch (Ended ended) {
            return ended.result;
        }
    }

    /** The request body: exactly the model, the messages, {@code max_tokens} and {@code stream}. */
    byte[] requestBody(String model, List<ChatMessage> messages) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put(
                "messages",
                messages.stream()
                        .map(message -> {
                            Map<String, String> entry = new LinkedHashMap<>();
                            entry.put("role", message.role());
                            entry.put("content", message.content());
                            return entry;
                        })
                        .toList());
        request.put("max_tokens", settings.maxTokens());
        request.put("stream", false);
        return REQUEST_JSON.writeValueAsBytes(request);
    }

    /**
     * The endpoint is the one of the user, and trusted; what is refused is a place where only a metadata service
     * lives. A host that is not spelled {@code 127.0.0.1} or {@code [::1]} is looked up (in the deadline and the
     * cancellation of the call) and every address must be acceptable; for the name {@code localhost} every address must
     * be a loopback one, which keeps the plain-http exception of {@link AiBaseUrl} safe. This is a check at one moment: a
     * name that gives another address when the connection is made (DNS rebinding) is not defended.
     */
    private void checkHost(URI base, long deadline, BooleanSupplier cancelled) {
        String host = base.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("127.0.0.1") || host.equals("[::1]")) {
            return;
        }
        String bare = host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
        CompletableFuture<InetAddress[]> lookup = CompletableFuture.supplyAsync(
                () -> {
                    try {
                        return resolver.resolve(bare);
                    } catch (UnknownHostException e) {
                        throw new CompletionException(e);
                    }
                },
                lookups);
        InetAddress[] addresses;
        try {
            addresses = await(lookup, deadline, cancelled);
        } catch (ExecutionException failed) {
            throw new Ended(Status.UNAVAILABLE, Cause.DNS);
        }
        if (addresses == null || addresses.length == 0) {
            throw new Ended(Status.UNAVAILABLE, Cause.DNS);
        }
        boolean localhost = AiBaseUrl.isLocalhostName(host);
        for (InetAddress address : addresses) {
            if (AiBaseUrl.isUnsafe(address) || (localhost && !address.isLoopbackAddress())) {
                throw new Ended(Status.REFUSED, Cause.URL_UNSAFE);
            }
        }
    }

    /**
     * Waits for a future in slices of 50 ms, looking at the caller and the clock between them: the one place where the
     * total timeout and the cancellation bind a lookup, a request and the reading of its body alike. Ends the call
     * with {@link Ended} when the caller gives up, when the deadline passes or when this thread is interrupted.
     */
    private <T> T await(CompletableFuture<T> future, long deadline, BooleanSupplier cancelled) throws ExecutionException {
        try {
            while (true) {
                if (cancelled.getAsBoolean()) {
                    future.cancel(true);
                    throw new Ended(Status.UNAVAILABLE, Cause.CANCELLED);
                }
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    future.cancel(true);
                    throw new Ended(Status.TIMEOUT, Cause.TOTAL_TIMEOUT);
                }
                try {
                    return future.get(Math.min(left, SLICE_NANOS), TimeUnit.NANOSECONDS);
                } catch (TimeoutException slice) {
                    // not yet: look at the caller and the clock again
                }
            }
        } catch (CancellationException cancelledByOthers) {
            throw new Ended(Status.UNAVAILABLE, Cause.CANCELLED);
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new Ended(Status.UNAVAILABLE, Cause.CANCELLED);
        }
    }

    private record Attempt(AiResult result, boolean retryable) {}

    private Attempt attempt(URI endpoint, AiSecret key, byte[] body, long deadline, BooleanSupplier cancelled) {
        long remaining = deadline - System.nanoTime();
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofNanos(Math.min(settings.readTimeout().toNanos(), remaining)))
                .header("Authorization", "Bearer " + key.reveal())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Accept-Encoding", "identity")
                .header("User-Agent", "ShipCheck")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        CompletableFuture<HttpResponse<Captured>> future = http.sendAsync(request, this::handle);
        try {
            return evaluate(await(future, deadline, cancelled));
        } catch (ExecutionException failed) {
            return new Attempt(classify(failed.getCause(), System.nanoTime() - deadline >= 0), false);
        }
    }

    /** What a failure of the transfer is: a timeout of the connection, of the headers or of the whole call, the network, a defect. */
    static AiResult classify(Throwable thrown, boolean pastDeadline) {
        Throwable cause = thrown instanceof CompletionException && thrown.getCause() != null ? thrown.getCause() : thrown;
        if (cause instanceof ResponseTooLarge) {
            return AiResult.of(Status.UNAVAILABLE, Cause.RESPONSE_TOO_LARGE);
        }
        if (cause instanceof HttpConnectTimeoutException) {
            return AiResult.of(Status.TIMEOUT, Cause.CONNECT_TIMEOUT);
        }
        if (cause instanceof HttpTimeoutException) {
            return AiResult.of(Status.TIMEOUT, pastDeadline ? Cause.TOTAL_TIMEOUT : Cause.READ_TIMEOUT);
        }
        if (cause instanceof IOException) {
            return AiResult.of(Status.UNAVAILABLE, Cause.NETWORK);
        }
        return AiResult.of(Status.UNAVAILABLE, Cause.INTERNAL);
    }

    private Attempt evaluate(HttpResponse<Captured> response) {
        int status = response.statusCode();
        if (status >= 300 && status < 400) {
            // never followed: the key stays with the host that the user named
            return final_(Status.REFUSED, Cause.REDIRECT);
        }
        if (status == 429) {
            return new Attempt(AiResult.of(Status.UNAVAILABLE, Cause.RATE_LIMITED), true);
        }
        if (status >= 500 && status < 600) {
            return new Attempt(AiResult.of(Status.UNAVAILABLE, Cause.HTTP_SERVER_ERROR), true);
        }
        if (status >= 400 && status < 500) {
            return final_(Status.REFUSED, Cause.HTTP_CLIENT_ERROR);
        }
        if (status < 200 || status >= 300) {
            return final_(Status.UNAVAILABLE, Cause.NETWORK);
        }
        Captured captured = response.body();
        if (captured.problem() != null) {
            return final_(Status.UNAVAILABLE, captured.problem());
        }
        try {
            JsonNode content = responseJson.readTree(captured.bytes()).path("choices").path(0).path("message").path("content");
            if (!content.isString()) {
                return final_(Status.UNAVAILABLE, Cause.BAD_JSON);
            }
            return new Attempt(AiResult.ok(content.asString()), false);
        } catch (RuntimeException notJson) {
            return final_(Status.UNAVAILABLE, Cause.BAD_JSON);
        }
    }

    private static Attempt final_(Status status, Cause cause) {
        return new Attempt(AiResult.of(status, cause), false);
    }

    // ---- the answer body -------------------------------------------------------------------------

    /** What of an answer is kept: the body of a 2xx answer that passed the header checks, or the reason it did not. */
    private record Captured(byte[] bytes, Cause problem) {
        static final Captured NOTHING = new Captured(new byte[0], null);
    }

    private static final class ResponseTooLarge extends IOException {
        private static final long serialVersionUID = 1L;

        ResponseTooLarge() {
            super("the answer is longer than the cap");
        }
    }

    private HttpResponse.BodySubscriber<Captured> handle(HttpResponse.ResponseInfo info) {
        int status = info.statusCode();
        if (status < 200 || status >= 300) {
            // the body of anything but a completion is not retained: the transfer is cancelled at once
            return new Dropped(Captured.NOTHING);
        }
        String encoding = info.headers().firstValue("Content-Encoding").orElse("identity").strip();
        if (!encoding.equalsIgnoreCase("identity")) {
            return new Dropped(new Captured(null, Cause.BAD_ENCODING));
        }
        String type = info.headers().firstValue("Content-Type").orElse("");
        String mediaType = type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (!mediaType.equals("application/json")) {
            return new Dropped(new Captured(null, Cause.BAD_CONTENT_TYPE));
        }
        return new CappedBody(settings.maxResponseBytes(), info.headers().firstValueAsLong("Content-Length").orElse(-1));
    }

    /** Takes no byte of the body: cancels the transfer when it is subscribed and is complete at once. */
    private static final class Dropped implements HttpResponse.BodySubscriber<Captured> {

        private final CompletableFuture<Captured> result;

        Dropped(Captured value) {
            this.result = CompletableFuture.completedFuture(value);
        }

        @Override
        public CompletableFuture<Captured> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            subscription.cancel();
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {}

        @Override
        public void onError(Throwable throwable) {}

        @Override
        public void onComplete() {}
    }

    /** Collects a body up to a cap and cancels the transfer at the first byte over it. */
    private static final class CappedBody implements HttpResponse.BodySubscriber<Captured> {

        private final int cap;
        private final long declared;
        private final CompletableFuture<Captured> result = new CompletableFuture<>();
        private final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        private Flow.Subscription subscription;

        CappedBody(int cap, long declared) {
            this.cap = cap;
            this.declared = declared;
        }

        @Override
        public CompletableFuture<Captured> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            if (declared > cap) {
                subscription.cancel();
                result.completeExceptionally(new ResponseTooLarge());
                return;
            }
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (bytes.size() + (long) buffer.remaining() > cap) {
                    subscription.cancel();
                    result.completeExceptionally(new ResponseTooLarge());
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable throwable) {
            result.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            result.complete(new Captured(bytes.toByteArray(), null));
        }
    }

    // ---- time --------------------------------------------------------------------------------------

    /** The real pause: in slices, so that the caller's cancellation ends it; true when it did (or the thread was interrupted). */
    static boolean sleep(Duration time, BooleanSupplier cancelled) {
        long end = System.nanoTime() + time.toNanos();
        try {
            while (System.nanoTime() - end < 0) {
                if (cancelled.getAsBoolean()) {
                    return true;
                }
                long left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
                Thread.sleep(Math.min(50, Math.max(1, left)));
            }
            return cancelled.getAsBoolean();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return true;
        }
    }
}
