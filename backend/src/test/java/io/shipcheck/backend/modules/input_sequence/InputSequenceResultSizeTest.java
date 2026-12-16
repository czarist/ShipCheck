package io.shipcheck.backend.modules.input_sequence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunResultSink;
import io.shipcheck.backend.modules.input_sequence.Recording.Control;
import io.shipcheck.backend.modules.input_sequence.Recording.ControlType;
import io.shipcheck.backend.modules.input_sequence.Recording.Device;
import io.shipcheck.backend.modules.input_sequence.Recording.DeviceKind;
import io.shipcheck.backend.modules.input_sequence.Recording.Rows;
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
 * The worst case of the result document (docs/input-sequence.md 5.2), computed and not hard-coded: six entries with the
 * longest paths and labels of four-byte characters, eight devices, eight controls with every statistic of B11 present
 * and the largest numbers the format allows, serialised as the sink does. It must stay below the three limits of the
 * channel, so a later change of a bound or of a member fails here and not in a run.
 */
@Tag("unit")
class InputSequenceResultSizeTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final int LIMIT_BYTES = 64 * 1024;
    private static final int LIMIT_VALUES = 10_000;
    private static final int LIMIT_DEPTH = 8;

    /** A four-byte character, the longest a string can be in bytes. */
    private static String longest(int codePoints) {
        return new String(Character.toChars(0x1D11E)).repeat(codePoints);
    }

    private static Map<String, Object> thresholds() {
        Map<String, Object> thresholds = new LinkedHashMap<>();
        for (String name : List.of(
                "maxDeadZonePermille",
                "severeDeadZonePermille",
                "restNoisePermille",
                "maxAsymmetryPermille",
                "maxAxisGapPermille",
                "maxDeadZoneGapPermille",
                "maxResponseMs",
                "maxUnansweredPermille")) {
            thresholds.put(name, 1000L);
        }
        return thresholds;
    }

    /** The latest time the format allows (2^53 - 1 microseconds): the longest {@code durationMs}. */
    private static final long LATEST = 9_007_199_254_740_991L;

    /**
     * The largest recording that the reader accepts, as the reader would hand it over: the longest labels, the most devices
     * with the most controls (the longest ids), 500000 rows split over both arrays, a span of 2^53 - 1 microseconds, every
     * control with rows (so that eight are described and the others only counted) and most rows on the described ones.
     */
    private static Recording worstRecording() {
        List<Device> devices = new ArrayList<>();
        for (int d = 0; d < RecordingReader.MAX_DEVICES; d++) {
            List<Control> controls = new ArrayList<>();
            for (int c = 0; c < RecordingReader.MAX_CONTROLS; c++) {
                controls.add(new Control("c".repeat(31) + (char) ('a' + c % 26), ControlType.TRIGGER, null));
            }
            devices.add(new Device("d".repeat(31) + d, DeviceKind.GAMEPAD, List.copyOf(controls)));
        }
        Rows events = rows(devices);
        Rows applied = rows(devices);
        return new Recording(longest(120), longest(120), List.copyOf(devices), events, applied);
    }

    private static Rows rows(List<Device> devices) {
        Rows rows = new Rows();
        int total = RecordingReader.MAX_ROWS / 2;
        int everyControl = devices.size() * RecordingReader.MAX_CONTROLS;
        for (int i = 0; i < total; i++) {
            long time = i == total - 1 ? LATEST : i;
            if (i < everyControl) {
                rows.add(time, i / RecordingReader.MAX_CONTROLS, i % RecordingReader.MAX_CONTROLS, 0);
            } else {
                rows.add(time, 0, i % Summary.MAX_CONTROLS, 0);
            }
        }
        return rows;
    }

    /** The members that B11 will fill, at their widest, on the control maps that {@code Summary} produced. */
    @SuppressWarnings("unchecked")
    private static void withStatistics(Map<String, Object> entry) {
        for (Object described : (List<Object>) entry.get("controls")) {
            Map<String, Object> control = (Map<String, Object>) described;
            control.put("reachPositivePermille", 1000L);
            control.put("reachNegativePermille", 1000L);
            control.put("steadySamples", 99_999_999L);
            control.put("deadZonePermille", 1000L);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("onsets", (long) RecordingReader.MAX_ROWS);
            response.put("unanswered", (long) RecordingReader.MAX_ROWS);
            response.put("p50Ms", 500L);
            response.put("p95Ms", 500L);
            control.put("response", response);
            List<Object> curve = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                curve.add(1000L);
            }
            control.put("curve", curve);
        }
    }

    /** What {@code Summary.of} (the production path) makes of {@link #worstRecording()}, with the longest path. */
    private static Map<String, Object> entry(Recording recording, boolean withStatistics) {
        Map<String, Object> entry = Summary.of(longest(1024), recording);
        if (withStatistics) {
            withStatistics(entry);
        }
        return entry;
    }

    private static Map<String, Object> worst(boolean withStatistics) {
        Recording recording = worstRecording();
        List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 0; i < InputSequenceModule.MAX_SEQUENCES; i++) {
            entries.add(entry(recording, withStatistics));
        }
        Map<String, Object> document = Summary.document(Integer.MAX_VALUE, entries);
        document.put("thresholds", withStatistics ? thresholds() : null);
        return document;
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

    private static void assertBelowTheLimits(Map<String, Object> document) {
        RunResultSink sink = new RunResultSink(InputSequenceModule.ID);

        sink.put(InputSequenceModule.SUMMARY_SCHEMA, document);

        String json = sink.result().orElseThrow().json();
        JsonNode tree = JSON.readTree(json);
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        // the figures are printed so that a change of a bound shows what moved
        System.out.println("InputSequenceResultSizeTest: " + bytes + " bytes, " + (values(tree) - 1) + " values, depth " + depth(tree));
        assertTrue(bytes < LIMIT_BYTES, bytes + " bytes");
        assertTrue(values(tree) - 1 < LIMIT_VALUES, (values(tree) - 1) + " values");
        assertTrue(depth(tree) <= LIMIT_DEPTH, "depth " + depth(tree));
        assertEquals(6, tree.get("sequences").size());
    }

    @Test
    void givenTheWorstDocumentOfB11WithEveryStatistic_whenStored_thenItIsBelowTheThreeLimitsOfTheChannel() {
        assertBelowTheLimits(worst(true));
    }

    @Test
    void givenTheWorstDocumentOfB10WithTheStatisticsNull_whenStored_thenItIsBelowTheThreeLimitsOfTheChannel() {
        assertBelowTheLimits(worst(false));
    }

    @Test
    void givenTheWorstCase_whenMeasured_thenItIsALargeDocumentAndNotAnEasyOne() {
        RunResultSink sink = new RunResultSink(InputSequenceModule.ID);
        sink.put(InputSequenceModule.SUMMARY_SCHEMA, worst(true));

        int bytes = sink.result().orElseThrow().json().getBytes(StandardCharsets.UTF_8).length;

        assertTrue(bytes > 40_000, "the worst case must really be large, it is " + bytes + " bytes");
    }
}
