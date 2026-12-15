package io.shipcheck.backend.core;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.jboss.logging.Logger;

/**
 * Runs a piece of module or adapter code on a thread of its own with a wall-clock budget (docs/module-interface.md,
 * "Time budget and stopping"): the caller waits for the budget, then asks the code to stop (an interrupt, and the
 * {@code onTimeout} hook that makes a {@code Cancellation} say so), waits the grace period, and abandons a thread that
 * still does not return, which is a defect of the code and is logged. A stop of the backend ends the wait the same
 * way, without interrupting the caller's own thread: the caller's database work after it still has to run.
 *
 * <p>The thread of the code has no database and no HTTP types; what it returns or throws is handed back, and a
 * throwable is never logged here (its message may quote a file).
 */
final class Bounded {

    private static final Logger LOG = Logger.getLogger(Bounded.class);

    /** How often the caller looks at the stop signal while it waits. */
    private static final Duration SLICE = Duration.ofMillis(50);

    enum Status {
        /** The code returned. */
        DONE,
        /** The code threw: {@link Result#failure()} is what it threw. */
        FAILED,
        /** The budget passed (or, after it, the grace period): whatever the code did afterwards is ignored. */
        TIMED_OUT,
        /** The backend is stopping. */
        STOPPED
    }

    record Result<T>(Status status, T value, Throwable failure) {}

    private Bounded() {}

    static <T> Result<T> call(
            String name,
            Duration budget,
            Duration grace,
            BooleanSupplier stopping,
            Runnable onTimeout,
            Callable<T> task) {
        return call(name, budget, grace, stopping, () -> grace, onTimeout, task);
    }

    /**
     * @param stopWait how long the caller may still wait for the code once the backend is stopping (the time left of
     *     the stop grace, less what the database writes that follow need); the wait for the code never lasts longer
     *     than that, whatever the verdict is, and never longer than {@code grace}
     */
    static <T> Result<T> call(
            String name,
            Duration budget,
            Duration grace,
            BooleanSupplier stopping,
            Supplier<Duration> stopWait,
            Runnable onTimeout,
            Callable<T> task) {
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = Thread.ofPlatform().name(name).daemon().unstarted(() -> {
            try {
                value.set(task.call());
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        });
        thread.start();
        long end = System.nanoTime() + budget.toNanos();
        try {
            while (!thread.join(SLICE)) {
                if (stopping.getAsBoolean()) {
                    return stopAndWait(thread, grace, Status.STOPPED, stopping, stopWait, onTimeout);
                }
                if (System.nanoTime() - end >= 0) {
                    return stopAndWait(thread, grace, Status.TIMED_OUT, stopping, stopWait, onTimeout);
                }
            }
        } catch (InterruptedException lastResort) {
            // the owner of the worker gave up waiting for it to stop: the code is asked to stop and the wait ends
            return stopAndWait(thread, grace, Status.STOPPED, stopping, stopWait, onTimeout);
        }
        Throwable thrown = failure.get();
        if (thrown instanceof InterruptedException && stopping.getAsBoolean()) {
            // the code saw the stop through its Cancellation and left by the exception that the contract asks for
            return new Result<>(Status.STOPPED, null, null);
        }
        return thrown == null
                ? new Result<>(Status.DONE, value.get(), null)
                : new Result<>(Status.FAILED, null, thrown);
    }

    /** Asks the code to stop and waits for it: the verdict is the one given, whether it returns or is abandoned. */
    private static <T> Result<T> stopAndWait(
            Thread thread,
            Duration grace,
            Status verdict,
            BooleanSupplier stopping,
            Supplier<Duration> stopWait,
            Runnable onTimeout) {
        onTimeout.run();
        thread.interrupt();
        long end = System.nanoTime() + grace.toNanos();
        try {
            while (thread.isAlive()) {
                long limit = end;
                if (stopping.getAsBoolean()) {
                    // a backend that is stopping has only what is left of its grace: the module grace is not that long
                    long stopEnd = System.nanoTime() + stopWait.get().toNanos();
                    limit = stopEnd - end < 0 ? stopEnd : end;
                }
                if (System.nanoTime() - limit >= 0) {
                    break;
                }
                thread.join(SLICE);
            }
        } catch (InterruptedException lastResort) {
            Thread.currentThread().interrupt();
        }
        if (thread.isAlive()) {
            LOG.errorf(
                    "The thread %s did not return after it was asked to stop and is abandoned: a defect of the module",
                    thread.getName());
        }
        return new Result<>(verdict, null, null);
    }
}
