package io.shipcheck.backend.modules.audio_cues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A log at the event caps is read, modelled and queried in linear time; a quadratic implementation would not finish in the
 * bound (the trap: every audio event of one directional cue and every visual event of one id inside one window).
 */
@Tag("unit")
class AudioCuesPerformanceTest {

    private static final String HEAD = "{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":1,"
            + "\"cues\":[{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"v\"],\"directional\":true}],\"visuals\":[\"v\"],";

    private static byte[] log(int audio, int visual, long step) {
        StringBuilder text = new StringBuilder(HEAD).append("\"audioEvents\":[");
        for (int i = 0; i < audio; i++) {
            text.append(i == 0 ? "" : ",").append("[").append(1000 + i * step).append(",0,").append(1 + i % 8).append("]");
        }
        text.append("],\"visualEvents\":[");
        for (int i = 0; i < visual; i++) {
            text.append(i == 0 ? "" : ",").append("[").append(1000 + i * step).append(",0,0]");
        }
        return text.append("]}").toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void givenAFileOfTheMostEventsAllowed_whenReadModelledAndQueried_thenItIsDoneWithinAGenerousBound() {
        byte[] bytes = log(LogReader.MAX_AUDIO_EVENTS, LogReader.MAX_VISUAL_EVENTS, 0);

        long[] counts = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            LogReader.Result result = LogReader.read(bytes);
            assertTrue(result.valid(), result.problems().toString());
            Model model = Model.of(result.log());
            long hits = 0;
            for (int i = 0; i < result.log().audio().size; i++) {
                long t = result.log().audio().time[i];
                if (model.visualInTime(0, t, 200_000)) {
                    hits++;
                }
                if (model.visualConveys(0, t, 200_000, 1 + i % 8)) {
                    hits++;
                }
            }
            return new long[] {model.occurrences(0), hits};
        });

        assertEquals(LogReader.MAX_AUDIO_EVENTS, counts[0]);
        assertEquals(LogReader.MAX_AUDIO_EVENTS, counts[1], "every audio event has a visual in the window, none of them says a direction");
    }

    @Test
    void givenTheQuadraticTrap_whenTheRulesRun_thenEveryOccurrenceIsClassedInBoundedTime() {
        // one directional cue, 100000 audio events and 150000 direction-0 visuals of one id, all inside one window
        byte[] bytes = log(LogReader.MAX_AUDIO_EVENTS, LogReader.MAX_VISUAL_EVENTS, 0);

        Rules.Analysis analysis = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            LogReader.Result result = LogReader.read(bytes);
            assertTrue(result.valid(), result.problems().toString());
            return Rules.analyze(result.log(), Model.of(result.log()), Thresholds.defaults(), () -> false);
        });

        Rules.CueStat stat = analysis.stats().get(0);
        assertEquals(LogReader.MAX_AUDIO_EVENTS, stat.occurrences());
        assertEquals(LogReader.MAX_AUDIO_EVENTS, stat.directionLost());
        assertEquals(0, stat.covered() + stat.missed());
        assertEquals(List.of(Rules.DIRECTION_LOST), analysis.findings().stream().map(Rules.Finding::code).toList());
    }

    @Test
    void givenOneHundredThousandIdenticalAudioEvents_whenRead_thenTheyAreAcceptedInBoundedTime() {
        byte[] bytes = log(LogReader.MAX_AUDIO_EVENTS, 0, 0);

        LogReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> LogReader.read(bytes));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(LogReader.MAX_AUDIO_EVENTS, result.log().audio().size);
    }

    @Test
    void givenMoreEventsThanTheCaps_whenRead_thenTheyAreRefusedInBoundedTime() {
        byte[] bytes = log(LogReader.MAX_AUDIO_EVENTS + 1, LogReader.MAX_VISUAL_EVENTS + 1, 1);

        LogReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> LogReader.read(bytes));

        assertEquals(List_of("too_many_items@/audioEvents", "too_many_items@/visualEvents"), problems(result));
    }

    private static java.util.List<String> List_of(String... values) {
        return java.util.List.of(values);
    }

    private static java.util.List<String> problems(LogReader.Result result) {
        return result.problems().stream().map(p -> p.problem().wire() + "@" + p.pointer()).toList();
    }
}
