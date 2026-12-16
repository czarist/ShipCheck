package io.shipcheck.backend.embedded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The folder and the files of the credentials: only their owner can use them, and a folder that is not ours is refused. */
@Tag("unit")
class PrivateFolderTest {

    @TempDir
    Path root;

    private static String mode(Path path) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    void givenAMissingFolder_whenEnsured_thenItIsCreatedOwnerOnlyWithItsParents() throws IOException {
        Path folder = root.resolve("a/b/postgres");

        new PrivateFolder().ensure(folder);

        assertTrue(Files.isDirectory(folder));
        assertEquals("rwx------", mode(folder));
    }

    @Test
    void givenAnOwnerOnlyFolder_whenEnsuredAgain_thenItIsAccepted() throws IOException {
        Path folder = root.resolve("postgres");
        new PrivateFolder().ensure(folder);

        new PrivateFolder().ensure(folder);

        assertTrue(Files.isDirectory(folder));
    }

    @Test
    void givenAFolderThatGroupOrOthersCanUse_whenEnsured_thenItIsRefused() throws IOException {
        Path folder = Files.createDirectory(root.resolve("postgres"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-x---"));

        DatabaseStartException failure = assertThrows(DatabaseStartException.class, () -> new PrivateFolder().ensure(folder));

        assertEquals("the database folder can be used by others", failure.getMessage());
    }

    @Test
    void givenAFolderThatIsALinkOrAFile_whenEnsured_thenItIsRefused() throws IOException {
        Path real = Files.createDirectory(root.resolve("real"));
        Path link = Files.createSymbolicLink(root.resolve("link"), real);
        Path file = Files.writeString(root.resolve("file"), "x");

        assertEquals(
                "the database folder is a link or not a directory",
                assertThrows(DatabaseStartException.class, () -> new PrivateFolder().ensure(link)).getMessage());
        assertEquals(
                "the database folder is a link or not a directory",
                assertThrows(DatabaseStartException.class, () -> new PrivateFolder().ensure(file)).getMessage());
    }

    @Test
    void givenAFile_whenWritten_thenItIsOwnerOnlyHoldsTheContentReplacesTheOldOneAndLeavesNothingBehind() throws IOException {
        Path folder = root.resolve("postgres");
        PrivateFolder folders = new PrivateFolder();
        folders.ensure(folder);
        Path file = folder.resolve("password");

        folders.writeFile(file, "first".getBytes());
        folders.writeFile(file, "second".getBytes());

        assertEquals("second", Files.readString(file));
        assertEquals("rw-------", mode(file));
        try (Stream<Path> children = Files.list(folder)) {
            assertEquals(List.of("password"), children.map(p -> p.getFileName().toString()).toList());
        }
    }

    @Test
    void givenAFileThatCannotBeMoved_whenWritten_thenNoTemporaryFileIsLeft() throws IOException {
        Path folder = root.resolve("postgres");
        PrivateFolder folders = new PrivateFolder();
        folders.ensure(folder);
        Path target = Files.createDirectory(folder.resolve("password"));
        Files.writeString(target.resolve("keeps-it-from-being-replaced"), "x");

        assertThrows(IOException.class, () -> folders.writeFile(target, "secret".getBytes()));

        try (Stream<Path> children = Files.list(folder)) {
            assertEquals(List.of("password"), children.map(p -> p.getFileName().toString()).toList());
        }
    }

    // ---- where there are no POSIX permissions ---------------------------------------------------------------

    private static final class RecordingAcl implements AclFileAttributeView {
        final List<List<AclEntry>> set = new ArrayList<>();
        final UserPrincipal owner;

        RecordingAcl(UserPrincipal owner) {
            this.owner = owner;
        }

        @Override
        public String name() {
            return "acl";
        }

        @Override
        public List<AclEntry> getAcl() {
            return List.of();
        }

        @Override
        public void setAcl(List<AclEntry> acl) {
            set.add(acl);
        }

        @Override
        public UserPrincipal getOwner() {
            return owner;
        }

        @Override
        public void setOwner(UserPrincipal owner) {}
    }

    @Test
    void givenNoPosixPermissions_whenAFolderIsCreated_thenItsAccessListIsTheOwnerAloneInheritedByWhatIsInIt() throws IOException {
        UserPrincipal owner = () -> "the-owner";
        RecordingAcl view = new RecordingAcl(owner);
        PrivateFolder windows = new PrivateFolder(false) {
            @Override
            AclFileAttributeView aclViewOf(Path directory) {
                return view;
            }

            @Override
            UserPrincipal processUser(Path directory, UserPrincipal folderOwner) {
                return folderOwner;
            }
        };

        windows.ensure(root.resolve("postgres"));

        assertEquals(1, view.set.size());
        AclEntry entry = view.set.get(0).get(0);
        assertEquals(AclEntryType.ALLOW, entry.type());
        assertEquals(owner, entry.principal());
        assertTrue(entry.flags().contains(AclEntryFlag.FILE_INHERIT));
        assertTrue(entry.flags().contains(AclEntryFlag.DIRECTORY_INHERIT));
    }

    @Test
    void regression_elevatedAdministratorFolderIsOwnedByAdministratorsSoTheAccessListMustNameTheUserNotTheOwner() throws IOException {
        UserPrincipal administrators = () -> "BUILTIN\\Administrators";
        UserPrincipal runner = () -> "RUNNER\\runneradmin";
        RecordingAcl view = new RecordingAcl(administrators);
        PrivateFolder elevated = new PrivateFolder(false) {
            @Override
            AclFileAttributeView aclViewOf(Path directory) {
                return view;
            }

            @Override
            UserPrincipal processUser(Path directory, UserPrincipal folderOwner) {
                return runner;
            }
        };

        elevated.ensure(root.resolve("postgres"));

        assertEquals(1, view.set.get(0).size(), "one entry: no Administrators, Users or Everyone");
        assertEquals(runner, view.set.get(0).get(0).principal());
        assertEquals(java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class), view.set.get(0).get(0).permissions());
    }

    @Test
    void givenNoPosixPermissionsAndNoAccessLists_whenAFolderIsCreated_thenItIsCreatedAnyway() throws IOException {
        PrivateFolder bare = new PrivateFolder(false) {
            @Override
            AclFileAttributeView aclViewOf(Path directory) {
                return null;
            }
        };
        Path folder = root.resolve("postgres");

        bare.ensure(folder);
        bare.writeFile(folder.resolve("password"), "x".getBytes());

        assertTrue(Files.isDirectory(folder));
        assertEquals("x", Files.readString(folder.resolve("password")));
        assertFalse(Files.isSymbolicLink(folder));
    }

    @Test
    void givenNoPosixPermissions_whenAnExistingFolderIsEnsured_thenOnlyTheLinkChecksApply() throws IOException {
        Path folder = Files.createDirectory(root.resolve("postgres"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxrwxrwx"));

        new PrivateFolder(false).ensure(folder);

        assertTrue(Files.isDirectory(folder));
    }

    // ---- a file that holds a credential --------------------------------------------------------------------------

    private Path secret(String content, String mode) throws IOException {
        Path file = Files.writeString(root.resolve("secret-" + System.nanoTime()), content);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode));
        return file;
    }

    @Test
    void givenAnOwnerOnlyRegularFile_whenReadAsASecret_thenTheTextIsReturnedWithoutItsNewline() throws IOException {
        assertEquals("abc-DEF_123", new PrivateFolder().readSecret(secret("abc-DEF_123\n", "rw-------"), "password"));
    }

    @Test
    void givenAFileThatGroupOrOthersCanRead_whenReadAsASecret_thenItIsRefusedWithoutItsContent() throws IOException {
        for (String mode : List.of("rw-r-----", "rw----r--", "rw-rw----", "rw------x")) {
            Path file = secret("never-printed-secret", mode);

            DatabaseStartException failure =
                    assertThrows(DatabaseStartException.class, () -> new PrivateFolder().readSecret(file, "password"), mode);

            assertEquals("the password file of the database can be read by others", failure.getMessage(), mode);
            assertFalse(failure.getMessage().contains("never-printed-secret"));
        }
    }

    @Test
    void givenALinkAFolderOrNothing_whenReadAsASecret_thenItIsRefused() throws IOException {
        Path real = secret("x", "rw-------");
        Path link = Files.createSymbolicLink(root.resolve("link"), real);
        Path folder = Files.createDirectory(root.resolve("folder"));

        assertTrue(assertThrows(DatabaseStartException.class, () -> new PrivateFolder().readSecret(link, "password"))
                .getMessage().contains("a link or not a regular file"));
        assertTrue(assertThrows(DatabaseStartException.class, () -> new PrivateFolder().readSecret(folder, "password"))
                .getMessage().contains("a link or not a regular file"));
        assertTrue(assertThrows(DatabaseStartException.class, () -> new PrivateFolder().readSecret(root.resolve("absent"), "password"))
                .getMessage().contains("is missing"));
    }

    @Test
    void givenAnEmptyOrAHugeFile_whenReadAsASecret_thenItIsRefused() throws IOException {
        Path empty = secret("  \n", "rw-------");
        Path huge = secret("x".repeat(2000), "rw-------");

        assertTrue(assertThrows(DatabaseStartException.class, () -> new PrivateFolder().readSecret(empty, "administrator password"))
                .getMessage().contains("administrator password of the database is empty"));
        assertTrue(assertThrows(DatabaseStartException.class, () -> new PrivateFolder().readSecret(huge, "password"))
                .getMessage().contains("too big"));
    }

    @Test
    void givenNoPosixPermissions_whenReadAsASecret_thenOnlyTheKindAndTheSizeAreChecked() throws IOException {
        assertEquals("s3cret", new PrivateFolder(false).readSecret(secret("s3cret", "rw-rw-rw-"), "password"));
    }

    @Test
    void givenALockFile_whenOpened_thenItIsCreatedOwnerOnlyAndALinkIsRefused() throws IOException {
        Path lock = root.resolve("start.lock");

        try (java.nio.channels.FileChannel channel = new PrivateFolder().openLockFile(lock)) {
            assertTrue(channel.isOpen());
        }
        assertEquals("rw-------", mode(lock));

        Path link = Files.createSymbolicLink(root.resolve("link.lock"), lock);
        assertTrue(assertThrows(DatabaseStartException.class, () -> new PrivateFolder().openLockFile(link))
                .getMessage().contains("lock file"));
    }
}
