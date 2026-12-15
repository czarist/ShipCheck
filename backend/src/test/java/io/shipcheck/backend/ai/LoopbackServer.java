package io.shipcheck.backend.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A fake model server on the loopback, for the tests that must see the wire: it records every request that reaches it
 * and answers from a queue of scripted answers (the last one repeats). The only server these tests talk to.
 */
final class LoopbackServer implements AutoCloseable {

    record Request(String method, String path, String query, com.sun.net.httpserver.Headers headers, String body) {
        String header(String name) {
            return headers.getFirst(name);
        }
    }

    /** What the server does with one request. */
    @FunctionalInterface
    interface Answer {
        void respond(HttpExchange exchange) throws Exception;
    }

    private final HttpServer server;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Queue<Answer> script = new ConcurrentLinkedQueue<>();
    private volatile Answer last = json(200, "{}");

    LoopbackServer() {
        this(InetAddress.getLoopbackAddress());
    }

    LoopbackServer(InetAddress address) {
        try {
            server = HttpServer.create(new InetSocketAddress(address, 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(pool);
        server.createContext("/", exchange -> {
            try {
                requests.add(new Request(
                        exchange.getRequestMethod(),
                        exchange.getRequestURI().getPath(),
                        exchange.getRequestURI().getRawQuery(),
                        exchange.getRequestHeaders(),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                Answer answer = script.poll();
                if (answer != null) {
                    last = answer;
                }
                last.respond(exchange);
            } catch (Exception ignored) {
                // the client may hang up on purpose
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    LoopbackServer then(Answer... answers) {
        script.addAll(List.of(answers));
        return this;
    }

    int port() {
        return server.getAddress().getPort();
    }

    /** {@code http://127.0.0.1:<port>/v1}, the base URL that a user of a local model would give. */
    URI base() {
        return URI.create("http://127.0.0.1:" + port() + "/v1");
    }

    // ---- scripted answers ---------------------------------------------------------------------

    static Answer json(int status, String body) {
        return exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            }
        };
    }

    static String completion(String content) {
        return "{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":" + quote(content)
                + "},\"finish_reason\":\"stop\"}]}";
    }

    static Answer ok(String content) {
        return json(200, completion(content));
    }

    static Answer withHeader(int status, String type, String name, String value, String body) {
        return exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            if (type != null) {
                exchange.getResponseHeaders().set("Content-Type", type);
            }
            if (name != null) {
                exchange.getResponseHeaders().set(name, value);
            }
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            }
        };
    }

    static Answer redirect(int status, String location) {
        return withHeader(status, null, "Location", location, "");
    }

    /** The headers are sent after {@code millis}. */
    static Answer slowHeaders(long millis) {
        return exchange -> {
            Thread.sleep(millis);
            ok("late").respond(exchange);
        };
    }

    /** Chunked body that gives one byte every {@code gapMillis} for {@code count} bytes: it never ends in time. */
    static Answer drip(long gapMillis, int count) {
        return exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            for (int i = 0; i < count; i++) {
                out.write(' ');
                out.flush();
                Thread.sleep(gapMillis);
            }
        };
    }

    /**
     * An answer with this status whose chunked body never ends (a space every 10 ms until the client hangs up), with
     * an optional header. A client that drains it waits for ever.
     */
    static Answer endless(int status, String type, String name, String value) {
        return exchange -> {
            if (type != null) {
                exchange.getResponseHeaders().set("Content-Type", type);
            }
            if (name != null) {
                exchange.getResponseHeaders().set(name, value);
            }
            exchange.sendResponseHeaders(status, 0);
            OutputStream out = exchange.getResponseBody();
            while (true) {
                out.write(' ');
                out.flush();
                Thread.sleep(10);
            }
        };
    }

    /** A chunked body of {@code bytes} spaces: no Content-Length announces it. */
    static Answer chunked(int bytes) {
        return exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                byte[] block = new byte[512];
                java.util.Arrays.fill(block, (byte) ' ');
                for (int sent = 0; sent < bytes; sent += block.length) {
                    out.write(block, 0, Math.min(block.length, bytes - sent));
                    out.flush();
                }
            }
        };
    }

    /** A chunked answer with the real completion split into small pieces. */
    static Answer chunkedCompletion(String content) {
        return exchange -> {
            byte[] bytes = completion(content).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                for (int i = 0; i < bytes.length; i += 7) {
                    out.write(bytes, i, Math.min(7, bytes.length - i));
                    out.flush();
                }
            }
        };
    }

    private static String quote(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    @Override
    public void close() {
        server.stop(0);
        pool.shutdownNow();
    }
}
