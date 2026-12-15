package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.shipcheck.backend.ingest.InputChecks.FileSystemView;
import io.shipcheck.backend.ingest.InputChecks.Problem;
import io.shipcheck.backend.ingest.InputChecks.Rejection;
import io.shipcheck.backend.ingest.ZipBytes.Spec;
import io.shipcheck.backend.module.InputKind;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The 422 checks of {@code POST /projects/{projectId}/runs}, in the order of the contract and with a stat only: a path
 * that does not exist, one that may not be read, one of another kind, a zip that cannot be read. The real file system
 * is used wherever the test container can produce the situation; the rest goes through the seam.
 */
@Tag("unit")
class InputChecksTest {

    @TempDir
    Path tmp;

    private static Optional<Problem> problem(Optional<Rejection> rejection) {
        return rejection.map(Rejection::problem);
    }

    private Path folder(String name) throws IOException {
        Path folder = Files.createDirectories(tmp.resolve(name));
        Files.writeString(folder.resolve("a.txt"), "a");
        return folder;
    }

    private Path zip(String name) throws IOException {
        return new ZipBytes().add(Spec.text("a.txt", "hello")).writeTo(tmp.resolve(name));
    }

    /** The attributes of a real path, handed to a seam that says what the test needs about the rest. */
    private static final class View implements FileSystemView {
        private final Path real;
        IOException attributesFail;
        boolean readable = true;
        boolean traversable = true;
        boolean zipReadable = true;
        final AtomicInteger zipOpened = new AtomicInteger();

        View(Path real) {
            this.real = real;
        }

        @Override
        public BasicFileAttributes attributes(Path path) throws IOException {
            if (attributesFail != null) {
                throw attributesFail;
            }
            return Files.readAttributes(real, BasicFileAttributes.class);
        }

        @Override
        public boolean readable(Path path) {
            return readable;
        }

        @Override
        public boolean traversable(Path path) {
            return traversable;
        }

        @Override
        public boolean zipReadable(Path path) {
            zipOpened.incrementAndGet();
            return zipReadable;
        }
    }

    // ---- what is accepted ----------------------------------------------------------------------

    @Test
    void givenAnExistingFolderAndAGoodZip_whenChecked_thenNothingIsRejected() throws IOException {
        assertEquals(Optional.empty(), InputChecks.check(InputKind.FOLDER, folder("game").toString()));
        assertEquals(Optional.empty(), InputChecks.check(InputKind.ZIP, zip("game.zip").toString()));
    }

    @Test
    void givenALinkToAFolderOrToAZip_whenChecked_thenTheLinkIsFollowedBecauseItIsTheUsersOwnPath() throws IOException {
        Path folderLink = Files.createSymbolicLink(tmp.resolve("folder-link"), folder("game"));
        Path zipLink = Files.createSymbolicLink(tmp.resolve("zip-link"), zip("game.zip"));

        assertEquals(Optional.empty(), InputChecks.check(InputKind.FOLDER, folderLink.toString()));
        assertEquals(Optional.empty(), InputChecks.check(InputKind.ZIP, zipLink.toString()));
    }

    // ---- input.not_found -----------------------------------------------------------------------

    @Test
    void givenAPathThatDoesNotExist_whenChecked_thenItIsNotFoundForEitherKind() {
        String missing = tmp.resolve("missing").toString();

        assertEquals(Optional.of(Problem.NOT_FOUND), problem(InputChecks.check(InputKind.FOLDER, missing)));
        assertEquals(Optional.of(Problem.NOT_FOUND), problem(InputChecks.check(InputKind.ZIP, missing)));
    }

    @Test
    void givenADanglingLink_whenChecked_thenItIsNotFound() throws IOException {
        Path dangling = Files.createSymbolicLink(tmp.resolve("dangling"), tmp.resolve("nowhere"));

        assertEquals(Optional.of(Problem.NOT_FOUND), problem(InputChecks.check(InputKind.FOLDER, dangling.toString())));
        assertEquals(Optional.of(Problem.NOT_FOUND), problem(InputChecks.check(InputKind.ZIP, dangling.toString())));
    }

    @Test
    void givenAPathBelowAFile_whenChecked_thenItNamesNothingAndIsNotFound() throws IOException {
        Path file = Files.writeString(tmp.resolve("file"), "x");

        assertEquals(Optional.of(Problem.NOT_FOUND), problem(InputChecks.check(InputKind.FOLDER, file + "/below")));
    }

    @Test
    void givenALoopOfLinks_whenChecked_thenItNamesNothingAndIsNotFound() throws IOException {
        Path a = tmp.resolve("a");
        Path b = tmp.resolve("b");
        Files.createSymbolicLink(a, b);
        Files.createSymbolicLink(b, a);

        assertEquals(Optional.of(Problem.NOT_FOUND), problem(InputChecks.check(InputKind.FOLDER, a.toString())));
    }

