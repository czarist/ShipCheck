package io.shipcheck.backend.ingest;

import io.shipcheck.backend.core.Text;
import io.shipcheck.backend.ingest.FolderFileSystem.Kind;
import io.shipcheck.backend.ingest.FolderFileSystem.Stat;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Walks a plain folder in place and records what it finds (docs/api.md, "Folder"): depth first, in the ordinal
 * order of the relative paths, so the result does not depend on the file system. It reads names, kinds and sizes,
 * never opens a file, and follows no link below the root.
 *
 * <ul>
 *   <li>A symbolic link, a junction or other reparse point is skipped as {@code symlink}, and so is a directory
 *       that is already one of the directories being walked (a loop, which a file system can only make with a bind
 *       mount or a hard-linked directory); the depth limit bounds anything else. A mount point inside the folder is
 *       an ordinary directory: the contract does not skip it.
 *   <li>A device, pipe or socket is skipped as {@code special_file}, and an entry that cannot be listed or
 *       stat'ed, or vanished since it was listed, as {@code unreadable}. Nothing here fails the run: a file system
 *       that changes under the walk gives a result that describes what was read.
 *   <li>The names of one directory are kept in memory a chunk at a time (the smallest ones after the last one
 *       processed), so a directory of a million entries needs the memory of a chunk and a few passes over the
 *       directory, never a list of a million names. The chunks of the directories being walked are alive at once
 *       (a directory is walked while its parent's chunk waits), so the chunk is one budget shared by the whole
 *       stack: a directory takes what its ancestors left of {@code listingChunk}, and at least {@link #FLOOR}
 *       names. The names held at any moment are at most {@code listingChunk} plus {@link #FLOOR} for each level of
 *       depth below the first.
 * </ul>
 *
 * <p>A directory sorts as its name followed by {@code /}, which is how its files sort in the full path, so the walk
 * order is exactly the order of the paths. Two names that read the same (bytes that are not text read U+FFFD) are
 * told apart by {@link FolderFileSystem#tieBreak}, so the order is total and a chunk boundary between two of them
 * loses neither.
 */
final class FolderWalker {

    /** The fewest names a directory takes for its chunk, whatever its ancestors hold. */
    static final int FLOOR = 128;

    private record Child(Path path, String name, String key, Stat stat) {}

    private final FolderFileSystem fileSystem;
    private final IngestSession session;
    private final IngestLimits limits;
    private final int floor;
    private final Comparator<Child> order;
    private final Deque<Object> ancestors = new ArrayDeque<>();

    FolderWalker(FolderFileSystem fileSystem, IngestSession session) {
        this(fileSystem, session, Math.min(FLOOR, session.limits().listingChunk()));
    }

    /** {@code floor} is a seam: the tests set it to the whole chunk to show what the shared budget prevents. */
    FolderWalker(FolderFileSystem fileSystem, IngestSession session, int floor) {
        this.fileSystem = fileSystem;
        this.session = session;
        this.limits = session.limits();
        this.floor = floor;
        this.order = (a, b) -> {
            int byKey = Text.compareCodePoints(a.key(), b.key());
            return byKey != 0 ? byKey : fileSystem.tieBreak(a.path(), b.path());
        };
    }

    /** Walks the folder; an input that is not a readable directory is {@code input_unavailable}. */
    void walk(Path root) {
        Stat rootStat;
        try {
            rootStat = fileSystem.statRoot(root);
        } catch (IOException | RuntimeException e) {
            throw new IngestFailure(IngestFailure.Cause.INPUT_UNAVAILABLE);
        }
        if (rootStat.kind() != Kind.DIRECTORY) {
            throw new IngestFailure(IngestFailure.Cause.INPUT_UNAVAILABLE);
        }
        if (rootStat.key() != null) {
            ancestors.push(rootStat.key());
        }
        directory(root, "", 0, true, 0);
    }

    /**
     * Returns false when an aggregate limit stopped the walk. {@code held} is the number of names the directories
     * above hold in their chunks.
     */
    private boolean directory(Path directory, String prefix, int levels, boolean isRoot, int held) {
        Child after = null;
        int take = Math.max(floor, limits.listingChunk() - held);
        while (true) {
            List<Child> chunk;
            try {
                chunk = nextChunk(directory, after, take, held);
            } catch (IngestFailure failure) {
                throw failure;
            } catch (IOException | RuntimeException e) {
                if (isRoot && after == null) {
                    throw new IngestFailure(IngestFailure.Cause.INPUT_UNAVAILABLE);
                }
                if (!session.admit()) {
                    return false;
                }
                // the folder itself (its name without the trailing /); the root has no name, so no path
                session.skip(SkipReason.UNREADABLE, prefix.isEmpty() ? null : prefix.substring(0, prefix.length() - 1));
                return true;
            }
            for (Child child : chunk) {
                if (!entry(prefix, levels, child, held + chunk.size())) {
                    return false;
                }
            }
            if (chunk.size() < take) {
                return true;
            }
            after = chunk.get(chunk.size() - 1);
        }
    }

    /** The smallest {@code take} children after {@code after} (the last one of the pass before), in order. */
    private List<Child> nextChunk(Path directory, Child after, int take, int held) throws IOException {
        PriorityQueue<Child> largestFirst = new PriorityQueue<>(order.reversed());
        fileSystem.children(directory, path -> {
            session.checkpoint();
            String name = path.getFileName().toString();
            if (cannotBelongToTheChunk(name, after, largestFirst, take)) {
                return;
            }
            Stat stat = null;
            try {
                stat = fileSystem.stat(path);
            } catch (IOException | RuntimeException e) {
                // vanished since it was listed, or not readable: the entry is skipped as unreadable
            }
            String key = stat != null && stat.kind() == Kind.DIRECTORY ? name + "/" : name;
            Child candidate = new Child(path, name, key, stat);
            if (after != null && order.compare(candidate, after) <= 0) {
                return;
            }
            largestFirst.add(candidate);
            if (largestFirst.size() > take) {
                largestFirst.poll();
            }
            session.listed(held + largestFirst.size());
        });
        List<Child> chunk = new ArrayList<>(largestFirst);
        chunk.sort(order);
        return chunk;
    }

    /**
     * Decides from the name alone, before the cost of a {@code stat}, that an entry is not among the next chunk. The
     * smallest key a name can have is the name itself (a directory adds {@code /}): an entry whose directory key is
     * before the last one processed was handled by an earlier pass, and one whose smallest key is after the largest
     * of a full chunk cannot enter it. A key that equals the one compared with is not decided here: the names tie,
     * and the order of the paths decides once the entry is known.
     */
    private boolean cannotBelongToTheChunk(String name, Child after, PriorityQueue<Child> largestFirst, int take) {
        if (after != null
                && Text.compareCodePoints(name, after.key()) < 0
                && Text.compareCodePoints(name + "/", after.key()) < 0) {
            return true;
        }
        return largestFirst.size() >= take
                && Text.compareCodePoints(name, largestFirst.peek().key()) > 0;
    }

    private boolean entry(String prefix, int levels, Child child, int held) {
        session.checkpoint();
        String relative = prefix + child.name();
        Stat stat = child.stat();
        boolean directory = stat != null && stat.kind() == Kind.DIRECTORY;
        SkipReason reason = reason(relative, levels, child.name(), stat, directory);
        if (reason != null) {
            if (!session.admit()) {
                return false;
            }
            session.skip(reason, relative);
            return true;
        }
        if (directory) {
            boolean marked = stat.key() != null;
            if (marked) {
                ancestors.push(stat.key());
            }
            try {
                return directory(child.path(), relative + "/", levels + 1, false, held);
            } finally {
                if (marked) {
                    ancestors.pop();
                }
            }
        }
        if (!session.admit()) {
            return false;
        }
        session.artifact(relative, stat.size());
        return true;
    }

    /** The rules of "Entry names" that apply to a folder, in their order; null when the entry is read. */
    private SkipReason reason(String relative, int levels, String name, Stat stat, boolean directory) {
        if (unusableName(name)) {
            return SkipReason.INVALID_NAME;
        }
        if (Text.length(relative) > limits.maxPathLength()) {
            return SkipReason.PATH_TOO_LONG;
        }
        if ((directory ? levels + 1 : levels) > limits.maxDepth()) {
            return SkipReason.TOO_DEEP;
        }
        if (stat == null) {
            return SkipReason.UNREADABLE;
        }
        return switch (stat.kind()) {
            case LINK -> SkipReason.SYMLINK;
            case OTHER -> SkipReason.SPECIAL_FILE;
            case DIRECTORY -> isLoop(stat) ? SkipReason.SYMLINK : null;
            case FILE -> null;
        };
    }

    /**
     * A name the file system gave as bytes that are not text: Java shows each undecodable byte as U+FFFD (or, on
     * Windows, a lone surrogate), so two different names would become the same artifact path, and a lone surrogate
     * cannot be written to the database. The one case where a folder entry is skipped for its name.
     */
    static boolean unusableName(String name) {
        return !Text.isWellFormed(name) || name.indexOf(Text.REPLACEMENT) >= 0;
    }

    private boolean isLoop(Stat stat) {
        return stat.key() != null && ancestors.contains(stat.key());
    }
}
