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

    private Outcome probe(int heapMegabytes, String argument) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Xmx" + heapMegabytes + "m");
        command.add("-XX:+ExitOnOutOfMemoryError");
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

    @Test
    void givenTheSameWorkInAHeapThatIsTooSmall_whenAnalyzed_thenItFailsSoTheSizeAboveIsReal() throws Exception {
        Outcome outcome = probe(24, "valid");

        assertNotEquals(0, outcome.exit(), "a heap of 24 MB cannot hold what the reader holds for an 8 MiB file: " + outcome.output());
        assertTrue(outcome.output().contains("OutOfMemoryError"), outcome.output());
    }
}
