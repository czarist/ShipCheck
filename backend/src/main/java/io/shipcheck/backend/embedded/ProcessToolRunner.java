package io.shipcheck.backend.embedded;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * The real {@link ToolRunner}: a child process with an environment built from nothing (so a {@code PGPASSWORD},
 * {@code PGOPTIONS} or {@code PGSERVICE} of the user's shell never reaches a tool), output in a file of ours (so no
 * pipe can fill up or be inherited by the postmaster that {@code pg_ctl start} leaves behind), and a time limit.
 * {@link #cancel()} ends the tool that runs, and what it started, from another thread.
 */
final class ProcessToolRunner implements ToolRunner {

    /** What a PostgreSQL tool needs from the environment, case-insensitively (Windows needs SystemRoot for sockets). */
    private static final Set<String> KEPT = Set.of("path", "systemroot", "windir", "temp", "tmp", "tmpdir");

    private static final int TAIL_BYTES = 4096;

    private final Path outputFile;
    private final Object lock = new Object();
    private boolean cancelled;
    private Process current;

    ProcessToolRunner(Path outputFile) {
        this.outputFile = outputFile;
    }

    @Override
    public ToolResult run(List<String> command, Duration timeout) throws IOException {
        return execute(command, timeout, true);
    }

    @Override
    public ToolResult runCleanup(List<String> command, Duration timeout) throws IOException {
        return execute(command, timeout, false);
    }

    private ToolResult execute(List<String> command, Duration timeout, boolean cancellable) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command);
        Map<String, String> environment = builder.environment();
        Map<String, String> inherited = Map.copyOf(environment);
        environment.clear();
        inherited.forEach((name, value) -> {
            if (KEPT.contains(name.toLowerCase(Locale.ROOT))) {
                environment.put(name, value);
            }
        });
        environment.put("LC_ALL", "C");
        builder.redirectErrorStream(true);
        builder.redirectOutput(outputFile.toFile());
        builder.redirectInput(ProcessBuilder.Redirect.from(nullDevice()));
        Process process;
        synchronized (lock) {
            if (cancellable && cancelled) {
                return new ToolResult(-1, false, true, "");
            }
            process = builder.start();
            if (cancellable) {
                current = process;
            }
        }
        boolean finished;
        try {
            finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finished = false;
        }
        boolean wasCancelled;
        synchronized (lock) {
            current = null;
            wasCancelled = cancellable && cancelled;
        }
        if (!finished) {
            kill(process);
        }
        return new ToolResult(finished ? process.exitValue() : -1, !finished && !wasCancelled, wasCancelled, tail());
    }

    @Override
    public void cancel() {
        Process running;
        synchronized (lock) {
            cancelled = true;
            running = current;
        }
        if (running != null) {
            // the thread that runs the tool sees it end and returns; nothing waits here
            killTree(running);
        }
    }

    /**
     * The descendants first, again until none is left (a {@code pg_ctl} that is forking the server while it is being
     * killed would otherwise leave it behind, out of the snapshot), then the tool itself. A server that still escapes
     * this is found by {@link EmbeddedPostgres}, through the pid file and the identity proof.
     */
    private static void killTree(Process process) {
        for (int round = 0; round < 3; round++) {
            List<ProcessHandle> children = process.descendants().toList();
            if (children.isEmpty()) {
                break;
            }
            children.forEach(ProcessHandle::destroyForcibly);
        }
        process.destroyForcibly();
    }

    /** The tool and everything it started (the server that {@code pg_ctl start} is waiting for, the backends of {@code initdb}). */
    private static void kill(Process process) {
        killTree(process);
        try {
            process.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static java.io.File nullDevice() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return new java.io.File(windows ? "NUL" : "/dev/null");
    }

    private String tail() {
        try {
            byte[] all = Files.readAllBytes(outputFile);
            int from = Math.max(0, all.length - TAIL_BYTES);
            return new String(all, from, all.length - from, StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            return "";
        }
    }
}
