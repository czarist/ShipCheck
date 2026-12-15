package io.shipcheck.backend.module;

/** Cooperative stop: a module checks it at least at each file. */
public interface Cancellation {

    boolean isCancelled();

    default void throwIfCancelled() throws InterruptedException {
        if (isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("the run was asked to stop");
        }
    }
}
