package io.shipcheck.backend.embedded;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Whether the process that a {@code postmaster.pid} names is the PostgreSQL server of this data folder. A process id
 * is only a number: after a reboot or a crash it may belong to any program, or to the server of another folder, and
 * {@code pg_ctl stop} would signal whatever has it. So nothing is stopped before this proves it, from three things the
 * system tells about the process itself:
 *
 * <ol>
 *   <li>its program is {@code postgres};
 *   <li>it started when the pid file says (the third line, within {@link #START_TOLERANCE}; the system and the server
 *       read the clock at different moments, a recycled number would start at another time);
 *   <li>it was started on this folder: its arguments hold {@code -D <this folder>}, or it works in this folder (a
 *       postmaster changes its directory to the data folder).
 * </ol>
 */
final class ServerIdentity {

    /**
     * The JDK derives the start of a process from a boot time that it reads once, in whole seconds, and in a
     * container or a virtual machine whose clock was stepped since that is off by many seconds: 3 s and 17 s were seen
     * on Docker Desktop, in the same test, in two runs (a window of 3 s, then of 10 s, failed). So the start time is
     * a coarse sanity check and not the proof: the program and the folder carry that (a process that runs {@code
     * postgres} on this very folder holds it, whenever it started); a start time further off than this is a refusal,
     * never a stop and never a deletion.
     */
    static final Duration START_TOLERANCE = Duration.ofSeconds(60);

    enum Verdict {
        /** Proven: this is the server of this folder. */
        OURS,
        /** Proven otherwise: another program, another start time or another folder. */
        NOT_OURS,
        /** A PostgreSQL that may be ours but the system does not say enough to tell: it is left alone and the start refused. */
        UNPROVEN
    }

    private ServerIdentity() {}

    static Verdict judge(PostmasterPid file, Path cluster, ProcessTable.Details process) {
        String program = process.program();
        if (!program.equals("postgres") && !program.equals("postgres.exe")) {
            return Verdict.NOT_OURS;
        }
        if (!sameFolder(file.dataDirectory(), cluster)) {
            return Verdict.NOT_OURS;
        }
        Optional<Boolean> byArguments = argumentsNameFolder(process.arguments(), cluster);
        Optional<Boolean> byDirectory = process.workingDirectory().map(directory -> sameFolder(directory.toString(), cluster));
        if (byArguments.equals(Optional.of(false)) || byDirectory.equals(Optional.of(false))) {
            // a PostgreSQL that was started on another folder: its number is in our file by accident
            return Verdict.NOT_OURS;
        }
        boolean folderMatches = byArguments.orElse(false) || byDirectory.orElse(false);
        boolean startsWhenTheFileSays = file.startEpoch() > 0
                && process.startedAt()
                        .map(started -> Duration.between(Instant.ofEpochSecond(file.startEpoch()), started).abs().compareTo(START_TOLERANCE) <= 0)
                        .orElse(false);
        // A time that differs, with the folder right, is not proof of anything either way (a clock that moved, a
        // server that someone else started on this folder): that is a refusal, not a stop and not a deletion.
        return folderMatches && startsWhenTheFileSays ? Verdict.OURS : Verdict.UNPROVEN;
    }

    /**
     * What the arguments say about the folder: empty when they name none, true when the one they name ({@code -D
     * <folder>}, {@code -D<folder>} or {@code --pgdata=<folder>}) is this one, false when it is another.
     */
    private static Optional<Boolean> argumentsNameFolder(List<String> arguments, Path cluster) {
        Optional<Boolean> named = Optional.empty();
        for (int i = 0; i < arguments.size(); i++) {
            String argument = arguments.get(i);
            String folder = null;
            if (argument.equals("-D") && i + 1 < arguments.size()) {
                folder = arguments.get(i + 1);
            } else if (argument.startsWith("-D") && argument.length() > 2) {
                folder = argument.substring(2);
            } else if (argument.startsWith("--pgdata=")) {
                folder = argument.substring("--pgdata=".length());
            }
            if (folder != null) {
                if (!sameFolder(folder, cluster)) {
                    return Optional.of(false);
                }
                named = Optional.of(true);
            }
        }
        return named;
    }

    static boolean sameFolder(String recorded, Path cluster) {
        try {
            return Path.of(recorded).toRealPath().equals(cluster.toRealPath());
        } catch (IOException | RuntimeException e) {
            try {
                return Path.of(recorded).normalize().equals(cluster.toAbsolutePath().normalize());
            } catch (RuntimeException invalid) {
                return false;
            }
        }
    }

    /** What the system told about the process, for the message of a refusal (no secret is in any of it). */
    static String describe(PostmasterPid file, Optional<ProcessTable.Details> process) {
        return process
                .map(details -> "program " + details.program() + ", started " + details.startedAt().map(Instant::toString).orElse("unknown")
                        + ", the pid file says " + file.startEpoch() + ", arguments " + details.arguments() + ", folder "
                        + details.workingDirectory().map(Path::toString).orElse("unknown"))
                .orElse("the system tells nothing about it");
    }

    /** The verdict for a live process; {@code NOT_OURS} when there is none. */
    static Verdict judge(PostmasterPid file, Path cluster, Optional<ProcessTable.Details> process) {
        return process.map(details -> judge(file, cluster, details)).orElse(Verdict.NOT_OURS);
    }
}
