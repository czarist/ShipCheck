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
 * by B14 and finished by B15; REST 0.6.0 is published whole by B20 and finished by B21). The contract tests hold these
 * sets apart from what the code declares, so a contract that grows ahead of the code cannot hide a defect:
 * {@code declared} and {@code pending} codes are disjoint and together they are the contract. A pending code is held to
 * the contract as a declared one is: its severities and params must be the ones of its row in {@code docs/api.md} and of
 * the schemas of {@code docs/api.openapi.yaml}. A task that implements a part removes it from here and declares it in its
 * module, with the same specification. Pending now: the five rule codes of Audio Cues and its AI summary (B21).
 */
public final class PendingContract {

    /** Modules of the contract that the application does not register yet (none: B20 registered Audio Cues). */
    public static final Set<String> MODULES = Set.of();

    /** Finding codes of the contract that no registered module declares yet, with their severities and params. */
    public static final List<FindingCodeSpec> CODES = List.of(
            spec("audio_cues.cue_without_alternative", Set.of(Severity.HIGH), string("cueId"), integer("occurrences")),
            spec(
                    "audio_cues.cue_never_covered",
                    Set.of(Severity.HIGH),
                    string("cueId"),
                    integer("windowMs"),
                    integer("occurrences"),
                    integer("firstOccurrenceIndex"),
                    integer("firstOccurrenceMs")),
            spec(
                    "audio_cues.cue_sometimes_missed",
                    Set.of(Severity.MEDIUM, Severity.HIGH),
                    string("cueId"),
                    integer("windowMs"),
                    integer("occurrences"),
                    integer("missed"),
                    integer("maxUncoveredPermille"),
                    integer("firstOccurrenceIndex"),
                    integer("firstOccurrenceMs")),
            spec(
                    "audio_cues.cue_direction_lost",
                    Set.of(Severity.MEDIUM, Severity.HIGH),
                    string("cueId"),
                    integer("windowMs"),
                    integer("occurrences"),
                    integer("directionLost"),
                    integer("maxUncoveredPermille"),
                    integer("firstOccurrenceIndex"),
                    integer("firstOccurrenceMs")),
            spec("audio_cues.cue_not_exercised", Set.of(Severity.LOW), string("cueId")));

    /** The codes of {@link #CODES}. */
    public static final Set<String> FINDING_CODES =
            CODES.stream().map(FindingCodeSpec::code).collect(Collectors.toUnmodifiableSet());

    /** Operations of the contract that the application does not implement yet (none: B9 implemented the three of the AI report). */
    public static final Set<String> OPERATIONS = Set.of();

    /**
     * Modules whose AI report the contract shows (the example says {@code aiReport: true}) and that the application
     * does not produce yet: {@code aiReport} is false for them in the running list of modules (Audio Cues until B21; B9,
     * B11 and B15 implemented the AI reports of the other three).
     */
    public static final Set<String> AI_REPORT_MODULES = Set.of("audio_cues");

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

    private static ParamSpec string(String name) {
        return ParamSpec.required(name, ParamType.STRING);
    }

    private static ParamSpec integer(String name) {
        return ParamSpec.required(name, ParamType.INTEGER);
    }

    private PendingContract() {}
}
