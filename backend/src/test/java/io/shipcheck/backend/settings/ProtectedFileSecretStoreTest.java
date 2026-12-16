package io.shipcheck.backend.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The key store of B6: the file is the user's own and nobody else's, a write is never half done and leaves nothing
 * behind, a folder or file that others could have touched is refused, and the key is in no message.
 */
@Tag("unit")
class ProtectedFileSecretStoreTest {

    private static final String KEY = "sk-live-0123456789abcdef";

    @TempDir
    Path root;

    Path folder;
    ProtectedFileSecretStore store;

    @BeforeEach
    void aStoreInAFolderThatDoesNotExistYet() {
        folder = root.resolve("data/secrets");
        store = new ProtectedFileSecretStore(folder);
    }

    private static String permissionsOf(Path path) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS));
    }

    private Path keyFile() {
        return folder.resolve(ProtectedFileSecretStore.FILE_NAME);
    }

    private List<String> names() throws IOException {
        try (Stream<Path> children = Files.list(folder)) {
            return children.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private static String everyMessage(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) {
            text.append(t.getClass().getName()).append(' ').append(t.getMessage()).append('\n');
        }
        return text.toString();
    }

    // ---- write and read ------------------------------------------------------------------------

    @Test
    void givenNothingStored_whenReadOrCleared_thenThereIsNoKeyAndNothingIsCreated() throws IOException {
        assertEquals(Optional.empty(), store.read());
        store.clear();

        assertFalse(Files.exists(folder), "reading and clearing never create the folder");
    }

    @Test
    void givenAKey_whenItIsWritten_thenItIsReadBackFromAFolderAndFileOnlyTheOwnerCanUse() throws IOException {
        store.put(KEY);

        assertEquals(Optional.of(KEY), store.read());
        assertEquals("rwx------", permissionsOf(folder));
        assertEquals("rw-------", permissionsOf(keyFile()));
        assertEquals(List.of(ProtectedFileSecretStore.FILE_NAME), names(), "no temporary file is left");
        assertEquals(KEY, Files.readString(keyFile(), StandardCharsets.UTF_8));
    }

    @Test
    void givenAStoredKey_whenAnotherIsWritten_thenItReplacesTheFirstInOneStep() throws IOException {
        store.put(KEY);
        store.put("sk-second-key");

        assertEquals(Optional.of("sk-second-key"), store.read());
        assertEquals(List.of(ProtectedFileSecretStore.FILE_NAME), names());
        assertEquals("rw-------", permissionsOf(keyFile()));
    }

    @Test
    void givenAFreshStoreOverTheSameFolder_whenRead_thenTheKeySurvivesARestart() {
        store.put(KEY);

        assertEquals(Optional.of(KEY), new ProtectedFileSecretStore(folder).read());
    }

    @Test
    void givenAnEmptyKeyFile_whenRead_thenThereIsNoKey() throws IOException {
        store.put(KEY);
        Files.write(keyFile(), new byte[0]);

        assertEquals(Optional.empty(), store.read());
    }

    @Test
    void givenAnEmptyNullOrHugeKey_whenWritten_thenTheStoreRefusesAndNamesTheRuleNotTheValue() {
        assertThrows(SecretStoreException.class, () -> store.put(null));
        assertThrows(SecretStoreException.class, () -> store.put(""));
        String huge = "k".repeat(4097);
        SecretStoreException tooLong = assertThrows(SecretStoreException.class, () -> store.put(huge));

        assertFalse(tooLong.getMessage().contains("kkkk"));
        assertFalse(Files.exists(folder), "a refused key creates nothing");
    }

    @Test
    void givenTheLongestKey_whenWritten_thenItIsStoredWhole() {
        String longest = "k".repeat(4096);

        store.put(longest);

        assertEquals(Optional.of(longest), store.read());
    }

    // ---- clear ---------------------------------------------------------------------------------

    @Test
    void givenAStoredKeyAndLeftoversOfAnInterruptedWrite_whenCleared_thenNothingOfTheKeyRemains() throws IOException {
        store.put(KEY);
        Files.writeString(folder.resolve("ai-api-key-123.tmp"), KEY);
        Files.writeString(folder.resolve("something-else"), "not ours");

        store.clear();
        store.clear();

        assertEquals(Optional.empty(), store.read());
        assertEquals(List.of("something-else"), names(), "only what belongs to the key is removed");
    }

    @Test
    void givenAKeyPathThatCannotBeDeleted_whenCleared_thenTheFailureIsAStoreFailureThatHasNoKey() throws IOException {
        store.put(KEY);
        Files.delete(keyFile());
        Files.createDirectories(keyFile().resolve("child"));

        SecretStoreException failure = assertThrows(SecretStoreException.class, store::clear);

        assertEquals("the key could not be cleared from the key store (DirectoryNotEmptyException)", failure.getMessage());
        assertFalse(everyMessage(failure).contains(KEY));
    }

    // ---- what is refused -----------------------------------------------------------------------

    @Test
    void givenAFolderThatGroupOrOthersCanReach_whenReadOrWritten_thenItIsRefused() throws IOException {
        store.put(KEY);
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-x---"));

        assertEquals(
                "the folder of the key store can be used by others",
                assertThrows(SecretStoreException.class, store::read).getMessage());
        assertEquals(
                "the folder of the key store can be used by others",
                assertThrows(SecretStoreException.class, () -> store.put("another")).getMessage());
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx-----x"));
        assertThrows(SecretStoreException.class, store::read);
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        assertEquals(Optional.of(KEY), store.read(), "the key itself was never touched");
    }

    @Test
    void givenAKeyFileThatOthersCanRead_whenRead_thenItIsRefusedWithoutReturningTheKey() throws IOException {
        store.put(KEY);
        Files.setPosixFilePermissions(keyFile(), PosixFilePermissions.fromString("rw-r-----"));

        SecretStoreException failure = assertThrows(SecretStoreException.class, store::read);

        assertEquals("the key file of the key store can be used by others", failure.getMessage());
        assertFalse(everyMessage(failure).contains(KEY));
    }

    @Test
    void givenAKeyFileThatIsALink_whenRead_thenItIsRefusedAndTheTargetIsNotRead() throws IOException {
        store.put("placeholder");
        Path target = root.resolve("elsewhere");
        Files.writeString(target, KEY);
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-------"));
        Files.delete(keyFile());
        Files.createSymbolicLink(keyFile(), target);

        SecretStoreException failure = assertThrows(SecretStoreException.class, store::read);

        assertEquals("the key file of the key store is not a regular file", failure.getMessage());
        assertFalse(everyMessage(failure).contains(KEY));
    }

    @Test
    void givenAKeyFileThatIsADirectory_whenRead_thenItIsRefused() throws IOException {
        store.put("placeholder");
        Files.delete(keyFile());
        Files.createDirectory(keyFile());

        assertEquals(
                "the key file of the key store is not a regular file",
                assertThrows(SecretStoreException.class, store::read).getMessage());
    }

    @Test
    void givenAKeyFileBiggerThanAnyKey_whenRead_thenItIsRefusedUnread() throws IOException {
        store.put(KEY);
        Files.write(keyFile(), new byte[4097]);

        assertEquals(
                "the key file of the key store is too big",
                assertThrows(SecretStoreException.class, store::read).getMessage());
    }

    @Test
    void givenAFolderThatIsALink_whenReadOrWritten_thenItIsRefused() throws IOException {
        Path real = root.resolve("real");
        Files.createDirectories(real);
        Files.setPosixFilePermissions(real, PosixFilePermissions.fromString("rwx------"));
        Files.writeString(real.resolve(ProtectedFileSecretStore.FILE_NAME), KEY);
        Files.createDirectories(folder.getParent());
        Files.createSymbolicLink(folder, real);

        assertEquals(
                "the folder of the key store is a link or not a directory",
                assertThrows(SecretStoreException.class, store::read).getMessage());
        assertThrows(SecretStoreException.class, () -> store.put("another"));
        assertEquals(KEY, Files.readString(real.resolve(ProtectedFileSecretStore.FILE_NAME)), "nothing was written through the link");
    }

    @Test
    void givenAFolderOrFileOfAnotherUser_whenReadOrWritten_thenItIsRefused() throws IOException {
        store.put(KEY);
        ProtectedFileSecretStore notTheOwner = new ProtectedFileSecretStore(folder) {
            @Override
            UserPrincipal currentUser() {
                return () -> "somebody-else";
            }
        };

        assertEquals(
                "the folder of the key store belongs to another user",
                assertThrows(SecretStoreException.class, notTheOwner::read).getMessage());
        assertEquals(
                "the folder of the key store belongs to another user",
                assertThrows(SecretStoreException.class, () -> notTheOwner.put("another")).getMessage());
        int[] asked = {0};
        ProtectedFileSecretStore fileOfAnother = new ProtectedFileSecretStore(folder) {
            @Override
            UserPrincipal currentUser() throws IOException {
                // the folder is ours (the first question), the key file is "someone else's" (the second)
                return ++asked[0] == 1 ? super.currentUser() : () -> "somebody-else";
            }
        };
        assertEquals(
                "the key file of the key store belongs to another user",
                assertThrows(SecretStoreException.class, fileOfAnother::read).getMessage());
    }

    // ---- a failed write ------------------------------------------------------------------------

    @Test
    void givenAWriteThatFailsWhileMoving_whenItIsRefused_thenTheTemporaryFileIsGoneAndTheOldKeyIsUntouched() throws IOException {
        store.put(KEY);
        Files.delete(keyFile());
        // a non-empty directory where the file goes: the move cannot replace it
        Files.createDirectories(keyFile().resolve("child"));

        SecretStoreException failure = assertThrows(SecretStoreException.class, () -> store.put("sk-new-key"));

        assertTrue(failure.getMessage().startsWith("the key could not be written to the key store ("), failure.getMessage());
        assertNotNull(failure.getCause());
        assertFalse(everyMessage(failure).contains("sk-new-key"));
        assertEquals(List.of(ProtectedFileSecretStore.FILE_NAME), names(), "the temporary file was removed");
    }

    @Test
    void givenAFolderThatCannotBeWrittenTo_whenAKeyIsWritten_thenTheOldKeyStaysAndTheFailureHasNoKey() throws IOException {
        store.put(KEY);
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"));
        try {
            if (Files.isWritable(folder)) {
                return; // a process that ignores permissions (root) cannot show this
            }
            SecretStoreException failure = assertThrows(SecretStoreException.class, () -> store.put("sk-new-key"));

            assertFalse(everyMessage(failure).contains("sk-new-key"));
            assertEquals(Optional.of(KEY), store.read());
        } finally {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void givenAFileWhereTheFolderGoes_whenAKeyIsWritten_thenItIsAStoreFailure() throws IOException {
        Files.createDirectories(root.resolve("data"));
        Files.writeString(folder, "a file, not a folder");

        SecretStoreException failure = assertThrows(SecretStoreException.class, () -> store.put(KEY));

        assertFalse(everyMessage(failure).contains(KEY));
    }

    // ---- where the folder is, who the user is --------------------------------------------------

    @Test
    void givenAConfiguredFolder_whenTheStoreIsCreated_thenItIsAnAbsoluteNormalisedPath() {
        ProtectedFileSecretStore configured = new ProtectedFileSecretStore("relative/../data/secrets");

        assertTrue(configured.directory().isAbsolute());
        assertEquals(Path.of("data/secrets").toAbsolutePath().normalize(), configured.directory());
    }

    @Test
    void givenTheUserOfTheProcess_whenAskedTwice_thenTheAnswerIsRememberedAndOwnsTheFolder() throws IOException {
        store.put(KEY);

        UserPrincipal me = store.currentUser();

        assertEquals(me, Files.getOwner(folder, LinkOption.NOFOLLOW_LINKS));
        assertEquals(me, Files.getOwner(keyFile(), LinkOption.NOFOLLOW_LINKS));
        assertSame(me, store.currentUser());
    }

    // ---- a system without POSIX permissions ----------------------------------------------------

    private static final class RecordingAcl implements AclFileAttributeView {
        final UserPrincipal owner = () -> "the-owner";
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
    void givenASystemWithoutPosixPermissions_whenAKeyIsWritten_thenTheFolderGetsAnAccessListWithTheOwnerAlone() {
        RecordingAcl acl = new RecordingAcl();
        ProtectedFileSecretStore windows = new ProtectedFileSecretStore(folder, false) {
            @Override
            AclFileAttributeView aclViewOf(Path path) {
                return acl;
            }

            @Override
            UserPrincipal processUser(Path path, UserPrincipal owner) {
                return owner;
            }
        };

        windows.put(KEY);

        assertEquals(Optional.of(KEY), windows.read());
        assertEquals(1, acl.set.size());
        AclEntry entry = acl.set.get(0);
        assertEquals(AclEntryType.ALLOW, entry.type());
        assertEquals(acl.owner, entry.principal());
        assertEquals(EnumSet.allOf(AclEntryPermission.class), entry.permissions());
        assertEquals(EnumSet.of(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT), entry.flags());
    }

    @Test
    void givenASystemWithNeitherPermissionsNorAccessLists_whenAKeyIsWritten_thenItIsRefusedBecauseNothingWouldProtectIt() throws IOException {
        ProtectedFileSecretStore bare = new ProtectedFileSecretStore(folder, false) {
            @Override
            AclFileAttributeView aclViewOf(Path path) {
                return null;
            }
        };

        SecretStoreException failure = assertThrows(SecretStoreException.class, () -> bare.put(KEY));

        assertEquals("the file system of the key store has neither permissions nor access lists", failure.getMessage());
        assertFalse(Files.exists(keyFile()), "no key is written where it cannot be protected");
    }

    @Test
    void givenAPosixSystem_whenAKeyIsWritten_thenNoAccessListIsAsked() {
        ProtectedFileSecretStore posix = new ProtectedFileSecretStore(folder, true) {
            @Override
            AclFileAttributeView aclViewOf(Path path) {
                throw new AssertionError("the modes 0700 and 0600 are the restriction on a POSIX system");
            }
        };

        posix.put(KEY);

        assertEquals(Optional.of(KEY), posix.read());
    }

    // ---- clear applies the checks of the folder (review finding 5) ------------------------------------

    @Test
    void regression_clearRefusesAFolderThatGroupOrOthersCanReachAndDeletesNothing() throws IOException {
        store.put(KEY);
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxrwx---"));

        assertEquals(
                "the folder of the key store can be used by others",
                assertThrows(SecretStoreException.class, store::clear).getMessage());

        assertTrue(Files.exists(keyFile()), "nothing was deleted from a folder that is not ours alone");
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
    }

    @Test
    void regression_clearRefusesAFolderThatIsALinkAndDeletesNothingThroughIt() throws IOException {
        Path real = root.resolve("real");
        Files.createDirectories(real);
        Files.setPosixFilePermissions(real, PosixFilePermissions.fromString("rwx------"));
        Files.writeString(real.resolve(ProtectedFileSecretStore.FILE_NAME), KEY);
        Files.createDirectories(folder.getParent());
        Files.createSymbolicLink(folder, real);

        assertEquals(
                "the folder of the key store is a link or not a directory",
                assertThrows(SecretStoreException.class, store::clear).getMessage());

        assertTrue(Files.exists(real.resolve(ProtectedFileSecretStore.FILE_NAME)));
    }

    @Test
    void regression_clearRefusesAFolderOfAnotherUserAndDeletesNothing() throws IOException {
        store.put(KEY);
        ProtectedFileSecretStore notTheOwner = new ProtectedFileSecretStore(folder) {
            @Override
            UserPrincipal currentUser() {
                return () -> "somebody-else";
            }
        };

        assertEquals(
                "the folder of the key store belongs to another user",
                assertThrows(SecretStoreException.class, notTheOwner::clear).getMessage());

        assertTrue(Files.exists(keyFile()));
    }

    // ---- the key is on disk before it replaces the old one (review finding 9) -----------------------------

    @Test
    void givenAKey_whenItIsWritten_thenTheNewFileIsForcedToDiskBeforeItIsMovedIntoPlace() {
        List<String> seen = new java.util.ArrayList<>();
        ProtectedFileSecretStore recording = new ProtectedFileSecretStore(folder) {
            @Override
            void force(java.nio.channels.FileChannel channel) throws IOException {
                try {
                    seen.add("force: key file there=" + Files.exists(keyFile()) + ", files=" + names());
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
                super.force(channel);
            }
        };

        recording.put(KEY);

        assertEquals(1, seen.size());
        assertTrue(seen.get(0).startsWith("force: key file there=false, files=[ai-api-key-"), seen.get(0));
        assertEquals(Optional.of(KEY), recording.read());
    }

    @Test
    void givenAFlushThatFails_whenAKeyIsWritten_thenTheOldKeyStaysAndNothingIsLeft() throws IOException {
        store.put(KEY);
        ProtectedFileSecretStore failing = new ProtectedFileSecretStore(folder) {
            @Override
            void force(java.nio.channels.FileChannel channel) throws IOException {
                throw new IOException("disk full");
            }
        };

        SecretStoreException failure = assertThrows(SecretStoreException.class, () -> failing.put("sk-new-key"));

        assertEquals("the key could not be written to the key store (IOException)", failure.getMessage());
        assertEquals(Optional.of(KEY), store.read());
        assertEquals(List.of(ProtectedFileSecretStore.FILE_NAME), names(), "the unflushed file was removed");
    }

    // ---- Windows: the access list is checked on read and clear, as far as it can be tested here ----------

    /** An access list view that reports the entries it is given. */
    private static final class FakeAcl implements AclFileAttributeView {
        final List<AclEntry> entries;

        FakeAcl(List<AclEntry> entries) {
            this.entries = entries;
        }

        @Override
        public String name() {
            return "acl";
        }

        @Override
        public List<AclEntry> getAcl() {
            return entries;
        }

        @Override
        public void setAcl(List<AclEntry> acl) {}

        @Override
        public UserPrincipal getOwner() {
            return () -> "the-owner";
        }

        @Override
        public void setOwner(UserPrincipal owner) {}
    }

    private static AclEntry entry(AclEntryType type, UserPrincipal principal) {
        return AclEntry.newBuilder()
                .setType(type)
                .setPrincipal(principal)
                .setPermissions(EnumSet.of(AclEntryPermission.READ_DATA))
                .build();
    }

    /** A store as on a system without POSIX permissions, whose access lists report these entries. */
    private ProtectedFileSecretStore withAcl(List<AclEntry> entries) {
        return new ProtectedFileSecretStore(folder, false) {
            @Override
            AclFileAttributeView aclViewOf(Path path) {
                return new FakeAcl(entries);
            }
        };
    }

    @Test
    void givenAnAccessListWithAnAllowEntryForAnotherPrincipal_whenReadOrCleared_thenItIsRefusedAndNothingIsRead() throws IOException {
        withAcl(List.of()).put(KEY);
        UserPrincipal me = Files.getOwner(folder, LinkOption.NOFOLLOW_LINKS);
        ProtectedFileSecretStore shared = withAcl(List.of(entry(AclEntryType.ALLOW, me), entry(AclEntryType.ALLOW, () -> "DOMAIN\\Users")));

        SecretStoreException read = assertThrows(SecretStoreException.class, shared::read);
        SecretStoreException clear = assertThrows(SecretStoreException.class, shared::clear);

        assertEquals("the folder of the key store has an access entry for another user or group", read.getMessage());
        assertEquals(read.getMessage(), clear.getMessage());
        assertFalse(everyMessage(read).contains(KEY));
        assertTrue(Files.exists(keyFile()), "a refused clear deletes nothing");
    }

    @Test
    void givenAFolderThatIsFineButAKeyFileWithAnEntryForAnotherPrincipal_whenRead_thenTheFileIsRefused() throws IOException {
        withAcl(List.of()).put(KEY);
        UserPrincipal me = Files.getOwner(folder, LinkOption.NOFOLLOW_LINKS);
        ProtectedFileSecretStore fileShared = new ProtectedFileSecretStore(folder, false) {
            @Override
            AclFileAttributeView aclViewOf(Path path) {
                return path.getFileName().toString().equals(ProtectedFileSecretStore.FILE_NAME)
                        ? new FakeAcl(List.of(entry(AclEntryType.ALLOW, () -> "DOMAIN\\Users")))
                        : new FakeAcl(List.of(entry(AclEntryType.ALLOW, me)));
            }
        };

        assertEquals(
                "the key file of the key store has an access entry for another user or group",
                assertThrows(SecretStoreException.class, fileShared::read).getMessage());
    }

    @Test
    void givenEntriesForTheOwnerTheUserSystemAndAdministratorsOrDenyEntries_whenRead_thenTheyAreAccepted() throws IOException {
        withAcl(List.of()).put(KEY);
        UserPrincipal me = Files.getOwner(folder, LinkOption.NOFOLLOW_LINKS);
        ProtectedFileSecretStore fine = withAcl(List.of(
                entry(AclEntryType.ALLOW, me),
                entry(AclEntryType.ALLOW, () -> "NT AUTHORITY\\SYSTEM"),
                entry(AclEntryType.ALLOW, () -> "BUILTIN\\Administrators"),
                entry(AclEntryType.DENY, () -> "DOMAIN\\Users")));

        assertEquals(Optional.of(KEY), fine.read());
        fine.clear();
        assertEquals(Optional.empty(), fine.read());
    }

    @Test
    void regression_elevatedAdministratorOwnsTheFolderSoTheAccessListNamesTheUserAccount() {
        RecordingAcl acl = new RecordingAcl();
        UserPrincipal runner = () -> "RUNNER\\runneradmin";
        ProtectedFileSecretStore elevated = new ProtectedFileSecretStore(folder, false) {
            @Override
            AclFileAttributeView aclViewOf(Path path) {
                return acl;
            }

            @Override
            UserPrincipal processUser(Path path, UserPrincipal owner) {
                return runner;
            }
        };

        elevated.put(KEY);

        assertEquals(1, acl.set.size());
        assertEquals(runner, acl.set.get(0).principal());
        assertNotEquals(acl.owner, acl.set.get(0).principal());
    }

    @Test
    void regression_elevatedAdministratorLayoutIsAcceptedOnReadWhenTheListGrantsOnlyTheUserAccount() throws IOException {
        withAcl(List.of()).put(KEY);
        UserPrincipal runner = () -> "RUNNER\\runneradmin";
        // the owner is Administrators (what the file system reports); the list grants the user account alone
        ProtectedFileSecretStore elevated = new ProtectedFileSecretStore(folder, false) {
            @Override
            AclFileAttributeView aclViewOf(Path path) {
                return new FakeAcl(List.of(entry(AclEntryType.ALLOW, runner)));
            }

            @Override
            UserPrincipal processUser(Path path, UserPrincipal owner) {
                return runner;
            }
        };

        assertEquals(Optional.of(KEY), elevated.read());
    }

    @Test
    void regression_elevatedLayoutWithAnExtraEveryoneOrUsersEntryIsRefused() throws IOException {
        withAcl(List.of()).put(KEY);
        UserPrincipal runner = () -> "RUNNER\\runneradmin";
        for (String extra : List.of("Everyone", "BUILTIN\\Users")) {
            ProtectedFileSecretStore loose = new ProtectedFileSecretStore(folder, false) {
                @Override
                AclFileAttributeView aclViewOf(Path path) {
                    return new FakeAcl(List.of(
                            entry(AclEntryType.ALLOW, runner),
                            entry(AclEntryType.ALLOW, () -> extra)));
                }

                @Override
                UserPrincipal processUser(Path path, UserPrincipal owner) {
                    return runner;
                }
            };

            assertEquals(
                    "the folder of the key store has an access entry for another user or group",
                    assertThrows(SecretStoreException.class, loose::read).getMessage(),
                    extra);
        }
    }

    @Test
    void regression_aListForTheUserAccountIsRefusedWhenThatIsNotTheUserOfTheProcess() throws IOException {
        withAcl(List.of()).put(KEY);
        ProtectedFileSecretStore other = new ProtectedFileSecretStore(folder, false) {
            @Override
            AclFileAttributeView aclViewOf(Path path) {
                return new FakeAcl(List.of(entry(AclEntryType.ALLOW, () -> "RUNNER\\someone-else")));
            }

            @Override
            UserPrincipal processUser(Path path, UserPrincipal owner) {
                return () -> "RUNNER\\runneradmin";
            }
        };

        assertThrows(SecretStoreException.class, other::read);
    }

    @Test
    void givenASystemWhoseAccessListsVanishAfterTheFolderExisted_whenRead_thenItIsRefused() throws IOException {
        withAcl(List.of()).put(KEY);
        int[] asked = {0};
        ProtectedFileSecretStore vanishing = new ProtectedFileSecretStore(folder, false) {
            @Override
            AclFileAttributeView aclViewOf(Path path) {
                // present for the check of the folder, gone for the check of the access entries
                return ++asked[0] == 1 ? new FakeAcl(List.of()) : null;
            }
        };

        assertEquals(
                "the file system of the key store has neither permissions nor access lists",
                assertThrows(SecretStoreException.class, vanishing::read).getMessage());
    }
}
