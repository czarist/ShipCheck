package io.shipcheck.backend.modules.layout_stress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The generated exports of docs/layout-stress.md 8.2 are byte for byte the files that the sample generator of the infra lane
 * writes: the size and the SHA-256 pinned in 8.2, and the counts of 8.3 and 8.4.
 */
@Tag("unit")
class SampleLayoutExportsTest {

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test
    void givenTheCompleteExport_whenGenerated_thenItsSizeHashAndCountsAreTheOnesOfSection82And83() throws Exception {
        byte[] bytes = SampleLayoutExports.complete();

        assertEquals(2815, bytes.length);
        assertEquals("2ef36a783c6d1428229aab7fca80394304cb19a591e4901b365a2ff61bfc0d04", sha256(bytes));
        ExportReader.Result result = ExportReader.read(bytes);
        assertTrue(result.valid(), result.problems().toString());
        LayoutExport export = result.export();
        assertEquals(3, export.layouts().size());
        assertEquals(19, export.elementsTotal());
        assertEquals(14, export.judgedElements());
        assertEquals(5, export.interactiveElements());
        assertEquals(2, export.decorElements());
    }

    @Test
    void givenTheBrokenExport_whenGenerated_thenItsSizeHashAndCountsAreTheOnesOfSection82And84() throws Exception {
        byte[] bytes = SampleLayoutExports.broken();

        assertEquals(3021, bytes.length);
        assertEquals("de80183e8422ef53941f675f35f157b5f7159b0a0921ccab05dd3f5b12ef9198", sha256(bytes));
        ExportReader.Result result = ExportReader.read(bytes);
        assertTrue(result.valid(), result.problems().toString());
        LayoutExport export = result.export();
        assertEquals(4, export.layouts().size());
        assertEquals(21, export.elementsTotal());
        assertEquals(16, export.judgedElements());
        assertEquals(11, export.interactiveElements());
        assertEquals(2, export.decorElements());
    }
}
