package io.shipcheck.backend.ingest;

import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * One directory with {@code count} files named {@code f0000000} up, listed in a scrambled order, that exists only as
 * numbers: a test can walk a million names without creating a million files.
 */
final class SyntheticFileSystem implements FolderFileSystem {

    private final int count;

    SyntheticFileSystem(int count) {
        this.count = count;
    }

    @Override
    public void children(Path directory, Consumer<Path> each) {
        for (int i = 0; i < count; i++) {
            long scrambled = (i * 7919L) % count;
            each.accept(directory.resolve(name((int) scrambled)));
        }
    }

    static String name(int number) {
        char[] chars = {'f', '0', '0', '0', '0', '0', '0', '0'};
        int rest = number;
        for (int i = 7; i >= 1; i--) {
            chars[i] = (char) ('0' + rest % 10);
            rest /= 10;
        }
        return new String(chars);
    }

    @Override
    public Stat stat(Path path) {
        return new Stat(Kind.FILE, 1, null);
    }

    @Override
    public Stat statRoot(Path path) {
        return new Stat(Kind.DIRECTORY, 0, null);
    }
}
