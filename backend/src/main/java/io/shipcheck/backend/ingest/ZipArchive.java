package io.shipcheck.backend.ingest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A zip file read through its central directory, with a reader of its own instead of {@code java.util.zip} (which
 * fails the whole archive on a name it cannot decode and keeps every entry in memory) or a library (the flags
 * and Unix modes the contract needs are not exposed). The central directory is streamed, one record at a time
 * through a 64 KiB window, so an archive with a million entries needs no more memory than one with ten; every
 * length, count and offset is checked against the size of the file before it is used, so a lying archive is a
 * {@link ZipFormatException}, never a crash, an endless loop or an allocation of the size it claims.
 *
 * <p>Nothing of the archive is ever executed or loaded. Zip64 is supported; several disks are not.
 */
final class ZipArchive implements AutoCloseable {

    /** What to do with each record of the central directory; {@code false} stops the walk. */
    @FunctionalInterface
    interface Visitor {
        boolean visit(ZipRecord record) throws IOException;
    }

    private static final int END_OF_CENTRAL_DIRECTORY = 0x06054b50;
    private static final int ZIP64_LOCATOR = 0x07064b50;
    private static final int ZIP64_END_OF_CENTRAL_DIRECTORY = 0x06064b50;
    private static final int CENTRAL_HEADER = 0x02014b50;
    private static final int LOCAL_HEADER = 0x04034b50;
    private static final int DIGITAL_SIGNATURE = 0x05054b50;
    private static final int END_RECORD_SIZE = 22;
    private static final int CENTRAL_FIXED_SIZE = 46;
    private static final int LOCAL_FIXED_SIZE = 30;
    private static final int MAX_COMMENT = 0xFFFF;
    private static final byte[] NO_EXTRA = new byte[0];

    private final FileChannel channel;
    private final long fileSize;
    private final long directoryOffset;
    private final long directorySize;
    private final long entryCount;
    private final Window window;

    private ZipArchive(FileChannel channel, long fileSize, long directoryOffset, long directorySize, long entryCount) {
        this.channel = channel;
        this.fileSize = fileSize;
        this.directoryOffset = directoryOffset;
        this.directorySize = directorySize;
        this.entryCount = entryCount;
        this.window = new Window(channel);
    }

