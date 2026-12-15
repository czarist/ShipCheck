package io.shipcheck.backend.module;

import java.util.Optional;

/** The five severities of docs/api.md ("Findings"), most severe first. */
public enum Severity {
    CRITICAL("critical", 4),
    HIGH("high", 3),
    MEDIUM("medium", 2),
    LOW("low", 1),
    INFO("info", 0);

    private final String wire;
    private final int rank;

    Severity(String wire, int rank) {
        this.wire = wire;
        this.rank = rank;
    }

    /** The value on the wire and in the database. */
    public String wire() {
        return wire;
    }

    /** 4 for {@code critical} down to 0 for {@code info}: the order of the stored {@code severity_rank}. */
    public int rank() {
        return rank;
    }

    public static Optional<Severity> fromWire(String wire) {
        for (Severity severity : values()) {
            if (severity.wire.equals(wire)) {
                return Optional.of(severity);
            }
        }
        return Optional.empty();
    }
}
