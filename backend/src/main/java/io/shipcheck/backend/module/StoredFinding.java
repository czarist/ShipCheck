package io.shipcheck.backend.module;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A finding as it was stored: no id, no run, no evidence beyond the excerpt (which Build Integrity never has).
 * {@code path}, {@code line} and {@code excerpt} may be null.
 */
public record StoredFinding(
        String code, Severity severity, String path, Integer line, Map<String, Object> params, String excerpt) {

    public StoredFinding {
        Objects.requireNonNull(code);
        Objects.requireNonNull(severity);
        params = params == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params));
    }
}
