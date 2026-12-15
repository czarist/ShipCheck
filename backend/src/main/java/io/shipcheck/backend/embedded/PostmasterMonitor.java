package io.shipcheck.backend.embedded;

import java.time.Duration;
import java.util.function.BooleanSupplier;

/** Watches the server process: when it ends and nobody asked it to, the database is lost ({@code docs/desktop.md} 2.8: exit 69). */
final class PostmasterMonitor {

    private PostmasterMonitor() {}

    /** Polls on a daemon thread until the server is gone ({@code onLost} runs once, unless stopping) or stopping. */
    static Thread start(long pid, ProcessTable processes, Duration interval, BooleanSupplier stopping, Runnable onLost) {
        return start(pid, processes, interval, stopping, onLost, () -> {});
    }

    /** As above, and {@code tick} runs at every poll while the server lives (the housekeeping of the server log). */
    static Thread start(
            long pid, ProcessTable processes, Duration interval, BooleanSupplier stopping, Runnable onLost, Runnable tick) {
        Thread thread = new Thread(
                () -> {
                    while (!stopping.getAsBoolean()) {
                        if (!processes.isAlive(pid)) {
                            if (!stopping.getAsBoolean()) {
                                onLost.run();
                            }
                            return;
                        }
                        tick.run();
                        try {
                            Thread.sleep(interval.toMillis());
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                },
                "postmaster-monitor");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
