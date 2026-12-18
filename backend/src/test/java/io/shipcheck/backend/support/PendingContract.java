package io.shipcheck.backend.support;

import io.shipcheck.backend.module.FindingCodeSpec;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What a wave publishes in the contract before the task that implements it lands (REST 0.3.0 was published whole and
 * implemented by B7, B8 and B9; REST 0.4.0 was published whole by B10 and finished by B11; REST 0.5.0 was published whole
 * by B14 and finished by B15; REST 0.6.0 was published whole by B20 and finished by B21; REST 0.7.0 was published whole by
 * B25 and finished by B26; REST 0.8.0 was published whole by B27 and finished by B28). The contract tests hold these
 * sets apart from what the code declares, so a contract that grows ahead of the code cannot hide a defect:
 * {@code declared} and {@code pending} codes are disjoint and together they are the contract. A pending code is held to
 * the contract as a declared one is: its severities and params must be the ones of its row in {@code docs/api.md} and of
 * the schemas of {@code docs/api.openapi.yaml}. A task that implements a part removes it from here and declares it in its
 * module, with the same specification. Nothing is pending now: B28 declared the nine rule codes of Layout Stress and its AI
 * summary (B26 did as much for UI Contrast, B21 for Audio Cues).
 */
public final class PendingContract {

    /** Modules of the contract that the application does not register yet (none: B27 registered Layout Stress). */
    public static final Set<String> MODULES = Set.of();

    /** Finding codes of the contract that no registered module declares yet, with their severities and params. */
    public static final List<FindingCodeSpec> CODES = List.of();

    /** The codes of {@link #CODES}. */
    public static final Set<String> FINDING_CODES =
            CODES.stream().map(FindingCodeSpec::code).collect(Collectors.toUnmodifiableSet());

    /** Operations of the contract that the application does not implement yet (none: B9 implemented the three of the AI report). */
    public static final Set<String> OPERATIONS = Set.of();

    /**
     * Modules whose AI report the contract shows (the example says {@code aiReport: true}) and that the application
     * does not produce yet: {@code aiReport} is false for them in the running list of modules (none: B9, B11, B15, B21, B26
     * and B28 implemented the AI reports).
     */
    public static final Set<String> AI_REPORT_MODULES = Set.of();

    /**
     * True while the AI report of the module is pending: the running list shows {@code aiReport} false, whatever the
     * example of the contract shows (it shows the contract whole).
     */
    public static boolean aiReportPending(String moduleId) {
        return AI_REPORT_MODULES.contains(moduleId)
                || OPERATIONS.stream().anyMatch(operation -> operation.contains("/ai-report"));
    }

    private PendingContract() {}
}
