package io.shipcheck.backend.modules.input_sequence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.support.ModuleTestKit;
import io.shipcheck.backend.support.ModuleTestKit.Outcome;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The time of a hostile recording (docs/input-sequence.md 3.7): a file at the row cap is read, judged and summarised
 * under a generous bound, so a quadratic implementation is caught and an ordinary machine is never flaky.
 */
@Tag("integration")
class InputSequencePerformanceTest {

    private static final long BOUND_NANOS = 30_000_000_000L;

    private static byte[] atTheRowCap() {
        StringBuilder text = new StringBuilder(RecordingReader.MAX_ROWS * 24 + 400);
        text.append("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,")
                .append("\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\",\"controls\":[")
                .append("{\"name\":\"left_x\",\"type\":\"axis\",\"stick\":\"left\"},{\"name\":\"left_y\",\"type\":\"axis\",\"stick\":\"left\"},")
                .append("{\"name\":\"trigger\",\"type\":\"trigger\"},{\"name\":\"a\",\"type\":\"button\"}]}],\"events\":[");
        int half = RecordingReader.MAX_ROWS / 2;
        // compact rows, as a producer that logs every change writes them: about 15 bytes each, so 500000 fit in 8 MiB
        for (int i = 0; i < half; i++) {
            text.append(i == 0 ? "" : ",").append('[').append(100_000 + i * 3L).append(",0,").append(i % 3).append(',').append(i % 2).append(']');
        }
        text.append("],\"applied\":[");
        for (int i = 0; i < half; i++) {
            text.append(i == 0 ? "" : ",").append('[').append(100_002 + i * 3L).append(",0,").append(i % 3).append(',').append(i % 2).append(']');
        }
        text.append("]}");
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void givenAFileAtTheRowCap_whenReadJudgedAndSummarised_thenItTakesFarLessThanTheBound() throws Exception {
        byte[] bytes = atTheRowCap();
        assertTrue(bytes.length < RecordingReader.MAX_BYTES, "the fixture fits the file limit: " + bytes.length);

        long start = System.nanoTime();
        Outcome outcome = ModuleTestKit.run(new InputSequenceModule(), Map.of("long.input-sequence.json", bytes));
        long elapsed = System.nanoTime() - start;

        System.out.println("InputSequencePerformanceTest: " + RecordingReader.MAX_ROWS + " rows in " + elapsed / 1_000_000 + " ms");
        assertTrue(elapsed < BOUND_NANOS, "500000 rows took " + elapsed / 1_000_000 + " ms");
        assertEquals(java.util.List.of(), outcome.findings());
        var entry = JsonMapper.builder().build().readTree(outcome.documentJson()).get("sequences").get(0);
        assertEquals("ok", entry.get("state").asString());
        assertEquals(RecordingReader.MAX_ROWS / 2, entry.get("events").asInt());
        assertEquals(RecordingReader.MAX_ROWS / 2, entry.get("applied").asInt());
    }

    @Test
    void givenAFileOneRowOverTheCap_whenRead_thenItIsRefusedQuickly() {
        byte[] bytes = atTheRowCap();
        String text = new String(bytes, StandardCharsets.UTF_8).replace("\"applied\":[", "\"applied\":[[1,0,0,0],");

        long start = System.nanoTime();
        RecordingReader.Result result = RecordingReader.read(text.getBytes(StandardCharsets.UTF_8));
        long elapsed = System.nanoTime() - start;

        assertEquals("too_many_items", result.problems().get(0).problem().wire());
        assertTrue(elapsed < BOUND_NANOS, "took " + elapsed / 1_000_000 + " ms");
    }
}
