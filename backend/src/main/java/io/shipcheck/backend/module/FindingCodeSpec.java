package io.shipcheck.backend.module;

import java.util.List;
import java.util.Set;

/** A finding code a module may emit: the severities it may take and its params. */
public record FindingCodeSpec(String code, Set<Severity> severities, List<ParamSpec> params) {

    public FindingCodeSpec {
        severities = severities == null ? Set.of() : Set.copyOf(severities);
        params = params == null ? List.of() : List.copyOf(params);
    }
}
