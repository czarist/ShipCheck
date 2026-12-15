package io.shipcheck.backend.ingest;

import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * A folder that exists only as numbers and is as deep and as wide as a hostile one: every directory above the last
 * level holds {@code width} subdirectories, the directories of the last level hold {@code width} files, and nothing
 * is on a disk. Walking it to the entry limit holds, at the deepest point, one chunk of names for every level of
 * the path, which is what {@link IngestMemoryTest} measures.
 */
final class NestedFileSystem implements FolderFileSystem {

    private final int levels;
    private final int width;
    private volatile int rootComponents = -1;

    /** @param levels how many directories deep the files are; @param width the entries of every directory */
    NestedFileSystem(int levels, int width) {
        this.levels = levels;
        this.width = width;
    }

    @Override
    public void children(Path directory, Consumer<Path> each) {
        int depth = directory.getNameCount() - rootComponents;
        char kind = depth < levels ? 'd' : 'f';
        for (int i = 0; i < width; i++) {
            long scrambled = (i * 7919L) % width;
            each.accept(directory.resolve(name(kind, (int) scrambled)));
        }
    }

    static String name(char kind, int number) {
        char[] chars = {kind, '0', '0', '0', '0', '0', '0', '0'};
        int rest = number;
        for (int i = 7; i >= 1; i--) {
            chars[i] = (char) ('0' + rest % 10);
            rest /= 10;
        }
        return new String(chars);
    }

    @Override
    public Stat stat(Path path) {
        return path.getFileName().toString().charAt(0) == 'd'
                ? new Stat(Kind.DIRECTORY, 0, null)
                : new Stat(Kind.FILE, 1, null);
    }

    @Override
    public Stat statRoot(Path path) {
        rootComponents = path.getNameCount();
        return new Stat(Kind.DIRECTORY, 0, null);
    }
}
