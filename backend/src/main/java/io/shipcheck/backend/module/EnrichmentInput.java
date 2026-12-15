package io.shipcheck.backend.module;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What the core hands a {@link ReportEnricher}, read from the stored run: never an {@link InputFiles}, never a file.
 *
 * @param result the stored result document of the module, or an empty map when it put none
 * @param findings the module's findings in canonical order (path, line, code, params), at most the stored 1000 per code
 */
public record EnrichmentInput(
        String runId, String moduleId, String moduleVersion, Map<String, Object> result, List<StoredFinding> findings) {

    public EnrichmentInput {
        Objects.requireNonNull(runId);
        Objects.requireNonNull(moduleId);
        Objects.requireNonNull(moduleVersion);
        // a document may hold a null member (docs/manifest.md, 5.2), which Map.copyOf refuses
        result = result == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(result));
        findings = findings == null ? List.of() : List.copyOf(findings);
    }
}
