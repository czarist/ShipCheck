package io.shipcheck.backend.ingest;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.InputKind;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

/**
 * The first step of a run as the pipeline sees it: read the input into the inventory of the run. {@link IngestService}
 * is the implementation; the interface is the seam where the tests of the pipeline put an ingestion that waits, fails
 * or ends in a way that is hard to produce with real files.
 */
public interface Ingestion {

    /**
     * Ingests the input of a run (docs/api.md, "Ingestion").
     *
     * @throws IngestFailure when the run cannot reach its end, with the cause of {@code core.run_failed}
     */
    IngestResult ingest(
            UUID runId, InputKind kind, Path input, IngestLimits limits, Cancellation cancellation, Instant deadline);
}
