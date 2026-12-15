package io.shipcheck.backend.api;

import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.ext.web.RoutingContext;
import java.util.Locale;

/**
 * An operation that takes no body ({@code POST .../ai-report}): "a body that is present and not empty is 400
 * {@code request.malformed}" (docs/api.md). The gate lets such a request through (a route that reads no body has no rule
 * about one); a body with a {@code Content-Length} is seen in the header, and a chunked one has been read by the gate
 * (within the 64 KiB limit) and is seen in the buffer, so a chunked body of zero bytes is an empty body and is accepted.
 */
final class NoBody {

    private NoBody() {}

    /** @throws ApiException {@code request.malformed} when the request carries a body that is not empty */
    static void require(HttpServerRequest request, RoutingContext context) {
        if (present(request, context)) {
            throw new ApiException(ErrorCode.REQUEST_MALFORMED);
        }
    }

    static boolean present(HttpServerRequest request, RoutingContext context) {
        String length = request.getHeader("Content-Length");
        // the gate has answered a length that is not a whole number, so any digit but 0 here is a body
        if (length != null && length.chars().anyMatch(c -> c != '0' && !Character.isWhitespace(c))) {
            return true;
        }
        String encoding = request.getHeader("Transfer-Encoding");
        if (encoding != null && encoding.toLowerCase(Locale.ROOT).contains("chunked")) {
            Buffer body = context.body() == null ? null : context.body().buffer();
            return body != null && body.length() > 0;
        }
        return false;
    }
}
