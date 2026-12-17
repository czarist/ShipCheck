package io.shipcheck.backend.ingest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Extracts a zip into the folder of its run, entry by entry, and records what it did in the session. It follows
 * the rules of docs/api.md, "Zip", "Entry names" and "Limits and budgets":
 *
 * <ul>
 *   <li>the names are checked before anything is written; a file is created only below the run folder, as a new
 *       regular file readable by its owner alone, never over another file and never as a link;
 *   <li>the declared sizes are trusted for nothing: the bytes really inflated are counted against the limits,
 *       the entry must end with exactly its declared size and CRC-32, and a header that lies makes the entry
 *       {@code unreadable} (the partial file is deleted, and the bytes it wrote still count toward the total);
 *   <li>entries whose data overlap (the quine bomb shares one run of data between thousands of names) are
 *       {@code unreadable} too;
 *   <li>only the stored and deflated methods are read, and an entry that is itself an archive is extracted as an
 *       ordinary file and never opened.
 * </ul>
 *
 * Memory is bounded by the entry limit: one record, two buffers, a digest of every name seen (to find duplicates)
 * and the offset of every entry that has data (to find overlaps), about 25 bytes per entry in all.
 *
 * <p>That the disk is full is decided from the file store alone (the usable space compared with what the failed
 * write needed), never from the text of an exception: the text is the system's, in its language, and it carries
 * the name of the entry, which the archive chose.
 */
final class ZipExtractor {

    /** What the extraction asks of the disk of the run folder (a seam: tests give a number, or a disk that fails). */
    interface Disk {
        /** The usable space where the run folder is, in bytes. */
        long usable() throws IOException;

        /** Creates the new file, owner-only; it fails when the name exists, whatever it is. */
        SeekableByteChannel create(Path file) throws IOException;

        /** Creates the folders of a path that are missing, owner-only. */
        void createDirectories(Path directory) throws IOException;
    }

    /** A write needs at least one block of the file store, whatever its size. */
    static final long MIN_NEEDED = 4096;

    private static final int INPUT_BUFFER = 32 * 1024;
    private static final int OUTPUT_BUFFER = 64 * 1024;
    /** Rounds in which the inflater neither produced nor asked for input: it is stuck, whatever the data says. */
    private static final int MAX_IDLE_ROUNDS = 8;

    private final ZipArchive archive;
    private final Path root;
    private final IngestSession session;
    private final IngestLimits limits;
    private final ZipNames names = new ZipNames();
    private final DigestSet seen = new DigestSet();
    private final OffsetIndex offsets = new OffsetIndex();
    private final byte[] input = new byte[INPUT_BUFFER];
    private final byte[] output = new byte[OUTPUT_BUFFER];
    private Path lastParent;
    private Disk disk;
    private SkipReason verdict;
    private boolean stopped;
    private long lastSize;
    private long lastChunk;

    /** {@code root} is the real path of the (empty) folder of the run. */
    ZipExtractor(ZipArchive archive, Path root, IngestSession session) {
        this.archive = archive;
        this.root = root;
        this.session = session;
        this.limits = session.limits();
    }

    void extractAll(Disk disk) throws IOException {
        this.disk = disk;
        long declared = survey();
        long needed = declared > Long.MAX_VALUE - limits.minFreeBytes() ? Long.MAX_VALUE : declared + limits.minFreeBytes();
        long usable;
        try {
            usable = disk.usable();
        } catch (IOException e) {
            throw new IngestFailure(IngestFailure.Cause.INTERNAL);
        }
        if (usable < needed) {
            throw new IngestFailure(IngestFailure.Cause.NO_SPACE);
        }
        archive.records(this::process);
    }

