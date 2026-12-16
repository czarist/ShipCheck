package io.shipcheck.backend.settings;

import io.shipcheck.backend.core.ProcessUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The key store of ShipCheck: one file in a folder that only its owner can use ({@code shipcheck.secrets-dir}, under
 * {@code SHIPCHECK_DATA_DIR} in the desktop app).
 *
 * <p><b>What it checks, by system.</b> Everywhere: the folder and the file are not links, belong to the user of the
 * process, and the file is a regular file of at most 4096 bytes; every read and every clear applies the checks of
 * the folder first. <b>On POSIX only:</b> the folder is created with mode 0700 and the file with mode 0600, and a
 * folder or file that group or others can reach is refused (tested on Linux). <b>On Windows (no POSIX
 * permissions)</b> the mode check does not exist. The folder gets, when this store creates it, an access list with
 * the owner alone, inherited by the file: that is best effort, because the Java API replaces the entries but cannot
 * mark the list as protected, so entries inherited from the parent folder may still apply. A read or a clear then
 * refuses a folder or file whose access list, as the system reports it (inherited entries included), has an ALLOW
 * entry for a principal other than the owner, the current user, {@code NT AUTHORITY\SYSTEM} and
 * {@code BUILTIN\Administrators}. That ACL check is unit tested against a fake access list view and has never run
 * on a real Windows system; a write does not check the access list, it sets it only when it creates the folder.
 *
 * <p><b>What it protects against.</b> On POSIX, another user of the same computer cannot read the key. It is
 * <b>not</b> encrypted: a process that runs as the same user can read it, and so can anyone with the disk itself
 * unless the operating system encrypts the disk. That is why the store is a seam ({@link SecretStore}) and why the
 * claim in {@code SECURITY.md} is limited to what is proved here.
 *
 * <p>A write is a new file in the same folder, created owner-only, written and flushed to disk (fsync), then moved
 * over the old one in one step, so the file is never half written, and the new key is on disk before the old one is
 * replaced. The key is never logged and never in a message of an exception.
 */
@ApplicationScoped
public class ProtectedFileSecretStore implements SecretStore {

    /** The name of the file of the AI key inside the folder. */
    static final String FILE_NAME = "ai-api-key";

    private static final String TEMP_PREFIX = "ai-api-key-";
    private static final String TEMP_SUFFIX = ".tmp";
    /** The longest key (4096 characters of ASCII) and a little more: anything bigger is not a key of ours. */
    private static final int MAX_BYTES = 4096;

    private static final Set<PosixFilePermission> OWNER_ONLY_DIRECTORY = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> OWNER_ONLY_FILE = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> OTHERS = EnumSet.of(
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.GROUP_WRITE,
            PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_WRITE,
            PosixFilePermission.OTHERS_EXECUTE);

    /** The principals besides the owner that a Windows access list may name (lower case, as compared). */
    private static final Set<String> TRUSTED_PRINCIPALS = Set.of("nt authority\\system", "builtin\\administrators");

    private final Path directory;
    private final boolean posix;
    private volatile UserPrincipal me;

    @Inject
    public ProtectedFileSecretStore(@ConfigProperty(name = "shipcheck.secrets-dir") String directory) {
        this(Path.of(directory).toAbsolutePath().normalize());
    }

