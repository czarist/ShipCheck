package io.shipcheck.backend.core;

import io.shipcheck.backend.model.FindingRepository.NewFinding;
import io.shipcheck.backend.module.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The rows that the pipeline stores for what a sink kept and for the findings that the core adds about a module. */
final class FindingRows {

    private FindingRows() {}

    /** The findings of a module in canonical order, as the sink returns them. */
    static List<NewFinding> of(RunFindingSink.Result result) {
        List<NewFinding> rows = new ArrayList<>();
        for (RunFindingSink.Stored stored : result.findings()) {
            rows.add(new NewFinding(
                    stored.code(),
                    stored.severity().wire(),
                    RunFindingSink.canonicalJson(stored.params()),
                    stored.path(),
                    stored.line(),
                    stored.excerpt()));
        }
        return rows;
    }

    /** One {@code core.findings_truncated} for each code that had more findings than the cap. */
    static List<NewFinding> truncations(RunFindingSink.Result result) {
        List<NewFinding> rows = new ArrayList<>();
        for (RunFindingSink.Overflow overflow : result.overflows()) {
            rows.add(aboutTheRun(
                    CoreModule.FINDINGS_TRUNCATED,
                    Severity.LOW,
                    Map.of(
                            "findingCode", overflow.code(),
                            "keptPerCode", (long) overflow.kept(),
                            "dropped", overflow.dropped())));
        }
        return rows;
    }

    /** The {@code core.module_failed} of a module that raised an error or did not return in time. */
    static NewFinding moduleFailed(String moduleId, String cause) {
        return aboutTheRun(CoreModule.MODULE_FAILED, Severity.HIGH, Map.of("module", moduleId, "cause", cause));
    }

    private static NewFinding aboutTheRun(String code, Severity severity, Map<String, Object> params) {
        return new NewFinding(code, severity.wire(), RunFindingSink.canonicalJson(params), null, null, null);
    }
}
