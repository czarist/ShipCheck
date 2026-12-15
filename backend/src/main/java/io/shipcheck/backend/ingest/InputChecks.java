package io.shipcheck.backend.ingest;

import io.shipcheck.backend.module.InputKind;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;

/**
 * The request-time checks of {@code POST /projects/{projectId}/runs} (docs/api.md, "Ingestion", 422): the path
 * exists, may be read, is of the requested kind and, for a zip, has a central directory that can be read. They stat
 * the path, following the links of the user's own path, and never open a pipe, device or other special file: the
 * kind is known before anything is opened, an archive of size zero is refused without being opened, and only a
 * regular file is read. The first failure wins, in the order of the contract.
 *
 * <p>Nothing here logs: the path is the user's and is never written to the log at INFO or above.
 */
public final class InputChecks {

    /** Why the input cannot be used; the catalogue codes {@code input.*} are made from these in the API layer. */
    public enum Problem {
        /** The path does not exist, a dangling link included, or names nothing on this file system. */
        NOT_FOUND,
        /** The path exists but the backend may not read it. */
        NOT_READABLE,
        /** The path is not of the requested kind; {@link Rejection#actualKind()} says what it is. */
        KIND_MISMATCH,
        /** A zip that is empty, is not a zip, or whose central directory cannot be read. */
        ARCHIVE_UNREADABLE
    }

    /** A failed check; {@code actualKind} is {@code folder}, {@code file} or {@code other} for a kind mismatch, else null. */
    public record Rejection(Problem problem, String actualKind) {}

    /** What the checks ask of the file system: a seam, so that every branch runs in the tests. */
    interface FileSystemView {

        BasicFileAttributes attributes(Path path) throws IOException;

        boolean readable(Path path);

        boolean traversable(Path path);

        boolean zipReadable(Path path);
    }

    private static final FileSystemView REAL = new FileSystemView() {
        @Override
        public BasicFileAttributes attributes(Path path) throws IOException {
            // follows a link: the user's own path is followed, and a dangling one does not exist
            return Files.readAttributes(path, BasicFileAttributes.class);
        }

        @Override
        public boolean readable(Path path) {
            return Files.isReadable(path);
        }

        @Override
        public boolean traversable(Path path) {
            return Files.isExecutable(path);
        }

        @Override
        public boolean zipReadable(Path path) {
            return ZipArchive.isReadable(path);
        }
    };

    private InputChecks() {}

    /** @param path the normalized absolute path that passed {@link InputPath} */
    public static Optional<Rejection> check(InputKind kind, String path) {
        return check(kind, path, REAL);
    }

    static Optional<Rejection> check(InputKind kind, String path, FileSystemView files) {
        Path input;
        try {
            input = Path.of(path);
        } catch (InvalidPathException e) {
            // a name this file system cannot spell: nothing is there
            return reject(Problem.NOT_FOUND);
        }
        BasicFileAttributes attributes;
        try {
            attributes = files.attributes(input);
        } catch (NoSuchFileException e) {
            return reject(Problem.NOT_FOUND);
        } catch (AccessDeniedException e) {
            return reject(Problem.NOT_READABLE);
        } catch (IOException e) {
            // a component that is not a directory, a loop of links, a name that is too long: the path names nothing
            return reject(Problem.NOT_FOUND);
        }
        if (!files.readable(input) || attributes.isDirectory() && kind == InputKind.FOLDER && !files.traversable(input)) {
            return reject(Problem.NOT_READABLE);
        }
        boolean fits = kind == InputKind.FOLDER ? attributes.isDirectory() : attributes.isRegularFile();
        if (!fits) {
            String actual = attributes.isDirectory() ? "folder" : attributes.isRegularFile() ? "file" : "other";
            return Optional.of(new Rejection(Problem.KIND_MISMATCH, actual));
        }
        if (kind == InputKind.ZIP && (attributes.size() == 0 || !files.zipReadable(input))) {
            return reject(Problem.ARCHIVE_UNREADABLE);
        }
        return Optional.empty();
    }

    private static Optional<Rejection> reject(Problem problem) {
        return Optional.of(new Rejection(problem, null));
    }
}
