package io.shipcheck.backend.module;

import java.util.Optional;

/** What a module sees of the engine adapter chosen for the input. */
public interface EngineProfile {

    String id();

    <T extends EngineCapability> Optional<T> capability(Class<T> type);
}
