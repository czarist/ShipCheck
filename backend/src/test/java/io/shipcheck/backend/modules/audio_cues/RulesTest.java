package io.shipcheck.backend.modules.audio_cues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.audio_cues.Rules.Analysis;
import io.shipcheck.backend.modules.audio_cues.Rules.CueStat;
import io.shipcheck.backend.modules.audio_cues.Rules.Finding;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The rules AC4 to AC7 of docs/audio-cues.md (section 4) at their edges: the window (symmetric and inclusive), the sector
 * distance, the evidence minimums, the share of {@code maxUncoveredPermille} in exact arithmetic, the severity levels, the
 * counts of the three classes and the statistics of the result. Every log is written as text and read by the real reader.
 */
@Tag("unit")
class RulesTest {

    private static final String H = "\"format\":\"shipcheck.audio-cues\",\"formatVersion\":1";
    private static final Thresholds DEFAULTS = Thresholds.defaults();

    private static String cue(String id, String extra) {
        return "{\"id\":\"" + id + "\",\"role\":\"gameplay\",\"alternatives\":[\"v\"]" + extra + "}";
    }

    private static AudioLog log(String cues, String visuals, String audio, String visual) {
        String text = "{" + H + ",\"cues\":[" + cues + "],\"visuals\":[" + visuals + "],\"audioEvents\":[" + audio
                + "],\"visualEvents\":[" + visual + "]}";
        return SampleAudioLogsTest.parsed(text.getBytes(StandardCharsets.UTF_8));
    }

    private static Analysis analyze(AudioLog log, Thresholds thresholds) throws InterruptedException {
        return Rules.analyze(log, Model.of(log), thresholds, () -> false);
    }

    private static Analysis analyze(String cues, String visuals, String audio, String visual) throws InterruptedException {
        return analyze(log(cues, visuals, audio, visual), DEFAULTS);
    }

    private static List<String> codes(Analysis analysis) {
        return analysis.findings().stream().map(Finding::code).toList();
    }

    private static CueStat stat(Analysis analysis, int cue) {
        return analysis.stats().get(cue);
    }

