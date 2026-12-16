package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The folders a zip is extracted into: owner-only, never someone else's, deleted without following a link. */
@Tag("unit")
class WorkFoldersTest {

    private static final UUID RUN = UUID.fromString("0198f3e6-6a30-7b15-a8d9-0c3e7f1b2d94");

    @TempDir
    Path tmp;

    Path work;
    WorkFolders folders;

    @BeforeEach
    void setUp() {
        work = tmp.resolve("work");
        folders = new WorkFolders(work);
    }

    private static String permissionsOf(Path path) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    void givenNoWorkFolderYet_whenAFolderIsCreated_thenTheWholeChainIsOwnerOnly() throws IOException {
        Path folder = folders.create(RUN);

        assertEquals(work.resolve("runs").resolve(RUN.toString()).toRealPath(), folder);
        assertEquals("rwx------", permissionsOf(work));
        assertEquals("rwx------", permissionsOf(work.resolve("runs")));
        assertEquals("rwx------", permissionsOf(folder));
        try (var children = Files.list(folder)) {
            assertEquals(0, children.count());
        }
    }

    @Test
    void givenAFolderLeftForTheSameRun_whenCreatedAgain_thenItStartsEmpty() throws IOException {
        Path first = folders.create(RUN);
        Files.writeString(first.resolve("old.txt"), "old");

        Path second = folders.create(RUN);

        assertEquals(first, second);
        assertFalse(Files.exists(second.resolve("old.txt")));
    }

    @Test
    void givenAFolderOfARun_whenDeleted_thenItIsGoneWithItsContentAndALinkInsideIsNotFollowed() throws IOException {
        Path outside = Files.createDirectory(tmp.resolve("outside"));
        Path precious = Files.writeString(outside.resolve("precious.txt"), "keep");
        Path folder = folders.create(RUN);
        Files.createDirectories(folder.resolve("a/b"));
        Files.writeString(folder.resolve("a/b/file.txt"), "x");
        Files.createSymbolicLink(folder.resolve("a/link"), outside);
        Files.createSymbolicLink(folder.resolve("a/file-link"), precious);

        folders.delete(RUN);

        assertFalse(Files.exists(folder, LinkOption.NOFOLLOW_LINKS));
        assertEquals("keep", Files.readString(precious));
    }

    @Test
    void givenAFolderThatIsItselfALink_whenDeleted_thenOnlyTheLinkGoes() throws IOException {
        Path outside = Files.createDirectory(tmp.resolve("outside"));
        Files.writeString(outside.resolve("precious.txt"), "keep");
        folders.create(RUN);
        folders.delete(RUN);
        Path folder = folders.folderOf(RUN);
        Files.createSymbolicLink(folder, outside);

        folders.delete(RUN);

        assertFalse(Files.exists(folder, LinkOption.NOFOLLOW_LINKS));
        assertTrue(Files.exists(outside.resolve("precious.txt")));
    }

    @Test
    void givenNothingToDelete_whenDeleted_thenItDoesNothing() {
        folders.delete(RUN);
        folders.delete(UUID.randomUUID());

        assertFalse(Files.exists(work));
    }

