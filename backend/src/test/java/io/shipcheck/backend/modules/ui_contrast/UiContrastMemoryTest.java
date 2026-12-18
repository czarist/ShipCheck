package io.shipcheck.backend.modules.ui_contrast;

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
 * The hostile exports of docs/ui-contrast.md (limits and memory bounds), in a heap sized from the arithmetic of 2.8
 * ({@link UiContrastMemoryProbe} in a separate JVM): {@code SafeJson} holds at most 5N = 40 MiB for the largest file, the
 * model of 5000 elements well under 1 MB, and the humongous regions of the collector need room beside them. Two control
 * runs must fail, which proves that the heap cap is enforced: 24 MiB cannot hold even the Latin-1 case, and 48 MiB cannot
 * hold the non-Latin case. They do not prove that 96 MiB is the minimum: with the small model of this module the
 * non-Latin file runs in 64 MiB and not in 56 (measured by B25), so the 96 MiB is a margin over the need.
 */
@Tag("integration")
class UiContrastMemoryTest {

    private static final int HEAP_MEGABYTES = 96;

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
        command.add("io.shipcheck.backend.modules.ui_contrast.UiContrastMemoryProbe");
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
    void givenAnEightMebibyteFileOfTheMostElementsAllowed_whenAnalyzedInTheSizedHeap_thenItIsReadAndJudged() throws Exception {
        assertResult("valid", "RESULT codes=[ui_contrast.findings_truncated, ui_contrast.text_contrast_low] problems=[] state=ok elements=5000");
    }

    @Test
    void givenTheSameFileWithOneNonLatinCharacter_whenAnalyzedInTheSizedHeap_thenItIsReadAndJudged() throws Exception {
        assertResult("non-latin", "RESULT codes=[ui_contrast.findings_truncated, ui_contrast.text_contrast_low] problems=[] state=ok elements=5000");
    }

    @Test
    void givenAFileOneByteOverTheLimit_whenAnalyzedInTheSizedHeap_thenItIsTooLarge() throws Exception {
        assertResult("too-large", "RESULT codes=[ui_contrast.export_invalid] problems=[too_large@] state=invalid elements=0");
    }

    @Test
    void givenFiveThousandAndOneElements_whenAnalyzedInTheSizedHeap_thenTheElementsAreRefused() throws Exception {
        assertResult(
                "too-many-elements",
                "RESULT codes=[ui_contrast.export_invalid] problems=[too_many_items@/screens/0/elements] state=invalid elements=0");
    }

    @Test
    void givenAnEightMebibyteExtensionMemberThatEndsTooDeep_whenAnalyzedInTheSizedHeap_thenItIsTooDeep() throws Exception {
        assertResult("deep", "RESULT codes=[ui_contrast.export_invalid] problems=[too_deep@] state=invalid elements=0");
    }

    @Test
    void givenALongNameAfterEightMebibytesOfText_whenAnalyzedInTheSizedHeap_thenItIsTooLong() throws Exception {
        assertResult("long-name", "RESULT codes=[ui_contrast.export_invalid] problems=[too_long@] state=invalid elements=0");
    }

    @Test
    void givenAnObjectOfHundredsOfThousandsOfUniqueNames_whenAnalyzedInTheSizedHeap_thenItIsReadAndForgotten() throws Exception {
        assertResult("wide", "RESULT codes=[ui_contrast.export_empty] problems=[] state=empty elements=0");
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
