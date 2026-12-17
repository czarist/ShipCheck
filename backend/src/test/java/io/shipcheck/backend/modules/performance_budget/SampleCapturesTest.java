package io.shipcheck.backend.modules.performance_budget;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The generated sessions of docs/performance-budget.md 8.2 are byte for byte the files that the sample generator of the
 * infra lane writes (X14): the size and the SHA-256 pinned in 8.2.
 */
@Tag("unit")
class SampleCapturesTest {

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test
    void givenTheCompleteSession_whenGenerated_thenItsSizeAndHashAreTheOnesOfSection82() throws Exception {
        byte[] bytes = SampleCaptures.complete();

        assertEquals(107_076, bytes.length);
        assertEquals("1b8f084b8c8cab935d16e6f166c546c8d889764240f043017f8e60c2b93bbaf3", sha256(bytes));
    }

    @Test
    void givenTheBrokenSession_whenGenerated_thenItsSizeAndHashAreTheOnesOfSection82() throws Exception {
        byte[] bytes = SampleCaptures.broken();

        assertEquals(107_084, bytes.length);
        assertEquals("99bec3026052ad8b48d56cf478c6789d0d0a6bd82f0c69276a64364d929d7703", sha256(bytes));
    }
}
