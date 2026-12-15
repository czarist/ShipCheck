package io.shipcheck.backend.embedded;

import java.io.IOException;
import java.io.InputStream;

/**
 * Standard input as a lifeline ({@code docs/desktop.md} 2.6, {@code DECISIONS.md} #25 point 7): Electron keeps the
 * pipe open for the whole life of the backend and never writes to it, so end of file (or a broken pipe) means the
 * shell is gone or asks the backend to stop. Anything that is written is read and ignored.
 */
final class StdinLifeline {

    private StdinLifeline() {}

    /** Reads {@code input} on a daemon thread until it ends, then runs {@code onClosed} once. */
    static Thread start(InputStream input, Runnable onClosed) {
        Thread thread = new Thread(
                () -> {
                    byte[] buffer = new byte[256];
                    try {
                        while (input.read(buffer) >= 0) {
                            // nothing is ever expected here: only the end matters
                        }
                    } catch (IOException e) {
                        // a broken pipe is the same as an end of file
                    }
                    onClosed.run();
                },
                "stdin-lifeline");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
