package io.shipcheck.backend.module;

import java.util.Optional;

/** What the input of a run is (docs/api.md "InputKind"). */
public enum InputKind {
    FOLDER("folder"),
    ZIP("zip");

    private final String wire;

    InputKind(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    public static Optional<InputKind> fromWire(String wire) {
        for (InputKind kind : values()) {
            if (kind.wire.equals(wire)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}
