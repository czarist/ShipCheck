package io.shipcheck.backend.modules.audio_cues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunResultSink;
import io.shipcheck.backend.modules.audio_cues.AudioLog.AudioEvents;
import io.shipcheck.backend.modules.audio_cues.AudioLog.Cue;
import io.shipcheck.backend.modules.audio_cues.AudioLog.VisualEvents;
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
 * The worst case of the result document (docs/audio-cues.md 5.2), computed and not hard-coded: six entries with the longest
 * paths and labels of four-byte characters, the largest log that the reader accepts (64 cues, 64 visuals, 100000 audio and
 * 150000 visual events), serialised as the sink does. A1 writes the file-level members; the second test fills every member
 * that the rules of B21 will fill with its widest value, so that a later change of a cap or a member fails here and not in a
 * run. Both must stay below the three limits of the channel.
 */
@Tag("unit")
class AudioCuesResultSizeTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int LIMIT_BYTES = 64 * 1024;
    private static final int LIMIT_VALUES = 10_000;
    private static final int LIMIT_DEPTH = 8;

    private static String longest(int codePoints) {
        return new String(Character.toChars(0x1D11E)).repeat(codePoints);
    }

    /** The largest log the reader accepts: 64 gameplay cues of 40 characters, 64 visuals, the most events. */
    private static AudioLog worstLog() {
        List<Cue> cues = new ArrayList<>();
        List<String> visuals = new ArrayList<>();
        for (int i = 0; i < LogReader.MAX_CUES; i++) {
            cues.add(new Cue(("c" + "x".repeat(37) + String.format("%02d", i)).substring(0, 40), true, true, 10_000, new int[] {i % 64}));
            visuals.add("v" + i);
        }
        AudioEvents audio = new AudioEvents();
        audio.allocate(LogReader.MAX_AUDIO_EVENTS);
        for (int i = 0; i < LogReader.MAX_AUDIO_EVENTS; i++) {
            audio.add(1_000_000L + i * 16L, i % 64, 1 + i % 8);
        }
        VisualEvents visual = new VisualEvents();
        visual.allocate(LogReader.MAX_VISUAL_EVENTS);
        for (int i = 0; i < LogReader.MAX_VISUAL_EVENTS; i++) {
            visual.add(1_000_000L + i * 11L, i % 64, i % 9);
        }
        return new AudioLog(longest(120), longest(120), longest(120), cues, visuals, audio, visual);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> worst(boolean widest) {
        AudioLog log = worstLog();
        Model model = Model.of(log);
        Rules.Analysis analysis;
        try {
            analysis = Rules.analyze(log, model, Thresholds.defaults(), () -> false);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 0; i < AudioCuesModule.MAX_LOGS; i++) {
            Map<String, Object> entry = Summary.of(longest(1024), log, model, analysis);
            if (widest) {
                entry.put("durationMs", 9_007_199_254_740L);
                List<Long> sixteen = new ArrayList<>();
                for (int s = 0; s < 16; s++) {
                    sixteen.add(999_999L);
                }
                Map<String, Object> timeline = new LinkedHashMap<>();
                timeline.put("audio", sixteen);
                timeline.put("uncovered", sixteen);
                entry.put("timeline", timeline);
                for (Object described : (List<Object>) entry.get("cues")) {
                    Map<String, Object> cue = (Map<String, Object>) described;
                    cue.put("windowMs", 10_000L);
                    cue.put("covered", 999_999L);
                    cue.put("directionLost", 999_999L);
                    cue.put("missed", 999_999L);
                    List<Long> times = new ArrayList<>();
                    for (int t = 0; t < 8; t++) {
                        times.add(9_007_199_254_740L);
                    }
                    cue.put("uncoveredMs", times);
                }
            }
            entries.add(entry);
        }
        Map<String, Object> thresholds = null;
        if (widest) {
            thresholds = new LinkedHashMap<>();
            thresholds.put("windowMs", 10_000L);
            thresholds.put("maxUncoveredPermille", 1000L);
        }
        return Summary.document(Integer.MAX_VALUE, entries, thresholds);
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
        RunResultSink sink = new RunResultSink(AudioCuesModule.ID);

        sink.put(AudioCuesModule.SUMMARY_SCHEMA, document);

        String json = sink.result().orElseThrow().json();
        JsonNode tree = JSON.readTree(json);
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        System.out.println("AudioCuesResultSizeTest: " + bytes + " bytes, " + (values(tree) - 1) + " values, depth " + depth(tree));
        assertTrue(bytes < LIMIT_BYTES, bytes + " bytes");
        assertTrue(values(tree) - 1 < LIMIT_VALUES, (values(tree) - 1) + " values");
        assertTrue(depth(tree) <= LIMIT_DEPTH, "depth " + depth(tree));
        assertEquals(6, tree.get("logs").size());
        assertEquals(Summary.MAX_CUES, tree.get("logs").get(0).get("cues").size());
        assertEquals(LogReader.MAX_CUES - Summary.MAX_CUES, tree.get("logs").get(0).get("cuesOmitted").asInt());
        return bytes;
    }

    @Test
    void givenTheLargestLogTheReaderAccepts_whenSummarisedWithTheRealRules_thenItIsBelowTheThreeLimitsOfTheChannel() {
        assertBelowTheLimits(worst(false));
    }

    @Test
    void givenTheWorstDocumentWithEveryStatisticAtItsWidest_whenStored_thenItIsBelowTheThreeLimitsOfTheChannel() {
        int bytes = assertBelowTheLimits(worst(true));

        assertTrue(bytes > 40_000, "the worst case must really be large, it is " + bytes + " bytes");
    }
}
