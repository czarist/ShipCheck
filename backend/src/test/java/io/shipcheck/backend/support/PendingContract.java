package io.shipcheck.backend.support;

import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What a wave publishes in the contract before the task that implements it lands (REST 0.3.0 is published whole and
 * implemented by B7, B8 and B9). The contract tests hold these sets apart from what the code declares, so a
 * contract that grows ahead of the code cannot hide a defect: {@code declared} and {@code pending} codes are disjoint
 * and together they are the contract. A pending code is held to the contract as a declared one is: its severities and
 * params must be the ones of its row in {@code docs/api.md} and of the schemas of {@code docs/api.openapi.yaml}. A task
 * that implements a part removes it from here and declares it in its module, with the same specification.
 */
public final class PendingContract {

    /** Modules of the contract that the application does not register yet (none: B7 registered Build Integrity). */
    public static final Set<String> MODULES = Set.of();

    private static final Set<Severity> BY_FLAGS = Set.of(Severity.CRITICAL, Severity.HIGH, Severity.MEDIUM);

    private static final ParamSpec FILE_GROUP = ParamSpec.required("fileGroup", ParamType.STRING);

    /**
     * Finding codes of the contract that no registered module declares yet: the four of B8 (hashes and references),
     * with the severities and params that the contract gives them.
     */
    public static final List<FindingCodeSpec> CODES = List.of(
            new FindingCodeSpec(
                    "build_integrity.file_hash_mismatch",
                    BY_FLAGS,
                    List.of(
                            FILE_GROUP,
                            ParamSpec.required("expectedSha256", ParamType.STRING),
                            ParamSpec.required("actualSha256", ParamType.STRING))),
            new FindingCodeSpec(
                    "build_integrity.broken_reference",
                    BY_FLAGS,
                    List.of(ParamSpec.required("referenceTarget", ParamType.STRING))),
            new FindingCodeSpec("build_integrity.hash_not_checked", Set.of(Severity.MEDIUM), List.of(FILE_GROUP)),
            new FindingCodeSpec(
                    "build_integrity.hashing_limited",
                    Set.of(Severity.MEDIUM),
                    List.of(
                            ParamSpec.requiredEnum("limitedBy", "bytes", "time"),
                            ParamSpec.required("maxHashedBytes", ParamType.INTEGER),
                            ParamSpec.required("notChecked", ParamType.INTEGER))));

    /** The codes of {@link #CODES}. */
    public static final Set<String> FINDING_CODES =
            CODES.stream().map(FindingCodeSpec::code).collect(Collectors.toUnmodifiableSet());

    /** Operations of the contract that the application does not implement yet: the AI report of B9. */
    public static final Set<String> OPERATIONS = Set.of(
            "GET /runs/{runId}/modules/{moduleId}/ai-report/preview",
            "POST /runs/{runId}/modules/{moduleId}/ai-report",
            "GET /runs/{runId}/modules/{moduleId}/ai-report");

    /**
     * True while the AI report operations are pending: no module has an AI report yet, so {@code aiReport} is false in
     * the running list of modules, whatever the example of the contract shows (it shows the contract whole).
     */
    public static boolean aiReportPending() {
        return OPERATIONS.stream().anyMatch(operation -> operation.contains("/ai-report"));
    }

    private PendingContract() {}
}
