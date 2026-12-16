package io.shipcheck.backend.ingest;

import io.shipcheck.backend.core.ProcessUser;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The work folders of the runs (docs/api.md, "Zip"): {@code <work>/runs/<runId>}, where {@code <work>} is the
 * property {@code shipcheck.work-dir} (by default {@code <temporary folder>/shipcheck-<user>}). A folder is created
 * for one run, owner-only (mode 0700 on Linux, the owner's access alone on Windows), holds the files extracted from
 * its zip and is deleted when the run ends, whatever the outcome. A folder that a crash left behind is deleted at
 * start-up ({@link WorkFolderCleaner}), and deleting never follows a link.
 *
 * <p>One backend owns a work folder: a second backend that shares the volume is not supported (its start-up
 * clean-up would delete the folders of the first one's runs, which only this instance's memory tells apart).
 * A work folder, or a {@code runs} folder, that belongs to another user, that is a link or that others can write to
 * is refused.
 */
@ApplicationScoped
public class WorkFolders {

    private static final boolean SYSTEM_POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    private static final Set<PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> LOOSE = EnumSet.of(
            PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE);

    private final Path workDirectory;
    private final boolean posix;
    private final Set<UUID> inUse = ConcurrentHashMap.newKeySet();
    private volatile UserPrincipal me;

    @Inject
    public WorkFolders(@ConfigProperty(name = "shipcheck.work-dir") String workDirectory) {
        this(Path.of(workDirectory));
    }

    WorkFolders(Path workDirectory) {
        this(workDirectory, SYSTEM_POSIX);
    }

    /** {@code posix} false takes the branches of a system without POSIX permissions (a seam: tests set it). */
    WorkFolders(Path workDirectory, boolean posix) {
        this.workDirectory = workDirectory.toAbsolutePath().normalize();
        this.posix = posix;
    }

    /** The folder of a run; it exists only while an extraction is in use. */
    Path folderOf(UUID runId) {
        return workDirectory.resolve("runs").resolve(runId.toString());
    }

    /**
     * Creates the empty owner-only folder of a run and returns its real path. A work folder or {@code runs} folder
     * that belongs to another user, that is a link, or that others can write to, is refused: a folder that someone
     * else controls is not a place to extract an archive into. The run is registered as in use before anything is
     * created, so a clean-up that lists the folder at any moment never takes it for a leftover.
     */
    Path create(UUID runId) throws IOException {
        inUse.add(runId);
        try {
            Path runs = workDirectory.resolve("runs");
            ownerOnlyDirectory(workDirectory);
            ownerOnlyDirectory(runs);
            Path folder = folderOf(runId);
            if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) {
                removeTree(folder);
            }
            makeDirectory(folder);
            restrictToOwner(folder);
            return folder.toRealPath();
        } catch (IOException | RuntimeException e) {
            inUse.remove(runId);
            throw e;
        }
    }

    /** Creates the folder of a run, owner-only, failing when the name exists (a seam: tests act in the gap). */
    void makeDirectory(Path folder) throws IOException {
        Files.createDirectory(folder, directoryAttributes());
    }

    /**
     * Deletes the folder of a run, if there is one, and releases it. Never follows a link, and never throws: what it
     * cannot delete is deleted at the next start, and the failure that ended the run is not replaced by this one.
     */
    void delete(UUID runId) {
        try {
            removeTree(folderOf(runId));
        } catch (IOException | RuntimeException e) {
            // best effort: what is left is deleted at the next start (a listing that fails midway is a
            // DirectoryIteratorException, a RuntimeException)
        } finally {
            inUse.remove(runId);
        }
    }

    /** Deletes a file, a link or a directory tree (a seam: tests make it fail). */
    void removeTree(Path path) throws IOException {
        deleteTree(path);
    }

    /** The usable space of the file store of the work folder (a seam: tests give a number). */
    long usableSpace(Path inside) throws IOException {
        return Files.getFileStore(inside).getUsableSpace();
    }

    /**
     * Whether the file store that holds the work folder has less than one block usable. Used after a failure to
     * create the folder: the answer comes from the store, never from the text of the exception.
     */
    boolean isFull() {
        Path existing = workDirectory;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return false;
        }
        try {
            return usableSpace(existing) < ZipExtractor.MIN_NEEDED;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Deletes the folders of {@code <work>/runs} that no run uses and returns how many it deleted; a folder it cannot
     * delete, or a listing that fails, is left for the next start. It is the cleanup of start-up: no run of this
     * instance is active then, and a folder of a run in use is never deleted.
     */
    int deleteLeftovers() {
        Path runs = workDirectory.resolve("runs");
        int deleted = 0;
        if (!Files.isDirectory(runs, LinkOption.NOFOLLOW_LINKS)) {
            return 0;
        }
        try (DirectoryStream<Path> children = Files.newDirectoryStream(runs)) {
            for (Path child : children) {
                if (isInUse(child)) {
                    continue;
                }
                try {
                    removeTree(child);
                    deleted++;
                } catch (IOException | RuntimeException e) {
                    // left for the next start
                }
            }
        } catch (IOException | RuntimeException e) {
            return deleted;
        }
        return deleted;
    }

    private boolean isInUse(Path child) {
        try {
            return inUse.contains(UUID.fromString(child.getFileName().toString()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Deletes a file, a link (the link, never its target) or a directory with everything in it. A directory that lost
     * its permissions is made enterable first: {@code Files.walkFileTree} opens a directory before it tells the
     * visitor about it, so it cannot do that. The depth is bounded by the depth limit of the extraction.
     */
    private static void deleteTree(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(path);
            return;
        }
        makeWritable(path);
        try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
            for (Path child : children) {
                deleteTree(child);
            }
        }
        Files.delete(path);
    }

    /** A directory that lost its permissions (a leftover of another tool) must be enterable to be emptied. */
    private static void makeWritable(Path dir) {
        if (SYSTEM_POSIX) {
            try {
                Files.setPosixFilePermissions(dir, OWNER_ONLY);
            } catch (IOException | RuntimeException e) {
                // the walk will report what it cannot delete
            }
        }
    }

    private FileAttribute<?>[] directoryAttributes() {
        return posix ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(OWNER_ONLY)} : new FileAttribute<?>[0];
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

    /**
     * Creates the directory owner-only when it is missing; refuses one that is a link, that belongs to another user
     * or that others can write to.
     */
    private void ownerOnlyDirectory(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(directory, directoryAttributes());
        }
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("a work folder is a link or not a directory");
        }
        if (!Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS).equals(currentUser())) {
            throw new IOException("a work folder belongs to another user");
        }
        if (posix) {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS);
            if (permissions.stream().anyMatch(LOOSE::contains)) {
                throw new IOException("a work folder can be written by others");
            }
        }
    }

    /** On a system without POSIX permissions the folder gets an access list with its owner only, inherited. */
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

    /** The account the access list names: the user of the process, not the owner (Administrators when elevated). A seam. */
    UserPrincipal processUser(Path folder, UserPrincipal owner) {
        return ProcessUser.of(folder, owner);
    }

    /** The access list view of a folder, or null where there is none (a seam: tests give a view). */
    AclFileAttributeView aclViewOf(Path folder) {
        return Files.getFileAttributeView(folder, AclFileAttributeView.class);
    }

    /** Creates a new regular file readable and writable by its owner only; fails when the name exists, whatever it is. */
    SeekableByteChannel createFile(Path file) throws IOException {
        FileAttribute<?>[] attributes = posix
                ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                : new FileAttribute<?>[0];
        return Files.newByteChannel(file, EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), attributes);
    }

    /** Creates the folders that are missing in the path of an extracted file, owner-only. */
    void createDirectories(Path directory) throws IOException {
        Files.createDirectories(directory, directoryAttributes());
    }
}
