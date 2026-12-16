package io.shipcheck.backend.embedded;

import io.shipcheck.backend.core.ProcessUser;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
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
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The folder of the embedded database and the files that hold a credential: only their owner can use them.
 *
 * <p>On POSIX the folder is created with mode 0700 and the password file with 0600, and a folder that is a link, is
 * owned by someone else or can be used by group or others is refused. Where there are no POSIX permissions
 * (Windows) the folder gets an access list with its owner alone, inherited by what is created in it, as a best
 * effort that is never verified (the Java API cannot mark the list as protected, so entries inherited from the
 * parent may still apply; the folder is in the profile of the user, which Windows keeps private by default).
 * PostgreSQL itself refuses a data folder that group or others can use on POSIX.
 */
class PrivateFolder {

    private static final Set<PosixFilePermission> OWNER_ONLY_DIRECTORY = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> OWNER_ONLY_FILE = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> OTHERS = EnumSet.of(
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.GROUP_WRITE,
            PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_WRITE,
            PosixFilePermission.OTHERS_EXECUTE);

    private final boolean posix;

    PrivateFolder() {
        this(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    }

    /** @param posix whether the file system has POSIX permissions (a seam: tests choose the other branch) */
    PrivateFolder(boolean posix) {
        this.posix = posix;
    }

    /** Creates the folder (and its parents, with the default mode) when missing, then refuses one that is not ours alone. */
    void ensure(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(directory.getParent());
            Files.createDirectory(directory, directoryAttributes());
            restrictToOwner(directory);
        }
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new DatabaseStartException("the database folder is a link or not a directory");
        }
        if (posix) {
            if (!Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS).equals(currentUser(directory))) {
                throw new DatabaseStartException("the database folder belongs to another user");
            }
            if (Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS).stream().anyMatch(OTHERS::contains)) {
                throw new DatabaseStartException("the database folder can be used by others");
            }
        }
    }

    /**
     * Writes a file only its owner can read: a new file in the same folder, created owner-only, written, forced to
     * disk and moved over the old one in one step, so it is never half written and never readable by others.
     */
    void writeFile(Path file, byte[] content) throws IOException {
        Path temp = Files.createTempFile(file.getParent(), file.getFileName() + "-", ".tmp", fileAttributes());
        boolean moved = false;
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(content);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(temp);
            }
        }
    }

    /**
     * Reads a file that holds a credential, after the checks that a file the application wrote must pass: a regular
     * file (not a link), small, and on POSIX owned by the user of the process with no permission for group or others.
     * A file that fails them may have been replaced or opened up by someone else: it is refused, not read.
     *
     * @param what how the message names the file ("password", "administrator password"); the path is never printed
     */
    String readSecret(Path file, String what) throws IOException {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new DatabaseStartException("the " + what + " of the database is missing: the data folder cannot be opened");
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new DatabaseStartException("the " + what + " file of the database is a link or not a regular file");
        }
        if (Files.size(file) > MAX_SECRET_BYTES) {
            throw new DatabaseStartException("the " + what + " file of the database is too big to be a password");
        }
        if (posix) {
            if (!Files.getOwner(file, LinkOption.NOFOLLOW_LINKS).equals(currentUser(file.getParent()))) {
                throw new DatabaseStartException("the " + what + " file of the database belongs to another user");
            }
            if (Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS).stream().anyMatch(OTHERS::contains)) {
                throw new DatabaseStartException("the " + what + " file of the database can be read by others");
            }
        }
        String secret = Files.readString(file, java.nio.charset.StandardCharsets.US_ASCII).strip();
        if (secret.isEmpty()) {
            throw new DatabaseStartException("the " + what + " of the database is empty: the data folder cannot be opened");
        }
        return secret;
    }

    /** At most this many bytes: a password is 43 characters. */
    private static final long MAX_SECRET_BYTES = 1024;

    /** Opens (and creates, owner-only) the file whose lock says that a backend is starting the database. */
    FileChannel openLockFile(Path file) throws IOException {
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new DatabaseStartException("the lock file of the database is a link or not a regular file");
        }
        return FileChannel.open(
                file,
                java.util.Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                fileAttributes());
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

    /** The owner of a file this process creates in the folder: the user of the process. */
    private static UserPrincipal currentUser(Path directory) throws IOException {
        Path probe = Files.createTempFile(directory, ".owner-", ".probe");
        try {
            return Files.getOwner(probe, LinkOption.NOFOLLOW_LINKS);
        } finally {
            Files.deleteIfExists(probe);
        }
    }

    private void restrictToOwner(Path directory) throws IOException {
        if (posix) {
            return;
        }
        AclFileAttributeView view = aclViewOf(directory);
        if (view == null) {
            return;
        }
        AclEntry entry = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(processUser(directory, view.getOwner()))
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build();
        view.setAcl(List.of(entry));
    }

    /**
     * The account the access list names: the user of the process, not the owner of the folder (which is
     * BUILTIN\Administrators when the process runs elevated, a group the restricted token of PostgreSQL cannot use).
     * A seam: tests give another user.
     */
    UserPrincipal processUser(Path directory, UserPrincipal owner) {
        return ProcessUser.of(directory, owner);
    }

    /** The access list view of a folder, or null where there is none (a seam: tests give none). */
    AclFileAttributeView aclViewOf(Path directory) {
        return Files.getFileAttributeView(directory, AclFileAttributeView.class);
    }
}
