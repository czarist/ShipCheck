package io.shipcheck.backend.modules.ui_contrast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The generated exports of docs/ui-contrast.md 8.2 are byte for byte the files that the sample generator of the infra lane
 * writes: the size and the SHA-256 pinned in 8.2.
 */
@Tag("unit")
class SampleUiExportsTest {

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test
    void givenTheCompleteExport_whenGenerated_thenItsSizeAndHashAreTheOnesOfSection82() throws Exception {
        byte[] bytes = SampleUiExports.complete();

        assertEquals(917, bytes.length);
        assertEquals("8d262a2648c1984dae76686b9dfb72245d7b4d2bbedc3f8bbd0673a5797aedd8", sha256(bytes));
        assertTrue(ExportReader.read(bytes).valid());
    }

    @Test
    void givenTheBrokenExport_whenGenerated_thenItsSizeAndHashAreTheOnesOfSection82() throws Exception {
        byte[] bytes = SampleUiExports.broken();

        assertEquals(1020, bytes.length);
        assertEquals("4882fd62f155ab0a90afa2a0355b6b76989b8d18c6ba410f45d15c7f182a7363", sha256(bytes));
        assertTrue(ExportReader.read(bytes).valid());
    }
}
