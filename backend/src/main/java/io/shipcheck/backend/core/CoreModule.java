package io.shipcheck.backend.core;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.Set;

/**
 * The built-in module {@code core}: it owns the seven findings about the run itself (docs/api.md
 * "FindingCode catalogue"). It is registered like any module, so its codes are validated and listed, but
 * the pipeline calls the ingestion directly, before an {@code InputFiles} exists: it never applies and
 * never analyzes (docs/module-interface.md, "Per run").
 */
@Singleton
public class CoreModule implements AnalyzerModule {

    public static final String ID = "core";
    public static final String VERSION = "0.1.0";

    /** The {@code MAJOR.MINOR} of docs/module-interface.md this core implements; R2 compares against it. */
    public static final String MODULE_API = "0.1";

    public static final String FILES_LIMIT_EXCEEDED = "core.files_limit_exceeded";
    public static final String BYTES_LIMIT_EXCEEDED = "core.bytes_limit_exceeded";
    public static final String ENTRY_SKIPPED = "core.entry_skipped";
    public static final String INPUT_EMPTY = "core.input_empty";
    public static final String RUN_FAILED = "core.run_failed";
    public static final String MODULE_FAILED = "core.module_failed";
    public static final String FINDINGS_TRUNCATED = "core.findings_truncated";

    /** The values of {@code skipReason}: the same list as {@code FindingParamSkipReason} in the YAML. */
    static final String[] SKIP_REASONS = {
        "path_traversal",
        "absolute_path",
        "invalid_name",
        "duplicate_name",
        "symlink",
        "special_file",
        "encrypted",
        "unsupported_compression",
        "path_too_long",
        "too_deep",
        "too_large",
        "ratio_exceeded",
        "unreadable"
    };

    /** The values of {@code cause}, shared by {@code run_failed} and {@code module_failed} (rule R6). */
    static final String[] CAUSES = {"interrupted", "input_unavailable", "internal", "timeout", "no_space"};

    private static final ModuleDescriptor DESCRIPTOR = new ModuleDescriptor(
            ID,
            VERSION,
            MODULE_API,
            Set.of(InputKind.FOLDER, InputKind.ZIP),
            List.of(
                    new FindingCodeSpec(
                            FILES_LIMIT_EXCEEDED,
                            Set.of(Severity.HIGH),
                            List.of(ParamSpec.required("maxFiles", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            BYTES_LIMIT_EXCEEDED,
                            Set.of(Severity.HIGH),
                            List.of(ParamSpec.required("maxBytes", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            ENTRY_SKIPPED,
                            Set.of(Severity.HIGH, Severity.MEDIUM, Severity.LOW),
                            List.of(ParamSpec.requiredEnum("skipReason", SKIP_REASONS))),
                    new FindingCodeSpec(INPUT_EMPTY, Set.of(Severity.MEDIUM), List.of()),
                    new FindingCodeSpec(
                            RUN_FAILED, Set.of(Severity.CRITICAL), List.of(ParamSpec.requiredEnum("cause", CAUSES))),
                    new FindingCodeSpec(
                            MODULE_FAILED,
                            Set.of(Severity.HIGH),
                            List.of(
                                    ParamSpec.required("module", ParamType.STRING),
                                    ParamSpec.requiredEnum("cause", CAUSES))),
                    new FindingCodeSpec(
                            FINDINGS_TRUNCATED,
                            Set.of(Severity.LOW),
                            List.of(
                                    ParamSpec.required("findingCode", ParamType.STRING),
                                    ParamSpec.required("keptPerCode", ParamType.INTEGER),
                                    ParamSpec.required("dropped", ParamType.INTEGER)))));

    @Override
    public ModuleDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public boolean appliesTo(AnalysisContext context) {
        return false;
    }

    @Override
    public void analyze(AnalysisContext context) {
        // The pipeline calls the ingestion itself; there is nothing to analyze here.
    }
}
