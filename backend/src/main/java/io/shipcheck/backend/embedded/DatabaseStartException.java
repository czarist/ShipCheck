package io.shipcheck.backend.embedded;

/**
 * The embedded database could not be started, checked or stopped: the backend exits with 69
 * ({@code docs/desktop.md} 2.8). The message says what failed and never holds a password; {@link #details()} holds
 * the tail of the output of the tool that failed (paths and server messages, never a credential).
 */
public final class DatabaseStartException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String details;

    public DatabaseStartException(String message) {
        this(message, "", null);
    }

    public DatabaseStartException(String message, Throwable cause) {
        this(message, "", cause);
    }

    public DatabaseStartException(String message, String details, Throwable cause) {
        super(message, cause);
        this.details = details == null ? "" : details;
    }

    /** What the failing tool printed (the last of it), possibly empty. */
    public String details() {
        return details;
    }
}
