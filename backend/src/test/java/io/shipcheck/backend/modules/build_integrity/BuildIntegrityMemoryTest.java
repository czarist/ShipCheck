package io.shipcheck.backend.modules.build_integrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The hostile inputs of docs/manifest.md, section 7, in a heap that cannot hold anything that grows with them
 * ({@link BuildIntegrityMemoryProbe} in a separate JVM): a manifest at the limit of every count, an 8 MiB manifest of
 * extension members, and a hundred thousand wrapper folders with a manifest each. The last test is the control: the same
 * work in a heap that is too small does fail, so the caps above are real.
 */
@Tag("integration")
class BuildIntegrityMemoryTest {

    @TempDir
    Path tmp;

    private record Outcome(int exit, String output) {
        String result() {
            return output.lines().filter(line -> line.startsWith("RESULT")).findFirst().orElse("(no result) " + output);
        }
    }

    private Outcome probe(int heapMegabytes, String argument) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Xmx" + heapMegabytes + "m");
        command.add("-XX:+ExitOnOutOfMemoryError");
        // the collector is named, not left to the host's CPUs and memory (B18): Serial counts bytes, G1 also regions
        command.add("-XX:+UseSerialGC");
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add("io.shipcheck.backend.modules.build_integrity.BuildIntegrityMemoryProbe");
        command.add(argument);
        Path log = Files.createTempFile(tmp, "probe", ".log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(300, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("the probe did not finish: " + Files.readString(log));
        }
        return new Outcome(process.exitValue(), Files.readString(log));
    }

    @Test
    void givenAManifestOfAHundredThousandFiles_whenAnalyzedInASmallHeap_thenEveryFileIsCheckedAndNothingIsFound() throws Exception {
        Outcome outcome = probe(256, "files");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals("RESULT codes=[] findings=0 state=ok expected=100000 ok=100000", outcome.result());
    }

    @Test
    void givenAnEightMebibyteManifestOfExtensionMembers_whenAnalyzedInASmallHeap_thenItIsReadAndForgotten() throws Exception {
        Outcome outcome = probe(160, "x-members");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals("RESULT codes=[] findings=0 state=ok expected=0 ok=0", outcome.result());
    }

    @Test
    void givenAnObjectOfNineHundredThousandUniqueNames_whenAnalyzedInASmallHeap_thenTheNamesAreTrackedWithoutAnObjectEach() throws Exception {
        Outcome outcome = probe(96, "wide");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals("RESULT codes=[] findings=0 state=ok expected=0 ok=0", outcome.result());
    }

    @Test
    void givenFiveHundredThousandBrokenReferences_whenAnalyzedInASmallHeap_thenTheyAreCountedAndOnlyAThousandFindingsAreKept() throws Exception {
        Outcome outcome = probe(128, "references");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(
                "RESULT codes=[build_integrity.broken_reference] findings=1000 state=ok expected=500 ok=500", outcome.result());
    }

    @Test
    void givenSixtyThousandFilesThatDeclareAHash_whenAnalyzedInASmallHeap_thenEveryFileIsHashedAndForgotten() throws Exception {
        Outcome outcome = probe(256, "hashes");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals("RESULT codes=[] findings=0 state=ok expected=60000 ok=60000", outcome.result());
    }

    @Test
    void givenAHundredThousandWrapperFolders_whenAnalyzedInASmallHeap_thenTheFindingHoldsOnlyTheFirstHundred() throws Exception {
        Outcome outcome = probe(128, "candidates");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(
                "RESULT codes=[build_integrity.manifest_ambiguous] findings=1 state=ambiguous expected=0 ok=0", outcome.result());
    }

    @Test
    void givenTheSameWorkInAHeapThatIsTooSmall_whenAnalyzed_thenItFailsSoTheCapsAboveAreReal() throws Exception {
        Outcome outcome = probe(16, "files");

        assertNotEquals(0, outcome.exit(), "a heap of 16 MB cannot hold the inventory the probe builds: " + outcome.output());
    }
}
