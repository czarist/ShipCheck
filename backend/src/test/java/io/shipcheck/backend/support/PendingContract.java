package io.shipcheck.backend.support;

import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What a wave publishes in the contract before the task that implements it lands (REST 0.3.0 was published whole and
 * implemented by B7, B8 and B9; REST 0.4.0 was published whole by B10 and finished by B11; REST 0.5.0 was published whole
 * by B14 and finished by B15; REST 0.6.0 was published whole by B20 and finished by B21; REST 0.7.0 was published whole by
 * B25 and finished by B26; REST 0.8.0 was published whole by B27 and is finished by B28). The contract tests hold these
 * sets apart from what the code declares, so a contract that grows ahead of the code cannot hide a defect:
 * {@code declared} and {@code pending} codes are disjoint and together they are the contract. A pending code is held to
 * the contract as a declared one is: its severities and params must be the ones of its row in {@code docs/api.md} and of
 * the schemas of {@code docs/api.openapi.yaml}. A task that implements a part removes it from here and declares it in its
 * module, with the same specification. Pending now: the nine codes of Layout Stress that B28 declares (B27 declared the
 * other three) and its AI summary.
 */
public final class PendingContract {

    /** Modules of the contract that the application does not register yet (none: B27 registered Layout Stress). */
    public static final Set<String> MODULES = Set.of();

    /** Finding codes of the contract that no registered module declares yet, with their severities and params. */
    public static final List<FindingCodeSpec> CODES = List.of(
            spec("layout_stress.element_offscreen", Set.of(Severity.MEDIUM, Severity.HIGH), layout()),
            spec(
                    "layout_stress.element_outside_viewport",
                    Set.of(Severity.MEDIUM, Severity.HIGH),
                    with(layout(), integer("outsideViewportPermille"))),
            spec(
                    "layout_stress.element_outside_safe_area",
                    Set.of(Severity.MEDIUM),
                    with(layout(), integer("outsideSafeAreaPermille"))),
            spec("layout_stress.element_clipped", Set.of(Severity.MEDIUM, Severity.HIGH), with(layout(), integer("clippedPermille"))),
            spec(
                    "layout_stress.interactive_overlap",
                    Set.of(Severity.MEDIUM),
                    with(layout(), string("otherElementId"), integer("overlapPermille"))),
            spec("layout_stress.interactive_covered", Set.of(Severity.HIGH), with(layout(), string("coveringElementId"))),
            spec(
                    "layout_stress.target_too_small",
                    Set.of(Severity.MEDIUM, Severity.HIGH),
                    with(layout(), integer("widthPx"), integer("heightPx"), integer("requiredPx"))),
            spec("layout_stress.text_overflow", Set.of(Severity.MEDIUM, Severity.HIGH), layout()),
            spec("layout_stress.findings_truncated", Set.of(Severity.MEDIUM), integer("maxFindings"), integer("findingsTotal")));

    /** The codes of {@link #CODES}. */
    public static final Set<String> FINDING_CODES =
            CODES.stream().map(FindingCodeSpec::code).collect(Collectors.toUnmodifiableSet());

    /** Operations of the contract that the application does not implement yet (none: B9 implemented the three of the AI report). */
    public static final Set<String> OPERATIONS = Set.of();

    /**
     * Modules whose AI report the contract shows (the example says {@code aiReport: true}) and that the application
     * does not produce yet: {@code aiReport} is false for them in the running list of modules (Layout Stress until B28; B9,
     * B11, B15, B21 and B26 implemented the AI reports of the others).
     */
    public static final Set<String> AI_REPORT_MODULES = Set.of("layout_stress");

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

    private static FindingCodeSpec spec(String code, Set<Severity> severities, List<ParamSpec> params) {
        return new FindingCodeSpec(code, severities, params);
    }

    /** The four params that name a layout and an element (docs/layout-stress.md, 5.1). */
    private static List<ParamSpec> layout() {
        return List.of(string("screenId"), integer("viewportWidthPx"), integer("viewportHeightPx"), string("elementId"));
    }

    private static List<ParamSpec> with(List<ParamSpec> base, ParamSpec... more) {
        List<ParamSpec> all = new ArrayList<>(base);
        all.addAll(List.of(more));
        return all;
    }

    private static ParamSpec string(String name) {
        return ParamSpec.required(name, ParamType.STRING);
    }

    private static ParamSpec integer(String name) {
        return ParamSpec.required(name, ParamType.INTEGER);
    }

    private PendingContract() {}
}
