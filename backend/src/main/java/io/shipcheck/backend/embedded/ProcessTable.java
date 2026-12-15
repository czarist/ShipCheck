package io.shipcheck.backend.embedded;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** What the embedded database needs to know about the processes of the machine (a seam: tests give a fake table). */
public interface ProcessTable {

    /**
     * What the system says about a live process: the name of its program, its arguments, when it started and the
     * folder it works in. Each part the system does not tell is empty (the arguments of another user's process, for
     * example); nothing is guessed.
     */
    record Details(String command, List<String> arguments, Optional<Instant> startedAt, Optional<Path> workingDirectory) {

        public Details {
            arguments = List.copyOf(arguments);
        }

        /** The program's file name in lower case: {@code postgres}, {@code postgres.exe}, {@code chrome}. */
        public String program() {
            Path name = command == null || command.isBlank() ? null : Path.of(command).getFileName();
            return name == null ? "" : name.toString().toLowerCase(Locale.ROOT);
        }
    }

    /** True when a process with this id exists and has not ended (a zombie that nobody reaped has ended). */
    boolean isAlive(long pid);

    /** What is known of the process, empty when no live process has this id. */
    Optional<Details> details(long pid);

    /** True when the process exists and is a PostgreSQL server ({@code postgres} or {@code postgres.exe}). */
    default boolean isPostgres(long pid) {
        return details(pid).map(Details::program).filter(name -> name.equals("postgres") || name.equals("postgres.exe")).isPresent();
    }

    /** The real table: the processes of the machine as the JDK sees them. */
    ProcessTable SYSTEM = new ProcessTable() {
        @Override
        public Optional<Details> details(long pid) {
            return ProcessHandle.of(pid).filter(handle -> isAlive(handle.pid())).map(handle -> {
                ProcessHandle.Info info = handle.info();
                List<String> arguments = info.arguments().map(List::of).orElse(List.of());
                return new Details(info.command().orElse(""), arguments, info.startInstant(), workingDirectory(pid));
            });
        }

        @Override
        public boolean isAlive(long pid) {
            return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) && !zombie(pid);
        }
    };

    /** Linux: where the process works ({@code /proc/<pid>/cwd}); empty elsewhere or when it cannot be read. */
    static Optional<Path> workingDirectory(long pid) {
        try {
            return Optional.of(Files.readSymbolicLink(Path.of("/proc", Long.toString(pid), "cwd")));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    /**
     * Linux: a process that ended and whose parent has not collected it (a container without an init process leaves
     * the orphans of a killed server that way) still has a process id but is not running. State {@code Z} of
     * {@code /proc/<pid>/stat}; false elsewhere or when the file cannot be read.
     */
    static boolean zombie(long pid) {
        try {
            String stat = Files.readString(Path.of("/proc", Long.toString(pid), "stat"), StandardCharsets.ISO_8859_1);
            int end = stat.lastIndexOf(')');
            return end >= 0 && end + 2 < stat.length() && stat.charAt(end + 2) == 'Z';
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
