package io.shipcheck.backend.http;

import java.util.List;
import java.util.Set;

/**
 * CORS of docs/api.md: the allowed origins come from {@code SHIPCHECK_ALLOWED_ORIGINS}, matched as
 * exact strings. There is no wildcard, and the opaque origin {@code null} never matches because the
 * configuration cannot contain it.
 */
public final class CorsPolicy {

    /** Fixed answer of an allowed preflight (docs/api.md, CORS). */
    public static final String ALLOW_METHODS = "GET, POST, PATCH, DELETE, OPTIONS";

    public static final String ALLOW_HEADERS = "Authorization, Content-Type";
    public static final String MAX_AGE_SECONDS = "600";

    private final Set<String> origins;

    public CorsPolicy(List<String> allowedOrigins) {
        this.origins = Set.copyOf(allowedOrigins);
    }

    /** @param originHeaders every {@code Origin} header of the request; exactly one can match */
    public boolean allows(List<String> originHeaders) {
        return originHeaders.size() == 1 && origins.contains(originHeaders.get(0));
    }
}
