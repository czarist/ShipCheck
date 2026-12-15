package io.shipcheck.backend.ingest;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.function.Consumer;

/**
 * What the folder walker needs from the file system, and nothing it should not: names, and the kind and size of a
 * name <em>without following links</em> ({@code lstat}). It has no way to open a file, so a walk cannot block on a
 * pipe or read a device. The tests give the walker a fake of it to produce the races of a real file system (a name
 * that vanishes, a directory that cannot be read, a directory that is its own ancestor).
 */
interface FolderFileSystem {

    enum Kind {
        DIRECTORY,
        FILE,
        /** A symbolic link, a Windows junction or another reparse point. */
        LINK,
        /** A device, pipe or socket. */
        OTHER
    }

    /**
     * @param key what identifies the entry on its device, or null; two directories with the same key are the same
     *     directory (the walker uses it to refuse a directory that it is already inside)
     */
    record Stat(Kind kind, long size, Object key) {}

    /** Hands every child of a directory to {@code each}, in no particular order. */
    void children(Path directory, Consumer<Path> each) throws IOException;

    /** The kind of an entry below the root; a link is a {@link Kind#LINK}, never followed. */
    Stat stat(Path path) throws IOException;

    /** The kind of the root of the input: the user's own path, whose links are followed. */
    Stat statRoot(Path path) throws IOException;

    /**
     * The order of two entries of one directory whose names read the same: names that are not text (bytes that no
     * encoding decodes) all read U+FFFD, so the text cannot tell them apart. The order of the paths is the order of
     * their raw bytes on Linux; it makes the order of the entries total, so a pass over a directory never loses or
     * repeats an entry that ties with the last one of the pass before.
     */
    default int tieBreak(Path a, Path b) {
        return a.compareTo(b);
    }

    /** The real file system. */
    static FolderFileSystem real(boolean windows) {
        return new Nio(windows);
    }

    /** The kind of an entry from what the attributes say; a Windows junction is both a directory and "other". */
    static Kind kindOf(boolean symlink, boolean directory, boolean regular, boolean other, boolean windows) {
        if (symlink || (windows && other)) {
            return Kind.LINK;
        }
        if (directory) {
            return Kind.DIRECTORY;
        }
        return regular ? Kind.FILE : Kind.OTHER;
    }

    final class Nio implements FolderFileSystem {

        private final boolean windows;

        Nio(boolean windows) {
            this.windows = windows;
        }

        @Override
        public void children(Path directory, Consumer<Path> each) throws IOException {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
                for (Path child : stream) {
                    each.accept(child);
                }
            } catch (DirectoryIteratorException e) {
                throw e.getCause();
            }
        }

        @Override
        public Stat stat(Path path) throws IOException {
            return stat(path, LinkOption.NOFOLLOW_LINKS);
        }

        @Override
        public Stat statRoot(Path path) throws IOException {
            return stat(path, new LinkOption[0]);
        }

        private Stat stat(Path path, LinkOption... options) throws IOException {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, options);
            Kind kind = kindOf(
                    attributes.isSymbolicLink(),
                    attributes.isDirectory(),
                    attributes.isRegularFile(),
                    attributes.isOther(),
                    windows);
            return new Stat(kind, attributes.size(), attributes.fileKey());
        }
    }
}
