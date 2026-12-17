package io.shipcheck.backend.modules.audio_cues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.modules.audio_cues.AudioLog.AudioEvents;
import io.shipcheck.backend.modules.audio_cues.AudioLog.Cue;
import io.shipcheck.backend.modules.audio_cues.AudioLog.VisualEvents;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Rule AC3 of docs/audio-cues.md (2.7, 2.8, 4.2): the origin, the span, the counts, the sector distance and the index. */
@Tag("unit")
class ModelTest {

    private static AudioLog log(List<Cue> cues, int visuals, long[][] audio, long[][] visual) {
        AudioEvents sounds = new AudioEvents();
        sounds.allocate(audio.length);
        for (long[] row : audio) {
            sounds.add(row[0], (int) row[1], (int) row[2]);
        }
        VisualEvents shown = new VisualEvents();
        shown.allocate(visual.length);
        for (long[] row : visual) {
            shown.add(row[0], (int) row[1], (int) row[2]);
        }
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < visuals; i++) {
            ids.add("v" + i);
        }
        return new AudioLog(null, null, null, cues, ids, sounds, shown);
    }

    private static Cue cue(String id, boolean gameplay) {
        return new Cue(id, gameplay, false, 0, new int[0]);
    }

    private static Model sample() {
        return Model.of(SampleAudioLogsTest.parsed(SampleAudioLogs.broken()));
    }

    // ---- origin, span, counts ------------------------------------------------------------------------------

    @Test
    void givenTheBrokenSample_whenModelled_thenTheOriginSpanAndCountsAreTheOnesOfSection84() {
        Model model = sample();

        assertEquals(5_000_000L, model.originUs());
        assertEquals(58_000_000L, model.spanUs());
        assertEquals(4, model.flavorOccurrences());
        assertEquals(6, model.occurrences(0));
        assertEquals(3, model.occurrences(1));
        assertEquals(2, model.occurrences(2));
        assertEquals(1, model.occurrences(3));
        assertEquals(4, model.occurrences(4));
        assertEquals(4, model.occurrences(5));
        assertEquals(0, model.occurrences(6));
        assertEquals(20_000, model.milliseconds(5_000_000L + 20_000_000L) );
    }

    @Test
    void givenAVisualEventBeforeTheFirstSound_whenModelled_thenTheOriginIsTheEarlierOfTheTwo() {
        Model model = Model.of(log(List.of(cue("a", true)), 1, new long[][] {{5_000_000, 0, 0}}, new long[][] {{4_000_000, 0, 0}, {7_000_000, 0, 0}}));

        assertEquals(4_000_000, model.originUs());
        assertEquals(3_000_000, model.spanUs());
    }

    @Test
    void givenNoVisualEvent_whenModelled_thenTheOriginIsTheFirstSound() {
        Model model = Model.of(log(List.of(cue("a", true)), 0, new long[][] {{5_000_000, 0, 0}, {6_000_000, 0, 0}}, new long[0][]));

        assertEquals(5_000_000, model.originUs());
        assertEquals(1_000_000, model.spanUs());
    }

    @Test
    void givenNoSound_whenModelled_thenTheSpanIsZeroWhateverTheVisuals() {
        Model model = Model.of(log(List.of(cue("a", true)), 1, new long[0][], new long[][] {{4_000_000, 0, 0}, {7_000_000, 0, 0}}));

        assertEquals(0, model.originUs());
        assertEquals(0, model.spanUs());
        assertEquals(0, model.occurrences(0));
    }

    @Test
    void givenTimesInMicroseconds_whenConverted_thenTheyAreWholeMillisecondsRoundedHalfUp() {
        assertEquals(0, Summary.milliseconds(499));
        assertEquals(1, Summary.milliseconds(500));
        assertEquals(2, Summary.milliseconds(1_500));
        assertEquals(58_000, Summary.milliseconds(58_000_000));
    }

    // ---- the sector distance -------------------------------------------------------------------------------

    @Test
    void givenAllSixtyFourPairsOfDirections_whenMeasured_thenTheDistanceIsTheCircularOneFromZeroToFour() {
        for (int a = 1; a <= 8; a++) {
            for (int b = 1; b <= 8; b++) {
                int linear = Math.abs(a - b);
                int expected = Math.min(linear, 8 - linear);

                assertEquals(expected, Model.sectorDistance(a, b), a + "," + b);
                assertEquals(Model.sectorDistance(b, a), Model.sectorDistance(a, b));
            }
        }
        assertEquals(1, Model.sectorDistance(1, 8));
        assertEquals(2, Model.sectorDistance(7, 1));
        assertEquals(4, Model.sectorDistance(3, 7));
    }

    // ---- the window ----------------------------------------------------------------------------------------

    @Test
    void givenTheEdgesOfTheWindow_whenAsked_thenExactlyTheWindowIsCoveredAndOneMicrosecondMoreIsNot() {
        Model model = Model.of(log(List.of(cue("a", true)), 1, new long[][] {{0, 0, 0}}, new long[][] {{1_000_000, 0, 0}}));

        assertTrue(model.visualInTime(0, 800_000, 200_000), "exactly at the edge, after the sound");
        assertFalse(model.visualInTime(0, 799_999, 200_000), "one microsecond further");
        assertTrue(model.visualInTime(0, 1_200_000, 200_000), "exactly at the edge, before the sound");
        assertFalse(model.visualInTime(0, 1_200_001, 200_000), "one microsecond further");
    }

    @Test
    void givenAVisualWithNoEvent_whenAsked_thenNothingIsInTime() {
        Model model = Model.of(log(List.of(cue("a", true)), 2, new long[][] {{0, 0, 0}}, new long[][] {{0, 1, 0}}));

        assertFalse(model.visualInTime(0, 0, 10_000_000));
        assertFalse(model.visualConveys(0, 0, 10_000_000, 1));
        assertTrue(model.visualInTime(1, 0, 0));
    }

    @Test
    void givenVisualEventsAtTheLargestTimes_whenAsked_thenTheArithmeticStaysInRange() {
        long top = 9_007_199_254_740_991L;
        Model model = Model.of(log(List.of(cue("a", true)), 1, new long[][] {{top, 0, 0}}, new long[][] {{top - 10_000_000, 0, 0}, {top, 0, 8}}));

        assertTrue(model.visualInTime(0, top, 10_000_000));
        assertTrue(model.visualInTime(0, top - 10_000_000, 10_000_000));
        assertTrue(model.visualConveys(0, top, 10_000_000, 1));
        assertFalse(model.visualInTime(0, 0, 10_000_000));
    }

    @Test
    void givenDirectionsAroundTheCircle_whenAsked_thenTheSameAndTheNextSectorConveyAndTheOneAfterDoesNot() {
        for (int d = 1; d <= 8; d++) {
            for (int shown = 1; shown <= 8; shown++) {
                Model model = Model.of(log(List.of(cue("a", true)), 1, new long[][] {{0, 0, d}}, new long[][] {{0, 0, shown}}));

                assertEquals(Model.sectorDistance(d, shown) <= 1, model.visualConveys(0, 0, 0, d), d + " against " + shown);
            }
        }
    }

    @Test
    void givenAVisualWithoutDirection_whenAsked_thenItIsInTimeAndConveysNothing() {
        Model model = Model.of(log(List.of(cue("a", true)), 1, new long[][] {{0, 0, 3}}, new long[][] {{50_000, 0, 0}}));

        assertTrue(model.visualInTime(0, 0, 200_000));
        for (int d = 1; d <= 8; d++) {
            assertFalse(model.visualConveys(0, 0, 200_000, d));
        }
    }

    // ---- the index against a scan --------------------------------------------------------------------------

    @Test
    void givenRandomLogsWithAFixedSeed_whenTheIndexIsAsked_thenItAgreesWithABruteForceScan() {
        Random random = new Random(20261217L);
        for (int round = 0; round < 40; round++) {
            int visuals = 1 + random.nextInt(4);
            int events = random.nextInt(60);
            long[][] shown = new long[events][];
            long t = 0;
            for (int i = 0; i < events; i++) {
                t += random.nextInt(6) * 40_000L;
                shown[i] = new long[] {t, random.nextInt(visuals), random.nextInt(9)};
            }
            Model model = Model.of(log(List.of(cue("a", true)), visuals, new long[0][], shown));
            for (int ask = 0; ask < 200; ask++) {
                int v = random.nextInt(visuals);
                long at = random.nextInt((int) (t / 1000 + 400_000)) * 1000L - 100_000;
                long window = 1 + random.nextInt(500_000);
                int d = 1 + random.nextInt(8);
                boolean inTime = false;
                boolean conveys = false;
                for (long[] row : shown) {
                    if (row[1] == v && Math.abs(row[0] - at) <= window) {
                        inTime = true;
                        conveys |= row[2] >= 1 && Model.sectorDistance(d, (int) row[2]) <= 1;
                    }
                }

                assertEquals(inTime, model.visualInTime(v, at, window), "round " + round + " ask " + ask);
                assertEquals(conveys, model.visualConveys(v, at, window, d), "round " + round + " ask " + ask);
            }
        }
    }

    @Test
    void givenTheReaderAndTheModel_whenARealLogIsModelled_thenTheLogOfTheModelIsTheLogRead() {
        AudioLog read = SampleAudioLogsTest.parsed(SampleAudioLogs.complete());

        assertEquals(read, Model.of(read).log());
        assertEquals(13, read.audio().size);
        assertEquals(11, read.visual().size);
        assertTrue(new String(SampleAudioLogs.complete(), StandardCharsets.UTF_8).startsWith("{\n"));
    }
}
