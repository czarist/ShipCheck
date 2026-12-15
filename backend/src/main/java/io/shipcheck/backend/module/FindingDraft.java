package io.shipcheck.backend.module;

import java.util.Map;

/**
 * What a module emits. {@code path}, {@code line} and {@code excerpt} may be null. The sink validates it
 * against the descriptor and turns it into a finding of docs/api.md.
 */
public record FindingDraft(
        String code, Severity severity, Map<String, Object> params, String path, Integer line, String excerpt) {

    public FindingDraft {
        params = params == null ? Map.of() : params;
    }

    /** A finding about the run as a whole: no path, line or excerpt. */
    public static FindingDraft about(String code, Severity severity, Map<String, Object> params) {
        return new FindingDraft(code, severity, params, null, null, null);
    }
}
