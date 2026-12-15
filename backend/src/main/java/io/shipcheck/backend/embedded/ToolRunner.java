package io.shipcheck.backend.embedded;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/**
 * Runs a PostgreSQL tool ({@code initdb}, {@code pg_ctl}) to its end. The command is an argument list, never a
 * shell line, and carries no secret: the password reaches {@code initdb} as a file name.
 */
public interface ToolRunner {

    /**
     * @param command the executable and its arguments
     * @param timeout the longest the tool may run; it is killed after that
     * @return the exit code and the last of its output; never null. After {@link #cancel()} no tool is started
     *     (the result is {@code -1} and {@link ToolResult#cancelled()})
     */
    ToolResult run(List<String> command, Duration timeout) throws IOException;

    /**
     * Runs a tool that puts things right (a {@code pg_ctl stop}): the same as {@link #run}, but a {@link #cancel()} neither
     * refuses it nor ends it, so a stop request can still stop the server.
     */
    ToolResult runCleanup(List<String> command, Duration timeout) throws IOException;

    /**
     * Ends the tool that runs now, with everything it started, and refuses every later {@link #run}. It never blocks
     * and may be called from any thread: it is how a stop request reaches a start that is in the middle of a tool.
     */
    void cancel();

    /** The outcome of one run: {@code output} is the tail of stdout and stderr together. */
    record ToolResult(int exitCode, boolean timedOut, boolean cancelled, String output) {

        public ToolResult(int exitCode, boolean timedOut, String output) {
            this(exitCode, timedOut, false, output);
        }

        public boolean ok() {
            return exitCode == 0 && !timedOut && !cancelled;
        }
    }
}
