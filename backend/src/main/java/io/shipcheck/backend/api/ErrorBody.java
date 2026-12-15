package io.shipcheck.backend.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The single error format of docs/api.md: a stable code and parameters, never display text. The
 * parameters never echo submitted values.
 */
public record ErrorBody(String code, Map<String, Object> params) {

    public ErrorBody {
        params = params == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params));
    }

    public static ErrorBody of(ErrorCode code) {
        return new ErrorBody(code.wire(), Map.of());
    }

    public static ErrorBody of(ErrorCode code, String name, Object value) {
        return new ErrorBody(code.wire(), Map.of(name, value));
    }
}
