package io.shipcheck.backend.ingest;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.RunFindingSink;
import io.shipcheck.backend.model.ArtifactRepository.NewArtifact;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.Severity;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The state of one ingestion, shared by the folder walker and the zip extractor: the entries counted against the
 * limit, the artifacts waiting for their transaction, the findings of {@code core} in the sink, the bytes written,
 * and the two things every loop asks before it goes on, whether the run was cancelled and whether its time is up.
 *
 * <p>It never stores or logs a path except in the artifacts and findings it hands to the store.
 */
final class IngestSession {

    private final UUID runId;
    private final IngestLimits limits;
    private final Cancellation cancellation;
    private final Instant deadline;
    private final Clock clock;
    private final IngestStore store;
    private final RunFindingSink sink;

    private final List<NewArtifact> batch = new ArrayList<>();
    private long entries;
    private long artifacts;
    private long skipped;
    private long bytesWritten;
    private boolean incomplete;
    private int largestListing;
    private int largestBatch;
    private long namesRemembered;

    IngestSession(
            UUID runId,
            IngestLimits limits,
            Cancellation cancellation,
            Instant deadline,
            Clock clock,
            IngestStore store,
            RunFindingSink sink) {
        this.runId = runId;
        this.limits = limits;
        this.cancellation = cancellation;
        this.deadline = deadline;
        this.clock = clock;
        this.store = store;
        this.sink = sink;
    }

    IngestLimits limits() {
        return limits;
    }

    /** Cancellation and the time budget, checked between entries and between the chunks of a large read. */
    void checkpoint() {
        if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new IngestFailure(IngestFailure.Cause.INTERRUPTED);
        }
        if (!clock.instant().isBefore(deadline)) {
            throw new IngestFailure(IngestFailure.Cause.TIMEOUT);
        }
    }

    /**
     * Counts one entry that is not a directory (a file or a skipped entry) against the entry limit. When the entry
     * would be one too many, the limit finding is recorded, the input is marked incomplete and false is returned:
     * the walk stops.
     */
    boolean admit() {
        if (incomplete) {
            return false;
        }
        if (entries >= limits.maxFiles()) {
            sink.emit(FindingDraft.about(
                    CoreModule.FILES_LIMIT_EXCEEDED, Severity.HIGH, Map.of("maxFiles", limits.maxFiles())));
            incomplete = true;
            return false;
        }
        entries++;
        return true;
    }

    /** One file of the inventory. Stored with the others of its batch. */
    void artifact(String path, long sizeBytes) {
        batch.add(new NewArtifact(path, sizeBytes));
        artifacts++;
        largestBatch = Math.max(largestBatch, batch.size());
        if (batch.size() >= limits.batchSize()) {
            flush();
        }
    }

    /** One entry that was not read: a {@code core.entry_skipped} with the name as found, or none for a hidden name. */
    void skip(SkipReason reason, String name) {
        skipped++;
        String path = reason.hidesTheName() ? null : name;
        sink.emit(new FindingDraft(
                CoreModule.ENTRY_SKIPPED, reason.severity(), Map.of("skipReason", reason.wire()), path, null, null));
    }

    /** Bytes still allowed before the aggregate byte limit is reached. */
    long byteRoom() {
        return limits.maxTotalBytes() - bytesWritten;
    }

    void bytesWritten(long count) {
        bytesWritten += count;
    }

    /** The extraction would write more than the limit: the finding, an incomplete input and a stopped walk. */
    void byteLimitReached() {
        sink.emit(FindingDraft.about(
                CoreModule.BYTES_LIMIT_EXCEEDED, Severity.HIGH, Map.of("maxBytes", limits.maxTotalBytes())));
        incomplete = true;
    }

    void listed(int names) {
        largestListing = Math.max(largestListing, names);
    }

    void namesRemembered(long count) {
        namesRemembered = count;
    }

    boolean incomplete() {
        return incomplete;
    }

    long artifacts() {
        return artifacts;
    }

    long skipped() {
        return skipped;
    }

    long bytesWritten() {
        return bytesWritten;
    }

    Footprint footprint() {
        return new Footprint(largestListing, largestBatch, namesRemembered);
    }

    /** The end of an ingestion that reached its end: the last batch and the findings of {@code core}. */
    void finish() {
        flush();
        if (artifacts == 0 && !incomplete) {
            sink.emit(FindingDraft.about(CoreModule.INPUT_EMPTY, Severity.MEDIUM, Map.of()));
        }
        storeFindings();
    }

    /**
     * The end of an ingestion that failed: what was found so far stays (docs/module-interface.md, a module's
     * findings are kept). It is best effort, because the failure may be the database going away.
     */
    void finishAfterFailure() {
        try {
            flush();
            storeFindings();
        } catch (RuntimeException e) {
            // the failure being reported is the one that matters
        }
    }

    private void flush() {
        if (batch.isEmpty()) {
            return;
        }
        List<NewArtifact> stored = List.copyOf(batch);
        batch.clear();
        store.artifacts(runId, stored);
    }

    private void storeFindings() {
        RunFindingSink.Result result = sink.result();
        List<NewFinding> findings = new ArrayList<>();
        for (RunFindingSink.Stored stored : result.findings()) {
            findings.add(new NewFinding(
                    stored.code(),
                    stored.severity().wire(),
                    RunFindingSink.canonicalJson(stored.params()),
                    stored.path(),
                    stored.line(),
                    stored.excerpt()));
        }
        for (RunFindingSink.Overflow overflow : result.overflows()) {
            Map<String, Object> params = Map.of(
                    "findingCode", overflow.code(), "keptPerCode", (long) overflow.kept(), "dropped", overflow.dropped());
            findings.add(new NewFinding(
                    CoreModule.FINDINGS_TRUNCATED,
                    Severity.LOW.wire(),
                    RunFindingSink.canonicalJson(params),
                    null,
                    null,
                    null));
        }
        store.findings(runId, findings);
    }
}
