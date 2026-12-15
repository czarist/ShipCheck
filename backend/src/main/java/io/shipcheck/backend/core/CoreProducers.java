package io.shipcheck.backend.core;

import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.EngineAdapter;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/**
 * Hands every module and engine adapter bean (step 1 of "Start-up" in docs/module-interface.md) to the
 * registries, which validate them when they are built. {@link ModuleRecorder} injects both at start, so a
 * descriptor that breaks a rule stops the application before it serves a request.
 */
@ApplicationScoped
public class CoreProducers {

    @Produces
    @Singleton
    ModuleRegistry moduleRegistry(@Any Instance<AnalyzerModule> modules) {
        return new ModuleRegistry(modules.stream().toList());
    }

    @Produces
    @Singleton
    EngineRegistry engineRegistry(@Any Instance<EngineAdapter> adapters) {
        return new EngineRegistry(adapters.stream().toList());
    }
}