    @Test
    void givenADirectoryWithoutPermissions_whenDeleted_thenItIsStillRemoved() throws IOException {
        Path folder = folders.create(RUN);
        Path locked = Files.createDirectories(folder.resolve("locked/inner"));
        Files.writeString(locked.resolve("f.txt"), "x");
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));

        folders.delete(RUN);

        assertFalse(Files.exists(folder, LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    void givenLeftoversAndARunInUse_whenCleanedAtStart_thenOnlyTheLeftoversGo() throws IOException {
        UUID active = UUID.randomUUID();
        Path activeFolder = folders.create(active);
        Path left = Files.createDirectories(work.resolve("runs").resolve(UUID.randomUUID().toString()).resolve("deep"));
        Files.writeString(left.resolve("f.txt"), "x");
        Path oddName = Files.createDirectories(work.resolve("runs").resolve("not-a-uuid"));
        Path stray = Files.writeString(work.resolve("runs").resolve("stray-file"), "x");
        Path outside = Files.createDirectory(tmp.resolve("outside"));
        Files.writeString(outside.resolve("precious.txt"), "keep");
        Path link = Files.createSymbolicLink(work.resolve("runs").resolve(UUID.randomUUID().toString()), outside);

        int deleted = folders.deleteLeftovers();

        assertEquals(4, deleted);
        assertTrue(Files.exists(activeFolder));
        assertFalse(Files.exists(left.getParent()));
        assertFalse(Files.exists(oddName));
        assertFalse(Files.exists(stray));
        assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS));
        assertTrue(Files.exists(outside.resolve("precious.txt")), "a link is deleted, never followed");
    }

    @Test
    void givenNoRunsFolder_whenCleanedAtStart_thenNothingHappens() {
        assertEquals(0, folders.deleteLeftovers());
        assertFalse(Files.exists(work));
    }

    @Test
    void givenARunsFolderThatIsALink_whenCleanedAtStart_thenItIsLeftAlone() throws IOException {
        Path outside = Files.createDirectories(tmp.resolve("outside/leftover"));
        Files.createDirectories(work);
        Files.createSymbolicLink(work.resolve("runs"), tmp.resolve("outside"));

        assertEquals(0, folders.deleteLeftovers());
        assertTrue(Files.exists(outside));
    }

    @Test
    void givenWorkFoldersThatAreNotTrustworthy_whenAFolderIsCreated_thenItIsRefused() throws IOException {
        Files.createDirectories(work);
        Path elsewhere = Files.createDirectory(tmp.resolve("elsewhere"));
        Files.createSymbolicLink(work.resolve("runs"), elsewhere);
        assertThrows(IOException.class, () -> folders.create(RUN));
        Files.delete(work.resolve("runs"));

        Files.writeString(work.resolve("runs"), "a file, not a folder");
        assertThrows(IOException.class, () -> folders.create(RUN));
        Files.delete(work.resolve("runs"));

        Files.createDirectory(work.resolve("runs"));
        Files.setPosixFilePermissions(work.resolve("runs"), PosixFilePermissions.fromString("rwxrwx---"));
        assertThrows(IOException.class, () -> folders.create(RUN));
        Files.setPosixFilePermissions(work.resolve("runs"), PosixFilePermissions.fromString("rwx----w-"));
        assertThrows(IOException.class, () -> folders.create(RUN));
        Files.setPosixFilePermissions(work.resolve("runs"), PosixFilePermissions.fromString("rwx------"));

        assertTrue(Files.exists(folders.create(RUN)));
        try (var children = Files.list(elsewhere)) {
            assertEquals(0, children.count(), "nothing was created through the link");
        }
    }

    @Test
    void givenTheConfiguredPath_whenTheServiceIsBuilt_thenItIsMadeAbsoluteAndNormalized() {
        WorkFolders configured = new WorkFolders(tmp + "/a/../work");

        assertEquals(tmp.resolve("work").resolve("runs").resolve(RUN.toString()), configured.folderOf(RUN));
    }

    @Test
    void givenAPath_whenTheSpaceIsAsked_thenItIsTheUsableSpaceOfItsFileStore() throws IOException {
        assertTrue(folders.usableSpace(tmp) > 0);
    }

    @Test
    void givenTheFileStoreOfTheWorkFolder_whenAskedIfItIsFull_thenItIsFullBelowOneBlockAndNeverFromAnException() throws IOException {
        // the work folder does not exist yet: the nearest folder that does (the temporary folder) is asked
        assertFalse(folders.isFull());
        assertFalse(new WorkFolders(tmp.resolve("a/b/c")) {
                    @Override
                    long usableSpace(Path inside) {
                        return ZipExtractor.MIN_NEEDED;
                    }
                }.isFull());
        assertTrue(new WorkFolders(tmp.resolve("a/b/c")) {
                    @Override
                    long usableSpace(Path inside) {
                        return ZipExtractor.MIN_NEEDED - 1;
                    }
                }.isFull());
        assertFalse(new WorkFolders(tmp.resolve("a/b/c")) {
                    @Override
                    long usableSpace(Path inside) throws IOException {
                        throw new IOException("No space left on device");
                    }
                }.isFull());
    }

    // ---- registered before it exists -----------------------------------------------------------

    /**
     * A clean-up that lists {@code runs} between the creation of the folder of a run and the moment the run is
     * registered as in use would take the new folder for a leftover. The run is registered first.
     */
    @Test
    @Tag("regression")
    void regression_aCleanUpThatListsInTheGapOfACreationDoesNotDeleteTheNewFolder() throws IOException {
        int[] deletedInTheGap = {-1};
        WorkFolders racing = new WorkFolders(work) {
            @Override
            void makeDirectory(Path folder) throws IOException {
                super.makeDirectory(folder);
                deletedInTheGap[0] = deleteLeftovers();
            }
        };

        Path folder = racing.create(RUN);

        assertEquals(0, deletedInTheGap[0], "the folder was listed while it was being created");
        assertTrue(Files.isDirectory(folder));
    }

    @Test
    void givenACreationThatFails_whenItEnds_thenTheRunIsNotInUseAndItsLeftoverIsDeleted() throws IOException {
        WorkFolders failing = new WorkFolders(work) {
            @Override
            void makeDirectory(Path folder) throws IOException {
                throw new IOException("cannot create");
            }
        };

        assertThrows(IOException.class, () -> failing.create(RUN));
        Files.createDirectories(failing.folderOf(RUN).resolve("left"));

        assertEquals(1, failing.deleteLeftovers(), "a failed creation does not keep the run registered");
    }

    @Test
    void givenACreationThatFailsWithARuntimeException_whenItEnds_thenTheRunIsNotInUse() throws IOException {
        WorkFolders failing = new WorkFolders(work) {
            @Override
            void makeDirectory(Path folder) {
                throw new IllegalStateException("cannot create");
            }
        };

        assertThrows(IllegalStateException.class, () -> failing.create(RUN));
        Files.createDirectories(failing.folderOf(RUN));

        assertEquals(1, failing.deleteLeftovers());
    }

    @Test
    void givenARunInUse_whenTheLeftoversAreDeleted_thenItsFolderStaysAndAfterItIsDeletedItIsALeftover() throws IOException {
        Path folder = folders.create(RUN);
        Files.writeString(folder.resolve("a.txt"), "a");

        assertEquals(0, folders.deleteLeftovers());
        assertTrue(Files.exists(folder.resolve("a.txt")));

        folders.delete(RUN);
        Files.createDirectories(folders.folderOf(RUN));
        assertEquals(1, folders.deleteLeftovers(), "released with the run");
    }

    // ---- a delete never throws -----------------------------------------------------------------

    /**
     * The listing of a directory that dies midway is a {@code DirectoryIteratorException}, a RuntimeException: it
     * used to leave {@code delete} with the exception, which replaced the failure of the run being abandoned.
     */
    @Test
    @Tag("regression")
    void regression_aListingThatDiesMidwayDoesNotMakeDeleteThrow() throws IOException {
        WorkFolders dying = new WorkFolders(work) {
            @Override
            void removeTree(Path path) {
                throw new DirectoryIteratorException(new IOException("the listing died"));
            }
        };
        dying.create(RUN);

        assertDoesNotThrow(() -> dying.delete(RUN));

        Files.createDirectories(dying.folderOf(RUN));
        assertEquals(0, dying.deleteLeftovers(), "nothing could be deleted, and the clean-up went on without throwing");
    }

    @Test
    void givenATreeThatCannotBeDeletedAtStart_whenTheLeftoversAreDeleted_thenTheOthersAreStillDeleted() throws IOException {
        Path stuck = Files.createDirectories(work.resolve("runs").resolve("00000000-0000-0000-0000-000000000001"));
        Files.createDirectories(work.resolve("runs").resolve("00000000-0000-0000-0000-000000000002"));
        WorkFolders partly = new WorkFolders(work) {
            @Override
            void removeTree(Path path) throws IOException {
                if (path.equals(stuck)) {
                    throw new DirectoryIteratorException(new IOException("the listing died"));
                }
                super.removeTree(path);
            }
        };

        assertEquals(1, partly.deleteLeftovers());
        assertTrue(Files.exists(stuck));
    }

    // ---- another user's folder -----------------------------------------------------------------

    private record Someone(String name) implements UserPrincipal {
        @Override
        public String getName() {
            return name;
        }
    }

    @Test
    void givenAWorkFolderOfAnotherUser_whenAFolderIsCreated_thenItIsRefusedAndNothingIsCreatedInIt() throws IOException {
        Files.createDirectories(work.resolve("runs"));
        WorkFolders notTheOwner = new WorkFolders(work) {
            @Override
            UserPrincipal currentUser() {
                return new Someone("somebody-else");
            }
        };

        IOException refused = assertThrows(IOException.class, () -> notTheOwner.create(RUN));

        assertEquals("a work folder belongs to another user", refused.getMessage());
        try (var children = Files.list(work.resolve("runs"))) {
            assertEquals(0, children.count());
        }
    }

    @Test
    void givenARunsFolderOfAnotherUserInAWorkFolderOfOurs_whenAFolderIsCreated_thenItIsRefused() throws IOException {
        Files.createDirectories(work.resolve("runs"));
        int[] asked = {0};
        WorkFolders mixed = new WorkFolders(work) {
            @Override
            UserPrincipal currentUser() throws IOException {
                // the work folder is ours, the runs folder is "someone else's" (the second question)
                return ++asked[0] == 1 ? super.currentUser() : new Someone("somebody-else");
            }
        };

        assertEquals(
                "a work folder belongs to another user",
                assertThrows(IOException.class, () -> mixed.create(RUN)).getMessage());
    }

    @Test
    void givenTheUserOfTheProcess_whenAFolderIsCreated_thenTheFoldersAreOwnedByThatUser() throws IOException {
        Path folder = folders.create(RUN);

        UserPrincipal me = folders.currentUser();
        assertEquals(me, Files.getOwner(work, LinkOption.NOFOLLOW_LINKS));
        assertEquals(me, Files.getOwner(work.resolve("runs"), LinkOption.NOFOLLOW_LINKS));
        assertEquals(me, Files.getOwner(folder, LinkOption.NOFOLLOW_LINKS));
        assertSame(me, folders.currentUser(), "asked once and remembered");
    }

    // ---- a system without POSIX permissions ----------------------------------------------------

    private static final class RecordingAcl implements AclFileAttributeView {
        final UserPrincipal owner = new Someone("the-owner");
        List<AclEntry> set;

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
            set = acl;
        }

        @Override
        public UserPrincipal getOwner() {
            return owner;
        }

        @Override
        public void setOwner(UserPrincipal owner) {}
    }

    @Test
    void givenASystemWithoutPosixPermissions_whenAFolderIsCreated_thenItsAccessListIsTheOwnersAloneAndInherited() throws IOException {
        RecordingAcl acl = new RecordingAcl();
        WorkFolders windows = new WorkFolders(work, false) {
            @Override
            AclFileAttributeView aclViewOf(Path folder) {
                return acl;
            }

            @Override
            UserPrincipal processUser(Path folder, UserPrincipal owner) {
                return owner;
            }
        };
        Files.createDirectories(work.resolve("runs"));
        Files.setPosixFilePermissions(work.resolve("runs"), PosixFilePermissions.fromString("rwxrwxrwx"));

        Path folder = windows.create(RUN);

        assertTrue(Files.isDirectory(folder), "no POSIX permission is looked at there");
        assertEquals(1, acl.set.size());
        AclEntry entry = acl.set.get(0);
        assertEquals(AclEntryType.ALLOW, entry.type());
        assertEquals(acl.owner, entry.principal());
        assertEquals(EnumSet.allOf(AclEntryPermission.class), entry.permissions());
        assertEquals(EnumSet.of(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT), entry.flags());
    }

    @Test
    void regression_elevatedAdministratorOwnsTheFolderSoTheAccessListNamesTheUserAccount() throws IOException {
        RecordingAcl acl = new RecordingAcl();
        UserPrincipal runner = () -> "RUNNER\\runneradmin";
        WorkFolders elevated = new WorkFolders(work, false) {
            @Override
            AclFileAttributeView aclViewOf(Path folder) {
                return acl;
            }

            @Override
            UserPrincipal processUser(Path folder, UserPrincipal owner) {
                return runner;
            }
        };

        elevated.create(RUN);

        assertEquals(1, acl.set.size());
        assertEquals(runner, acl.set.get(0).principal());
    }

    @Test
    void givenASystemWithoutAnAccessListView_whenAFolderIsCreated_thenItIsCreatedAndNothingIsSet() throws IOException {
        WorkFolders bare = new WorkFolders(work, false) {
            @Override
            AclFileAttributeView aclViewOf(Path folder) {
                return null;
            }
        };

        assertTrue(Files.isDirectory(bare.create(RUN)));
    }

    @Test
    void givenAPosixSystem_whenAFolderIsCreated_thenNoAccessListIsAsked() throws IOException {
        WorkFolders posix = new WorkFolders(work, true) {
            @Override
            AclFileAttributeView aclViewOf(Path folder) {
                throw new AssertionError("the mode 0700 is the restriction on a POSIX system");
            }
        };

        assertTrue(Files.isDirectory(posix.create(RUN)));
    }

    @Test
    void givenBothKindsOfSystem_whenAFileOrFoldersAreCreated_thenTheFileIsNewAndOwnerOnlyWhereThereIsPosix() throws IOException {
        Path folder = folders.create(RUN);
        try (var channel = folders.createFile(folder.resolve("f.bin"))) {
            channel.write(java.nio.ByteBuffer.wrap(new byte[] {1}));
        }
        folders.createDirectories(folder.resolve("a/b"));

        assertEquals("rw-------", permissionsOf(folder.resolve("f.bin")));
        assertEquals("rwx------", permissionsOf(folder.resolve("a")));
        assertEquals("rwx------", permissionsOf(folder.resolve("a/b")));
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> folders.createFile(folder.resolve("f.bin")));

        WorkFolders other = new WorkFolders(tmp.resolve("other"), false);
        Path otherFolder = other.create(UUID.randomUUID());
        try (var channel = other.createFile(otherFolder.resolve("g.bin"))) {
            channel.write(java.nio.ByteBuffer.wrap(new byte[] {2}));
        }
        other.createDirectories(otherFolder.resolve("c/d"));
        assertTrue(Files.isRegularFile(otherFolder.resolve("g.bin")));
        assertTrue(Files.isDirectory(otherFolder.resolve("c/d")));
    }

    @Test
    void givenTheShippedConfiguration_whenTheWorkFolderIsRead_thenTheDefaultIsAFolderOfTheUser() throws IOException {
        java.util.Properties properties = new java.util.Properties();
        try (var in = WorkFoldersTest.class.getResourceAsStream("/application.properties")) {
            properties.load(in);
        }

        assertEquals("${java.io.tmpdir}/shipcheck-${user.name}", properties.getProperty("shipcheck.work-dir"));
        assertEquals("${java.io.tmpdir}/shipcheck-test-${user.name}", properties.getProperty("%test.shipcheck.work-dir"));
    }
}
