package io.shipcheck.backend.core;

import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.ModuleDescriptor;

/** A module that passed R1 to R9, with the answer of its start-up self check. */
public record RegisteredModule(AnalyzerModule module, ModuleDescriptor descriptor, ModuleState state) {

    public String id() {
        return descriptor.id();
    }
}
