package io.shipcheck.backend.core;

/** The start-up state of a module (docs/api.md "ModuleState"). */
public enum ModuleState {
    READY("ready"),
    UNAVAILABLE("unavailable");

    private final String wire;

    ModuleState(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }
}
