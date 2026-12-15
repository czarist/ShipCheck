package io.shipcheck.backend.ingest;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.RunFindingSink;
import io.shipcheck.backend.model.ArtifactRepository.NewArtifact;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import io.shipcheck.backend.module.InputKind;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

/**
 * Ingests a very large input in a JVM whose heap is capped by the test that starts it ({@link IngestMemoryTest}), so
 * that an unbounded collection shows as an {@link OutOfMemoryError}, and prints what the ingestion held. It runs
 * without a database: the store counts and forgets.
 *
 * <p>Arguments: {@code zip <file> <work> <maxFiles>}, {@code folder <count> <input> <chunk> <maxFiles>} or
 * {@code nested <levels> <width> <chunk> <maxFiles> <floor> <input>}.
 */
public final class IngestMemoryProbe {

    private IngestMemoryProbe() {}

    /** A store that only counts: the repositories are not the thing being measured. */
    private static final class CountingStore implements IngestStore {
        long artifacts;
        long findings;
        long largestBatch;
        String lastCode = "";

        @Override
        public void artifacts(UUID runId, List<NewArtifact> batch) {
            artifacts += batch.size();
            largestBatch = Math.max(largestBatch, batch.size());
        }

        @Override
        public void findings(UUID runId, List<NewFinding> list) {
            findings += list.size();
            for (NewFinding finding : list) {
                lastCode = finding.code();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        CountingStore store = new CountingStore();
        UUID run = UUID.fromString("0198f3e6-6a30-7b15-a8d9-0c3e7f1b2d94");
        IngestResult result;
        try {
            if (args[0].equals("nested")) {
                nested(args, store, run);
                return;
            }
            if (args[0].equals("zip")) {
                Path zip = Path.of(args[1]);
                WorkFolders folders = new WorkFolders(Path.of(args[2]));
                IngestLimits limits = IngestLimits.DEFAULTS.withMaxFiles(Long.parseLong(args[3])).withMinFreeBytes(0);
                IngestService service = new IngestService(
                        store, folders, new CoreModule(), Clock.systemUTC(), FolderFileSystem.real(false));
                result = service.ingest(
                        run, InputKind.ZIP, zip, limits, () -> false, IngestService.deadline(Clock.systemUTC().instant(), limits));
            } else {
                int count = Integer.parseInt(args[1]);
                Path input = Files.createDirectories(Path.of(args[2]));
                IngestLimits limits = IngestLimits.DEFAULTS
                        .withMaxFiles(Long.parseLong(args[4]))
                        .withListingChunk(Integer.parseInt(args[3]));
                IngestService service = new IngestService(
                        store,
                        new WorkFolders(input.resolve("unused-work")),
                        new CoreModule(),
                        Clock.systemUTC(),
                        new SyntheticFileSystem(count));
                result = service.ingest(
                        run, InputKind.FOLDER, input, limits, () -> false, IngestService.deadline(Clock.systemUTC().instant(), limits));
            }
        } catch (OutOfMemoryError e) {
            System.out.println("RESULT out-of-memory");
            System.exit(3);
            return;
        }
        Footprint footprint = result.footprint();
        System.out.println("RESULT artifacts=" + result.artifacts()
                + " skipped=" + result.skippedEntries()
                + " incomplete=" + result.incomplete()
                + " storedArtifacts=" + store.artifacts
                + " storedFindings=" + store.findings
                + " largestBatch=" + footprint.largestBatch()
                + " largestListing=" + footprint.largestListing()
                + " names=" + footprint.namesRemembered());
        result.close();
    }

    /**
     * {@code nested <levels> <width> <chunk> <maxFiles> <floor> <input>}: a folder {@code levels} deep with
     * {@code width} entries in every directory ({@link NestedFileSystem}), walked directly with the walker (the
     * {@code floor} is the fewest names a directory takes for its chunk; the chunk itself, as the floor, is the walk
     * without a budget shared by the directories being walked).
     */
    private static void nested(String[] args, CountingStore store, UUID run) throws Exception {
        int levels = Integer.parseInt(args[1]);
        int width = Integer.parseInt(args[2]);
        int chunk = Integer.parseInt(args[3]);
        IngestLimits limits = IngestLimits.DEFAULTS.withMaxFiles(Long.parseLong(args[4])).withListingChunk(chunk);
        int floor = Integer.parseInt(args[5]);
        Path input = Files.createDirectories(Path.of(args[6]));
        IngestSession session = new IngestSession(
                run,
                limits,
                () -> false,
                IngestService.deadline(Clock.systemUTC().instant(), limits),
                Clock.systemUTC(),
                store,
                RunFindingSink.forIngestion(new CoreModule().descriptor()));
        new FolderWalker(new NestedFileSystem(levels, width), session, floor).walk(input);
        session.finish();
        Footprint footprint = session.footprint();
        System.out.println("RESULT artifacts=" + session.artifacts()
                + " skipped=" + session.skipped()
                + " incomplete=" + session.incomplete()
                + " largestListing=" + footprint.largestListing());
    }
}