    /**
     * A write failed: the disk is full when the file store has less usable space than that write needed (at least
     * one block). When the store cannot be asked, or has the room, the failure is about the entry, not the disk.
     */
    private boolean diskIsFull(long needed) {
        try {
            return disk.usable() < Math.max(needed, MIN_NEEDED);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * One pass over the directory before anything is written: the offsets of the entries that have data (so
     * overlaps can be found) and the sum of the declared sizes of the entries that will be extracted, at most the
     * byte limit (for the free space guard). It stops once it has seen one entry more than the limit allows, because
     * the extraction stops there.
     */
    private long survey() throws IOException {
        long[] declared = {0};
        long[] files = {0};
        archive.records(record -> {
            session.checkpoint();
            if (record.isDirectory()) {
                return true;
            }
            files[0]++;
            offsets.add(record.localOffset());
            if (willBeExtracted(record)) {
                declared[0] = declared[0] > Long.MAX_VALUE - record.size() ? Long.MAX_VALUE : declared[0] + record.size();
            }
            return files[0] <= limits.maxFiles();
        });
        offsets.seal();
        return Math.min(declared[0], limits.maxTotalBytes());
    }

    private boolean willBeExtracted(ZipRecord record) {
        ZipNames.Decoded decoded = names.decode(record.name(), record.utf8());
        EntryNames.Verdict verdict = EntryNames.check(decoded.text(), decoded.undecodable());
        return verdict.skip() == null && lateReason(record, verdict.path()) == null;
    }

    private boolean process(ZipRecord record) throws IOException {
        session.checkpoint();
        if (record.isDirectory()) {
            return true;
        }
        ZipNames.Decoded decoded = names.decode(record.name(), record.utf8());
        if (!session.admit()) {
            return false;
        }
        EntryNames.Verdict named = EntryNames.check(decoded.text(), decoded.undecodable());
        if (named.skip() != null) {
            session.skip(named.skip(), decoded.text());
            return true;
        }
        String path = named.path();
        boolean first = seen.add(EntryNames.foldedKey(path));
        session.namesRemembered(seen.size());
        if (!first) {
            session.skip(SkipReason.DUPLICATE_NAME, decoded.text());
            return true;
        }
        SkipReason reason = lateReason(record, path);
        if (reason != null) {
            session.skip(reason, decoded.text());
            return true;
        }
        return extract(record, path, decoded.text());
    }

    /** Rules 5 to 11 as far as the header shows them. */
    private SkipReason lateReason(ZipRecord record, String path) {
        SkipReason reason = EntryNames.tooLong(path, limits);
        if (reason != null) {
            return reason;
        }
        if (record.isUnixSymlink()) {
            return SkipReason.SYMLINK;
        }
        if (record.isUnixSpecial()) {
            return SkipReason.SPECIAL_FILE;
        }
        if (record.encrypted()) {
            return SkipReason.ENCRYPTED;
        }
        if (record.method() != 0 && record.method() != 8) {
            return SkipReason.UNSUPPORTED_COMPRESSION;
        }
        if (record.size() > limits.maxFileBytes()) {
            return SkipReason.TOO_LARGE;
        }
        return null;
    }

    /** Returns false when an aggregate limit stopped the extraction. */
    private boolean extract(ZipRecord record, String path, String name) throws IOException {
        long start;
        try {
            start = archive.dataStart(record);
            if (!offsets.fitsBeforeTheNext(record.localOffset(), start + record.compressedSize())) {
                throw new ZipFormatException("the data of the entry overlaps another entry");
            }
        } catch (ZipFormatException e) {
            session.skip(SkipReason.UNREADABLE, name);
            return true;
        }
        Path target;
        try {
            target = targetOf(path);
        } catch (IOException | InvalidPathException e) {
            if (e instanceof IOException && diskIsFull(0)) {
                throw new IngestFailure(IngestFailure.Cause.NO_SPACE);
            }
            session.skip(SkipReason.UNREADABLE, name);
            return true;
        }
        verdict = null;
        stopped = false;
        lastSize = 0;
        lastChunk = 0;
        SeekableByteChannel out;
        try {
            out = disk.create(target);
        } catch (IOException e) {
            if (diskIsFull(0)) {
                throw new IngestFailure(IngestFailure.Cause.NO_SPACE);
            }
            // nothing was created, so there is nothing of ours to delete (a name that exists is another entry's)
            session.skip(SkipReason.UNREADABLE, name);
            return true;
        }
        boolean complete = false;
        try (out) {
            SkipReason reason = copy(record, start, out);
            complete = reason == null && !stopped;
            if (reason != null) {
                verdict = reason;
            }
        } catch (ZipFormatException e) {
            verdict = SkipReason.UNREADABLE;
        } catch (IOException e) {
            if (diskIsFull(lastChunk)) {
                throw new IngestFailure(IngestFailure.Cause.NO_SPACE);
            }
            verdict = SkipReason.UNREADABLE;
        } finally {
            if (!complete) {
                try {
                    Files.deleteIfExists(target);
                } catch (IOException e) {
                    // the whole folder is deleted when the run ends
                }
            }
        }
        if (stopped) {
            return false;
        }
        if (verdict != null) {
            session.skip(verdict, name);
        } else {
            session.artifact(path, lastSize);
        }
        return true;
    }

    private SkipReason copy(ZipRecord record, long start, SeekableByteChannel out) throws IOException {
        if (record.size() == 0 && record.compressedSize() == 0) {
            return record.crc() == 0 ? null : SkipReason.UNREADABLE;
        }
        return record.method() == 0 ? stored(record, start, out) : deflated(record, start, out);
    }

    private SkipReason stored(ZipRecord record, long start, SeekableByteChannel out) throws IOException {
        if (record.compressedSize() != record.size()) {
            return SkipReason.UNREADABLE;
        }
        CRC32 crc = new CRC32();
        long done = 0;
        while (done < record.size()) {
            session.checkpoint();
            int count = (int) Math.min(output.length, record.size() - done);
            archive.read(start + done, output, 0, count);
            done += count;
            if (!write(out, count, done, done, record.size())) {
                return verdict;
            }
            crc.update(output, 0, count);
        }
        if (crc.getValue() != record.crc()) {
            return SkipReason.UNREADABLE;
        }
        lastSize = done;
        return null;
    }

    private SkipReason deflated(ZipRecord record, long start, SeekableByteChannel out) throws IOException {
        Inflater inflater = new Inflater(true);
        try {
            CRC32 crc = new CRC32();
            long fed = 0;
            long produced = 0;
            int idle = 0;
            while (true) {
                session.checkpoint();
                // All the input may be consumed while the inflater still holds output it could not fit in the last
                // buffer (a long match at the end of a highly compressed entry): only an inflate that yields nothing
                // with no input left proves the data ended early.
                if (inflater.needsInput() && fed < record.compressedSize()) {
                    long left = record.compressedSize() - fed;
                    int count = (int) Math.min(input.length, left);
                    archive.read(start + fed, input, 0, count);
                    fed += count;
                    inflater.setInput(input, 0, count);
                }
                int count;
                try {
                    count = inflater.inflate(output);
                } catch (DataFormatException e) {
                    throw new ZipFormatException("the data does not inflate");
                }
                if (count == 0 && !inflater.finished() && inflater.needsInput() && fed >= record.compressedSize()) {
                    throw new ZipFormatException("the data ends before the compressed stream does");
                }
                idle = count > 0 || inflater.needsInput() ? 0 : idle + 1;
                if (idle > MAX_IDLE_ROUNDS) {
                    throw new ZipFormatException("the stream makes no progress");
                }
                if (count > 0) {
                    produced += count;
                    if (!write(out, count, produced, inflater.getBytesRead(), record.size())) {
                        return verdict;
                    }
                    crc.update(output, 0, count);
                } else if (inflater.needsDictionary()) {
                    throw new ZipFormatException("the stream asks for a dictionary");
                }
                if (inflater.finished()) {
                    break;
                }
            }
            if (produced != record.size() || crc.getValue() != record.crc()) {
                return SkipReason.UNREADABLE;
            }
            lastSize = produced;
            return null;
        } finally {
            inflater.end();
        }
    }

    /**
     * Writes one chunk of {@code output} after the checks of the limits, in the order of the rules: the file limit by
     * the bytes really produced, the compression ratio, a header that lies about the size, and the byte limit of
     * the whole extraction. False means the entry ends here: {@code verdict} says why, or, when the aggregate limit
     * stopped everything, {@code stopped} is set and the verdict is empty.
     */
    private boolean write(SeekableByteChannel out, int count, long produced, long consumed, long declared)
            throws IOException {
        if (produced > limits.maxFileBytes()) {
            verdict = SkipReason.TOO_LARGE;
            return false;
        }
        if (produced > limits.ratioThresholdBytes()
                && produced > saturatedProduct(limits.maxCompressionRatio(), Math.max(consumed, 1L))) {
            verdict = SkipReason.RATIO_EXCEEDED;
            return false;
        }
        if (produced > declared) {
            verdict = SkipReason.UNREADABLE;
            return false;
        }
        if (count > session.byteRoom()) {
            session.byteLimitReached();
            stopped = true;
            return false;
        }
        lastChunk = count;
        ByteBuffer buffer = ByteBuffer.wrap(output, 0, count);
        while (buffer.hasRemaining()) {
            out.write(buffer);
        }
        session.bytesWritten(count);
        return true;
    }

    private static long saturatedProduct(long a, long b) {
        return a > Long.MAX_VALUE / b ? Long.MAX_VALUE : a * b;
    }

    /** The path of the file inside the run folder; it and its parent are checked to be inside, and real. */
    private Path targetOf(String path) throws IOException {
        Path target = root.resolve(path).normalize();
        if (!target.startsWith(root) || target.equals(root)) {
            throw new IOException("the path leaves the run folder");
        }
        Path parent = target.getParent();
        if (!parent.equals(lastParent)) {
            if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
                disk.createDirectories(parent);
            }
            if (!parent.toRealPath().startsWith(root)) {
                throw new IOException("the folder leaves the run folder");
            }
            lastParent = parent;
        }
        return target;
    }

    /** The offsets of the local headers of the entries that have data, sorted once the survey is over. */
    private static final class OffsetIndex {

        private long[] values = new long[1024];
        private int size;

        void add(long value) {
            if (size == values.length) {
                values = Arrays.copyOf(values, size * 2);
            }
            values[size++] = value;
        }

        void seal() {
            Arrays.sort(values, 0, size);
        }

        /** False when another entry starts at the same offset, or the entry runs past the start of the next one. */
        boolean fitsBeforeTheNext(long offset, long end) {
            int low = 0;
            int high = size;
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (values[middle] < offset) {
                    low = middle + 1;
                } else {
                    high = middle;
                }
            }
            if (low >= size || values[low] != offset) {
                return true;
            }
            int next = low + 1;
            if (next < size && values[next] == offset) {
                return false;
            }
            return next >= size || end <= values[next];
        }
    }
}
