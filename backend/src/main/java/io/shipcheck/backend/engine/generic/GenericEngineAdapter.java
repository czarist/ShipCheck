package io.shipcheck.backend.engine.generic;

import io.shipcheck.backend.module.Detection;
import io.shipcheck.backend.module.EngineAdapter;
import io.shipcheck.backend.module.EngineCapability;
import io.shipcheck.backend.module.InputFiles;
import jakarta.inject.Singleton;
import java.util.Optional;

/**
 * The adapter for an input whose engine is not recognized. It always answers confidence 0 and has no
 * capability, so the core never needs an engine marker and a module applies only its engine-independent
 * rules (docs/module-interface.md, "Engine adapters").
 */
@Singleton
public class GenericEngineAdapter implements EngineAdapter {

    public static final String ID = "generic";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Detection detect(InputFiles files) {
        return Detection.none();
    }

    @Override
    public <T extends EngineCapability> Optional<T> capability(Class<T> type) {
        return Optional.empty();
    }
}
