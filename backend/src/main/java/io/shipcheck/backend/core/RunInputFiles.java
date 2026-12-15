package io.shipcheck.backend.core;

import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.SkippedEntry;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * The only way a module reaches the input of a run (docs/module-interface.md, "What a module receives"): the
 * inventory that the ingestion stored, and a read-only reader of the files of the folder (the input itself, or what a
 * zip was extracted into). There is no path, no file handle and nothing to write with.
 *
 * <p>A file is opened again at read time and every time under the same rules, because a folder is read in place and
 * can change during a run: the entry must be one of the inventory, it must still be a regular file (a link, a pipe or
 * a device that took its place is refused, and a pipe is never opened), its real path must still be inside the root,
 * and it is opened without following a link. What is read is at most the size that the inventory recorded. A failure
 * is an {@link IOException}: the ones this class raises have no path in their message, the ones of the file system do,
 * so what a module lets propagate is logged by class only, as everything else (docs/api.md, "Untrusted text").
 */
public final class RunInputFiles implements InputFiles {

    private final Path root;
    private final Path realRoot;
    private final List<FileEntry> entries;
    private final List<SkippedEntry> skipped;
    private final boolean skippedComplete;

    /**
     * An input whose ingestion skipped nothing that it could name.
     *
     * @param root the input folder, or the folder a zip was extracted into
     * @param entries the inventory in the ordinal order of the path ({@code ArtifactRepository.inventory})
     * @throws IOException when the root cannot be resolved (it vanished)
     */
    public RunInputFiles(Path root, List<FileEntry> entries) throws IOException {
        this(root, entries, List.of(), true);
    }

    /**
     * @param skipped what {@code core.entry_skipped} recorded, sorted by path and then reason ({@code
     *     ArtifactRepository.skipped})
     * @param skippedComplete false when the core had to drop some of those findings
     */
    public RunInputFiles(Path root, List<FileEntry> entries, List<SkippedEntry> skipped, boolean skippedComplete)
            throws IOException {
        this.root = root;
        this.realRoot = root.toRealPath();
        this.entries = Collections.unmodifiableList(entries);
        this.skipped = List.copyOf(skipped);
        this.skippedComplete = skippedComplete;
    }

    @Override
    public List<FileEntry> entries() {
        return entries;
    }

    @Override
    public List<SkippedEntry> skippedEntries() {
        return skipped;
    }

    @Override
    public boolean skippedEntriesComplete() {
        return skippedComplete;
    }

    @Override
    public Optional<FileEntry> find(String path) {
        int low = 0;
        int high = entries.size() - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            int order = Text.compareCodePoints(entries.get(middle).path(), path);
            if (order == 0) {
                return Optional.of(entries.get(middle));
            }
            if (order < 0) {
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return Optional.empty();
    }

    @Override
    public InputStream open(FileEntry entry) throws IOException {
        if (entry == null || find(entry.path()).filter(entry::equals).isEmpty()) {
            throw new IOException("the file is not an entry of the inventory");
        }
        Path file = root.resolve(entry.path());
        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            throw new IOException("the entry is no longer a regular file");
        }
        if (!file.toRealPath().startsWith(realRoot)) {
            throw new IOException("the entry is no longer inside the input");
        }
        return new AtMost(Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS), entry.sizeBytes());
    }

    @Override
    public byte[] readUpTo(FileEntry entry, int maxBytes) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes is negative");
        }
        try (InputStream in = open(entry)) {
            return in.readNBytes(maxBytes);
        }
    }

    /**
     * Delivers no more than the size the inventory recorded, whatever the file has grown to, and says so: when a reader
     * that has had every recorded byte asks for more and the file has more, the read fails with an {@link IOException}
     * (docs/module-interface.md 0.1.5), so a module cannot take the prefix of a grown file for the file. A reader that
     * stops at the recorded size never asks, and sees no difference.
     */
    private static final class AtMost extends FilterInputStream {

        private long remaining;
        private boolean ended;
        private boolean grown;

        AtMost(InputStream in, long limit) {
            super(in);
            this.remaining = Math.max(limit, 0);
        }

        /** The recorded size has been delivered: end of file, or a file that is larger than the inventory says. */
        private int beyond() throws IOException {
            if (!grown && !ended) {
                if (super.read() >= 0) {
                    grown = true;
                } else {
                    ended = true;
                }
            }
            if (grown) {
                throw new IOException("the file is larger than the inventory says");
            }
            return -1;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return beyond();
            }
            int next = super.read();
            if (next >= 0) {
                remaining--;
            }
            return next;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (remaining <= 0) {
                return beyond();
            }
            int count = super.read(buffer, offset, (int) Math.min(length, remaining));
            if (count > 0) {
                remaining -= count;
            }
            return count;
        }

        @Override
        public long skip(long n) throws IOException {
            if (n <= 0 || remaining <= 0) {
                return 0;
            }
            long skipped = super.skip(Math.min(n, remaining));
            remaining -= Math.max(skipped, 0);
            return skipped;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(super.available(), remaining);
        }

        @Override
        public boolean markSupported() {
            return false;
        }
    }
}
