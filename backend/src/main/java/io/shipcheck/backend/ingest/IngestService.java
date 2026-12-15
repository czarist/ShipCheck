package io.shipcheck.backend.ingest;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.RunFindingSink;
import io.shipcheck.backend.http.Failures;
import io.shipcheck.backend.model.ArtifactRepository;
import io.shipcheck.backend.model.ArtifactRepository.NewArtifact;
import io.shipcheck.backend.model.FindingRepository;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.InputKind;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * The first step of a run: reads a plain folder or a zip into the inventory of the run (docs/api.md, "Ingestion").
 * It never executes, loads or modifies anything of the input. It stores the artifacts in batches as it goes and the
 * findings of {@code core} at the end, through the repositories; the pipeline (B4b) calls it, records the
 * {@code core.run_failed} of an {@link IngestFailure}, and closes the {@link IngestResult} when the run ends.
 *
 * <p>A zip is extracted into the run's work folder rather than streamed: the modules read a file as often as they
 * need and the deflate format cannot be read from the middle, the archive is not held open (and locked on Windows)
 * for the length of the run, a file swapped after the request is never read, and the free space, byte and ratio
 * limits of the contract are limits of an extraction. The folder is owner-only and is deleted when the run ends.
 *
 * <p>The path of the input is never logged: the log has the run id and counts only.
 */
@ApplicationScoped
public class IngestService implements Ingestion {

    private static final Logger LOG = Logger.getLogger(IngestService.class);

    private final IngestStore store;
    private final WorkFolders folders;
    private final CoreModule core;
    private final Clock clock;
    private final FolderFileSystem fileSystem;

    @Inject
    public IngestService(
            ArtifactRepository artifacts, FindingRepository findings, WorkFolders folders, CoreModule core) {
        this(
                new RepositoryStore(artifacts, findings),
                folders,
                core,
                Clock.systemUTC(),
                FolderFileSystem.real(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")));
    }

    IngestService(IngestStore store, WorkFolders folders, CoreModule core, Clock clock, FolderFileSystem fileSystem) {
        this.store = store;
        this.folders = folders;
        this.core = core;
        this.clock = clock;
        this.fileSystem = fileSystem;
    }

    /** The end of the time budget of an ingestion that starts at {@code start}. */
    public static Instant deadline(Instant start, IngestLimits limits) {
        return start.plus(limits.timeout());
    }

    /**
     * Ingests the input of a run.
     *
     * @param runId the run; its artifacts and findings are stored under it and its work folder is named after it
     * @param kind {@code FOLDER} or {@code ZIP}
     * @param input the absolute path of the folder or the zip (the user's own path: a link at the root is followed)
     * @param cancellation asked between entries and between the chunks of a large read
     * @param deadline when the time budget ends (see {@link #deadline})
     * @return the result; close it when the run ends
     * @throws IngestFailure when the run cannot reach its end, with the cause of {@code core.run_failed}
     */
    @Override
    public IngestResult ingest(
            UUID runId, InputKind kind, Path input, IngestLimits limits, Cancellation cancellation, Instant deadline) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(limits, "limits");
        Objects.requireNonNull(cancellation, "cancellation");
        Objects.requireNonNull(deadline, "deadline");
        IngestSession session = new IngestSession(
                runId, limits, cancellation, deadline, clock, store, RunFindingSink.forIngestion(core.descriptor()));
        try {
            session.checkpoint();
            Path root = input;
            Runnable cleanup = () -> {};
            requireKind(input, kind);
            if (kind == InputKind.FOLDER) {
                new FolderWalker(fileSystem, session).walk(input);
            } else {
                root = extract(runId, input, session);
                cleanup = () -> folders.delete(runId);
            }
            session.finish();
            LOG.debugf("Ingested run %s: %d artifacts, %d entries skipped", runId, session.artifacts(), session.skipped());
            return new IngestResult(
                    runId,
                    root,
                    session.incomplete(),
                    session.artifacts(),
                    session.skipped(),
                    session.bytesWritten(),
                    session.footprint(),
                    cleanup);
        } catch (IngestFailure failure) {
            abandon(runId, session);
            LOG.warnf("The ingestion of run %s failed: %s", runId, failure.reason().wire());
            throw failure;
        } catch (RuntimeException unexpected) {
            abandon(runId, session);
            LOG.errorf("The ingestion of run %s failed unexpectedly: %s", runId, Failures.describe(unexpected));
            throw new IngestFailure(IngestFailure.Cause.INTERNAL);
        } catch (Throwable fatal) {
            // an Error (out of memory, stack overflow, a failed assertion): the folder is still deleted and what was
            // found is still kept, as far as the Error lets it, and the Error goes on to whoever can deal with it
            try {
                abandon(runId, session);
                LOG.errorf("The ingestion of run %s ended with an error: %s", runId, Failures.describe(fatal));
            } catch (Throwable secondary) {
                if (secondary != fatal) {
                    fatal.addSuppressed(secondary);
                }
            }
            throw fatal;
        }
    }

    private void abandon(UUID runId, IngestSession session) {
        folders.delete(runId);
        session.finishAfterFailure();
    }

    /** The worker checks the kind again (following the user's own links): a path that changed kind is unavailable. */
    private static void requireKind(Path input, InputKind kind) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(input, BasicFileAttributes.class);
            boolean fits = kind == InputKind.FOLDER ? attributes.isDirectory() : attributes.isRegularFile();
            if (!fits) {
                throw new IngestFailure(IngestFailure.Cause.INPUT_UNAVAILABLE);
            }
        } catch (IOException e) {
            throw new IngestFailure(IngestFailure.Cause.INPUT_UNAVAILABLE);
        }
    }

    private Path extract(UUID runId, Path input, IngestSession session) {
        ZipArchive archive;
        try {
            archive = ZipArchive.open(input);
        } catch (IOException e) {
            throw new IngestFailure(IngestFailure.Cause.INPUT_UNAVAILABLE);
        }
        try {
            Path root;
            try {
                root = folders.create(runId);
            } catch (IOException e) {
                // the disk is full when the file store says so, never when the text of the exception does
                throw new IngestFailure(folders.isFull() ? IngestFailure.Cause.NO_SPACE : IngestFailure.Cause.INTERNAL);
            }
            try {
                new ZipExtractor(archive, root, session).extractAll(new ZipExtractor.Disk() {
                    @Override
                    public long usable() throws IOException {
                        return folders.usableSpace(root);
                    }

                    @Override
                    public SeekableByteChannel create(Path file) throws IOException {
                        return folders.createFile(file);
                    }

                    @Override
                    public void createDirectories(Path directory) throws IOException {
                        folders.createDirectories(directory);
                    }
                });
            } catch (IOException e) {
                // what is left is a read of the archive that failed
                throw new IngestFailure(IngestFailure.Cause.INPUT_UNAVAILABLE);
            }
            return root;
        } finally {
            try {
                archive.close();
            } catch (IOException e) {
                // nothing was written to it
            }
        }
    }

    /** Stores through the repositories: the artifacts of a run, and the findings of the module {@code core}. */
    private record RepositoryStore(ArtifactRepository artifacts, FindingRepository findings) implements IngestStore {

        @Override
        public void artifacts(UUID runId, List<NewArtifact> batch) {
            artifacts.insertAll(runId, batch);
        }

        @Override
        public void findings(UUID runId, List<NewFinding> list) {
            findings.insertAll(runId, CoreModule.ID, list);
        }
    }
}
