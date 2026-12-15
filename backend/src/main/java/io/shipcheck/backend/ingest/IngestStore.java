package io.shipcheck.backend.ingest;

import io.shipcheck.backend.model.ArtifactRepository.NewArtifact;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import java.util.List;
import java.util.UUID;

/**
 * Where an ingestion puts what it found: artifacts in batches while it goes, the findings of the module
 * {@code core} once at the end. The service stores through the repositories; the tests of the walkers keep it in
 * memory, so they need no database.
 */
interface IngestStore {

    void artifacts(UUID runId, List<NewArtifact> batch);

    void findings(UUID runId, List<NewFinding> findings);
}
