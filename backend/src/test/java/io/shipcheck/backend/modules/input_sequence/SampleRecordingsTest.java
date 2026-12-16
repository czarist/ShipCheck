package io.shipcheck.backend.modules.input_sequence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The generator of docs/input-sequence.md 8.2 reproduces the sample recordings byte for byte: the sizes and the SHA-256
 * of the document, and the row counts that the reader finds.
 */
@Tag("unit")
class SampleRecordingsTest {

    @ParameterizedTest
    @CsvSource({
        "COMPLETE, 9050, 983e22d3f60c4d927a051187e50fc361ce53b33efcd1fb4d55a186edc6683592, 228, 180",
        "A, 7480, 4aa208395bc8d93696f55552ddfc7c600599c82383b48a7d2791086f26c7c786, 196, 140",
        "B, 9952, 285894eb7b12b61654212bf0540c8ef42a69a0c60e76597f6c6579d8aa96350c, 228, 224",
    })
    void givenASampleProfile_whenTheSessionIsGenerated_thenItHasTheSizeHashAndRowsOfTheDocument(
            String profile, int size, String sha256, int events, int applied) throws Exception {
        SampleRecordings.Profile chosen = switch (profile) {
            case "COMPLETE" -> SampleRecordings.COMPLETE;
            case "A" -> SampleRecordings.A;
            default -> SampleRecordings.B;
        };

        byte[] bytes = SampleRecordings.session(chosen);

        assertEquals(size, bytes.length);
        assertEquals(sha256, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        RecordingReader.Result result = RecordingReader.read(bytes);
        assertTrue(result.valid(), result.problems().toString());
        assertEquals(events, result.recording().events().size);
        assertEquals(applied, result.recording().applied().size);
        assertEquals('\n', bytes[bytes.length - 1]);
        assertEquals(-1, new String(bytes, StandardCharsets.UTF_8).indexOf('\r'));
    }

    @Test
    void givenThePermilleWriter_whenGivenTheExamplesOfTheDocument_thenItWritesTheShortestDecimal() {
        assertEquals("0", SampleRecordings.fmt(0));
        assertEquals("0.005", SampleRecordings.fmt(5));
        assertEquals("0.625", SampleRecordings.fmt(625));
        assertEquals("-0.8", SampleRecordings.fmt(-800));
        assertEquals("1", SampleRecordings.fmt(1000));
        assertEquals(0, SampleRecordings.answer(100, 100));
        assertEquals(55, SampleRecordings.answer(150, 100));
        assertEquals(-55, SampleRecordings.answer(-150, 100));
    }

    @Test
    void givenTheSessionOfTheBrokenProfileA_whenItsFirstAndLastRowsAreRead_thenTheyAreThoseOfTheDocument() {
        String text = SampleRecordings.text(SampleRecordings.A);

        assertTrue(text.contains("[1000000,0,0,0],\n[1000000,0,1,0],\n[1000000,0,2,0],\n[1000000,0,3,0],\n[1300000,0,0,0.005],\n[1600000,0,0,0.01]"));
        assertTrue(text.contains("[58900000,0,3,1],\n[59100000,0,3,0]\n],"));
        assertTrue(text.contains("[58932000,0,3,1],\n[59132000,0,3,0]\n]\n}\n"));
    }
}
