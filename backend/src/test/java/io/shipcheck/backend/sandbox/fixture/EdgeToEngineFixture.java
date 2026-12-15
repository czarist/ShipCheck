package io.shipcheck.backend.sandbox.fixture;

import io.shipcheck.backend.engine.generic.GenericEngineAdapter;

/**
 * A class that would be a module (scanned as {@code modules.fixture}) with an edge to an engine adapter:
 * the one dependency direction that the layering rule forbids (docs/module-interface.md, "Packages").
 */
@SuppressWarnings("unused")
public final class EdgeToEngineFixture {

    GenericEngineAdapter adapter = new GenericEngineAdapter();
}
