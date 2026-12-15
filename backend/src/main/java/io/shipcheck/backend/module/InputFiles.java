package io.shipcheck.backend.module;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;

/**
 * The only way a module reaches the input: a read-only inventory and reader. There is no path, no
 * file handle and nothing to write with (docs/module-interface.md, "What a module receives").
 */
public interface InputFiles {

    /** Every artifact, in the ordinal order of the path. Does not change during a run. */
    List<FileEntry> entries();

    Optional<FileEntry> find(String path);

    /** Read-only and bounded; a link is refused at open time. A failure is an {@link IOException}. */
    InputStream open(FileEntry entry) throws IOException;

    /** The first {@code maxBytes} bytes of the file (fewer when it is shorter). */
    byte[] readUpTo(FileEntry entry, int maxBytes) throws IOException;
}
