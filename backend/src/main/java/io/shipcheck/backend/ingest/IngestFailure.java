package io.shipcheck.backend.ingest;

/**
 * The ingestion could not reach its end: the run is {@code failed} and the pipeline records one
 * {@code core.run_failed} whose {@code cause} is {@link Cause#wire()} (docs/api.md, "Run lifecycle"). It never
 * carries a path or the message of an I/O failure, which would quote the input.
 */
public final class IngestFailure extends RuntimeException {

    /** The values of the {@code cause} param of {@code core.run_failed}. */
    public enum Cause {
        INTERRUPTED("interrupted"),
        INPUT_UNAVAILABLE("input_unavailable"),
        INTERNAL("internal"),
        TIMEOUT("timeout"),
        NO_SPACE("no_space");

        private final String wire;

        Cause(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }
    }

    private final Cause reason;

    public IngestFailure(Cause reason) {
        super("The ingestion failed: " + reason.wire());
        this.reason = reason;
    }

    public Cause reason() {
        return reason;
    }
}
