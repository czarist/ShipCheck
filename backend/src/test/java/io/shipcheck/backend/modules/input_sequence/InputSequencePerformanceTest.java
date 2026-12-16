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

    /** 500000 rows of short holds: every rule has work (onsets everywhere, one hold per row), the answers come late by 2 us. */
    private static byte[] denseWithAllRules() {
        StringBuilder text = new StringBuilder(RecordingReader.MAX_ROWS * 16 + 400);
        text.append("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,")
                .append("\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\",\"controls\":[")
                .append("{\"name\":\"left_x\",\"type\":\"axis\",\"stick\":\"left\"},{\"name\":\"left_y\",\"type\":\"axis\",\"stick\":\"left\"},")
                .append("{\"name\":\"trigger\",\"type\":\"trigger\"},{\"name\":\"a\",\"type\":\"button\"}]}],\"events\":[");
        String[] axis = {"0", "1", "0", "-1"};
        int half = RecordingReader.MAX_ROWS / 2;
        for (int array = 0; array < 2; array++) {
            for (int i = 0; i < half; i++) {
                int control = i % 4;
                int phase = (i / 4) % 4;
                String value = control < 2 ? axis[phase] : phase % 2 == 0 ? "0" : "1";
                text.append(i == 0 ? "" : ",").append('[').append(1000 + i * 3L + array * 2L).append(",0,").append(control).append(',').append(value).append(']');
            }
            text.append(array == 0 ? "],\"applied\":[" : "]}");
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** 200000 rows of long holds: every hold has the 40 steady samples, and so every pair is looked at. */
    private static byte[] sparseWithManyPairs() {
        StringBuilder text = new StringBuilder(5_500_000);
        text.append("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,")
                .append("\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\",\"controls\":[")
                .append("{\"name\":\"left_x\",\"type\":\"axis\",\"stick\":\"left\"},{\"name\":\"left_y\",\"type\":\"axis\",\"stick\":\"left\"}]}],\"events\":[");
        String[] raw = {"0.1", "0.3", "0.6", "0.9"};
        String[] applied = {"0", "0.2", "0.55", "0.9"};
        int half = 100_000;
        for (int array = 0; array < 2; array++) {
            for (int i = 0; i < half; i++) {
                String[] values = array == 0 ? raw : applied;
                text.append(i == 0 ? "" : ",").append('[').append(i * 10_000_000L + array).append(",0,").append(i % 2).append(',').append(values[(i / 2) % 4]).append(']');
            }
            text.append(array == 0 ? "],\"applied\":[" : "]}");
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static tools.jackson.databind.JsonNode control(String documentJson, String name) throws Exception {
        for (var control : JsonMapper.builder().build().readTree(documentJson).get("sequences").get(0).get("controls")) {
            if (name.equals(control.get("control").asString())) {
                return control;
            }
        }
        throw new AssertionError("no control " + name);
    }

    @Test
    void givenHalfAMillionDenseRowsAndEveryRuleOn_whenAnalysed_thenItTakesFarLessThanTheBound() throws Exception {
        byte[] bytes = denseWithAllRules();
        assertTrue(bytes.length < RecordingReader.MAX_BYTES, "the fixture fits the file limit: " + bytes.length);

        long start = System.nanoTime();
        Outcome outcome = ModuleTestKit.run(new InputSequenceModule(), Map.of("dense.input-sequence.json", bytes));
        long elapsed = System.nanoTime() - start;

        System.out.println("InputSequencePerformanceTest dense with rules: " + elapsed / 1_000_000 + " ms");
        assertTrue(elapsed < BOUND_NANOS, "took " + elapsed / 1_000_000 + " ms");
        var response = control(outcome.documentJson(), "a").get("response");
        assertEquals(31_250, response.get("onsets").asInt(), "the response rule saw the onsets: " + response);
        assertEquals(31_250, control(outcome.documentJson(), "trigger").get("response").get("onsets").asInt());
    }

    @Test
    void givenLongHoldsWithFortySteadySamplesEach_whenAnalysed_thenEveryPairIsLookedAtInTime() throws Exception {
        byte[] bytes = sparseWithManyPairs();
        assertTrue(bytes.length < RecordingReader.MAX_BYTES, "the fixture fits the file limit: " + bytes.length);

        long start = System.nanoTime();
        Outcome outcome = ModuleTestKit.run(new InputSequenceModule(), Map.of("sparse.input-sequence.json", bytes));
        long elapsed = System.nanoTime() - start;

        System.out.println("InputSequencePerformanceTest sparse with pairs: " + elapsed / 1_000_000 + " ms");
        assertTrue(elapsed < BOUND_NANOS, "took " + elapsed / 1_000_000 + " ms");
        var left = control(outcome.documentJson(), "left_x");
        assertTrue(left.get("steadySamples").asInt() > 100_000, "the pairs were built: " + left);
        assertTrue(left.get("curve").isArray(), "the curve was computed: " + left);
    }

    private static final String ONE_BUTTON = "{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,"
            + "\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"a\",\"type\":\"button\"}]}],\"events\":[";

    @Test
    void givenTwoHundredFiftyThousandOnsetsInOneHalfSecondWindow_whenAnalysed_thenTheAnswerIndexKeepsItLinear() throws Exception {
        // a press and a release every microsecond for 250 ms; the game's only answer arrives at 250 ms, so every onset before it
        // is answered (the same row serves them all) and every one after it finds the answer already up
        StringBuilder text = new StringBuilder(ONE_BUTTON);
        int onsets = 249_000;
        for (int i = 0; i < onsets; i++) {
            text.append(i == 0 ? "" : ",").append('[').append(2L * i).append(",0,0,1],[").append(2L * i + 1).append(",0,0,0]");
        }
        text.append("],\"applied\":[[0,0,0,0],[250000,0,0,1],[250001,0,0,1],[250002,0,0,0],[499999,0,0,0]]}");
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length < RecordingReader.MAX_BYTES, "the fixture fits the file limit: " + bytes.length);

        long start = System.nanoTime();
        Outcome outcome = ModuleTestKit.run(new InputSequenceModule(), Map.of("window.input-sequence.json", bytes));
        long elapsed = System.nanoTime() - start;

        System.out.println("InputSequencePerformanceTest 249000 onsets in 500 ms: " + elapsed / 1_000_000 + " ms");
        assertTrue(elapsed < BOUND_NANOS, "took " + elapsed / 1_000_000 + " ms");
        var response = control(outcome.documentJson(), "a").get("response");
        // the 125000 onsets before 250 ms (0 to 249998 us) are answered by the one row at 250 ms; the onset at 250000 finds the
        // answer in force and is not measured; the 123999 from 250002 on have no answer ahead: 125000 + 123999 measured
        assertEquals(248_999, response.get("onsets").asInt(), response.toString());
        assertEquals(123_999, response.get("unanswered").asInt(), response.toString());
        assertEquals(125, response.get("p50Ms").asInt(), "the middle of 0 to 250 ms of waiting");
    }

    @Test
    void givenOneHundredThousandIdenticalRows_whenAnalysed_thenThereIsOneHoldAndAtMostFortySamples() throws Exception {
        StringBuilder text = new StringBuilder(
                "{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\","
                        + "\"controls\":[{\"name\":\"x\",\"type\":\"axis\"}]}],\"events\":[");
        for (int i = 0; i < 100_000; i++) {
            text.append(i == 0 ? "" : ",").append("[1000000,0,0,0.5]");
        }
        text.append("],\"applied\":[[0,0,0,0.5]]}");

        long start = System.nanoTime();
        Outcome outcome = ModuleTestKit.run(new InputSequenceModule(), Map.of("same.input-sequence.json", text.toString().getBytes(StandardCharsets.UTF_8)));
        long elapsed = System.nanoTime() - start;

        assertTrue(elapsed < BOUND_NANOS, "took " + elapsed / 1_000_000 + " ms");
        // every row is at one instant: one hold of one microsecond, no steady sample at all
        assertEquals(0, control(outcome.documentJson(), "x").get("steadySamples").asInt());
        assertEquals(java.util.List.of(), outcome.findings());
    }

    @Test
    void givenSixtyFourControlsAndFiveHundredThousandRows_whenAnalysed_thenEveryRuleRunsInTime() throws Exception {
        StringBuilder text = new StringBuilder(
                "{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\",\"controls\":[");
        for (int c = 0; c < 64; c++) {
            text.append(c == 0 ? "" : ",").append("{\"name\":\"c").append(c).append("\",\"type\":\"").append(c % 3 == 0 ? "axis" : c % 3 == 1 ? "trigger" : "button").append("\"}");
        }
        text.append("]}],\"events\":[");
        int rows = 240_000;
        for (int i = 0; i < rows; i++) {
            int c = i % 64;
            String value = c % 3 == 2 ? String.valueOf(i / 64 % 2) : i / 64 % 2 == 0 ? "0.7" : "0";
            text.append(i == 0 ? "" : ",").append('[').append(i * 40L).append(",0,").append(c).append(',').append(value).append(']');
        }
        text.append("],\"applied\":[");
        for (int i = 0; i < rows; i++) {
            int c = i % 64;
            String value = c % 3 == 2 ? String.valueOf(i / 64 % 2) : i / 64 % 2 == 0 ? "0.7" : "0";
            text.append(i == 0 ? "" : ",").append('[').append(i * 40L + 3_000).append(",0,").append(c).append(',').append(value).append(']');
        }
        text.append("]}");
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length < RecordingReader.MAX_BYTES, "the fixture fits the file limit: " + bytes.length);

        long start = System.nanoTime();
        Outcome outcome = ModuleTestKit.run(new InputSequenceModule(), Map.of("many.input-sequence.json", bytes));
        long elapsed = System.nanoTime() - start;

        System.out.println("InputSequencePerformanceTest 64 controls, " + 2 * rows + " rows: " + elapsed / 1_000_000 + " ms");
        assertTrue(elapsed < BOUND_NANOS, "took " + elapsed / 1_000_000 + " ms");
        var entry = JsonMapper.builder().build().readTree(outcome.documentJson()).get("sequences").get(0);
        assertEquals("ok", entry.get("state").asString(), outcome.findings().toString());
        assertEquals(8, entry.get("controls").size(), "the document keeps the first eight controls (5.2)");
        assertEquals(56, entry.get("controlsOmitted").asInt());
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
