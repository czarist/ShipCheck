package io.shipcheck.backend.startup;

/** Process exit codes of the backend (docs/desktop.md section 2.8). */
public final class ExitCodes {

    /** Missing or invalid configuration; nothing was served. Implemented by B2. */
    public static final int CONFIG = 78;

    /**
     * The embedded database could not start, migrations failed, or a live PostgreSQL still holds
     * the data folder. Owned by B12 (the {@code desktop} profile); B2 only reserves the number.
     */
    public static final int DATABASE = 69;

    private ExitCodes() {}
}
