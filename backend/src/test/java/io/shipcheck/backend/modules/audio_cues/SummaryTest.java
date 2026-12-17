package io.shipcheck.backend.modules.audio_cues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The result document of docs/audio-cues.md 5.2: the cap of twelve cues with the flagged ones first, empty and invalid entries. */
@Tag("unit")
class SummaryTest {

    private static AudioLog manyCues(int cues, String audio, String visual) {
        List<String> declared = new ArrayList<>();
        for (int i = 0; i < cues; i++) {
            declared.add("{\"id\":\"c" + i + "\",\"role\":\"gameplay\",\"alternatives\":[\"v\"]}");
        }
        String text = "{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":1,\"cues\":[" + String.join(",", declared)
                + "],\"visuals\":[\"v\"],\"audioEvents\":[" + audio + "],\"visualEvents\":[" + visual + "]}";
        return SampleAudioLogsTest.parsed(text.getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    @Test
    void givenMoreThanTwelveGameplayCues_whenSummarised_thenTheFlaggedOnesComeFirstAndTheRestIsCounted() throws Exception {
        // cue 14 and cue 13 have no occurrence in the log: they are not exercised, so they are flagged
        StringBuilder audio = new StringBuilder();
        for (int i = 0; i < 13; i++) {
            audio.append(i == 0 ? "" : ",").append("[").append(1_000_000 + i * 1_000_000).append(",").append(i).append(",0]");
        }
        StringBuilder visual = new StringBuilder();
        for (int i = 0; i < 13; i++) {
            visual.append(i == 0 ? "" : ",").append("[").append(1_000_000 + i * 1_000_000).append(",0,0]");
        }
        AudioLog log = manyCues(15, audio.toString(), visual.toString());
        Model model = Model.of(log);
        Rules.Analysis analysis = Rules.analyze(log, model, Thresholds.defaults(), () -> false);

        Map<String, Object> entry = Summary.of("a.audio-cues.json", log, model, analysis);

        List<Map<String, Object>> cues = (List<Map<String, Object>>) entry.get("cues");
        assertEquals(12, cues.size());
        assertEquals("c13", cues.get(0).get("id"));
        assertEquals("c14", cues.get(1).get("id"));
        assertEquals("c0", cues.get(2).get("id"));
        assertEquals("c9", cues.get(11).get("id"));
        assertEquals(3L, entry.get("cuesOmitted"));
        assertEquals(15L, entry.get("declaredCues"));
    }

    @Test
    void givenALogWithNoAudioEvent_whenSummarised_thenItIsEmptyWithNoTimelineAndNoCue() throws Exception {
        AudioLog log = manyCues(2, "", "[1000,0,0]");
        Model model = Model.of(log);

        Map<String, Object> entry = Summary.of("a.audio-cues.json", log, model, Rules.none());

        assertEquals("empty", entry.get("state"));
        assertNull(entry.get("timeline"));
        assertEquals(List.of(), entry.get("cues"));
        assertEquals(0L, entry.get("durationMs"));
    }

    @Test
    void givenAnInvalidLog_whenSummarised_thenItIsTheEntryOfSection52() {
        Map<String, Object> entry = Summary.invalid("x.audio-cues.json");

        assertEquals("invalid", entry.get("state"));
        assertNull(entry.get("log"));
        assertNull(entry.get("timeline"));
        assertEquals(List.of(), entry.get("cues"));
        assertTrue(entry.keySet().containsAll(List.of("declaredCues", "declaredVisuals", "audioEvents", "visualEvents", "cuesOmitted")));
    }

    @Test
    void givenMicroseconds_whenRoundedToMilliseconds_thenItIsHalfUp() {
        assertEquals(0, Summary.milliseconds(499));
        assertEquals(1, Summary.milliseconds(500));
        assertEquals(2, Summary.milliseconds(1_500));
    }
}