    ProtectedFileSecretStore(Path directory) {
        this(directory, FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    }

    /** @param posix whether the file system has POSIX permissions (a seam: tests choose the other branch) */
    ProtectedFileSecretStore(Path directory, boolean posix) {
        this.directory = directory;
        this.posix = posix;
    }

    /** The folder of the store, for the tests and the documentation. */
    Path directory() {
        return directory;
    }

    @Override
    public synchronized void put(String value) {
        if (value == null || value.isEmpty()) {
            throw new SecretStoreException("the key to store is empty");
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new SecretStoreException("the key to store is longer than " + MAX_BYTES + " bytes");
        }
        Path temp = null;
        try {
            ownerOnlyDirectory(true);
            temp = Files.createTempFile(directory, TEMP_PREFIX, TEMP_SUFFIX, fileAttributes());
            writeAndSync(temp, bytes);
            replace(temp, directory.resolve(FILE_NAME));
            temp = null;
        } catch (SecretStoreException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new SecretStoreException("the key could not be written to the key store (" + e.getClass().getSimpleName() + ")", e);
        } finally {
            if (temp != null) {
                deleteQuietly(temp);
            }
        }
    }

    @Override
    public synchronized Optional<String> read() {
        Path file = directory.resolve(FILE_NAME);
        try {
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                    || !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                return Optional.empty();
            }
            ownerOnlyDirectory(false);
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
                throw new SecretStoreException("the key file of the key store is not a regular file");
            }
            if (attributes.size() > MAX_BYTES) {
                throw new SecretStoreException("the key file of the key store is too big");
            }
            if (!Files.getOwner(file, LinkOption.NOFOLLOW_LINKS).equals(currentUser())) {
                throw new SecretStoreException("the key file of the key store belongs to another user");
            }
            if (posix && Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS).stream().anyMatch(OTHERS::contains)) {
                throw new SecretStoreException("the key file of the key store can be used by others");
            }
            requireOwnerOnlyAcl(file, "the key file");
            String value = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            return value.isEmpty() ? Optional.empty() : Optional.of(value);
        } catch (IOException e) {
            throw new SecretStoreException("the key could not be read from the key store (" + e.getClass().getSimpleName() + ")", e);
        }
    }

    @Override
    public synchronized void clear() {
        try {
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            // the same checks of the folder as a read: a folder that is a link or that someone else could have
            // swapped a file in is not one to delete from
            ownerOnlyDirectory(false);
            Files.deleteIfExists(directory.resolve(FILE_NAME));
            // what an interrupted write may have left: the same key in a file of the same owner
            try (DirectoryStream<Path> leftovers = Files.newDirectoryStream(directory, TEMP_PREFIX + "*" + TEMP_SUFFIX)) {
                for (Path leftover : leftovers) {
                    Files.deleteIfExists(leftover);
                }
            }
        } catch (SecretStoreException e) {
            throw e;
        } catch (IOException e) {
            throw new SecretStoreException("the key could not be cleared from the key store (" + e.getClass().getSimpleName() + ")", e);
        }
    }

    /** Writes the key to the new file and forces it to disk before it replaces the old one. */
    private void writeAndSync(Path temp, byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            force(channel);
        }
    }

    /** The flush to disk (a seam: a test sees that it happens before the move). */
    void force(FileChannel channel) throws IOException {
        channel.force(true);
    }

    /** Moves the finished file over the key file in one step; where that is not possible, replaces it. */
    private static void replace(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException | RuntimeException e) {
            // the failure that matters is already on its way; the leftover is removed by the next clear()
        }
    }

    private FileAttribute<?>[] directoryAttributes() {
        return posix
                ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(OWNER_ONLY_DIRECTORY)}
                : new FileAttribute<?>[0];
    }

    private FileAttribute<?>[] fileAttributes() {
        return posix
                ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(OWNER_ONLY_FILE)}
                : new FileAttribute<?>[0];
    }

    /**
     * The folder is the user's own and nobody else's: created owner-only when missing and {@code create} is set, then
     * refused when it is a link or not a directory, belongs to another user or can be used by group or others.
     */
    private void ownerOnlyDirectory(boolean create) throws IOException {
        if (create && !Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(directory, directoryAttributes());
            restrictToOwner(directory);
        }
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecretStoreException("the folder of the key store is a link or not a directory");
        }
        if (!Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS).equals(currentUser())) {
            throw new SecretStoreException("the folder of the key store belongs to another user");
        }
        if (posix && Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS).stream().anyMatch(OTHERS::contains)) {
            throw new SecretStoreException("the folder of the key store can be used by others");
        }
        if (!posix && aclViewOf(directory) == null) {
            throw new SecretStoreException("the file system of the key store has neither permissions nor access lists");
        }
        if (!create) {
            requireOwnerOnlyAcl(directory, "the folder");
        }
    }

    /**
     * Where there are no POSIX permissions: refuses a path whose access list, as reported (inherited entries
     * included), has an ALLOW entry for a principal other than the owner, the user of the process, SYSTEM and the
     * Administrators group. Nothing to check on a POSIX system, where the mode is checked instead.
     */
    private void requireOwnerOnlyAcl(Path path, String what) throws IOException {
        if (posix) {
            return;
        }
        AclFileAttributeView view = aclViewOf(path);
        if (view == null) {
            throw new SecretStoreException("the file system of the key store has neither permissions nor access lists");
        }
        UserPrincipal owner = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS);
        UserPrincipal user = currentUser();
        UserPrincipal account = processUser(path, owner);
        for (AclEntry entry : view.getAcl()) {
            if (entry.type() != AclEntryType.ALLOW) {
                continue;
            }
            UserPrincipal principal = entry.principal();
            if (!principal.equals(owner)
                    && !principal.equals(user)
                    && !principal.equals(account)
                    && !TRUSTED_PRINCIPALS.contains(principal.getName().toLowerCase(Locale.ROOT))) {
                throw new SecretStoreException(what + " of the key store has an access entry for another user or group");
            }
        }
    }

    /** On a system without POSIX permissions the folder gets an access list with its owner only, inherited by the file. */
    private void restrictToOwner(Path folder) throws IOException {
        if (posix) {
            return;
        }
        AclFileAttributeView view = aclViewOf(folder);
        if (view == null) {
            return;
        }
        AclEntry entry = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(processUser(folder, view.getOwner()))
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build();
        view.setAcl(List.of(entry));
    }

    /**
     * The account the access list names: the user of the process, not the owner of the folder (BUILTIN\Administrators
     * when the process runs elevated). A seam: tests give another user.
     */
    UserPrincipal processUser(Path path, UserPrincipal owner) {
        return ProcessUser.of(path, owner);
    }

    /** The access list view of a folder, or null where there is none (a seam: tests give none). */
    AclFileAttributeView aclViewOf(Path folder) {
        return Files.getFileAttributeView(folder, AclFileAttributeView.class);
    }

    /** The user of this process: the owner of a file this process creates (a seam: tests give another user). */
    UserPrincipal currentUser() throws IOException {
        UserPrincipal known = me;
        if (known == null) {
            Path probe = Files.createTempFile("shipcheck-owner-", ".probe");
            try {
                known = Files.getOwner(probe);
            } finally {
                Files.deleteIfExists(probe);
            }
            me = known;
        }
        return known;
    }
}
