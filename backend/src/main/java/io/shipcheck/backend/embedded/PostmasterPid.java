package io.shipcheck.backend.embedded;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * The first lines of {@code postmaster.pid}, which a PostgreSQL server writes at start and removes at a clean stop:
 * the process id, the data folder it serves, the time it started (seconds since the epoch) and the port it listens on.
 *
 * @param startEpoch the third line, or -1 when it is missing or not a number
 */
record PostmasterPid(long pid, String dataDirectory, int port, long startEpoch) {

    PostmasterPid(long pid, String dataDirectory, int port) {
        this(pid, dataDirectory, port, -1);
    }

    /** The parsed file; empty when it does not exist or is not what a postmaster writes. */
    static Optional<PostmasterPid> read(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 4096) {
            return Optional.empty();
        }
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        if (lines.size() < 4) {
            return Optional.empty();
        }
        try {
            long pid = Long.parseLong(lines.get(0).strip());
            int port = Integer.parseInt(lines.get(3).strip());
            return pid > 0 ? Optional.of(new PostmasterPid(pid, lines.get(1).strip(), port, epoch(lines.get(2)))) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static long epoch(String line) {
        try {
            return Long.parseLong(line.strip());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
