package io.shipcheck.backend.modules.session_stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunResultSink;
import io.shipcheck.backend.modules.session_stability.SessionLog.Kind;
import io.shipcheck.backend.modules.session_stability.SessionLog.Resource;
import io.shipcheck.backend.modules.session_stability.SessionLog.Unit;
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
 * The worst case of the result document (docs/session-stability.md 5.2), computed and not hard-coded, in two parts. First the
 * largest file that the reader accepts (16 resources, 50000 samples in each of four, ids of 40 characters, labels of four-byte
 * characters), written by {@code Summary.of}, the production path, three times with the longest paths, serialised as the sink
 * does. The second test fills every member that the rules task will write with its widest value, exactly as 5.2 computes its
 * worst case (12 resources of 32 series values, every level, rate and series value at 2^53 - 1, a rate at its negative clamp,
 * every time at 2^40 - 1, {@code logsTotal} 99999), so that a later change of a cap or a member fails here and not in a run.
 * Both must stay below the three limits of the channel, and the second must have the nesting of exactly six levels that 5.2
 * states and not more than the 54359 bytes and 1917 values it computes.
 */
@Tag("unit")
class SessionStabilityResultSizeTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int LIMIT_BYTES = 64 * 1024;
    private static final int LIMIT_VALUES = 10_000;
    private static final int LIMIT_DEPTH = 8;
    private static final long MAX_TIME = SessionReader.MAX_TIME;
    private static final long MAX_VALUE = SessionReader.MAX_VALUE;

    private static String longest(int codePoints) {
        return new String(Character.toChars(0x1D11E)).repeat(codePoints);
    }

    /**
     * The largest file the reader accepts: 16 resources, four of them of 50000 samples that are 60001 ms apart (the warm-up of one hour takes the first 60 out of the window),
     * the others empty, ids of 40 characters, kind {@code gpu_memory} and the labels at 120 code points.
     */
    private static SessionLog worstLog() {
        List<Resource> resources = new ArrayList<>();
        for (int r = 0; r < SessionReader.MAX_RESOURCES; r++) {
            int count = r < 4 ? SessionReader.MAX_RESOURCE_SAMPLES : 0;
            long[] times = new long[count];
            long[] values = new long[count];
            for (int i = 0; i < count; i++) {
                times[i] = 60_001L * i;
                values[i] = MAX_VALUE;
            }
            resources.add(new Resource(
                    "r".repeat(37) + String.format("%03d", r), Kind.GPU_MEMORY, Unit.BYTES, null, times, values));
        }
        return new SessionLog(longest(120), longest(120), longest(120), SessionReader.MAX_WARMUP_MS, resources);
    }

    private static Map<String, Object> widestSeriesResource(Map<String, Object> resource) {
        resource.put("maxGrowthPerMinute", 1L << 40);
        resource.put("trend", "not_judged");
        resource.put("startLevel", MAX_VALUE);
        resource.put("endLevel", MAX_VALUE);
        resource.put("peakLevel", MAX_VALUE);
        resource.put("ratePerMinute", -MAX_VALUE);
        resource.put("tailRatePerMinute", MAX_VALUE);
        resource.put("stepSize", MAX_VALUE);
        resource.put("stepMs", MAX_TIME);
        List<Object> series = new ArrayList<>();
        for (int k = 0; k < SessionLog.BINS; k++) {
            series.add(MAX_VALUE);
        }
        resource.put("series", series);
        resource.put("samples", 50_000L);
        resource.put("windowSamples", 50_000L);
        resource.put("analyzedMs", MAX_TIME);
        resource.put("binsFilled", 32L);
        resource.put("gaps", 49_999L);
        resource.put("longestGapMs", MAX_TIME);
        return resource;
    }

    private static Rules.Analysis analyze(SessionLog log) {
        try {
            return Rules.analyze(log, Thresholds.defaults(), () -> false);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> worst(boolean widest) {
        List<Map<String, Object>> entries = new ArrayList<>();
        SessionLog log = worstLog();
        Rules.Analysis analysis = analyze(log);
        for (int i = 0; i < SessionStabilityModule.MAX_LOGS; i++) {
            Map<String, Object> entry = Summary.of(longest(1024), log, analysis);
            if (widest) {
                entry.put("samples", 200_000L);
                entry.put("durationMs", MAX_TIME);
                for (Object resource : (List<Object>) entry.get("resources")) {
                    widestSeriesResource((Map<String, Object>) resource);
                }
            }
            entries.add(entry);
        }
        Map<String, Object> thresholds = new LinkedHashMap<>();
        thresholds.put("maxGrowthBytesPerMinute", 1L << 40);
        thresholds.put("maxGrowthItemsPerMinute", 1_000_000L);
        return Summary.document(99_999, entries, widest ? thresholds : Thresholds.defaults().toDocument());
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

    private static JsonNode assertBelowTheLimits(Map<String, Object> document) {
        RunResultSink sink = new RunResultSink(SessionStabilityModule.ID);

        sink.put(SessionStabilityModule.SUMMARY_SCHEMA, document);

        String json = sink.result().orElseThrow().json();
        JsonNode tree = JSON.readTree(json);
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        System.out.println("SessionStabilityResultSizeTest: " + bytes + " bytes, " + (values(tree) - 1) + " values, depth " + depth(tree));
        assertTrue(bytes < LIMIT_BYTES, bytes + " bytes");
        assertTrue(values(tree) - 1 < LIMIT_VALUES, (values(tree) - 1) + " values");
        assertTrue(depth(tree) <= LIMIT_DEPTH, "depth " + depth(tree));
        assertEquals(SessionStabilityModule.MAX_LOGS, tree.get("logs").size());
        return tree;
    }

    @Test
    void givenTheLargestFileTheReaderAccepts_whenSummarisedByTheProductionPath_thenItIsBelowTheThreeLimitsOfTheChannel() {
        JsonNode tree = assertBelowTheLimits(worst(false));

        JsonNode entry = tree.get("logs").get(0);
        assertEquals(16, entry.get("declaredResources").asInt());
        assertEquals(200_000, entry.get("samples").asInt());
        assertEquals(12, entry.get("resources").size());
        assertEquals(4, entry.get("resourcesOmitted").asInt());
        assertEquals(49_939, entry.get("resources").get(0).get("gaps").asInt());
        assertEquals(49_940, entry.get("resources").get(0).get("windowSamples").asInt());
        assertEquals(32, entry.get("resources").get(0).get("binsFilled").asInt());
    }

    @Test
    void givenTheWorstDocumentWithEveryStatisticAtItsWidest_whenStored_thenItIsBelowTheThreeLimitsAndSixLevelsDeep() {
        JsonNode tree = assertBelowTheLimits(worst(true));

        int bytes = tree.toString().getBytes(StandardCharsets.UTF_8).length;
        assertTrue(bytes > 40_000, "the worst case must really be large, it is " + bytes + " bytes");
        // docs/session-stability.md 5.2 computes 54359 bytes and 1917 values for the same shape (it takes every time at 2^40 - 1,
        // which a file cannot do, so it is an upper bound of this one); the number of values and the nesting are exact
        assertTrue(bytes <= 54_359, bytes + " bytes against the 54359 of the format document");
        assertEquals(1917, values(tree) - 1);
        // the nesting is exactly six levels: document, logs, entry, resources, resource, series
        assertEquals(6, depth(tree));
    }

    @Test
    void givenTwelveResourcesThatStepFromZeroToTheLargestValue_whenJudgedAndSummarisedByTheProductionPath_thenTheWholeDocumentIsBelowTheLimits() {
        // twelve judged resources of 16000 samples (192000 of the 200000 of a file), a step of 2^53 - 1 in the middle of each
        List<Resource> resources = new ArrayList<>();
        for (int r = 0; r < 12; r++) {
            long[] times = new long[16_000];
            long[] values = new long[16_000];
            for (int i = 0; i < times.length; i++) {
                times[i] = 250L * i;
                values[i] = i < 8_000 ? 0 : MAX_VALUE;
            }
            resources.add(new Resource("r".repeat(37) + String.format("%03d", r), Kind.GPU_MEMORY, Unit.BYTES, 1L << 40, times, values));
        }
        SessionLog log = new SessionLog(longest(120), longest(120), longest(120), 0, resources);
        Rules.Analysis analysis = analyze(log);
        List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 0; i < SessionStabilityModule.MAX_LOGS; i++) {
            entries.add(Summary.of(longest(1024), log, analysis));
        }

        JsonNode tree = assertBelowTheLimits(Summary.document(99_999, entries, Thresholds.defaults().toDocument()));

        JsonNode resource = tree.get("logs").get(0).get("resources").get(0);
        assertEquals("step", resource.get("trend").asString());
        assertEquals(MAX_VALUE, resource.get("stepSize").asLong());
        assertEquals(MAX_VALUE, resource.get("endLevel").asLong());
        assertEquals(0L, resource.get("ratePerMinute").asLong());
        assertEquals(32, resource.get("series").size());
        assertEquals(6, depth(tree));
    }
}