    @Test
    void givenAnotherFailureOfTheStat_whenChecked_thenTheSeamMapsItAsTheContractDoes() throws IOException {
        Path real = folder("game");
        View view = new View(real);

        view.attributesFail = new IOException("the name is too long");
        assertEquals(Optional.of(Problem.NOT_FOUND), problem(InputChecks.check(InputKind.FOLDER, real.toString(), view)));

        view.attributesFail = new java.nio.file.NoSuchFileException("gone");
        assertEquals(Optional.of(Problem.NOT_FOUND), problem(InputChecks.check(InputKind.FOLDER, real.toString(), view)));

        view.attributesFail = new AccessDeniedException("denied");
        assertEquals(Optional.of(Problem.NOT_READABLE), problem(InputChecks.check(InputKind.FOLDER, real.toString(), view)));
    }

    @Test
    void givenANameThisFileSystemCannotSpell_whenChecked_thenNothingIsThereAndItIsNotFound() {
        assertEquals(Optional.of(Problem.NOT_FOUND), problem(InputChecks.check(InputKind.FOLDER, "/a\u0000b")));
    }

    // ---- input.not_readable --------------------------------------------------------------------

    @Test
    void givenAFolderTheBackendMayNotRead_whenChecked_thenItIsNotReadable() throws IOException {
        assumeNotRoot();
        Path folder = folder("locked");
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("---------"));
        try {
            assertEquals(Optional.of(Problem.NOT_READABLE), problem(InputChecks.check(InputKind.FOLDER, folder.toString())));
        } finally {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void givenAFolderThatCanBeListedButNotEntered_whenChecked_thenItIsNotReadableBecauseTheWalkNeedsBoth() throws IOException {
        assumeNotRoot();
        Path folder = folder("no-search");
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r--------"));
        try {
            assertEquals(Optional.of(Problem.NOT_READABLE), problem(InputChecks.check(InputKind.FOLDER, folder.toString())));
        } finally {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void givenAZipTheBackendMayNotRead_whenChecked_thenItIsNotReadableAndNotOpened() throws IOException {
        assumeNotRoot();
        Path zip = zip("locked.zip");
        Files.setPosixFilePermissions(zip, PosixFilePermissions.fromString("---------"));
        try {
            assertEquals(Optional.of(Problem.NOT_READABLE), problem(InputChecks.check(InputKind.ZIP, zip.toString())));
        } finally {
            Files.setPosixFilePermissions(zip, PosixFilePermissions.fromString("rw-------"));
        }
    }

    @Test
    void givenAPathInsideAFolderThatCannotBeEntered_whenChecked_thenItIsNotReadable() throws IOException {
        assumeNotRoot();
        Path outer = folder("outer");
        Path inner = Files.createDirectory(outer.resolve("inner"));
        Files.setPosixFilePermissions(outer, PosixFilePermissions.fromString("---------"));
        try {
            assertEquals(Optional.of(Problem.NOT_READABLE), problem(InputChecks.check(InputKind.FOLDER, inner.toString())));
        } finally {
            Files.setPosixFilePermissions(outer, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void givenTheSeamSaysTheFileIsNotReadable_whenChecked_thenTheKindIsNotLookedAtFirst() throws IOException {
        Path real = folder("game");
        View view = new View(real);
        view.readable = false;

        // a folder given as a zip is also unreadable: the order of the contract is readable, then kind, then archive
        assertEquals(Optional.of(Problem.NOT_READABLE), problem(InputChecks.check(InputKind.ZIP, real.toString(), view)));
        assertEquals(0, view.zipOpened.get());
    }

    @Test
    void givenAFolderTheSeamCannotEnter_whenCheckedAsAFolder_thenItIsNotReadableButAsAZipItIsAKindMismatch() throws IOException {
        Path real = folder("game");
        View view = new View(real);
        view.traversable = false;

        assertEquals(Optional.of(Problem.NOT_READABLE), problem(InputChecks.check(InputKind.FOLDER, real.toString(), view)));
        assertEquals(Optional.of(Problem.KIND_MISMATCH), problem(InputChecks.check(InputKind.ZIP, real.toString(), view)));
    }

    // ---- input.kind_mismatch -------------------------------------------------------------------

    @Test
    void givenAFileAsAFolderOrAFolderAsAZip_whenChecked_thenTheActualKindIsReported() throws IOException {
        Path file = zip("game.zip");
        Path folder = folder("game");

        assertEquals(
                Optional.of(new Rejection(Problem.KIND_MISMATCH, "file")), InputChecks.check(InputKind.FOLDER, file.toString()));
        assertEquals(
                Optional.of(new Rejection(Problem.KIND_MISMATCH, "folder")), InputChecks.check(InputKind.ZIP, folder.toString()));
    }

    @Test
    void givenADevice_whenCheckedAsEitherKind_thenItIsOtherAndNothingIsOpened() {
        assumeTrue(Files.exists(Path.of("/dev/null")));

        assertEquals(
                Optional.of(new Rejection(Problem.KIND_MISMATCH, "other")), InputChecks.check(InputKind.FOLDER, "/dev/null"));
        assertEquals(Optional.of(new Rejection(Problem.KIND_MISMATCH, "other")), InputChecks.check(InputKind.ZIP, "/dev/null"));
    }

    @Test
    void givenANamedPipe_whenCheckedAsAZip_thenItIsOtherAndTheCheckDoesNotBlockOnIt() throws Exception {
        Path pipe = tmp.resolve("pipe");
        boolean made;
        try {
            made = new ProcessBuilder("mkfifo", pipe.toString()).redirectErrorStream(true).start().waitFor() == 0;
        } catch (IOException noMkfifo) {
            made = false;
        }
        assumeTrue(made, "mkfifo is not available");
        // opening a pipe for reading blocks until a writer comes: the check must not open it
        Rejection[] answer = new Rejection[1];

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> answer[0] = InputChecks.check(InputKind.ZIP, pipe.toString()).orElse(null));

        assertEquals(new Rejection(Problem.KIND_MISMATCH, "other"), answer[0]);
        assertEquals(Optional.of(new Rejection(Problem.KIND_MISMATCH, "other")), InputChecks.check(InputKind.FOLDER, pipe.toString()));
    }

    // ---- input.archive_unreadable ---------------------------------------------------------------

    @Test
    void givenAnEmptyFile_whenCheckedAsAZip_thenItIsUnreadableAndNotOpened() throws IOException {
        Path empty = Files.createFile(tmp.resolve("empty.zip"));
        View view = new View(empty);

        assertEquals(Optional.of(Problem.ARCHIVE_UNREADABLE), problem(InputChecks.check(InputKind.ZIP, empty.toString(), view)));
        assertEquals(0, view.zipOpened.get(), "a file of size zero is refused without being opened");
        assertEquals(Optional.of(Problem.ARCHIVE_UNREADABLE), problem(InputChecks.check(InputKind.ZIP, empty.toString())));
    }

    @Test
    void givenAFileThatIsNotAZip_whenCheckedAsAZip_thenItIsUnreadable() throws IOException {
        Path text = Files.writeString(tmp.resolve("notes.zip"), "this is not an archive at all, just text");

        assertEquals(Optional.of(Problem.ARCHIVE_UNREADABLE), problem(InputChecks.check(InputKind.ZIP, text.toString())));
    }

    @Test
    void givenAZipWhoseDirectoryIsCut_whenCheckedAsAZip_thenItIsUnreadable() throws IOException {
        byte[] whole = Files.readAllBytes(zip("whole.zip"));
        Path cut = tmp.resolve("cut.zip");
        Files.write(cut, java.util.Arrays.copyOf(whole, whole.length - 10));

        assertEquals(Optional.of(Problem.ARCHIVE_UNREADABLE), problem(InputChecks.check(InputKind.ZIP, cut.toString())));
    }

    @Test
    void givenTheSeamSaysTheArchiveIsFine_whenChecked_thenNothingIsRejected() throws IOException {
        Path real = zip("game.zip");
        View view = new View(real);

        assertEquals(Optional.empty(), InputChecks.check(InputKind.ZIP, real.toString(), view));
        assertEquals(1, view.zipOpened.get());
        view.zipReadable = false;
        assertEquals(Optional.of(Problem.ARCHIVE_UNREADABLE), problem(InputChecks.check(InputKind.ZIP, real.toString(), view)));
    }

    @Test
    void givenAFolderAsAFolder_whenChecked_thenNoArchiveIsOpened() throws IOException {
        Path real = folder("game");
        View view = new View(real);

        assertEquals(Optional.empty(), InputChecks.check(InputKind.FOLDER, real.toString(), view));
        assertEquals(0, view.zipOpened.get());
    }

    @Test
    void givenARejection_whenItIsPrinted_thenItDoesNotCarryAPath() {
        Rejection rejection = new Rejection(Problem.NOT_FOUND, null);

        assertFalse(rejection.toString().contains("/"));
    }

    private static void assumeNotRoot() {
        assumeTrue(!"root".equals(System.getProperty("user.name")), "permissions do not stop root");
    }
}
