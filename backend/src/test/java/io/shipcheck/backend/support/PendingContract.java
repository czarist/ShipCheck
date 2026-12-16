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
 * implemented by B7, B8 and B9; REST 0.4.0 is published whole by B10 and finished by B11). The contract tests hold
 * these sets apart from what the code declares, so a contract that grows ahead of the code cannot hide a defect:
 * {@code declared} and {@code pending} codes are disjoint and together they are the contract. A pending code is held
 * to the contract as a declared one is: its severities and params must be the ones of its row in {@code docs/api.md}
 * and of the schemas of {@code docs/api.openapi.yaml}. A task that implements a part removes it from here and declares
 * it in its module, with the same specification (B11 removes the seven codes of the Input Sequence rules and
 * {@code input_sequence} from {@link #AI_REPORT_MODULES}).
 */
public final class PendingContract {

    /** Modules of the contract that the application does not register yet (none: B10 registered Input Sequence). */
    public static final Set<String> MODULES = Set.of();

    /** Finding codes of the contract that no registered module declares yet, with their severities and params (the seven rules of B11). */
    public static final List<FindingCodeSpec> CODES = List.of(
            new FindingCodeSpec(
                    "input_sequence.dead_zone_large",
                    Set.of(Severity.MEDIUM, Severity.HIGH),
                    List.of(
                            ParamSpec.required("deviceId", ParamType.STRING),
                            ParamSpec.required("controlName", ParamType.STRING),
                            ParamSpec.required("deadZonePermille", ParamType.INTEGER),
                            ParamSpec.required("maxDeadZonePermille", ParamType.INTEGER))),
            new FindingCodeSpec(
                    "input_sequence.dead_zone_small",
                    Set.of(Severity.MEDIUM),
                    List.of(
                            ParamSpec.required("deviceId", ParamType.STRING),
                            ParamSpec.required("controlName", ParamType.STRING),
                            ParamSpec.required("leakPermille", ParamType.INTEGER),
                            ParamSpec.required("restNoisePermille", ParamType.INTEGER))),
            new FindingCodeSpec(
                    "input_sequence.axes_dead_zone_mismatch",
                    Set.of(Severity.MEDIUM),
                    List.of(
                            ParamSpec.required("deviceId", ParamType.STRING),
                            ParamSpec.required("stickName", ParamType.STRING),
                            ParamSpec.required("xDeadZonePermille", ParamType.INTEGER),
                            ParamSpec.required("yDeadZonePermille", ParamType.INTEGER),
                            ParamSpec.required("maxDeadZoneGapPermille", ParamType.INTEGER))),
            new FindingCodeSpec(
                    "input_sequence.axis_asymmetric",
                    Set.of(Severity.LOW),
                    List.of(
                            ParamSpec.required("deviceId", ParamType.STRING),
                            ParamSpec.required("controlName", ParamType.STRING),
                            ParamSpec.required("reachPositivePermille", ParamType.INTEGER),
                            ParamSpec.required("reachNegativePermille", ParamType.INTEGER),
                            ParamSpec.required("maxAsymmetryPermille", ParamType.INTEGER))),
            new FindingCodeSpec(
                    "input_sequence.axes_range_mismatch",
                    Set.of(Severity.LOW),
                    List.of(
                            ParamSpec.required("deviceId", ParamType.STRING),
                            ParamSpec.required("stickName", ParamType.STRING),
                            ParamSpec.required("xReachPermille", ParamType.INTEGER),
                            ParamSpec.required("yReachPermille", ParamType.INTEGER),
                            ParamSpec.required("maxAxisGapPermille", ParamType.INTEGER))),
            new FindingCodeSpec(
                    "input_sequence.response_slow",
                    Set.of(Severity.MEDIUM, Severity.HIGH),
                    List.of(
                            ParamSpec.required("deviceId", ParamType.STRING),
                            ParamSpec.required("controlName", ParamType.STRING),
                            ParamSpec.required("responseP95Ms", ParamType.INTEGER),
                            ParamSpec.required("maxResponseMs", ParamType.INTEGER))),
            new FindingCodeSpec(
                    "input_sequence.input_ignored",
                    Set.of(Severity.HIGH),
                    List.of(
                            ParamSpec.required("deviceId", ParamType.STRING),
                            ParamSpec.required("controlName", ParamType.STRING),
                            ParamSpec.required("onsets", ParamType.INTEGER),
                            ParamSpec.required("unansweredOnsets", ParamType.INTEGER),
                            ParamSpec.required("maxUnansweredPermille", ParamType.INTEGER))));

    /** The codes of {@link #CODES}. */
    public static final Set<String> FINDING_CODES =
            CODES.stream().map(FindingCodeSpec::code).collect(Collectors.toUnmodifiableSet());

    /** Operations of the contract that the application does not implement yet (none: B9 implemented the three of the AI report). */
    public static final Set<String> OPERATIONS = Set.of();

    /**
     * Modules whose AI report the contract shows (the example says {@code aiReport: true}) and that the application
     * does not produce yet: {@code aiReport} is false for them in the running list of modules (B11 implements the AI
     * summary of Input Sequence and empties this set).
     */
    public static final Set<String> AI_REPORT_MODULES = Set.of("input_sequence");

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