    /** n audio events of cue 0 (direction 0 unless {@code direction} is given), one microsecond-second apart. */
    private static String audio(int n, int direction) {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            rows.add("[" + (10_000_000L + i * 1_000_000L) + ",0," + direction + "]");
        }
        return String.join(",", rows);
    }

    // ---- the window ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({
        "0, covered", "199999, covered", "200000, covered", "200001, missed",
        "-199999, covered", "-200000, covered", "-200001, missed",
    })
    void givenAVisualAtAnOffset_whenClassed_thenTheWindowIsSymmetricAndInclusive(long offset, String expected) throws Exception {
        Analysis analysis = analyze(cue("a", ""), "\"v\"", "[10000000,0,0]", "[" + (10_000_000L + offset) + ",0,0]");

        CueStat stat = stat(analysis, 0);
        assertEquals(expected.equals("covered") ? 1 : 0, stat.covered(), expected + " at " + offset);
        assertEquals(expected.equals("missed") ? 1 : 0, stat.missed(), expected + " at " + offset);
    }

    @Test
    void givenACueWithItsOwnWindow_whenClassed_thenItWinsOverTheProperty() throws Exception {
        String cues = cue("a", ",\"windowMs\":500");
        AudioLog log = log(cues, "\"v\"", "[10000000,0,0]", "[10500000,0,0]");

        assertEquals(1, stat(analyze(log, new Thresholds(100, 0)), 0).covered());
        assertEquals(500, stat(analyze(log, new Thresholds(100, 0)), 0).windowMs());
        AudioLog plain = log(cue("a", ""), "\"v\"", "[10000000,0,0]", "[10500000,0,0]");
        CueStat property = stat(analyze(plain, new Thresholds(499, 0)), 0);
        assertEquals(1, property.missed());
        assertEquals(499, property.windowMs());
        assertEquals(1, stat(analyze(plain, new Thresholds(500, 0)), 0).covered());
    }

    @Test
    void givenOneVisualEvent_whenSeveralSoundsAreInItsWindow_thenItCoversThemAll() throws Exception {
        Analysis analysis = analyze(cue("a", ""), "\"v\"", "[10000000,0,0],[10050000,0,0],[10100000,0,0]", "[10000000,0,0]");

        assertEquals(3, stat(analysis, 0).covered());
        assertEquals(List.of(), codes(analysis));
    }

    @Test
    void givenTwoAlternatives_whenEitherIsInTime_thenTheOccurrenceIsCoveredAndOnlyTheDeclaredOnesCount() throws Exception {
        String cues = "{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"v\",\"w\"]}";
        Analysis analysis = analyze(cues + "," + cue("b", ""), "\"v\",\"w\",\"x\"", "[10000000,0,0],[20000000,1,0]",
                "[10000000,1,0],[20000000,2,0]");

        assertEquals(1, stat(analysis, 0).covered());
        assertEquals(1, stat(analysis, 1).missed());
    }

    // ---- direction ---------------------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"3, 3, covered", "3, 4, covered", "3, 2, covered", "3, 5, lost", "3, 1, lost", "3, 0, lost",
        "8, 1, covered", "1, 8, covered", "1, 7, lost", "5, 1, lost", "7, 1, lost", "7, 8, covered"})
    void givenADirectionalCue_whenTheVisualHasADirection_thenItIsCoveredWithinOneSector(int audio, int visual, String expected)
            throws Exception {
        Analysis analysis = analyze(
                cue("a", ",\"directional\":true"), "\"v\"", "[10000000," + 0 + "," + audio + "]", "[10000000,0," + visual + "]");

        CueStat stat = stat(analysis, 0);
        assertEquals(expected.equals("covered") ? 1 : 0, stat.covered(), expected);
        assertEquals(expected.equals("lost") ? 1 : 0, stat.directionLost(), expected);
        assertEquals(0, stat.missed());
    }

    @Test
    void givenACueThatIsNotDirectional_whenTheVisualHasAnyDirection_thenItIsCovered() throws Exception {
        Analysis analysis = analyze(cue("a", ""), "\"v\"", "[10000000,0,0]", "[10000000,0,5]");

        assertEquals(1, stat(analysis, 0).covered());
        assertEquals(0, stat(analysis, 0).directionLost());
    }

    @Test
    void givenADirectionalCueWithATimeAndADirectionOnDifferentEvents_whenClassed_thenItIsLost() throws Exception {
        // one visual in time with the wrong direction, one with the right direction outside the window
        Analysis analysis = analyze(cue("a", ",\"directional\":true"), "\"v\"", "[10000000,0,3]", "[10000000,0,7],[10300000,0,3]");

        assertEquals(1, stat(analysis, 0).directionLost());
    }

    @Test
    void givenADirectionalCueWithTwoAlternatives_whenTheSecondSaysWhere_thenItIsCovered() throws Exception {
        String cues = "{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"v\",\"w\"],\"directional\":true}";

        Analysis analysis = analyze(cues, "\"v\",\"w\"", "[10000000,0,3]", "[10000000,0,0],[10010000,1,3]");

        assertEquals(1, stat(analysis, 0).covered());
    }

    // ---- never covered, sometimes missed -----------------------------------------------------------------------

    @Test
    void givenOneOccurrenceWithNoVisual_whenJudged_thenItIsNeverCoveredWithItsFirstOccurrence() throws Exception {
        Analysis analysis = analyze(cue("a", ""), "\"v\"", "[12000000,0,0]", "");

        assertEquals(List.of(Rules.NEVER_COVERED), codes(analysis));
        Finding finding = analysis.findings().get(0);
        assertEquals(Severity.HIGH, finding.severity());
        assertEquals(
                Map.of("cueId", "a", "windowMs", 200L, "occurrences", 1L, "firstOccurrenceIndex", 0L, "firstOccurrenceMs", 0L),
                finding.params());
    }

    @Test
    void givenEveryOccurrenceMissed_whenJudged_thenItIsNeverCoveredAndNotSometimesMissed() throws Exception {
        Analysis analysis = analyze(cue("a", ""), "\"v\"", audio(5, 0), "");

        assertEquals(List.of(Rules.NEVER_COVERED), codes(analysis));
        assertEquals(5L, analysis.findings().get(0).params().get("occurrences"));
    }

    @ParameterizedTest
    @CsvSource({
        // n, missed, expected severity ("-" for no finding)
        "1, 1, high",   // never covered
        "2, 2, high",   // never covered
        "2, 1, -",      // under the evidence of 3
        "3, 0, -",
        "3, 1, medium",
        "3, 2, high",   // 2 * 2 > 3
        "4, 2, medium", // 2 * 2 is not over 4
        "4, 3, high",
        "5, 2, medium",
        "5, 3, high",
    })
    void givenCounts_whenJudged_thenTheEvidenceAndTheSeverityAreExact(int n, int missed, String expected) throws Exception {
        // the first `missed` occurrences have no visual, the others have one at the same time
        List<String> visual = new ArrayList<>();
        for (int i = missed; i < n; i++) {
            visual.add("[" + (10_000_000L + i * 1_000_000L) + ",0,0]");
        }
        Analysis analysis = analyze(cue("a", ""), "\"v\"", audio(n, 0), String.join(",", visual));

        if (expected.equals("-")) {
            assertEquals(List.of(), codes(analysis));
        } else {
            Finding finding = analysis.findings().get(0);
            assertEquals(Severity.valueOf(expected.toUpperCase()), finding.severity(), n + " " + missed);
            assertEquals(missed == n ? Rules.NEVER_COVERED : Rules.SOMETIMES_MISSED, finding.code());
        }
        assertEquals(missed, stat(analysis, 0).missed());
        assertEquals(n - missed, stat(analysis, 0).covered());
    }

    @ParameterizedTest
    @CsvSource({"0, true", "249, true", "250, false", "251, false", "999, false"})
    void givenAShareOfFourOccurrencesWithOneMissed_whenTheAllowedShareIsRaised_thenTheComparisonIsExact(
            int permille, boolean finding) throws Exception {
        // missed * 1000 = 1000 > permille * 4 when permille < 250
        AudioLog log = log(cue("a", ""), "\"v\"", audio(4, 0), "[11000000,0,0],[12000000,0,0],[13000000,0,0]");

        Analysis analysis = analyze(log, new Thresholds(200, permille));

        assertEquals(finding ? List.of(Rules.SOMETIMES_MISSED) : List.of(), codes(analysis), "permille " + permille);
        if (finding) {
            assertEquals((long) permille, analysis.findings().get(0).params().get("maxUncoveredPermille"));
        }
    }

    @Test
    void givenAllowedShareOfNinetyNineNinePermille_whenEveryOccurrenceIsMissed_thenItIsStillNeverCovered() throws Exception {
        Analysis analysis = analyze(log(cue("a", ""), "\"v\"", audio(3, 0), ""), new Thresholds(200, 999));

        assertEquals(List.of(Rules.NEVER_COVERED), codes(analysis));
    }

    // ---- direction lost ------------------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"2, 1, -", "3, 1, medium", "3, 2, high", "4, 2, medium", "4, 3, high", "3, 0, -"})
    void givenDirectionalOccurrences_whenSomeLoseTheirDirection_thenEvidenceAndSeverityAreExact(int n, int lost, String expected)
            throws Exception {
        List<String> visual = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            visual.add("[" + (10_000_000L + i * 1_000_000L) + ",0," + (i < lost ? 0 : 1) + "]");
        }
        Analysis analysis = analyze(cue("a", ",\"directional\":true"), "\"v\"", audio(n, 1), String.join(",", visual));

        if (expected.equals("-")) {
            assertEquals(List.of(), codes(analysis));
        } else {
            assertEquals(List.of(Rules.DIRECTION_LOST), codes(analysis));
            Finding finding = analysis.findings().get(0);
            assertEquals(Severity.valueOf(expected.toUpperCase()), finding.severity());
            assertEquals((long) lost, finding.params().get("directionLost"));
            assertEquals(0L, finding.params().get("firstOccurrenceIndex"));
        }
        assertEquals(lost, stat(analysis, 0).directionLost());
    }

    @Test
    void givenADirectionalCueWithMissesAndLostDirections_whenJudged_thenItHasBothFindingsEachWithItsFirstOccurrence() throws Exception {
        // occurrences 0..3: lost, covered, missed, missed
        Analysis analysis = analyze(
                cue("a", ",\"directional\":true"), "\"v\"", audio(4, 2), "[10000000,0,0],[11000000,0,2]");

        assertEquals(List.of(Rules.SOMETIMES_MISSED, Rules.DIRECTION_LOST), codes(analysis));
        assertEquals(2L, analysis.findings().get(0).params().get("firstOccurrenceIndex"));
        assertEquals(0L, analysis.findings().get(1).params().get("firstOccurrenceIndex"));
        assertEquals(Severity.MEDIUM, analysis.findings().get(1).severity());
        assertEquals(Severity.MEDIUM, analysis.findings().get(0).severity());
        assertEquals(List.of(0L, 2L, 3L).size(), stat(analysis, 0).uncoveredMs().size());
    }

    @Test
    void givenACueThatIsNotDirectional_whenItIsMissedOften_thenThereIsNoDirectionFinding() throws Exception {
        Analysis analysis = analyze(cue("a", ""), "\"v\"", audio(4, 0), "[10000000,0,0]");

        assertFalse(codes(analysis).contains(Rules.DIRECTION_LOST));
    }

    // ---- no alternative, not exercised ---------------------------------------------------------------------------

    @Test
    void givenAGameplayCueWithNoAlternative_whenJudged_thenThereIsOneHighFindingWithItsOccurrences() throws Exception {
        String cues = "{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[]}," + cue("b", "");

        Analysis analysis = analyze(cues, "\"v\"", "[10000000,0,0],[11000000,0,0],[12000000,1,0]", "[12000000,0,0]");

        assertEquals(List.of(Rules.WITHOUT_ALTERNATIVE), codes(analysis));
        assertEquals(Map.of("cueId", "a", "occurrences", 2L), analysis.findings().get(0).params());
        assertEquals(Severity.HIGH, analysis.findings().get(0).severity());
        assertEquals(2, stat(analysis, 0).missed());
        assertEquals(0, stat(analysis, 0).covered());
        assertEquals(1, stat(analysis, 1).covered());
    }

    @Test
    void givenACueWithNoAlternativeAndNoOccurrence_whenJudged_thenItHasTheOneFindingWithZeroOccurrences() throws Exception {
        String cues = "{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[]}," + cue("b", "");

        Analysis analysis = analyze(cues, "\"v\"", "[10000000,1,0]", "[10000000,0,0]");

        assertEquals(List.of(Rules.WITHOUT_ALTERNATIVE), codes(analysis));
        assertEquals(Map.of("cueId", "a", "occurrences", 0L), analysis.findings().get(0).params());
    }

    @Test
    void givenACueWithAnAlternativeThatNeverPlays_whenJudged_thenItIsNotExercisedWithJustItsId() throws Exception {
        Analysis analysis = analyze(cue("a", "") + "," + cue("b", ""), "\"v\"", "[10000000,1,0]", "[10000000,0,0]");

        assertEquals(List.of(Rules.NOT_EXERCISED), codes(analysis));
        Finding finding = analysis.findings().get(0);
        assertEquals(Severity.LOW, finding.severity());
        assertEquals(Map.of("cueId", "a"), finding.params());
    }

    @Test
    void givenAFlavorCue_whenItPlaysWithNothingAround_thenItIsNeverJudged() throws Exception {
        String cues = "{\"id\":\"a\",\"role\":\"flavor\",\"alternatives\":[]},{\"id\":\"b\",\"role\":\"flavor\",\"alternatives\":[\"v\"]},"
                + cue("c", "");

        Analysis analysis = analyze(cues, "\"v\"", "[10000000,0,0],[11000000,2,0]", "[11000000,0,0]");

        assertEquals(List.of(), codes(analysis));
        assertEquals(List.of(2), List.copyOf(analysis.stats().keySet()));
        assertEquals(1, analysis.audio()[0] + analysis.audio()[15] - 1, "the flavor event is in the timeline");
    }

    // ---- statistics and timeline -----------------------------------------------------------------------------------

    @Test
    void givenMoreThanEightUncoveredOccurrences_whenCounted_thenOnlyTheFirstEightTimesAreListedInTimeOrder() throws Exception {
        Analysis analysis = analyze(cue("a", ""), "\"v\"", audio(12, 0), "[10000000,0,0]");

        CueStat stat = stat(analysis, 0);
        assertEquals(11, stat.missed());
        assertEquals(List.of(1000L, 2000L, 3000L, 4000L, 5000L, 6000L, 7000L, 8000L), stat.uncoveredMs());
    }

    @Test
    void givenAnUncoveredOccurrenceOfEveryClass_whenCounted_thenTheTimelineCountsThemInTheirSlots() throws Exception {
        // origin 10000000 (the first audio event), duration 15000 ms: 1000 ms is slot 1, 15000 ms is slot 15
        Analysis analysis = analyze(
                cue("a", ",\"directional\":true"), "\"v\"", "[10000000,0,1],[11000000,0,1],[25000000,0,1]", "[11000000,0,5]");

        assertEquals(1, analysis.audio()[0]);
        assertEquals(1, analysis.audio()[1]);
        assertEquals(1, analysis.audio()[15]);
        long uncovered = 0;
        for (long slot : analysis.uncovered()) {
            uncovered += slot;
        }
        assertEquals(3, uncovered);
        assertEquals(1, analysis.uncovered()[0]);
        assertEquals(1, analysis.uncovered()[1]);
        assertEquals(1, analysis.uncovered()[15]);
    }

    @ParameterizedTest
    @CsvSource({"0, 0, 0", "0, 58000, 0", "3624, 58000, 0", "3625, 58000, 1", "55000, 58000, 15", "58000, 58000, 15",
        "57999, 58000, 15", "7249, 58000, 1", "7250, 58000, 2", "5, 0, 0"})
    void givenAMillisecondAndADuration_whenSlotted_thenItIsTheFlooredSixteenth(long x, long duration, int slot) {
        assertEquals(slot, Rules.slot(x, duration));
    }

    @Test
    void givenALogWithOneEvent_whenAnalyzed_thenTheDurationIsZeroAndTheEventIsInSlotZero() throws Exception {
        Analysis analysis = analyze(cue("a", ""), "\"v\"", "[10000000,0,0]", "");

        assertEquals(1, analysis.audio()[0]);
        assertEquals(1, analysis.uncovered()[0]);
    }

    @Test
    void givenTheSamples_whenAnalyzed_thenTheStatisticsAreTheOnesOfSections83And84() throws Exception {
        AudioLog complete = SampleAudioLogsTest.parsed(SampleAudioLogs.complete());
        Analysis analysis = analyze(complete, DEFAULTS);

        assertEquals(List.of(), codes(analysis));
        assertEquals(4, stat(analysis, 0).covered());
        assertEquals(500, stat(analysis, 2).windowMs());
        assertEquals(List.of(1L, 0L, 1L, 0L, 1L, 2L, 0L, 1L, 1L, 1L, 1L, 1L, 0L, 1L, 1L, 1L), boxed(analysis.audio()));

        AudioLog broken = SampleAudioLogsTest.parsed(SampleAudioLogs.broken());
        Analysis brokenAnalysis = analyze(broken, DEFAULTS);

        assertEquals(6, brokenAnalysis.findings().size());
        assertEquals(List.of(0L, 0L, 0L, 1L, 0L, 1L, 1L, 0L, 1L, 1L, 0L, 2L, 1L, 0L, 0L, 2L), boxed(brokenAnalysis.uncovered()));
        assertEquals(List.of(20000L, 30000L, 40000L), stat(brokenAnalysis, 0).uncoveredMs());
        assertEquals(java.util.Set.of("enemy_footstep_near", "objective_complete", "timer_expired", "low_health_beep", "boss_roar"),
                brokenAnalysis.flagged());
    }

    private static List<Long> boxed(long[] values) {
        List<Long> list = new ArrayList<>();
        for (long value : values) {
            list.add(value);
        }
        return list;
    }

    // ---- determinism -------------------------------------------------------------------------------------------

    private static String signature(Analysis analysis) {
        return analysis.findings() + "|" + analysis.stats() + "|" + java.util.Arrays.toString(analysis.audio()) + "|"
                + java.util.Arrays.toString(analysis.uncovered());
    }

    @Test
    void givenTheBrokenSample_whenAnalyzedUnderOtherLocalesZonesAndThreads_thenTheResultIsTheSame() throws Exception {
        AudioLog log = SampleAudioLogsTest.parsed(SampleAudioLogs.broken());
        String baseline = signature(analyze(log, DEFAULTS));
        java.util.Locale locale = java.util.Locale.getDefault();
        java.util.TimeZone zone = java.util.TimeZone.getDefault();
        try {
            for (String tag : List.of("tr-TR", "ar-EG", "de-DE")) {
                java.util.Locale.setDefault(java.util.Locale.forLanguageTag(tag));
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Pacific/Kiritimati"));
                assertEquals(baseline, signature(analyze(log, DEFAULTS)), tag);
            }
        } finally {
            java.util.Locale.setDefault(locale);
            java.util.TimeZone.setDefault(zone);
        }
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Future<String>> runs = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                runs.add(pool.submit(() -> signature(analyze(log, DEFAULTS))));
            }
            for (java.util.concurrent.Future<String> run : runs) {
                assertEquals(baseline, run.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- the run -------------------------------------------------------------------------------------------------------

    @Test
    void givenARunThatWasAskedToStop_whenAnalyzed_thenTheRulesStopWithTheInterruption() {
        AudioLog log = log(cue("a", ""), "\"v\"", "[10000000,0,0]", "");

        assertThrows(InterruptedException.class, () -> Rules.analyze(log, Model.of(log), DEFAULTS, () -> true));
    }

    @Test
    void givenNothingToJudge_whenAskedForNone_thenThereIsNoFindingAndNoStatistic() {
        Analysis none = Rules.none();

        assertTrue(none.findings().isEmpty());
        assertTrue(none.stats().isEmpty());
        assertEquals(16, none.audio().length);
        assertEquals(16, none.uncovered().length);
    }
}
