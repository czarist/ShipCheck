package io.shipcheck.backend.module;

import java.util.Optional;

/**
 * Knowledge of one game engine, or of none ({@code generic}). Stateless, pure, no network
 * (docs/module-interface.md, "Engine adapters").
 */
public interface EngineAdapter {

    /** {@code ^[a-z][a-z0-9_]{0,39}$}. */
    String id();

    /** Pure; reads names, sizes and at most the first bytes of a small file. */
    Detection detect(InputFiles files);

    <T extends EngineCapability> Optional<T> capability(Class<T> type);
}