    /** Opens the file for reading once and reads the end of the archive. The caller closes the archive. */
    static ZipArchive open(Path path) throws IOException {
        FileChannel channel = FileChannel.open(path, StandardOpenOption.READ);
        try {
            return open(channel);
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    /**
     * True when the file has a central directory that can be read, every record of it (docs/api.md, "Zip"): the
     * directory is streamed through a 64 KiB window, so the check costs a read of the directory and no memory.
     */
    static boolean isReadable(Path path) {
        try (ZipArchive archive = open(path)) {
            archive.records(record -> true);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static ZipArchive open(FileChannel channel) throws IOException {
        long size = channel.size();
        if (size < END_RECORD_SIZE) {
            throw new ZipFormatException("the file is too short to be a zip archive");
        }
        int tailLength = (int) Math.min(size, END_RECORD_SIZE + MAX_COMMENT);
        byte[] tail = new byte[tailLength];
        readFully(channel, size - tailLength, tail, 0, tailLength);
        int end = -1;
        for (int i = tailLength - END_RECORD_SIZE; i >= 0; i--) {
            // the comment has to end the file: a record "inside" another record's comment is not the end of the archive
            if (le32(tail, i) == END_OF_CENTRAL_DIRECTORY && i + END_RECORD_SIZE + le16(tail, i + 20) == tailLength) {
                end = i;
                break;
            }
        }
        if (end < 0) {
            throw new ZipFormatException("no end of central directory record");
        }
        long endPosition = size - tailLength + end;
        long disk = le16(tail, end + 4);
        long directoryDisk = le16(tail, end + 6);
        long onThisDisk = le16(tail, end + 8);
        long total = le16(tail, end + 10);
        long directorySize = u32(tail, end + 12);
        long directoryOffset = u32(tail, end + 16);
        long limit = endPosition;
        // 0xFFFF and 0xFFFFFFFF say "look in the zip64 record" only where a zip64 locator ends the file's directory;
        // without one they are the values themselves (an archive can hold 65535 entries with no zip64 at all)
        long locatorPosition = endPosition - 20;
        boolean marker = onThisDisk == 0xFFFF || total == 0xFFFF || directorySize == 0xFFFFFFFFL || directoryOffset == 0xFFFFFFFFL;
        byte[] locator = null;
        if (marker && locatorPosition >= 0) {
            byte[] candidate = new byte[20];
            readFully(channel, locatorPosition, candidate, 0, 20);
            if (le32(candidate, 0) == ZIP64_LOCATOR) {
                locator = candidate;
            }
        }
        if (locator != null) {
            long recordDisk = u32(locator, 4);
            long recordPosition = le64(locator, 8);
            long disks = u32(locator, 16);
            if (recordDisk != 0 || disks > 1 || recordPosition < 0 || recordPosition > locatorPosition - 56) {
                throw new ZipFormatException("the zip64 locator is not valid");
            }
            byte[] record = new byte[56];
            readFully(channel, recordPosition, record, 0, 56);
            if (le32(record, 0) != ZIP64_END_OF_CENTRAL_DIRECTORY) {
                throw new ZipFormatException("the zip64 end of central directory record is missing");
            }
            disk = u32(record, 16);
            directoryDisk = u32(record, 20);
            onThisDisk = le64(record, 24);
            total = le64(record, 32);
            directorySize = le64(record, 40);
            directoryOffset = le64(record, 48);
            limit = recordPosition;
        }
        if (disk != 0 || directoryDisk != 0 || onThisDisk != total) {
            throw new ZipFormatException("an archive over several disks is not supported");
        }
        if (total < 0 || directorySize < 0 || directoryOffset < 0 || directoryOffset > limit || directorySize > limit - directoryOffset) {
            throw new ZipFormatException("the central directory does not fit in the file");
        }
        if (total > directorySize / CENTRAL_FIXED_SIZE) {
            throw new ZipFormatException("the central directory is too small for its entry count");
        }
        return new ZipArchive(channel, size, directoryOffset, directorySize, total);
    }

    /** The number of records the archive says it has (the walk checks it). */
    long entryCount() {
        return entryCount;
    }

    long fileSize() {
        return fileSize;
    }

    long directoryOffset() {
        return directoryOffset;
    }

    /**
     * Walks the central directory in order. A record that does not parse, or a directory that holds more or fewer
     * records than the archive says, is a {@link ZipFormatException}. The check of the end is made only when the
     * visitor has seen every record.
     */
    void records(Visitor visitor) throws IOException {
        long position = directoryOffset;
        long end = directoryOffset + directorySize;
        byte[] header = new byte[CENTRAL_FIXED_SIZE];
        for (long index = 0; index < entryCount; index++) {
            if (end - position < CENTRAL_FIXED_SIZE) {
                throw new ZipFormatException("the central directory is truncated");
            }
            window.readFully(position, header, 0, CENTRAL_FIXED_SIZE);
            if (le32(header, 0) != CENTRAL_HEADER) {
                throw new ZipFormatException("a central directory record has a wrong signature");
            }
            int nameLength = le16(header, 28);
            int extraLength = le16(header, 30);
            int commentLength = le16(header, 32);
            long recordSize = (long) CENTRAL_FIXED_SIZE + nameLength + extraLength + commentLength;
            if (end - position < recordSize) {
                throw new ZipFormatException("a central directory record runs past the directory");
            }
            byte[] name = new byte[nameLength];
            window.readFully(position + CENTRAL_FIXED_SIZE, name, 0, nameLength);
            byte[] extra = NO_EXTRA;
            if (extraLength > 0) {
                extra = new byte[extraLength];
                window.readFully(position + CENTRAL_FIXED_SIZE + nameLength, extra, 0, extraLength);
            }
            position += recordSize;
            if (!visitor.visit(record(header, name, extra))) {
                return;
            }
        }
        if (position != end && !(end - position >= 6 && signatureAt(position) == DIGITAL_SIGNATURE)) {
            throw new ZipFormatException("the central directory holds more records than the archive says");
        }
    }

    private int signatureAt(long position) throws IOException {
        byte[] signature = new byte[4];
        window.readFully(position, signature, 0, 4);
        return le32(signature, 0);
    }

    private static ZipRecord record(byte[] header, byte[] name, byte[] extra) throws ZipFormatException {
        int madeBy = le16(header, 4);
        long compressedSize = u32(header, 20);
        long size = u32(header, 24);
        long diskStart = le16(header, 34);
        long localOffset = u32(header, 42);
        boolean needSize = size == 0xFFFFFFFFL;
        boolean needCompressed = compressedSize == 0xFFFFFFFFL;
        boolean needOffset = localOffset == 0xFFFFFFFFL;
        boolean needDisk = diskStart == 0xFFFF;
        if (needSize || needCompressed || needOffset || needDisk) {
            boolean found = false;
            int offset = 0;
            while (offset + 4 <= extra.length) {
                int tag = le16(extra, offset);
                int length = le16(extra, offset + 2);
                offset += 4;
                if (offset + length > extra.length) {
                    throw new ZipFormatException("an extra field runs past the extra data");
                }
                if (tag == 1) {
                    found = true;
                    int p = offset;
                    int limit = offset + length;
                    if (needSize) {
                        size = zip64Value(extra, p, limit);
                        p += 8;
                    }
                    if (needCompressed) {
                        compressedSize = zip64Value(extra, p, limit);
                        p += 8;
                    }
                    if (needOffset) {
                        localOffset = zip64Value(extra, p, limit);
                        p += 8;
                    }
                    if (needDisk) {
                        if (p + 4 > limit) {
                            throw new ZipFormatException("the zip64 extra field is too short");
                        }
                        diskStart = u32(extra, p);
                    }
                }
                offset += length;
            }
            if (!found) {
                throw new ZipFormatException("the zip64 extra field is missing");
            }
        }
        if (diskStart != 0) {
            throw new ZipFormatException("an archive over several disks is not supported");
        }
        return new ZipRecord(
                name,
                madeBy >>> 8,
                le16(header, 8),
                le16(header, 10),
                u32(header, 16),
                compressedSize,
                size,
                localOffset,
                u32(header, 38));
    }

    private static long zip64Value(byte[] extra, int position, int limit) throws ZipFormatException {
        if (position + 8 > limit) {
            throw new ZipFormatException("the zip64 extra field is too short");
        }
        long value = le64(extra, position);
        if (value < 0) {
            throw new ZipFormatException("a zip64 value is out of range");
        }
        return value;
    }

    /**
     * Where the data of an entry starts, after its local header. The data and the header have to lie in the part of
     * the file before the central directory.
     */
    long dataStart(ZipRecord record) throws IOException {
        long offset = record.localOffset();
        if (offset > directoryOffset - LOCAL_FIXED_SIZE) {
            throw new ZipFormatException("a local header lies outside the entry area");
        }
        byte[] header = new byte[LOCAL_FIXED_SIZE];
        readFully(channel, offset, header, 0, LOCAL_FIXED_SIZE);
        if (le32(header, 0) != LOCAL_HEADER) {
            throw new ZipFormatException("a local header has a wrong signature");
        }
        long start = offset + LOCAL_FIXED_SIZE + le16(header, 26) + le16(header, 28);
        if (start > directoryOffset || record.compressedSize() > directoryOffset - start) {
            throw new ZipFormatException("the data of an entry runs into the central directory");
        }
        return start;
    }

    /** Reads {@code length} bytes of the file at {@code position}; fewer left is a truncated archive. */
    void read(long position, byte[] destination, int offset, int length) throws IOException {
        readFully(channel, position, destination, offset, length);
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }

    private static void readFully(FileChannel channel, long position, byte[] destination, int offset, int length)
            throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(destination, offset, length);
        long at = position;
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, at);
            if (read < 0) {
                throw new ZipFormatException("the archive is truncated");
            }
            at += read;
        }
    }

    private static int le16(byte[] b, int offset) {
        return (b[offset] & 0xFF) | ((b[offset + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] b, int offset) {
        return le16(b, offset) | (le16(b, offset + 2) << 16);
    }

    private static long u32(byte[] b, int offset) {
        return le32(b, offset) & 0xFFFFFFFFL;
    }

    private static long le64(byte[] b, int offset) {
        return u32(b, offset) | (u32(b, offset + 4) << 32);
    }

    /** A 64 KiB window over the file for the sequential reads of the central directory. */
    private static final class Window {

        private final FileChannel channel;
        private final byte[] buffer = new byte[64 * 1024];
        private long start = -1;
        private int length;

        Window(FileChannel channel) {
            this.channel = channel;
        }

        void readFully(long position, byte[] destination, int offset, int count) throws IOException {
            long at = position;
            int to = offset;
            int left = count;
            while (left > 0) {
                if (start < 0 || at < start || at >= start + length) {
                    refill(at);
                }
                int copy = (int) Math.min(start + length - at, left);
                System.arraycopy(buffer, (int) (at - start), destination, to, copy);
                at += copy;
                to += copy;
                left -= copy;
            }
        }

        private void refill(long position) throws IOException {
            int read = channel.read(ByteBuffer.wrap(buffer), position);
            if (read <= 0) {
                throw new ZipFormatException("the archive is truncated");
            }
            start = position;
            length = read;
        }
    }
}
