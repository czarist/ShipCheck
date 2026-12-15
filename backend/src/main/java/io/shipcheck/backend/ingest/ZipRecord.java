package io.shipcheck.backend.ingest;

/**
 * One record of the central directory of a zip, with the zip64 sizes and offset already resolved. The name is the
 * raw bytes; {@link ZipNames} decodes it.
 *
 * @param name the raw bytes of the entry name
 * @param madeByHost the host system of the creating tool (3 and 19 keep a Unix mode in the external attributes)
 * @param flags the general-purpose bit flag
 * @param method 0 stored, 8 deflated, anything else is not supported
 * @param crc the CRC-32 of the uncompressed data
 * @param compressedSize bytes of the entry data in the archive
 * @param size bytes of the uncompressed data, as the header declares them
 * @param localOffset where the local header of the entry starts
 * @param externalAttributes the external file attributes (the Unix mode is in the high 16 bits)
 */
record ZipRecord(
        byte[] name,
        int madeByHost,
        int flags,
        int method,
        long crc,
        long compressedSize,
        long size,
        long localOffset,
        long externalAttributes) {

    private static final int S_IFMT = 0170000;
    private static final int S_IFDIR = 0040000;
    private static final int S_IFREG = 0100000;
    private static final int S_IFLNK = 0120000;
    private static final int DOS_DIRECTORY = 0x10;

    boolean encrypted() {
        return (flags & 0x1) != 0;
    }

    boolean utf8() {
        return (flags & 0x800) != 0;
    }

    /** The Unix file type bits, or 0 when the creating system keeps no Unix mode. */
    int unixType() {
        if (madeByHost != 3 && madeByHost != 19) {
            return 0;
        }
        return (int) ((externalAttributes >>> 16) & S_IFMT);
    }

    boolean isUnixDirectory() {
        return unixType() == S_IFDIR;
    }

    boolean isUnixSymlink() {
        return unixType() == S_IFLNK;
    }

    /** A device, pipe or socket by the Unix mode: a type that is neither a regular file, a directory nor a link. */
    boolean isUnixSpecial() {
        int type = unixType();
        return type != 0 && type != S_IFREG && type != S_IFDIR && type != S_IFLNK;
    }

    /** A directory by the attributes: the Unix mode, or the MS-DOS directory bit. */
    boolean isDirectoryByAttributes() {
        return isUnixDirectory() || (externalAttributes & DOS_DIRECTORY) != 0 && unixType() == 0;
    }

    /** A directory by the last byte of its name: {@code /}, or {@code \} (the same bytes in UTF-8 and in CP437). */
    boolean endsLikeADirectory() {
        return name.length > 0 && (name[name.length - 1] == '/' || name[name.length - 1] == '\\');
    }

    boolean isDirectory() {
        return endsLikeADirectory() || isDirectoryByAttributes();
    }
}
