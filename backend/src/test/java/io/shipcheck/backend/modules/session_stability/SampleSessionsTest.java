package io.shipcheck.backend.modules.session_stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The generated sessions of docs/session-stability.md 8.2 are byte for byte the files that the sample generator of the infra
 * lane writes: the size and the SHA-256 pinned in 8.2, and the counts of 8.3 and 8.4.
 */
@Tag("unit")
class SampleSessionsTest {

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test
    void givenTheCompleteSession_whenGenerated_thenItsSizeHashAndCountsAreTheOnesOfSection82And83() throws Exception {
        byte[] bytes = SampleSessions.complete();

        assertEquals(18648, bytes.length);
        assertEquals("d920dec1636bb3f2e8f5248aaaa2b0a8d70a04840acf2d097ef63aee375b8793", sha256(bytes));
        SessionReader.Result result = SessionReader.read(bytes);
        assertTrue(result.valid(), result.problems().toString());
        SessionLog log = result.log();
        assertEquals(3, log.resources().size());
        assertEquals(1083, log.samplesTotal());
        assertEquals(3_600_000, log.durationMs());
        assertEquals(7_200_000, log.origin());
        assertEquals(300_000, log.warmupMs());
    }

    @Test
    void givenTheBrokenSession_whenGenerated_thenItsSizeHashAndCountsAreTheOnesOfSection82And84() throws Exception {
        byte[] bytes = SampleSessions.broken();

        assertEquals(28186, bytes.length);
        assertEquals("3288225c98971225d35d2ea3246b232bb576ac7e65100d9df82e67a87b07b5f6", sha256(bytes));
        SessionReader.Result result = SessionReader.read(bytes);
        assertTrue(result.valid(), result.problems().toString());
        SessionLog log = result.log();
        assertEquals(5, log.resources().size());
        assertEquals(1498, log.samplesTotal());
        assertEquals(3_600_000, log.durationMs());
    }
}
