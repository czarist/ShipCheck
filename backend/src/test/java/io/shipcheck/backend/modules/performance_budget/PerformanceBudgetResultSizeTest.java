package io.shipcheck.backend.modules.performance_budget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunResultSink;
import io.shipcheck.backend.modules.performance_budget.Capture.Budget;
import io.shipcheck.backend.modules.performance_budget.Capture.Frames;
import io.shipcheck.backend.modules.performance_budget.Capture.Markers;
import io.shipcheck.backend.modules.performance_budget.Capture.Metric;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The worst case of the result document (docs/performance-budget.md 5.2), computed and not hard-coded: six entries with the
 * longest paths and labels of four-byte characters, the largest capture that the reader accepts (32 scenes, 250000 frames,
 * a span of 2^53 - 1 microseconds), three described scenes with every member that the rules of P2 fill replaced by its
 * widest value, serialised as the sink does. It must stay below the three limits of the channel, so that a later change of
 * a cap or a member fails here and not in a run.
 */
@Tag("unit")
class PerformanceBudgetResultSizeTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int LIMIT_BYTES = 64 * 1024;
    private static final int LIMIT_VALUES = 10_000;
    private static final int LIMIT_DEPTH = 8;
    private static final long WIDEST = 9_007_199_254_740_991L;

    private static String longest(int codePoints) {
        return new String(Character.toChars(0x1D11E)).repeat(codePoints);
    }

    /** The largest capture the reader accepts: 32 scenes of 32 characters, 250000 frames, the last one ends at 2^53 - 1. */
    private static Capture worstCapture() {
        List<String> scenes = new ArrayList<>();
        Markers markers = new Markers();
        markers.allocate(CaptureReader.MAX_SCENES);
        for (int s = 0; s < CaptureReader.MAX_SCENES; s++) {
            scenes.add("s".repeat(31) + (char) ('a' + s % 26));
            markers.add(s * 7000L, s);
        }
        Frames frames = new Frames();
        frames.allocate(CaptureReader.MAX_FRAMES, true, true);
        for (int i = 0; i < CaptureReader.MAX_FRAMES; i++) {
            boolean last = i == CaptureReader.MAX_FRAMES - 1;
            frames.add(last ? WIDEST - 60_000_000L : i * 28L, last ? 60_000_000 : 20_000, 100_000_000, (1L << 40) - 1);
        }
        return new Capture(
                longest(120), longest(120), longest(120), scenes, List.of(Metric.DRAW_CALLS, Metric.MEMORY_BYTES), Budget.NONE, markers, frames);
    }

    private static List<Long> pair() {
        return List.of(WIDEST, WIDEST);
    }

    private static List<Long> sixteen() {
        List<Long> list = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            list.add(60_000_000L);
        }
        return list;
    }

    /** The members that P2 fills, at their widest (docs/performance-budget.md 5.2, depth 8 at the pairs of {@code spans}). */
    @SuppressWarnings("unchecked")
    private static void withStatistics(Map<String, Object> entry) {
        for (Object described : (List<Object>) entry.get("scenes")) {
            Map<String, Object> scene = (Map<String, Object>) described;
            Map<String, Object> budget = new LinkedHashMap<>();
            for (String name : List.of("minFps", "sustainMs", "spikeMs", "maxSpikes", "maxDrawCalls")) {
                budget.put(name, 100_000_000L);
            }
            budget.put("maxMemoryBytes", 1L << 40);
            budget.put("maxGrowthBytesPerMinute", WIDEST);
            scene.put("budget", budget);
            Map<String, Object> times = new LinkedHashMap<>();
            for (String name : List.of("p50", "p95", "p99", "max")) {
                times.put(name, 60_000_000L);
            }
            scene.put("frameTimeUs", times);
            Map<String, Object> low = new LinkedHashMap<>();
            low.put("runs", WIDEST);
            low.put("longestMs", WIDEST);
            low.put("lowestFps", 1000L);
            low.put("firstFrameIndex", 249_999L);
            low.put("startMs", WIDEST);
            low.put("spans", List.of(pair(), pair(), pair(), pair()));
            scene.put("lowFps", low);
            scene.put("spikes", Map.of("frames", 250_000L, "worstMs", 60_000L));
            scene.put("drawCalls", Map.of("p50", 100_000_000L, "p95", 100_000_000L, "peak", 100_000_000L));
            Map<String, Object> memory = new LinkedHashMap<>();
            memory.put("peakBytes", (1L << 40) - 1);
            memory.put("startBytes", (1L << 40) - 1);
            memory.put("endBytes", (1L << 40) - 1);
            memory.put("growthBytesPerMinute", WIDEST);
            scene.put("memory", memory);
            scene.put("gaps", Map.of("count", 250_000L, "longestMs", 60_000L));
            Map<String, Object> strip = new LinkedHashMap<>();
            strip.put("avgUs", sixteen());
            strip.put("maxUs", sixteen());
            scene.put("strip", strip);
        }
        entry.put("scenesOmitted", 32L);
    }

    private static Map<String, Object> worst(boolean widest) {
        Capture capture = worstCapture();
        Model model = Model.of(capture);
        List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 0; i < PerformanceBudgetModule.MAX_CAPTURES; i++) {
            Map<String, Object> entry = Summary.of(longest(1024), capture, model);
            if (widest) {
                withStatistics(entry);
            }
            entries.add(entry);
        }
        Map<String, Object> thresholds = new LinkedHashMap<>();
        if (widest) {
            thresholds.put("minFps", 1000L);
            thresholds.put("sustainMs", 600_000L);
            thresholds.put("spikeMs", 60_000L);
            thresholds.put("maxSpikes", 1_000_000L);
        }
        return Summary.document(Integer.MAX_VALUE, entries, widest ? thresholds : null);
    }

    private static int values(JsonNode node) {
        int count = 1;
        for (JsonNode child : node) {
            count += values(child);
        }
        return count;
    }

    private static int depth(JsonNode node) {
        int deepest = 0;
        for (JsonNode child : node) {
            deepest = Math.max(deepest, depth(child));
        }
        return deepest + (node.isArray() || node.isObject() ? 1 : 0);
    }

    private static int assertBelowTheLimits(Map<String, Object> document) {
        return assertBelowTheLimits(document, -1, -1);
    }

    /** As above, and when {@code values} and {@code depth} are not -1 the document has exactly those (the numbers of 5.2). */
    private static int assertBelowTheLimits(Map<String, Object> document, int values, int depth) {
        RunResultSink sink = new RunResultSink(PerformanceBudgetModule.ID);

        sink.put(PerformanceBudgetModule.SUMMARY_SCHEMA, document);

        String json = sink.result().orElseThrow().json();
        JsonNode tree = JSON.readTree(json);
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        System.out.println("PerformanceBudgetResultSizeTest: " + bytes + " bytes, " + (values(tree) - 1) + " values, depth " + depth(tree));
        assertTrue(bytes < LIMIT_BYTES, bytes + " bytes");
        assertTrue(values(tree) - 1 < LIMIT_VALUES, (values(tree) - 1) + " values");
        assertTrue(depth(tree) <= LIMIT_DEPTH, "depth " + depth(tree));
        if (values >= 0) {
            assertEquals(values, values(tree) - 1, "the number of values that docs/performance-budget.md 5.2 states");
            assertEquals(depth, depth(tree), "the number of levels that docs/performance-budget.md 5.2 states");
        }
        assertEquals(6, tree.get("captures").size());
        assertEquals(3, tree.get("captures").get(0).get("scenes").size());
        return bytes;
    }

    @Test
    void givenTheWorstDocumentWithEveryStatisticAtItsWidest_whenStored_thenItIsBelowTheThreeLimitsOfTheChannel() {
        int bytes = assertBelowTheLimits(worst(true), 1670, 8);

        assertTrue(bytes > 40_000, "the worst case must really be large, it is " + bytes + " bytes");
    }

    @Test
    void givenTheWorstDocumentAsP1MakesIt_whenStored_thenItIsBelowTheThreeLimitsOfTheChannel() {
        assertBelowTheLimits(worst(false));
    }
}
