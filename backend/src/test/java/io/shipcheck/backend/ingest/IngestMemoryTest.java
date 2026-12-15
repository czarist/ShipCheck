package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A million entries, a heap that cannot hold them: the zip and the directory listing are walked in a separate JVM
 * with a capped heap ({@link IngestMemoryProbe}), so a collection that grows with the input ends in an
 * {@code OutOfMemoryError} instead of a passing test. The archive is generated here (about 100 MB, deleted after);
 * nothing large is versioned. The last test is the control: the same walk in a heap that is too small does fail, so
 * the caps above are real.
 */
@Tag("integration")
class IngestMemoryTest {

    @TempDir
    static Path shared;

    static Path zip;

    @BeforeAll
    static void generateTheArchive() throws IOException {
        zip = shared.resolve("million.zip");
        ZipBytes.writeManyEmptyEntries(zip, 1_000_000, 99);
    }

    private record Outcome(int exit, String output) {
        String result() {
            return output.lines().filter(line -> line.startsWith("RESULT")).findFirst().orElse("(no result) " + output);
        }
    }

    private Outcome probe(int heapMegabytes, String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Xmx" + heapMegabytes + "m");
        command.add("-XX:+ExitOnOutOfMemoryError");
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add("io.shipcheck.backend.ingest.IngestMemoryProbe");
        command.addAll(List.of(arguments));
        Path log = Files.createTempFile(shared, "probe", ".log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(300, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("the probe did not finish: " + Files.readString(log));
        }
        return new Outcome(process.exitValue(), Files.readString(log));
    }

    @Test
    void givenAZipOfAMillionEntries_whenIngestedWithTheDefaultEntryLimit_thenItStopsAtTheLimitWithinASmallHeap() throws Exception {
        Outcome outcome = probe(48, "zip", zip.toString(), shared.resolve("work-1").toString(), "200000");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(
                "RESULT artifacts=0 skipped=200000 incomplete=true storedArtifacts=0 storedFindings=1002 largestBatch=0"
                        + " largestListing=0 names=200000",
                outcome.result(),
                "1000 entry_skipped, their truncation, and the limit finding");
    }

    @Test
    void givenAZipOfAMillionEntries_whenTheLimitIsRaised_thenEveryEntryIsWalkedWithinABoundedHeap() throws Exception {
        Outcome outcome = probe(160, "zip", zip.toString(), shared.resolve("work-2").toString(), "1000000");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(
                "RESULT artifacts=0 skipped=1000000 incomplete=false storedArtifacts=0 storedFindings=1002 largestBatch=0"
                        + " largestListing=0 names=1000000",
                outcome.result(),
                "1000 entry_skipped, their truncation, and input_empty");
    }

    @Test
    void givenADirectoryOfAMillionNames_whenWalked_thenAFlatListingHoldsOneChunkAtATime() throws Exception {
        Outcome outcome = probe(96, "folder", "1000000", shared.resolve("input").toString(), "100000", "1000000");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(
                "RESULT artifacts=1000000 skipped=0 incomplete=false storedArtifacts=1000000 storedFindings=0"
                        + " largestBatch=500 largestListing=100000 names=0",
                outcome.result());
    }

    /**
     * The directories being walked hold their chunks at the same time (a directory is walked while the chunk of its
     * parent waits), so the memory of a walk is not one chunk but one per level of depth, unless the chunks share a
     * budget: 64 levels of 10,000 subdirectories each would be 650,000 names. The probe walks exactly that, with the
     * budget, in a heap that holds the real bound and not the unshared one.
     */
    @Test
    void givenSixtyFourLevelsOfTenThousandSubdirectories_whenWalked_thenTheNamesHeldAreOneChunkPlusTheFloorOfEveryLevel() throws Exception {
        Outcome outcome = probe(96, "nested", "64", "10000", "10000", "30000", "128", shared.resolve("nested-1").toString());

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(
                "RESULT artifacts=30000 skipped=0 incomplete=true largestListing=" + (10_000 + 64 * FolderWalker.FLOOR),
                outcome.result(),
                "the root holds its chunk, the 64 directories below it hold 128 names each");
    }

    @Test
    void givenTheSameNestedFolderAndHeap_whenEveryDirectoryTakesAWholeChunk_thenTheProbeRunsOutOfMemory() throws Exception {
        Outcome outcome = probe(96, "nested", "64", "10000", "10000", "30000", "10000", shared.resolve("nested-2").toString());

        assertNotEquals(
                0,
                outcome.exit(),
                "the control: without the shared budget the same walk needs 650,000 names, or the bound above proves nothing");
    }

    @Test
    void givenAHeapThatCannotHoldAMillionNames_whenTheSameZipIsWalked_thenTheProbeRunsOutOfMemory() throws Exception {
        Outcome outcome = probe(16, "zip", zip.toString(), shared.resolve("work-3").toString(), "1000000");

        assertNotEquals(0, outcome.exit(), "the control: a heap this small must fail, or the caps above prove nothing");
    }
}
