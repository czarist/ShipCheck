package io.shipcheck.backend.support;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.Severity;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Small modules for the tests of the registry and the sink: a descriptor and nothing else. */
public final class Modules {

    private Modules() {}

    public static ModuleDescriptor descriptor(String id, FindingCodeSpec... codes) {
        return new ModuleDescriptor(id, "1.0.0", "0.1", Set.of(InputKind.FOLDER), List.of(codes));
    }

    /** A code that may be {@code high}, with the given params. */
    public static FindingCodeSpec code(String code, ParamSpec... params) {
        return new FindingCodeSpec(code, Set.of(Severity.HIGH), List.of(params));
    }

    public static AnalyzerModule module(ModuleDescriptor descriptor) {
        return new Simple(descriptor, ModuleHealth.READY, context -> {});
    }

    public static AnalyzerModule module(String id, FindingCodeSpec... codes) {
        return module(descriptor(id, codes));
    }

    public static AnalyzerModule withHealth(ModuleDescriptor descriptor, ModuleHealth health) {
        return new Simple(descriptor, health, context -> {});
    }

    /** A module whose self check fails with an exception. */
    public static AnalyzerModule brokenSelfCheck(ModuleDescriptor descriptor) {
        return new Simple(descriptor, null, context -> {}) {
            @Override
            public ModuleHealth selfCheck() {
                throw new IllegalStateException("rule table missing");
            }
        };
    }

    /** A module that emits through {@code body} when it analyzes. */
    public static AnalyzerModule analyzing(ModuleDescriptor descriptor, Consumer<AnalysisContext> body) {
        return new Simple(descriptor, ModuleHealth.READY, body);
    }

    private static class Simple implements AnalyzerModule {
        private final ModuleDescriptor descriptor;
        private final ModuleHealth health;
        private final Consumer<AnalysisContext> body;

        Simple(ModuleDescriptor descriptor, ModuleHealth health, Consumer<AnalysisContext> body) {
            this.descriptor = descriptor;
            this.health = health;
            this.body = body;
        }

        @Override
        public ModuleDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public ModuleHealth selfCheck() {
            return health;
        }

        @Override
        public boolean appliesTo(AnalysisContext context) {
            return true;
        }

        @Override
        public void analyze(AnalysisContext context) {
            body.accept(context);
        }
    }
}
