package io.shipcheck.backend.modules.audio_cues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The generated sessions of docs/audio-cues.md 8.2 are byte for byte the files that the sample generator of the infra
 * lane writes: the size and the SHA-256 pinned in 8.2.
 */
@Tag("unit")
class SampleAudioLogsTest {

    /** The log of a sample, read by the production reader. */
    static AudioLog parsed(byte[] bytes) {
        LogReader.Result result = LogReader.read(bytes);
        assertTrue(result.valid(), result.problems().toString());
        return result.log();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test
    void givenTheCompleteSession_whenGenerated_thenItsSizeAndHashAreTheOnesOfSection82() throws Exception {
        byte[] bytes = SampleAudioLogs.complete();

        assertEquals(1061, bytes.length);
        assertEquals("574fdcbfd5a174714d4aa51cfd593458f451393bf13da8fcd09ff0d8f557d7b7", sha256(bytes));
    }

    @Test
    void givenTheBrokenSession_whenGenerated_thenItsSizeAndHashAreTheOnesOfSection82() throws Exception {
        byte[] bytes = SampleAudioLogs.broken();

        assertEquals(1329, bytes.length);
        assertEquals("9e7859076e01bb629fc49cb972e981f4dfa956c35b984b28b910ebb95026c01a", sha256(bytes));
    }
}
