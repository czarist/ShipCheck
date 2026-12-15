package io.shipcheck.backend.embedded;

/**
 * The start of the database was cut short because the backend was asked to stop ({@link EmbeddedDatabase#cancel()}).
 * It is not a failure: nothing is left running, and the process ends with the exit code of a stop request.
 */
public final class StartCancelledException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public StartCancelledException() {
        super("the start of the embedded database was cancelled by a stop request");
    }
}
