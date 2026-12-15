package io.shipcheck.backend.ingest;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What an ingestion that reached its end leaves for the pipeline: the folder the modules read, whether an aggregate
 * limit stopped it, and its counts. Closing it deletes the extracted folder of a zip (the run is over, whatever its
 * outcome); closing the result of a folder deletes nothing, because a folder is read in place.
 */
public final class IngestResult implements AutoCloseable {

    private final UUID runId;
    private final Path root;
    private final boolean incomplete;
    private final long artifacts;
    private final long skippedEntries;
    private final long bytesWritten;
    private final Footprint footprint;
    private final Runnable cleanup;
    private final AtomicBoolean closed = new AtomicBoolean();

    IngestResult(
            UUID runId,
            Path root,
            boolean incomplete,
            long artifacts,
            long skippedEntries,
            long bytesWritten,
            Footprint footprint,
            Runnable cleanup) {
        this.runId = runId;
        this.root = root;
        this.incomplete = incomplete;
        this.artifacts = artifacts;
        this.skippedEntries = skippedEntries;
        this.bytesWritten = bytesWritten;
        this.footprint = footprint;
        this.cleanup = cleanup;
    }

    /**
     * A result that the pipeline can take as it takes the one of {@link IngestService}: for an ingestion that is not
     * the real one (the tests of the pipeline use it). {@code cleanup} runs once, when the result is closed.
     */
    public static IngestResult of(
            UUID runId, Path root, boolean incomplete, long artifacts, long skippedEntries, Runnable cleanup) {
        return new IngestResult(
                runId, root, incomplete, artifacts, skippedEntries, 0, new Footprint(0, 0, 0), cleanup);
    }

    public UUID runId() {
        return runId;
    }

    /** The input folder itself, or the folder a zip was extracted into. The modules read below it. */
    public Path root() {
        return root;
    }

    /** An aggregate limit (entries or bytes) stopped the ingestion: the inventory is partial and no module runs. */
    public boolean incomplete() {
        return incomplete;
    }

    /** Files of the inventory. */
    public long artifacts() {
        return artifacts;
    }

    /** Entries that were not read (each has a {@code core.entry_skipped}, up to the cap of the findings). */
    public long skippedEntries() {
        return skippedEntries;
    }

    /** Bytes the extraction of a zip wrote; 0 for a folder. */
    public long bytesWritten() {
        return bytesWritten;
    }

    /** What the ingestion held in memory at its peak. */
    public Footprint footprint() {
        return footprint;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            cleanup.run();
        }
    }
}
