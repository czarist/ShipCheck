package io.shipcheck.backend.modules.input_sequence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * The hostile recordings of docs/input-sequence.md, sections 3.7 and 7, in a heap sized from the arithmetic of 3.7
 * ({@link InputSequenceMemoryProbe} in a separate JVM).
 *
 * <p>The sizing: {@code SafeJson} decodes the whole file, so at the moment of {@code toString()} it holds the bytes (N),
 * the decoded characters (2N) and the string: N when every character is in Latin-1, 2N when one is not (the
 * {@code non-latin} probe). The worst case is {@code 5N = 40 MiB} for the largest file; the row arrays of 500000 rows
 * hold about 7 MB; the module, the sink and the JVM need some more. The reader forgets each pass before it starts the
 * next, so two decoded texts are never alive together. The control run below uses {@code 24 MiB}, which cannot hold even
 * the Latin-1 case (32 MiB), and must fail: that proves that the heap cap is what the test says it is.
 */
@Tag("integration")
class InputSequenceMemoryTest {

    private static final int HEAP_MEGABYTES = 64;

    @TempDir
    Path tmp;

    private record Outcome(int exit, String output) {
        String result() {
            return output.lines().filter(line -> line.startsWith("RESULT")).findFirst().orElse("(no result) " + output);
        }
    }

    /**
     * The collector is named, not left to the host (B18): the JVM picks G1 or Serial from the number of CPUs and the
     * memory of the machine, and G1 gives a heap of 64 MB 1 MB regions in which an array of 8 MiB takes nine and needs
     * them side by side, so the same work fitted on one machine and ran out of memory on another. Serial counts the
     * bytes and nothing else, which is what the sizing in the comment above is about.
     */
    private Outcome probe(int heapMegabytes, String argument) throws IOException, InterruptedException {
        return probe(heapMegabytes, argument, "-XX:+UseSerialGC");
    }

    private Outcome probe(int heapMegabytes, String argument, String collector) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Xmx" + heapMegabytes + "m");
        command.add("-XX:+ExitOnOutOfMemoryError");
        command.add(collector);
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add("io.shipcheck.backend.modules.input_sequence.InputSequenceMemoryProbe");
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
    void givenAnEightMebibyteFileOfValidCompactRows_whenAnalyzedInTheSizedHeap_thenItIsReadAndJudged() throws Exception {
        Outcome outcome = probe(HEAP_MEGABYTES, "valid");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals("RESULT codes=[] problems=[] state=ok events=300000", outcome.result());
    }

    @Test
    void givenHalfAMillionRowsOnWhichEveryRuleWorks_whenAnalyzedInTheSizedHeap_thenItIsReadJudgedAndSummarised() throws Exception {
        Outcome outcome = probe(HEAP_MEGABYTES, "busy");

        assertEquals(0, outcome.exit(), outcome.output());
        assertTrue(outcome.result().startsWith("RESULT codes="), outcome.result());
        assertTrue(outcome.result().endsWith("state=ok events=250000"), outcome.result());
    }

    @Test
    void givenAnEightMebibyteFileWithOneNonLatinOneCharacter_whenAnalyzedInTheSizedHeap_thenItIsReadAndJudged() throws Exception {
        Outcome outcome = probe(HEAP_MEGABYTES, "non-latin");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals("RESULT codes=[] problems=[] state=ok events=300000", outcome.result());
    }

    @Test
    void givenAFileOneByteOverTheLimit_whenAnalyzedInTheSizedHeap_thenItIsTooLarge() throws Exception {
        Outcome outcome = probe(HEAP_MEGABYTES, "too-large");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(
                "RESULT codes=[input_sequence.sequence_invalid] problems=[too_large@] state=invalid events=0", outcome.result());
    }

    @Test
    void givenFiveHundredThousandAndOneRows_whenAnalyzedInTheSizedHeap_thenTheRowsAreRefused() throws Exception {
        Outcome outcome = probe(HEAP_MEGABYTES, "too-many-rows");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(
                "RESULT codes=[input_sequence.sequence_invalid] problems=[too_many_items@/events] state=invalid events=0",
                outcome.result());
    }

    @Test
    void givenAnEightMebibyteExtensionMemberThatEndsTooDeep_whenAnalyzedInTheSizedHeap_thenItIsTooDeep() throws Exception {
        Outcome outcome = probe(HEAP_MEGABYTES, "deep");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(
                "RESULT codes=[input_sequence.sequence_invalid] problems=[too_deep@] state=invalid events=0", outcome.result());
    }

    @Test
    void givenALongNameAfterEightMebibytesOfText_whenAnalyzedInTheSizedHeap_thenItIsTooLong() throws Exception {
        Outcome outcome = probe(HEAP_MEGABYTES, "long-name");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(
                "RESULT codes=[input_sequence.sequence_invalid] problems=[too_long@] state=invalid events=0", outcome.result());
    }

    @Test
    void givenTensOfThousandsOfDevices_whenAnalyzedInTheSizedHeap_thenOnlyTheLimitIsKeptAndTheArrayIsRefused() throws Exception {
        Outcome outcome = probe(HEAP_MEGABYTES, "many-devices");

        assertEquals(0, outcome.exit(), outcome.output());
        assertTrue(outcome.result().contains("too_many_items@/devices"), outcome.result());
    }

    @Test
    void givenAnObjectOfHundredsOfThousandsOfUniqueNames_whenAnalyzedInTheSizedHeap_thenItIsReadAndForgotten() throws Exception {
        Outcome outcome = probe(HEAP_MEGABYTES, "wide");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals("RESULT codes=[input_sequence.sequence_empty] problems=[] state=empty events=0", outcome.result());
    }

    /**
     * B18. The wide object ran out of memory on a GitHub runner (G1, 4 CPUs) and not on others: {@code SafeJson} kept a
     * 64-bit hash for each name, a fourth array of 8 MiB for 700000 names, and in 1 MB G1 regions the arrays of the
     * table (nine regions each) left no free regions side by side for the next doubling in some runs. Without the stored
     * hash the object needs about 55 MB in either collector (before: 61 to 64); it must be read in 60 MB under G1, where
     * the stored hash made it fail every time.
     */
    @Test
    @Tag("regression")
    void regression_b18_aWideObjectNeedsRoomForTheNextDoublingOfItsTableUnderG1() throws Exception {
        Outcome outcome = probe(60, "wide", "-XX:+UseG1GC");

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals("RESULT codes=[input_sequence.sequence_empty] problems=[] state=empty events=0", outcome.result());
    }

    @Test
    void givenTheSameWorkInAHeapThatIsTooSmall_whenAnalyzed_thenItFailsSoTheSizeAboveIsReal() throws Exception {
        Outcome outcome = probe(24, "valid");

        assertNotEquals(0, outcome.exit(), "a heap of 24 MB cannot hold what the reader holds for an 8 MiB file: " + outcome.output());
        assertTrue(outcome.output().contains("OutOfMemoryError"), outcome.output());
    }
}
