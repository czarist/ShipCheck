package io.shipcheck.backend.support;

import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What a wave publishes in the contract before the task that implements it lands (REST 0.3.0 was published whole and
 * implemented by B7, B8 and B9; REST 0.4.0 was published whole by B10 and finished by B11; REST 0.5.0 was published whole
 * by B14 and finished by B15; REST 0.6.0 was published whole by B20 and finished by B21; REST 0.7.0 was published whole by
 * B25 and finished by B26; REST 0.8.0 was published whole by B27 and finished by B28; REST 0.9.0 was published whole by
 * B29 and is finished by B30). The contract tests hold these sets apart from what the code declares, so a contract that
 * grows ahead of the code cannot hide a defect: {@code declared} and {@code pending} codes are disjoint and together they
 * are the contract. A pending code is held to the contract as a declared one is: its severities and params must be the ones
 * of its row in {@code docs/api.md} and of the schemas of {@code docs/api.openapi.yaml}. A task that implements a part
 * removes it from here and declares it in its module, with the same specification. Pending now: the six rule codes of
 * Session Stability that B30 declares (B29 declared the other three) and its AI summary (B28 did as much for Layout Stress,
 * B26 for UI Contrast).
 */
public final class PendingContract {

    /** Modules of the contract that the application does not register yet (none: B29 registered Session Stability). */
    public static final Set<String> MODULES = Set.of();

    /** Finding codes of the contract that no registered module declares yet, with their severities and params. */
    public static final List<FindingCodeSpec> CODES = List.of(
            spec(
                    "session_stability.resource_not_judged",
                    Set.of(Severity.LOW),
                    string("resourceId"),
                    new ParamSpec("notJudgedReason", ParamType.STRING, true, List.of("too_short", "too_few_samples", "too_few_bins")),
                    integer("analyzedMs"),
                    integer("minAnalyzedMs"),
                    integer("windowSamples"),
                    integer("minSamples"),
                    integer("binsFilled"),
                    integer("minBins")),
            spec(
                    "session_stability.series_gap",
                    Set.of(Severity.LOW),
                    string("resourceId"),
                    integer("sampleGaps"),
                    integer("longestSampleGapMs"),
                    integer("firstGapMs"),
                    integer("maxGapMs")),
            spec(
                    "session_stability.bytes_step_up",
                    Set.of(Severity.LOW),
                    string("resourceId"),
                    kind(),
                    integer("stepBytes"),
                    integer("minStepBytes"),
                    integer("stepMs")),
            spec(
                    "session_stability.items_step_up",
                    Set.of(Severity.LOW),
                    string("resourceId"),
                    kind(),
                    integer("stepItems"),
                    integer("minStepItems"),
                    integer("stepMs")),
            spec(
                    "session_stability.bytes_leak_suspected",
                    Set.of(Severity.MEDIUM, Severity.HIGH),
                    string("resourceId"),
                    kind(),
                    integer("trendBytesPerMinute"),
                    integer("maxTrendBytesPerMinute"),
                    integer("startBytes"),
                    integer("endBytes"),
                    integer("analyzedMs")),
            spec(
                    "session_stability.items_leak_suspected",
                    Set.of(Severity.MEDIUM, Severity.HIGH),
                    string("resourceId"),
                    kind(),
                    integer("trendItemsPerMinute"),
                    integer("maxTrendItemsPerMinute"),
                    integer("startItems"),
                    integer("endItems"),
                    integer("analyzedMs")));

    /** The codes of {@link #CODES}. */
    public static final Set<String> FINDING_CODES =
            CODES.stream().map(FindingCodeSpec::code).collect(Collectors.toUnmodifiableSet());

    /** Operations of the contract that the application does not implement yet (none: B9 implemented the three of the AI report). */
    public static final Set<String> OPERATIONS = Set.of();

    /**
     * Modules whose AI report the contract shows (the example says {@code aiReport: true}) and that the application
     * does not produce yet: {@code aiReport} is false for them in the running list of modules (Session Stability until
     * B30; B9, B11, B15, B21, B26 and B28 implemented the AI reports of the others).
     */
    public static final Set<String> AI_REPORT_MODULES = Set.of("session_stability");

    /**
     * True while the AI report of the module is pending: the running list shows {@code aiReport} false, whatever the
     * example of the contract shows (it shows the contract whole).
     */
    public static boolean aiReportPending(String moduleId) {
        return AI_REPORT_MODULES.contains(moduleId)
                || OPERATIONS.stream().anyMatch(operation -> operation.contains("/ai-report"));
    }

    private static FindingCodeSpec spec(String code, Set<Severity> severities, ParamSpec... params) {
        return new FindingCodeSpec(code, severities, List.of(params));
    }

    private static ParamSpec kind() {
        return new ParamSpec(
                "resourceKind", ParamType.STRING, true, List.of("memory", "gpu_memory", "handles", "threads", "objects", "other"));
    }

    private static ParamSpec string(String name) {
        return ParamSpec.required(name, ParamType.STRING);
    }

    private static ParamSpec integer(String name) {
        return ParamSpec.required(name, ParamType.INTEGER);
    }

    private PendingContract() {}
}
