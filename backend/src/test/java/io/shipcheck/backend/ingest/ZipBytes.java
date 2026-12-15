package io.shipcheck.backend.ingest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Builds zip archives from bytes, field by field, so a test can write what a well-behaved tool never would: names
 * with controls, headers that lie about sizes, offsets that point at the wrong entry, counts that do not match.
 * Nothing is read from a binary fixture; every hostile archive of the tests is made here.
 */
final class ZipBytes {

    /** One entry: the bytes of the local header and data, and what the central directory claims about them. */
    static final class Spec {
        byte[] name;
        byte[] data;
        int method;
        long crc;
        long compressed;
        long size;
        int flags;
        int madeBy = 0x0314;
        long attributes;
        byte[] extra = new byte[0];
        long centralOffset = -1;
        boolean zip64;
        int diskStart;

        static Spec deflated(String name, byte[] content) {
            byte[] packed = deflate(content);
            Spec spec = new Spec();
            spec.name = name.getBytes(StandardCharsets.UTF_8);
            spec.data = packed;
            spec.method = 8;
            spec.crc = crcOf(content);
            spec.compressed = packed.length;
            spec.size = content.length;
            return spec;
        }

        static Spec stored(String name, byte[] content) {
            Spec spec = new Spec();
            spec.name = name.getBytes(StandardCharsets.UTF_8);
            spec.data = content;
            spec.method = 0;
            spec.crc = crcOf(content);
            spec.compressed = content.length;
            spec.size = content.length;
            return spec;
        }

        static Spec text(String name, String content) {
            return deflated(name, content.getBytes(StandardCharsets.UTF_8));
        }

        static Spec directory(String name) {
            return stored(name.endsWith("/") ? name : name + "/", new byte[0]);
        }

        Spec name(byte[] bytes) {
            this.name = bytes;
            return this;
        }

        Spec flags(int value) {
            this.flags = value;
            return this;
        }

        Spec utf8() {
            this.flags |= 0x800;
            return this;
        }

        Spec encrypted() {
            this.flags |= 0x1;
            return this;
        }

        /** The creating system is Unix and its mode is {@code mode} (for example {@code 0120777} for a link). */
        Spec unixMode(int mode) {
            this.madeBy = 0x0314;
            this.attributes = ((long) mode) << 16;
            return this;
        }

        Spec madeBy(int value) {
            this.madeBy = value;
            return this;
        }

        Spec attributes(long value) {
            this.attributes = value;
            return this;
        }

        Spec method(int value) {
            this.method = value;
            return this;
        }

        Spec crc(long value) {
            this.crc = value;
            return this;
        }

        Spec size(long value) {
            this.size = value;
            return this;
        }

        Spec compressedSize(long value) {
            this.compressed = value;
            return this;
        }

        Spec data(byte[] bytes) {
            this.data = bytes;
            return this;
        }

        Spec extra(byte[] bytes) {
            this.extra = bytes;
            return this;
        }

        /** The central directory points at another place than where the local header is. */
        Spec centralOffset(long value) {
            this.centralOffset = value;
            return this;
        }

        /** The central record says {@code 0xFFFFFFFF} and carries the real values in a zip64 extra field. */
        Spec zip64() {
            this.zip64 = true;
            return this;
        }

        /** The disk the entry starts on, as the central record claims it. */
        Spec diskStart(int value) {
            this.diskStart = value;
            return this;
        }
    }

    private final ByteArrayOutputStream body = new ByteArrayOutputStream();
    private final List<Spec> specs = new ArrayList<>();
    private final List<Long> offsets = new ArrayList<>();
    private int claimed = -1;
    private byte[] comment = new byte[0];
    private boolean zip64End;
    private int skipFromDirectory;
    private boolean signed;

