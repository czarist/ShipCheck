package io.shipcheck.backend.modules.performance_budget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunFindingSink;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.support.ModuleTestKit;
import io.shipcheck.backend.support.ModuleTestKit.Outcome;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Rules PB4 to PB8, the windows of 4.2, the budget resolution of 3.2 and the statistics of 5.2 on small captures built
 * around the edge of each threshold (docs/performance-budget.md, section 9: "Windows and stretches", "Rules", "Budget
 * resolution").
 */
@Tag("unit")
class RulesTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String FILE = "a.perf-capture.json";
    private static final long MIB = 1_048_576L;

    /** A capture under construction: scenes, metrics, the budget text, markers and rows {@code [t, ft, drawCalls, memory]}. */
    private static final class Cap {
        String scenes = "[\"a\"]";
        String metrics = "";
        String budget = "";
        String markers = "";
        final List<long[]> rows = new ArrayList<>();

        Cap scenes(String json) {
            scenes = json;
            return this;
        }

        Cap budget(String json) {
            budget = ",\"budget\":" + json;
            return this;
        }

        Cap metrics(String json) {
            metrics = ",\"metrics\":" + json;
            return this;
        }

        Cap markers(String json) {
            markers = ",\"markers\":" + json;
            return this;
        }

        /** {@code count} frames of {@code ft} microseconds, back to back from the end of the last one. */
        Cap frames(int count, long ft) {
            return frames(count, ft, 0, 0);
        }

        Cap frames(int count, long ft, long drawCalls, long memory) {
            long t = rows.isEmpty() ? 0 : rows.get(rows.size() - 1)[0] + rows.get(rows.size() - 1)[1];
            for (int i = 0; i < count; i++) {
                rows.add(new long[] {t, ft, drawCalls, memory});
                t += ft;
            }
            return this;
        }

        Cap row(long t, long ft, long drawCalls, long memory) {
            rows.add(new long[] {t, ft, drawCalls, memory});
            return this;
        }

        byte[] bytes() {
            boolean draws = metrics.contains("drawCalls");
            boolean mem = metrics.contains("memoryBytes");
            StringBuilder out = new StringBuilder("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1,\"scenes\":")
                    .append(scenes)
                    .append(metrics)
                    .append(budget)
                    .append(markers)
                    .append(",\"frames\":[");
            boolean first = true;
            for (long[] row : rows) {
                out.append(first ? "" : ",").append('[').append(row[0]).append(',').append(row[1]);
                first = false;
                if (metrics.indexOf("drawCalls") >= 0 && metrics.indexOf("memoryBytes") >= 0
                        && metrics.indexOf("drawCalls") > metrics.indexOf("memoryBytes")) {
                    out.append(',').append(row[3]).append(',').append(row[2]);
                } else {
                    if (draws) {
                        out.append(',').append(row[2]);
                    }
                    if (mem) {
                        out.append(',').append(row[3]);
                    }
                }
                out.append(']');
            }
            return out.append("]}").toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    private static Outcome run(Cap cap) throws InterruptedException {
        return ModuleTestKit.run(new PerformanceBudgetModule(), Map.of(FILE, cap.bytes()));
    }

    private static Outcome run(Cap cap, Thresholds thresholds) throws InterruptedException {
        return ModuleTestKit.run(new PerformanceBudgetModule(thresholds), Map.of(FILE, cap.bytes()));
    }

    private static List<String> codes(Outcome outcome) {
        return outcome.findings().stream().map(RunFindingSink.Stored::code).toList();
    }

    private static RunFindingSink.Stored one(Outcome outcome, String code) {
        List<RunFindingSink.Stored> found = outcome.findings().stream().filter(f -> f.code().equals(code)).toList();
        assertEquals(1, found.size(), code + " in " + codes(outcome));
        return found.get(0);
    }

    private static boolean has(Outcome outcome, String code) {
        return codes(outcome).contains("performance_budget." + code);
    }

    private static JsonNode scene(Outcome outcome, int index) {
        return JSON.readTree(outcome.documentJson()).get("captures").get(0).get("scenes").get(index);
    }

    private static String budget(String entry) {
        return "{\"default\":" + entry + "}";
    }

    // ---- the window of 4.2 and the stretches of 4.3 ---------------------------------------------------------

    @Test
    void givenFramesThatAlternateTenAndFortyMilliseconds_whenJudgedAt45Fps_thenTheAverageOf40FpsIsFound() throws Exception {
        Cap cap = new Cap().budget(budget("{\"minFps\":45,\"sustainMs\":0}"));
        for (int i = 0; i < 100; i++) {
            cap.frames(1, i % 2 == 0 ? 10_000 : 40_000);
        }

        Outcome outcome = run(cap);

        RunFindingSink.Stored found = one(outcome, Rules.LOW_FPS_SUSTAINED);
        assertEquals(40L, found.params().get("lowestFps"));
        assertEquals(45L, found.params().get("minFps"));
        assertEquals(Severity.MEDIUM, found.severity());
    }

    @Test
    void givenASingleFreezeInsideA30FpsBudget_whenJudged_thenOnlyTheSpikeIsFoundNotLowFps() throws Exception {
        Cap cap = new Cap().frames(50, 20_000).frames(1, 150_000).frames(50, 20_000);

        Outcome outcome = run(cap);

        assertFalse(has(outcome, "low_fps_sustained"), codes(outcome).toString());
        assertTrue(has(outcome, "frame_spikes"));
    }

    @Test
    void givenLessThan500MillisecondsOfFrames_whenJudged_thenNoFrameHasAWindowAndNothingIsSlow() throws Exception {
        Cap cap = new Cap().budget(budget("{\"minFps\":1000,\"sustainMs\":0}")).frames(24, 20_000);

        Outcome outcome = run(cap);

        assertEquals(List.of(), codes(outcome));
        assertTrue(scene(outcome, 0).get("lowFps").isNull());
    }

    @Test
    void givenAnAverageExactlyAtTheBudget_whenJudged_thenEqualIsNotUnder() throws Exception {
        // 25 frames of 20000 are 500000 microseconds: 25000000 is not under 50 * 500000
        assertFalse(has(run(new Cap().budget(budget("{\"minFps\":50,\"sustainMs\":0}")).frames(100, 20_000)), "low_fps_sustained"));
        assertTrue(has(run(new Cap().budget(budget("{\"minFps\":51,\"sustainMs\":0}")).frames(100, 20_000)), "low_fps_sustained"));
    }

    @Test
    void givenAStretchOf320Milliseconds_whenSustainMsIsAtAndBelowIt_thenOnlyMoreThanTheLimitCounts() throws Exception {
        // twenty frames of 40000: the window falls under 30 FPS at the thirteenth frame and the stretch is 8 frames
        Cap at = new Cap().budget(budget("{\"minFps\":30,\"sustainMs\":320}")).frames(20, 40_000);
        Cap below = new Cap().budget(budget("{\"minFps\":30,\"sustainMs\":319}")).frames(20, 40_000);

        assertFalse(has(run(at), "low_fps_sustained"));
        RunFindingSink.Stored found = one(run(below), Rules.LOW_FPS_SUSTAINED);
        assertEquals(12L, found.params().get("firstFrameIndex"));
        assertEquals(320L, found.params().get("longestLowFpsMs"));
        assertEquals(480L, found.params().get("startMs"));
        assertEquals(1L, found.params().get("lowFpsRuns"));
    }

    @Test
    void givenTheLowestFpsAtAndBelowHalfOfTheBudget_whenJudged_thenHighNeedsStrictlyLessThanHalf() throws Exception {
        // the lowest window is 13 frames of 40000 microseconds: 25 FPS
        Cap half = new Cap().budget(budget("{\"minFps\":50,\"sustainMs\":0}")).frames(30, 40_000);
        Cap under = new Cap().budget(budget("{\"minFps\":51,\"sustainMs\":0}")).frames(30, 40_000);

        assertEquals(Severity.MEDIUM, one(run(half), Rules.LOW_FPS_SUSTAINED).severity());
        assertEquals(Severity.HIGH, one(run(under), Rules.LOW_FPS_SUSTAINED).severity());
    }

    @Test
    void givenAGapInTheMiddleOfASlowStretch_whenJudged_thenTheSegmentsAreJudgedAloneAndTheGapIsAFinding() throws Exception {
        Cap cut = new Cap().budget(budget("{\"minFps\":45,\"sustainMs\":0}")).frames(10, 40_000);
        cut.row(10 * 40_000 + 300_000, 40_000, 0, 0);
        cut.frames(9, 40_000);
        Cap joined = new Cap().budget(budget("{\"minFps\":45,\"sustainMs\":0}")).frames(20, 40_000);

        Outcome withGap = run(cut);

        assertFalse(has(withGap, "low_fps_sustained"), "each segment has 400 ms and no window");
        assertEquals(List.of("performance_budget.capture_gap"), codes(withGap));
        assertTrue(has(run(joined), "low_fps_sustained"));
    }

    @Test
    void givenTwoVisitsOfOneScene_whenTheyAreShort_thenNeitherHasAWindowAndTheVisitsAreCounted() throws Exception {
        Cap cap = new Cap()
                .budget(budget("{\"minFps\":45,\"sustainMs\":0}"))
                .markers("[[0,0],[400000,0]]")
                .frames(20, 40_000);

        Outcome outcome = run(cap);

        assertEquals(List.of(), codes(outcome));
        assertEquals(2, scene(outcome, 0).get("visits").asInt());
    }

    @Test
    void givenSeveralStretches_whenJudged_thenTheLongestIsReportedAndTheSpansAreTheFirstFourInOrder() throws Exception {
        Cap cap = new Cap().budget(budget("{\"minFps\":45,\"sustainMs\":0}"));
        for (int round = 0; round < 6; round++) {
            cap.frames(60, 20_000);
            cap.frames(round == 4 ? 60 : 30, 40_000);
        }
        cap.frames(60, 20_000);

        Outcome outcome = run(cap);

        JsonNode low = scene(outcome, 0).get("lowFps");
        assertEquals(6, low.get("runs").asInt());
        assertEquals(4, low.get("spans").size());
        assertTrue(low.get("spans").get(0).get(0).asLong() < low.get("spans").get(1).get(0).asLong());
        assertEquals(one(outcome, Rules.LOW_FPS_SUSTAINED).params().get("longestLowFpsMs"), low.get("longestMs").asLong());
        assertEquals(one(outcome, Rules.LOW_FPS_SUSTAINED).params().get("firstFrameIndex"), low.get("firstFrameIndex").asLong());
    }

    // ---- PB5 -------------------------------------------------------------------------------------------

    @Test
    void givenAFrameEqualToTheSpikeLimit_whenJudged_thenItIsNotASpikeButOneMicrosecondMoreIs() throws Exception {
        Cap equal = new Cap().frames(5, 20_000).frames(1, 100_000).frames(5, 20_000);
        Cap over = new Cap().frames(5, 20_000).frames(1, 100_001).frames(5, 20_000);

        assertFalse(has(run(equal), "frame_spikes"));
        RunFindingSink.Stored found = one(run(over), Rules.FRAME_SPIKES);
        assertEquals(1L, found.params().get("spikeFrames"));
        assertEquals(100L, found.params().get("worstFrameMs"));
        assertEquals(5L, found.params().get("firstFrameIndex"));
        assertEquals(Severity.MEDIUM, found.severity());
    }

    @Test
    void givenSpikesWithinTheTolerance_whenJudged_thenThereIsNoFindingAndAFreezeOfHalfASecondIsHigh() throws Exception {
        Cap tolerated = new Cap().budget(budget("{\"maxSpikes\":2}")).frames(5, 20_000).frames(2, 150_000);
        Cap over = new Cap().budget(budget("{\"maxSpikes\":2}")).frames(5, 20_000).frames(3, 150_000);
        Cap freeze = new Cap().frames(5, 20_000).frames(1, 500_000);
        Cap almost = new Cap().frames(5, 20_000).frames(1, 499_999);

        assertFalse(has(run(tolerated), "frame_spikes"));
        assertEquals(3L, one(run(over), Rules.FRAME_SPIKES).params().get("spikeFrames"));
        assertEquals(Severity.HIGH, one(run(freeze), Rules.FRAME_SPIKES).severity());
        assertEquals(Severity.MEDIUM, one(run(almost), Rules.FRAME_SPIKES).severity());
    }

    // ---- PB6 -------------------------------------------------------------------------------------------

    private static Cap draws(int frames, int over, long ceiling, long high) {
        Cap cap = new Cap().metrics("[\"drawCalls\"]").budget(budget("{\"maxDrawCalls\":" + ceiling + "}"));
        cap.frames(frames - over, 20_000, 100, 0).frames(over, 20_000, high, 0);
        return cap;
    }

    @Test
    void givenTwentyNineAndThirtyFrames_whenJudged_thenTheEvidenceStartsAtThirty() throws Exception {
        assertTrue(scene(run(draws(29, 29, 1000, 5000)), 0).get("drawCalls").isNull());
        assertFalse(has(run(draws(29, 29, 1000, 5000)), "draw_calls_over"));
        assertEquals(5000, scene(run(draws(30, 30, 1000, 5000)), 0).get("drawCalls").get("p95").asInt());
        assertTrue(has(run(draws(30, 30, 1000, 5000)), "draw_calls_over"));
    }

    @Test
    void givenTheNinetyFifthPercentile_whenFiveAndSixPercentOfTheFramesAreOver_thenOnlySixIsAFinding() throws Exception {
        Outcome five = run(draws(100, 5, 1000, 2000));
        Outcome six = run(draws(100, 6, 1000, 2000));

        assertFalse(has(five, "draw_calls_over"));
        assertEquals(2000, scene(five, 0).get("drawCalls").get("peak").asInt());
        assertEquals(100, scene(five, 0).get("drawCalls").get("p95").asInt());
        RunFindingSink.Stored found = one(six, Rules.DRAW_CALLS_OVER);
        assertEquals(2000L, found.params().get("drawCallsP95"));
        assertEquals(94L, found.params().get("firstFrameIndex"));
        assertEquals(1880L, found.params().get("startMs"));
    }

    @Test
    void givenTheCeilingAndFiftyPercentOver_whenJudged_thenHighNeedsStrictlyMoreThanFiftyPercent() throws Exception {
        assertFalse(has(run(draws(40, 40, 1000, 1000)), "draw_calls_over"), "equal is not over");
        assertEquals(Severity.MEDIUM, one(run(draws(40, 40, 1000, 1500)), Rules.DRAW_CALLS_OVER).severity());
        assertEquals(Severity.HIGH, one(run(draws(40, 40, 1000, 1501)), Rules.DRAW_CALLS_OVER).severity());
    }

    // ---- PB7 -------------------------------------------------------------------------------------------

    @Test
    void givenThePeakAtAndOverTheCeiling_whenJudged_thenEqualIsNotOverAndHighNeedsMoreThan25Percent() throws Exception {
        String metrics = "[\"memoryBytes\"]";
        Cap equal = new Cap().metrics(metrics).budget(budget("{\"maxMemoryMiB\":4}")).frames(5, 20_000, 0, 4 * MIB);
        Cap over = new Cap().metrics(metrics).budget(budget("{\"maxMemoryMiB\":4}")).frames(5, 20_000, 0, 4 * MIB)
                .frames(1, 20_000, 0, 4 * MIB + 1);
        Cap quarter = new Cap().metrics(metrics).budget(budget("{\"maxMemoryMiB\":4}")).frames(2, 20_000, 0, 1)
                .frames(1, 20_000, 0, 5 * MIB);
        Cap more = new Cap().metrics(metrics).budget(budget("{\"maxMemoryMiB\":4}")).frames(2, 20_000, 0, 1)
                .frames(1, 20_000, 0, 5 * MIB + 1);

        assertFalse(has(run(equal), "memory_over"));
        RunFindingSink.Stored found = one(run(over), Rules.MEMORY_OVER);
        assertEquals(4 * MIB, found.params().get("maxMemoryBytes"));
        assertEquals(4 * MIB + 1, found.params().get("peakMemoryBytes"));
        assertEquals(5L, found.params().get("firstFrameIndex"));
        assertEquals(Severity.MEDIUM, found.severity());
        assertEquals(Severity.MEDIUM, one(run(quarter), Rules.MEMORY_OVER).severity());
        assertEquals(Severity.HIGH, one(run(more), Rules.MEMORY_OVER).severity());
    }

    /** {@code frames} frames of 100000 microseconds (30 s from 300 of them) whose memory rises by {@code step} each. */
    private static Cap rising(int frames, long step, long base) {
        return rising(frames, step, base, 1);
    }

    private static Cap rising(int frames, long step, long base, int limitMiB) {
        Cap cap = new Cap().metrics("[\"memoryBytes\"]").budget(budget("{\"maxMemoryGrowthMiBPerMin\":" + limitMiB + "}"));
        for (int i = 0; i < frames; i++) {
            cap.frames(1, 100_000, 0, base + i * step);
        }
        return cap;
    }

    @Test
    void givenAVisitThatIsTooShort_whenJudged_thenThereIsNoGrowthStatisticOrFinding() throws Exception {
        Outcome fewFrames = run(rising(299, 1_000_000, 0));
        Outcome tooShort = run(new Cap().metrics("[\"memoryBytes\"]").budget(budget("{\"maxMemoryGrowthMiBPerMin\":1}"))
                .frames(300, 20_000, 0, 0));

        assertFalse(has(fewFrames, "memory_growth"));
        assertTrue(scene(fewFrames, 0).get("memory").get("growthBytesPerMinute").isNull());
        assertTrue(scene(fewFrames, 0).get("memory").get("startBytes").isNull());
        assertFalse(has(tooShort, "memory_growth"));
    }

    @Test
    void givenAVisitThatGrows_whenJudged_thenTheRateIsExactAndTheSeverityHasTheFourTimesLimit() throws Exception {
        // 300 frames, h = 30: the medians are of frames 0..29 (rank 15: index 14) and 270..299 (index 284)
        // dt = t[285] - t[15] = 270 frames of 100000 microseconds = 27 s
        long step = 100_000;
        Outcome outcome = run(rising(300, step, 0, 30));

        RunFindingSink.Stored found = one(outcome, Rules.MEMORY_GROWTH);
        long start = 14 * step;
        long end = 284 * step;
        long expected = BigInteger.valueOf(end - start).multiply(BigInteger.valueOf(60_000_000L)).divide(BigInteger.valueOf(27_000_000L)).longValue();
        assertEquals(expected, found.params().get("growthBytesPerMinute"));
        assertEquals(start, found.params().get("memoryStartBytes"));
        assertEquals(end, found.params().get("memoryEndBytes"));
        assertEquals(30 * MIB, found.params().get("maxGrowthBytesPerMinute"));
        assertEquals(0L, found.params().get("firstFrameIndex"));
        // 60000000 bytes per minute (57 MiB): over 30 MiB and under four times it; three times the step is over four times
        assertEquals(60_000_000L, found.params().get("growthBytesPerMinute"));
        assertEquals(Severity.MEDIUM, found.severity());
        assertEquals(Severity.HIGH, one(run(rising(300, step * 3, 0, 30)), Rules.MEMORY_GROWTH).severity());
        assertEquals(expected, scene(outcome, 0).get("memory").get("growthBytesPerMinute").asLong());
    }

    @Test
    void givenAGrowthThatNeedsMoreThan64Bits_whenJudged_thenTheRateIsExactAndTheDocumentWritesAtMost2Pow53MinusOne() throws Exception {
        // 300 frames one microsecond apart, frame time 100000: dt is 270 microseconds
        Cap cap = new Cap().metrics("[\"memoryBytes\"]").budget(budget("{\"maxMemoryGrowthMiBPerMin\":1}"));
        for (int i = 0; i < 300; i++) {
            cap.row(i, 100_000, 0, i < 150 ? 0 : (1L << 40) - 1);
        }

        Outcome outcome = run(cap);

        RunFindingSink.Stored found = one(outcome, Rules.MEMORY_GROWTH);
        assertEquals((1L << 53) - 1, found.params().get("growthBytesPerMinute"));
        assertEquals(Severity.HIGH, found.severity());
        assertEquals((1L << 53) - 1, scene(outcome, 0).get("memory").get("growthBytesPerMinute").asLong());
        assertEquals(BigInteger.valueOf((1L << 40) - 1).multiply(BigInteger.valueOf(60_000_000L)),
                Rules.rate((1L << 40) - 1, 1));
    }

    @Test
    void givenAVisitThatShrank_whenJudged_thenTheRateIsNull() throws Exception {
        Outcome outcome = run(rising(300, -1_000, 1_000_000_000L));

        assertFalse(has(outcome, "memory_growth"));
        assertTrue(scene(outcome, 0).get("memory").get("growthBytesPerMinute").isNull());
        assertEquals(1_000_000_000L, scene(outcome, 0).get("memory").get("peakBytes").asLong());
    }

    @Test
    void givenSeveralVisitsOfOneScene_whenOneGrowsFasterThanTheOther_thenTheLargestRateAndItsVisitAreReported() throws Exception {
        Cap cap = new Cap().metrics("[\"memoryBytes\"]").budget(budget("{\"maxMemoryGrowthMiBPerMin\":1}"))
                .markers("[[0,0],[30000000,0],[60000000,0]]");
        for (int i = 0; i < 300; i++) {
            cap.frames(1, 100_000, 0, i * 100_000L);
        }
        for (int i = 0; i < 300; i++) {
            cap.frames(1, 100_000, 0, i * 400_000L);
        }
        for (int i = 0; i < 300; i++) {
            cap.frames(1, 100_000, 0, i * 200_000L);
        }

        Outcome outcome = run(cap);

        RunFindingSink.Stored found = one(outcome, Rules.MEMORY_GROWTH);
        assertEquals(300L, found.params().get("firstFrameIndex"));
        assertEquals(3, scene(outcome, 0).get("visits").asInt());
    }

    // ---- PB8 -------------------------------------------------------------------------------------------

    @Test
    void givenGapsAtTheEdge_whenJudged_thenOnly250001MicrosecondsIsAGapAndAnOverlapIsNot() throws Exception {
        Cap edge = new Cap().frames(3, 20_000).row(60_000 + 250_000, 20_000, 0, 0).frames(3, 20_000);
        Cap over = new Cap().frames(3, 20_000).row(60_000 + 250_001, 20_000, 0, 0).frames(3, 20_000);
        Cap overlap = new Cap().frames(3, 20_000).row(50_000, 20_000, 0, 0).frames(3, 20_000);

        assertFalse(has(run(edge), "capture_gap"));
        assertFalse(has(run(overlap), "capture_gap"));
        RunFindingSink.Stored found = one(run(over), Rules.CAPTURE_GAP);
        assertEquals(1L, found.params().get("gaps"));
        assertEquals(250L, found.params().get("longestGapMs"));
        assertEquals(3L, found.params().get("firstFrameIndex"));
    }

    @Test
    void givenAGapBetweenTwoVisits_whenJudged_thenItIsNotAFindingAndSeveralGapsAreCountedWithTheLongest() throws Exception {
        Cap visits = new Cap().markers("[[0,0],[100000,0]]").frames(5, 20_000).row(100_000 + 5_000_000, 20_000, 0, 0);
        Cap several = new Cap().frames(2, 20_000).row(40_000 + 300_000, 20_000, 0, 0).row(60_000 + 300_000 + 900_000, 20_000, 0, 0);

        assertFalse(has(run(visits), "capture_gap"));
        RunFindingSink.Stored found = one(run(several), Rules.CAPTURE_GAP);
        assertEquals(2L, found.params().get("gaps"));
        assertEquals(900L, found.params().get("longestGapMs"));
        assertEquals(2L, found.params().get("firstFrameIndex"));
    }

    @Test
    void givenADeclaredSceneWithoutAFrame_whenJudged_thenItIsNotCapturedAndNotDescribed() throws Exception {
        Cap cap = new Cap().scenes("[\"a\",\"b\"]").markers("[[0,0]]").frames(3, 20_000);

        Outcome outcome = run(cap);

        RunFindingSink.Stored found = one(outcome, Rules.SCENE_NOT_CAPTURED);
        assertEquals("b", found.params().get("sceneId"));
        assertEquals(Severity.MEDIUM, found.severity());
        JsonNode scenes = JSON.readTree(outcome.documentJson()).get("captures").get(0).get("scenes");
        assertEquals(1, scenes.size());
        assertEquals("a", scenes.get(0).get("id").asString());
    }

    // ---- budget resolution (3.2, 3.3) ---------------------------------------------------------------------------

    @Test
    void givenABudgetOnTheSceneTheDefaultAndTheProperty_whenResolved_thenTheSceneWinsThenTheDefaultThenTheProperty() throws Exception {
        Cap cap = new Cap().scenes("[\"a\",\"b\"]").markers("[[0,0],[1000000,1]]").metrics("[\"drawCalls\",\"memoryBytes\"]")
                .budget("{\"default\":{\"minFps\":40,\"maxDrawCalls\":7,\"maxMemoryMiB\":9},"
                        + "\"scenes\":[{\"id\":\"b\",\"minFps\":50,\"maxSpikes\":3,\"maxMemoryGrowthMiBPerMin\":2}]}")
                .frames(100, 20_000, 1, 1);

        JsonNode outcome = JSON.readTree(run(cap, new Thresholds(20, 500, 90, 1)).documentJson());

        JsonNode a = outcome.get("captures").get(0).get("scenes").get(0).get("budget");
        JsonNode b = outcome.get("captures").get(0).get("scenes").get(1).get("budget");
        assertEquals(List.of(40L, 500L, 90L, 1L, 7L, 9 * MIB), longs(a, "minFps", "sustainMs", "spikeMs", "maxSpikes", "maxDrawCalls", "maxMemoryBytes"));
        assertTrue(a.get("maxGrowthBytesPerMinute").isNull());
        assertEquals(List.of(50L, 500L, 90L, 3L, 7L, 9 * MIB, 2 * MIB), longs(b, "minFps", "sustainMs", "spikeMs", "maxSpikes", "maxDrawCalls", "maxMemoryBytes", "maxGrowthBytesPerMinute"));
        assertEquals(20, outcome.get("thresholds").get("minFps").asInt());
    }

    @Test
    void givenNoBudget_whenResolved_thenOnlyTheFourPropertiesApplyAndTheCeilingsAreOff() throws Exception {
        Cap cap = new Cap().metrics("[\"drawCalls\",\"memoryBytes\"]").frames(60, 20_000, 99_999_999, (1L << 40) - 1);

        Outcome outcome = run(cap);

        assertEquals(List.of(), codes(outcome));
        JsonNode budget = scene(outcome, 0).get("budget");
        assertTrue(budget.get("maxDrawCalls").isNull());
        assertTrue(budget.get("maxMemoryBytes").isNull());
        assertTrue(budget.get("maxGrowthBytesPerMinute").isNull());
        assertEquals(30, budget.get("minFps").asInt());
        assertEquals(99_999_999, scene(outcome, 0).get("drawCalls").get("peak").asInt());
    }

    @Test
    void givenACeilingWhoseMetricIsNotDeclared_whenJudged_thenItsStatisticsAreNullAndNothingIsFound() throws Exception {
        Cap cap = new Cap().budget(budget("{\"maxDrawCalls\":1,\"maxMemoryMiB\":1,\"maxMemoryGrowthMiBPerMin\":1}")).frames(60, 20_000);

        Outcome outcome = run(cap);

        assertEquals(List.of(), codes(outcome));
        assertTrue(scene(outcome, 0).get("drawCalls").isNull());
        assertTrue(scene(outcome, 0).get("memory").isNull());
        assertEquals(1, scene(outcome, 0).get("budget").get("maxDrawCalls").asInt());
    }

    @Test
    void givenEachOfTheFourProperties_whenChanged_thenItTakesEffectAndIsInTheFindingAndInTheThresholds() throws Exception {
        Cap slow = new Cap().frames(40, 40_000);
        Cap spiky = new Cap().frames(5, 20_000).frames(2, 60_000).frames(5, 20_000);

        assertTrue(has(run(slow), "low_fps_sustained"), "30 FPS: 25 FPS for 1.1 s is a finding");
        assertFalse(has(run(slow, new Thresholds(20, 1000, 100, 0)), "low_fps_sustained"), "min-fps 20");
        assertFalse(has(run(slow, new Thresholds(30, 1200, 100, 0)), "low_fps_sustained"), "sustain-ms 1200");
        assertEquals(30L, one(run(slow), Rules.LOW_FPS_SUSTAINED).params().get("minFps"));
        assertEquals(1000L, one(run(slow), Rules.LOW_FPS_SUSTAINED).params().get("sustainMs"));
        assertEquals(900L, one(run(slow, new Thresholds(30, 900, 100, 0)), Rules.LOW_FPS_SUSTAINED).params().get("sustainMs"));
        assertEquals(List.of(), codes(run(spiky)), "a 60 ms frame is not a spike at 100");
        assertEquals(50L, one(run(spiky, new Thresholds(30, 1000, 50, 0)), Rules.FRAME_SPIKES).params().get("spikeMs"));
        assertEquals(List.of(), codes(run(spiky, new Thresholds(30, 1000, 50, 2))), "max-spikes 2 tolerates two");
        JsonNode thresholds = JSON.readTree(run(spiky, new Thresholds(31, 2, 50, 3)).documentJson()).get("thresholds");
        assertEquals(List.of(31L, 2L, 50L, 3L), longs(thresholds, "minFps", "sustainMs", "spikeMs", "maxSpikes"));
    }

    private static List<Long> longs(JsonNode node, String... names) {
        List<Long> values = new ArrayList<>();
        for (String name : names) {
            values.add(node.get(name).asLong());
        }
        return values;
    }

    // ---- the values of the four properties ----------------------------------------------------------------

    @Test
    void givenAValueOutsideItsRange_whenTheThresholdsAreBuilt_thenTheMessageNamesTheProperty() {
        for (int[] values : new int[][] {
            {0, 1000, 100, 0}, {1001, 1000, 100, 0}, {30, -1, 100, 0}, {30, 600_001, 100, 0},
            {30, 1000, 0, 0}, {30, 1000, 60_001, 0}, {30, 1000, 100, -1}, {30, 1000, 100, 1_000_001}
        }) {
            IllegalArgumentException e = assertThrows(
                    IllegalArgumentException.class, () -> new Thresholds(values[0], values[1], values[2], values[3]));
            assertTrue(e.getMessage().startsWith("shipcheck.performance-budget."), e.getMessage());
        }
        new Thresholds(1, 0, 1, 0);
        new Thresholds(1000, 600_000, 60_000, 1_000_000);
        assertEquals(new Thresholds(30, 1000, 100, 0), Thresholds.defaults());
    }

    @Test
    void givenTheConfigurationDefaults_whenTheThresholdsAreRead_thenTheyAreTheDefaultsOfSection33() {
        PerformanceBudgetConfig config = new PerformanceBudgetConfig() {
            public int minFps() {
                return 30;
            }

            public int sustainMs() {
                return 1000;
            }

            public int spikeMs() {
                return 100;
            }

            public int maxSpikes() {
                return 0;
            }
        };

        assertEquals(Thresholds.defaults(), Thresholds.of(config));
        assertEquals(Thresholds.defaults(), new PerformanceBudgetModule(config).thresholds());
    }

    // ---- statistics of the document --------------------------------------------------------------------------

    @Test
    void givenFewerThan16Frames_whenTheStripIsMade_thenTheEmptySlotsAreNullAndTheMeansAreFloored() throws Exception {
        Outcome outcome = run(new Cap().row(0, 10, 0, 0).row(100, 21, 0, 0).row(200, 10, 0, 0));

        JsonNode strip = scene(outcome, 0).get("strip");
        assertEquals(16, strip.get("avgUs").size());
        assertEquals(10, strip.get("avgUs").get(0).asInt());
        assertEquals(21, strip.get("maxUs").get(5).asInt());
        assertTrue(strip.get("maxUs").get(1).isNull());
        assertEquals(10, strip.get("maxUs").get(10).asInt());
    }

    @Test
    void givenManyFramesOverTwoVisits_whenTheStripIsMade_thenTheSlotsFollowTheFramesInOrder() throws Exception {
        Cap cap = new Cap().markers("[[0,0],[1000000,0]]").frames(50, 20_000).frames(50, 10_000);

        JsonNode strip = scene(run(cap), 0).get("strip");

        assertEquals(20_000, strip.get("avgUs").get(0).asInt());
        assertEquals(10_000, strip.get("avgUs").get(15).asInt());
    }

    @Test
    void givenFourScenesAndAFindingInTheLast_whenTheDocumentIsMade_thenTheSceneWithTheFindingComesFirstAndTheOthersAreCounted()
            throws Exception {
        Cap cap = new Cap().scenes("[\"a\",\"b\",\"c\",\"d\",\"e\"]").markers("[[0,0],[100000,1],[200000,2],[300000,3],[400000,4]]")
                .frames(5, 20_000).frames(5, 20_000).frames(5, 20_000).frames(1, 150_000).frames(5, 20_000).frames(5, 20_000);

        Outcome outcome = run(cap);

        JsonNode entry = JSON.readTree(outcome.documentJson()).get("captures").get(0);
        List<String> ids = new ArrayList<>();
        entry.get("scenes").forEach(s -> ids.add(s.get("id").asString()));
        assertEquals(List.of("d", "a", "b"), ids);
        assertEquals(2, entry.get("scenesOmitted").asInt());
    }

    @Test
    void givenAnEmptyCapture_whenJudged_thenNoRuleRunsAndTheSceneListIsEmpty() throws Exception {
        Outcome outcome = run(new Cap());

        assertEquals(List.of("performance_budget.capture_empty"), codes(outcome));
        assertEquals(0, JSON.readTree(outcome.documentJson()).get("captures").get(0).get("scenes").size());
    }

    @Test
    void givenTheBrokenSample_whenJudged_thenTheWholeAnalysisIsDeterministicInAnyEnvironment() throws Exception {
        ModuleTestKit.assertDeterministic(new PerformanceBudgetModule(), Map.of(SampleCaptures.NAME, SampleCaptures.broken()));
    }

    @Test
    void givenTheNearestRank_whenAskedAtTheEdges_thenItIsTheCeilingOfPTimesNOver100() {
        assertEquals(29, Rules.rank(95, 30));
        assertEquals(1, Rules.rank(50, 1));
        assertEquals(1, Rules.rank(1, 1));
        assertEquals(100, Rules.rank(100, 100));
        assertEquals(19, Rules.rank(95, 20));
        assertEquals(20, Rules.rank(95, 21));
        assertEquals(15, Rules.median(new long[] {9, 1, 8, 2, 7, 3, 6, 4, 5, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30}, 0, 30));
    }

    @Test
    void givenTheSelfTestOfTheRules_whenRunOnTheConstants_thenItPassesAndFailsOnAChangedCapture() throws Exception {
        PerformanceBudgetModule module = new PerformanceBudgetModule();

        assertTrue(module.selfCheck().ready());
        CaptureReader.Result flat = CaptureReader.read(new Cap().frames(20, 20_000).bytes());
        assertFalse(Rules.selfTest(flat.capture(), Model.of(flat.capture()), () -> false));
    }

    /** One long scene with every metric: each per-frame pass looks at the stop request at least every 10000 frames (4.9). */
    @Test
    void givenOneLongScene_whenAStopComesAtAnyLook_thenTheAnalysisStopsWithinTheBound() throws Exception {
        Cap cap = new Cap().metrics("[\"drawCalls\",\"memoryBytes\"]")
                .budget(budget("{\"maxDrawCalls\":10,\"maxMemoryMiB\":1,\"maxMemoryGrowthMiBPerMin\":1}"));
        for (int i = 0; i < 45_000; i++) {
            cap.frames(1, 100_000, 5 + i % 30, 1_000_000L + i * 100_000L);
        }
        Map<String, byte[]> contents = Map.of(FILE, cap.bytes());
        AtomicInteger looks = new AtomicInteger();
        ModuleTestKit.run(
                new PerformanceBudgetModule(),
                ModuleTestKit.files(contents),
                ModuleTestKit.genericEngine(),
                () -> {
                    looks.incrementAndGet();
                    return false;
                },
                ModuleTestKit.CLOCK);
        int total = looks.get();
        // the reader, the frame set, the sort copies, the windows, spikes, draw calls, memory and the strip: 4 looks each
        assertTrue(total >= 8 * 4, "looks: " + total);
        for (int stopAt = 1; stopAt <= total; stopAt += 3) {
            int limit = stopAt;
            AtomicInteger seen = new AtomicInteger();
            assertThrows(
                    InterruptedException.class,
                    () -> ModuleTestKit.run(
                            new PerformanceBudgetModule(),
                            ModuleTestKit.files(contents),
                            ModuleTestKit.genericEngine(),
                            () -> seen.incrementAndGet() >= limit,
                            ModuleTestKit.CLOCK),
                    "stop at look " + limit);
        }
    }
}
