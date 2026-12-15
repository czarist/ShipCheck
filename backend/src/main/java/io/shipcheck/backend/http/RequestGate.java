package io.shipcheck.backend.http;

import io.quarkus.vertx.http.runtime.filters.Filters;
import io.shipcheck.backend.api.ErrorCode;
import io.shipcheck.backend.startup.RuntimeSettings;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The first handler of every request. It applies, in the order of docs/api.md ("Check order",
 * first failure wins): Host, CORS preflight, token, routing (404 and 405), body required but empty
 * (400), media type (415) and body size (413). JSON parsing (400) and validation (400) belong to the
 * resource layer, which only ever sees requests that passed this gate.
 *
 * <p>It also puts {@code Cache-Control: no-store} on every response, and the CORS headers on every
 * response to an allowed origin, whatever produced that response.
 */
@ApplicationScoped
public class RequestGate {

    /** Above the priority of every framework filter, so nothing runs before the gate. */
    static final int PRIORITY = 10_000;

    /** Request body limit: 64 KiB (docs/api.md, Request limits). */
    public static final int MAX_BODY_BYTES = 65_536;

    private final HostPolicy hosts;
    private final CorsPolicy cors;
    private final TokenVerifier tokens;
    private final RouteTable routes;
    private final ErrorWriter errors;
    private final BodyHandler bodyReader = BodyHandler.create(false).setBodyLimit(MAX_BODY_BYTES);

    @Inject
    public RequestGate(RuntimeSettings settings, RouteTable routes, ErrorWriter errors) {
        this.hosts = new HostPolicy(settings.allowedHosts());
        this.cors = new CorsPolicy(settings.allowedOrigins());
        this.tokens = new TokenVerifier(settings.sessionToken());
        this.routes = routes;
        this.errors = errors;
    }

    void install(@Observes Filters filters) {
        filters.register(this::handle, PRIORITY);
    }

    void handle(RoutingContext context) {
        HttpServerRequest request = context.request();
        List<String> origin = request.headers().getAll("Origin");
        boolean originAllowed = cors.allows(origin);
        context.addHeadersEndHandler(done -> commonHeaders(request.response(), originAllowed ? origin.get(0) : null));

        // 1. Host
        if (!hosts.allows(request.headers().getAll("Host"))) {
            errors.send(context, ErrorCode.REQUEST_HOST_NOT_ALLOWED);
            return;
        }

        // 2. CORS preflight: answered before the token check and carries no data
        if (isPreflight(request)) {
            if (originAllowed) {
                HttpServerResponse response = request.response();
                response.setStatusCode(204);
                response.putHeader("Access-Control-Allow-Methods", CorsPolicy.ALLOW_METHODS);
                response.putHeader("Access-Control-Allow-Headers", CorsPolicy.ALLOW_HEADERS);
                response.putHeader("Access-Control-Max-Age", CorsPolicy.MAX_AGE_SECONDS);
                response.end();
            } else {
                errors.sendEmpty(context, 403);
            }
            return;
        }

        // 3. Token
        // A switch expression without a default: a new Outcome value does not compile until it is
        // mapped here, so it can never fall through as "authenticated".
        ErrorCode denied = switch (tokens.check(request.headers().getAll("Authorization"))) {
            case OK -> null;
            case MISSING -> ErrorCode.AUTH_TOKEN_MISSING;
            case INVALID -> ErrorCode.AUTH_TOKEN_INVALID;
        };
        if (denied != null) {
            errors.send(context, denied, Map.of(), Map.of("WWW-Authenticate", "Bearer"));
            return;
        }

        // 4. Routing
        RouteTable.Route route;
        switch (routes.match(request.method().name(), request.path())) {
            case RouteTable.NotFound _ -> {
                errors.send(context, ErrorCode.RESOURCE_NOT_FOUND);
                return;
            }
            case RouteTable.MethodNotAllowed notAllowed -> {
                errors.send(
                        context,
                        ErrorCode.METHOD_NOT_ALLOWED,
                        Map.of("allowed", notAllowed.allowed()),
                        Map.of("Allow", String.join(", ", notAllowed.allowed())));
                return;
            }
            case RouteTable.Found found -> route = found.route();
        }

        // 5 to 7. Body: required but empty (400), media type (415), size (413)
        long contentLength = contentLength(request);
        boolean chunked = isChunked(request);
        if (contentLength == -2) {
            errors.send(context, ErrorCode.REQUEST_MALFORMED);
            return;
        }
        if (route.takesBody()) {
            if (contentLength <= 0 && !chunked) {
                errors.send(context, ErrorCode.REQUEST_MALFORMED);
                return;
            }
            if (!mediaTypeMatches(request.getHeader("Content-Type"), route.consumes())) {
                errors.send(
                        context, ErrorCode.REQUEST_UNSUPPORTED_MEDIA_TYPE, Map.of("expected", route.consumes().get(0)));
                return;
            }
        }
        if (contentLength > MAX_BODY_BYTES) {
            errors.send(context, ErrorCode.REQUEST_TOO_LARGE, Map.of("max", MAX_BODY_BYTES));
            return;
        }

        // Responses are always application/json: a client's Accept header never turns into a 406.
        request.headers().remove("Accept");
        if (chunked) {
            // No Content-Length: read the body with a hard limit; exceeding it fails with 413.
            bodyReader.handle(context);
        } else {
            context.next();
        }
    }

    private static void commonHeaders(HttpServerResponse response, String allowedOrigin) {
        response.headers().set("Cache-Control", "no-store");
        if (allowedOrigin != null) {
            response.headers().set("Access-Control-Allow-Origin", allowedOrigin);
            response.headers().set("Vary", "Origin");
        }
    }

    /** A CORS preflight is an OPTIONS request with both {@code Origin} and a requested method. */
    static boolean isPreflight(HttpServerRequest request) {
        return HttpMethod.OPTIONS.equals(request.method())
                && request.headers().contains("Origin")
                && request.headers().contains("Access-Control-Request-Method");
    }

    /** The declared length; -1 when absent; -2 when it is not a non-negative integer. */
    static long contentLength(HttpServerRequest request) {
        String raw = request.getHeader("Content-Length");
        if (raw == null) {
            return -1;
        }
        try {
            long length = Long.parseLong(raw.trim());
            return length < 0 ? -2 : length;
        } catch (NumberFormatException e) {
            return -2;
        }
    }

    static boolean isChunked(HttpServerRequest request) {
        String encoding = request.getHeader("Transfer-Encoding");
        return encoding != null && encoding.toLowerCase(Locale.ROOT).contains("chunked");
    }

    /** True when the media type of {@code contentType} (parameters ignored) is one of {@code expected}. */
    static boolean mediaTypeMatches(String contentType, List<String> expected) {
        if (contentType == null) {
            return false;
        }
        String mediaType = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return expected.contains(mediaType);
    }
}