    static byte[] deflate(byte[] content) {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION, true);
        try {
            deflater.setInput(content);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            while (!deflater.finished()) {
                int count = deflater.deflate(buffer);
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    static long crcOf(byte[] content) {
        CRC32 crc = new CRC32();
        crc.update(content);
        return crc.getValue();
    }

    ZipBytes add(Spec spec) {
        offsets.add((long) body.size());
        specs.add(spec);
        ByteBuffer header = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0x04034b50).putShort((short) 20).putShort((short) spec.flags).putShort((short) spec.method);
        header.putShort((short) 0).putShort((short) 0x21);
        header.putInt((int) spec.crc).putInt((int) spec.compressed).putInt((int) spec.size);
        header.putShort((short) spec.name.length).putShort((short) 0);
        body.writeBytes(header.array());
        body.writeBytes(spec.name);
        body.writeBytes(spec.data);
        return this;
    }

    /** The count the end record claims, whatever the directory holds. */
    ZipBytes claim(int entries) {
        this.claimed = entries;
        return this;
    }

    ZipBytes comment(byte[] bytes) {
        this.comment = bytes;
        return this;
    }

    /** Writes a zip64 end record and its locator; the classic end record then says {@code 0xFFFF}. */
    ZipBytes zip64End() {
        this.zip64End = true;
        return this;
    }

    /** Drops the last {@code bytes} of the central directory (a truncated or corrupt directory). */
    ZipBytes cutDirectory(int bytes) {
        this.skipFromDirectory = bytes;
        return this;
    }

    /** Ends the central directory with a digital signature record, which the reader tolerates and ignores. */
    ZipBytes signed() {
        this.signed = true;
        return this;
    }

    byte[] build() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(body.toByteArray());
        long directoryOffset = out.size();
        ByteArrayOutputStream directory = new ByteArrayOutputStream();
        for (int i = 0; i < specs.size(); i++) {
            directory.writeBytes(central(specs.get(i), offsets.get(i)));
        }
        if (signed) {
            directory.writeBytes(new byte[] {0x50, 0x4b, 0x05, 0x05, 2, 0, 1, 2});
        }
        byte[] directoryBytes = directory.toByteArray();
        if (skipFromDirectory > 0) {
            directoryBytes = java.util.Arrays.copyOf(directoryBytes, directoryBytes.length - skipFromDirectory);
        }
        out.writeBytes(directoryBytes);
        long directorySize = directoryBytes.length;
        int count = claimed >= 0 ? claimed : specs.size();
        if (zip64End) {
            long recordPosition = out.size();
            ByteBuffer record = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN);
            record.putInt(0x06064b50).putLong(44).putShort((short) 45).putShort((short) 45).putInt(0).putInt(0);
            record.putLong(count).putLong(count).putLong(directorySize).putLong(directoryOffset);
            out.writeBytes(record.array());
            ByteBuffer locator = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
            locator.putInt(0x07064b50).putInt(0).putLong(recordPosition).putInt(1);
            out.writeBytes(locator.array());
            out.writeBytes(end(0xFFFF, 0xFFFFFFFFL, 0xFFFFFFFFL));
        } else {
            out.writeBytes(end(count, directorySize, directoryOffset));
        }
        return out.toByteArray();
    }

    private byte[] end(int count, long directorySize, long directoryOffset) {
        ByteBuffer end = ByteBuffer.allocate(22 + comment.length).order(ByteOrder.LITTLE_ENDIAN);
        end.putInt(0x06054b50).putShort((short) 0).putShort((short) 0).putShort((short) count).putShort((short) count);
        end.putInt((int) directorySize).putInt((int) directoryOffset).putShort((short) comment.length);
        end.put(comment);
        return end.array();
    }

    private static byte[] central(Spec spec, long localOffset) {
        long offset = spec.centralOffset >= 0 ? spec.centralOffset : localOffset;
        byte[] extra = spec.extra;
        long size = spec.size;
        long compressed = spec.compressed;
        long where = offset;
        if (spec.zip64) {
            ByteBuffer field = ByteBuffer.allocate(4 + 24).order(ByteOrder.LITTLE_ENDIAN);
            field.putShort((short) 1).putShort((short) 24).putLong(spec.size).putLong(spec.compressed).putLong(offset);
            extra = field.array();
            size = 0xFFFFFFFFL;
            compressed = 0xFFFFFFFFL;
            where = 0xFFFFFFFFL;
        }
        ByteBuffer header = ByteBuffer.allocate(46 + spec.name.length + extra.length).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0x02014b50).putShort((short) spec.madeBy).putShort((short) 20).putShort((short) spec.flags);
        header.putShort((short) spec.method).putShort((short) 0).putShort((short) 0x21);
        header.putInt((int) spec.crc).putInt((int) compressed).putInt((int) size);
        header.putShort((short) spec.name.length).putShort((short) extra.length).putShort((short) 0);
        header.putShort((short) spec.diskStart).putShort((short) 0).putInt((int) spec.attributes).putInt((int) where);
        header.put(spec.name).put(extra);
        return header.array();
    }

    Path writeTo(Path file) throws IOException {
        Files.write(file, build());
        return file;
    }

    /**
     * Writes an archive of {@code count} entries without keeping them in memory: each is {@code f0000000.bin}, with
     * no data and a compression method nobody reads, so the extraction skips it without writing a file. The archive
     * has the size of its names (about 100 bytes an entry), which is what a million entries cost.
     */
    static void writeManyEmptyEntries(Path file, int count, int method) throws IOException {
        try (OutputStream raw = Files.newOutputStream(file);
                java.io.BufferedOutputStream out = new java.io.BufferedOutputStream(raw, 1 << 16)) {
            long[] position = {0};
            for (int i = 0; i < count; i++) {
                byte[] name = String.format("f%07d.bin", i).getBytes(StandardCharsets.US_ASCII);
                ByteBuffer header = ByteBuffer.allocate(30 + name.length).order(ByteOrder.LITTLE_ENDIAN);
                header.putInt(0x04034b50).putShort((short) 20).putShort((short) 0).putShort((short) method);
                header.putShort((short) 0).putShort((short) 0x21).putInt(0).putInt(0).putInt(0);
                header.putShort((short) name.length).putShort((short) 0).put(name);
                out.write(header.array());
                position[0] += header.capacity();
            }
            long directoryOffset = position[0];
            long directorySize = 0;
            for (int i = 0; i < count; i++) {
                byte[] name = String.format("f%07d.bin", i).getBytes(StandardCharsets.US_ASCII);
                long offset = (long) i * (30 + name.length);
                ByteBuffer header = ByteBuffer.allocate(46 + name.length).order(ByteOrder.LITTLE_ENDIAN);
                header.putInt(0x02014b50).putShort((short) 0x0314).putShort((short) 20).putShort((short) 0);
                header.putShort((short) method).putShort((short) 0).putShort((short) 0x21);
                header.putInt(0).putInt(0).putInt(0);
                header.putShort((short) name.length).putShort((short) 0).putShort((short) 0);
                header.putShort((short) 0).putShort((short) 0).putInt(0).putInt((int) offset).put(name);
                out.write(header.array());
                directorySize += header.capacity();
            }
            // more than 65534 entries need the zip64 end record: the classic count cannot hold them
            long recordPosition = directoryOffset + directorySize;
            ByteBuffer record = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN);
            record.putInt(0x06064b50).putLong(44).putShort((short) 45).putShort((short) 45).putInt(0).putInt(0);
            record.putLong(count).putLong(count).putLong(directorySize).putLong(directoryOffset);
            out.write(record.array());
            ByteBuffer locator = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
            locator.putInt(0x07064b50).putInt(0).putLong(recordPosition).putInt(1);
            out.write(locator.array());
            ByteBuffer end = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN);
            end.putInt(0x06054b50).putShort((short) 0).putShort((short) 0).putShort((short) 0xFFFF).putShort((short) 0xFFFF);
            end.putInt((int) 0xFFFFFFFFL).putInt((int) 0xFFFFFFFFL).putShort((short) 0);
            out.write(end.array());
        }
    }
}
