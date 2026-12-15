package io.shipcheck.backend.embedded;

import java.util.List;

/** The embedded database of the {@code desktop} profile: started before the application, stopped after it. */
public interface EmbeddedDatabase {

    /**
     * Starts the database (and builds it on the first start) and says how to reach it. Throws
     * {@link DatabaseStartException} on any failure and {@link StartCancelledException} after {@link #cancel()}.
     */
    DatabaseConnection start();

    /**
     * A stop request reaches a start that has not finished: the tool that runs is ended, no other is started and
     * {@link #start()} throws {@link StartCancelledException}. Never blocks, any thread, idempotent.
     */
    void cancel();

    /**
     * Stops the database: a fast shutdown, then an immediate one, within a few seconds. Cancels a start that is still
     * going on and never waits for it for long; idempotent, never throws.
     */
    void stop();

    /** The process id of the server, 0 before it started. */
    long postmasterPid();

    /** What start did that the log should say (a server left by an earlier run was stopped, a cluster was built). */
    List<String> notes();

    /** Housekeeping that the monitor calls every second while the database runs (the cap of the server log). Never throws. */
    default void maintain() {}
}
