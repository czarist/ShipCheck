package io.shipcheck.backend.modules.session_stability;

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
 * The hostile files of docs/session-stability.md (limits and memory bounds), in a heap sized from the arithmetic of 2.7
 * ({@link SessionStabilityMemoryProbe} in a separate JVM): {@code SafeJson} holds at most 5N = 40 MiB for the largest file, the
 * model of 200000 samples 3.2 MB, and the humongous regions of the collector need room beside them. Two control runs
 * must fail, which proves that the heap cap is enforced: 24 MiB cannot hold even the Latin-1 case, and 48 MiB cannot hold
 * the non-Latin case. They do not prove that 96 MiB is the minimum; it is a margin over the need.
 */
@Tag("integration")
class SessionStabilityMemoryTest {

    private static final int HEAP_MEGABYTES = 96;
    private static final String VALID = "RESULT codes=[session_stability.resource_not_judged] problems=[] state=ok samples=200000";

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
        command.add("io.shipcheck.backend.modules.session_stability.SessionStabilityMemoryProbe");
        command.add(argument);
        Path log = Files.createTempFile(tmp, "probe", ".log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(300, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("the probe did not finish: " + Files.readString(log));
        }
        return new Outcome(process.exitValue(), Files.readString(log));
    }

    private void assertResult(String argument, String expected) throws Exception {
        Outcome outcome = probe(HEAP_MEGABYTES, argument);

        assertEquals(0, outcome.exit(), outcome.output());
        assertEquals(expected, outcome.result());
    }

    @Test
    void givenAnEightMebibyteFileOfTheMostSamplesAllowed_whenAnalyzedInTheSizedHeap_thenItIsReadAndJudged() throws Exception {
        assertResult("valid", VALID);
    }

    @Test
    void givenTwoHundredThousandSamplesInAJudgedWindow_whenAnalyzedInTheSizedHeap_thenTheRulesRunAndItIsRead() throws Exception {
        assertResult("judged", "RESULT codes=[] problems=[] state=ok samples=200000");
    }

    @Test
    void givenTheSameFileWithOneNonLatinCharacter_whenAnalyzedInTheSizedHeap_thenItIsReadAndJudged() throws Exception {
        assertResult("non-latin", VALID);
    }

    @Test
    void givenAFileOneByteOverTheLimit_whenAnalyzedInTheSizedHeap_thenItIsTooLarge() throws Exception {
        assertResult("too-large", "RESULT codes=[session_stability.log_invalid] problems=[too_large@] state=invalid samples=0");
    }

    @Test
    void givenTwoHundredThousandAndOneSamples_whenAnalyzedInTheSizedHeap_thenTheSamplesAreRefused() throws Exception {
        assertResult(
                "too-many-samples",
                "RESULT codes=[session_stability.log_invalid] problems=[too_many_items@/resources] state=invalid samples=0");
    }

    @Test
    void givenAnEightMebibyteExtensionMemberThatEndsTooDeep_whenAnalyzedInTheSizedHeap_thenItIsTooDeep() throws Exception {
        assertResult("deep", "RESULT codes=[session_stability.log_invalid] problems=[too_deep@] state=invalid samples=0");
    }

    @Test
    void givenALongNameAfterEightMebibytesOfText_whenAnalyzedInTheSizedHeap_thenItIsTooLong() throws Exception {
        assertResult("long-name", "RESULT codes=[session_stability.log_invalid] problems=[too_long@] state=invalid samples=0");
    }

    @Test
    void givenAnObjectOfHundredsOfThousandsOfUniqueNames_whenAnalyzedInTheSizedHeap_thenItIsReadAndForgotten() throws Exception {
        assertResult("wide", "RESULT codes=[session_stability.log_empty] problems=[] state=empty samples=0");
    }

    @Test
    void givenTheSameWorkInAHeapThatIsTooSmall_whenAnalyzed_thenItFailsSoTheSizeAboveIsReal() throws Exception {
        Outcome outcome = probe(24, "valid");

        assertNotEquals(0, outcome.exit(), outcome.output());
        assertTrue(outcome.output().contains("OutOfMemoryError"), outcome.output());
    }

    @Test
    void givenTheNonLatinFileInA48MebibyteHeap_whenAnalyzed_thenItFailsSoTheCapIsEnforced() throws Exception {
        Outcome outcome = probe(48, "non-latin");

        assertNotEquals(0, outcome.exit(), outcome.output());
        assertTrue(outcome.output().contains("OutOfMemoryError"), outcome.output());
    }
}
