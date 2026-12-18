package io.shipcheck.backend.modules.session_stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.session_stability.SessionLog.Kind;
import io.shipcheck.backend.modules.session_stability.SessionLog.Resource;
import io.shipcheck.backend.modules.session_stability.SessionLog.Unit;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.TimeZone;
import java.util.function.IntToLongFunction;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The rules SS4 to SS7 of docs/session-stability.md (section 4) on series built in memory: the bins and the evidence at their
 * edge, the exact estimator against a reference of its own, the step, the plateau and the recovery, the two severities and
 * the two families of codes. The exact lines have two samples a bin, both at the middle of the bin ({@code c_k = 15000 *
 * (2k + 1)} for a window of 960000 ms), so that every point lies exactly on the line and the rate is exact.
 */
@Tag("unit")
class RulesTest {

    private static final long MIB = 1_048_576L;
    private static final long L_BYTES = 5 * MIB;
    private static final Thresholds DEFAULTS = Thresholds.defaults();

    private static final int MANY = 200_000;

    private static Rules.Judgement judgedWithin(long[] times, long[] values) {
        Resource resource = resource("hostile", Kind.MEMORY, Unit.BYTES, null, times, values);
        return assertTimeoutPreemptively(Duration.ofSeconds(30), () -> analyze(log(0, resource)).resources().get(0));
    }

    private static long[] evenTimes() {
        long[] times = new long[MANY];
        for (int i = 0; i < MANY; i++) {
            times[i] = 960_000L * i / (MANY - 1);
        }
        return times;
    }

    // ---- hostile files, bounded in time (docs/session-stability.md, section 7) -----------------------------

    @Test
    void givenAllButTwoSamplesInOneBin_whenJudged_thenItIsJudgedWithinTheBound() {
        long[] times = new long[MANY];
        long[] values = new long[MANY];
        Arrays.fill(times, 500_000L);
        times[0] = 0;
        times[MANY - 1] = 960_000L;
        for (int i = 0; i < MANY; i++) {
            values[i] = (i * 7919L) % 1_000_003L;
        }

        Rules.Judgement judgement = judgedWithin(times, values);

        assertEquals(Rules.Trend.NOT_JUDGED, judgement.trend(), "one occupied bin is not the 24 the evidence needs");
    }

    @Test
    void givenAllButTwentyFourSamplesInOneBin_whenJudged_thenItIsJudgedWithinTheBound() {
        long[] times = new long[MANY];
        long[] values = new long[MANY];
        for (int i = 0; i < MANY; i++) {
            times[i] = i < 23 ? 30_000L * i : i < MANY - 1 ? 690_100L : 960_000L;
            values[i] = (i * 7919L) % 1_000_003L;
        }

        Rules.Judgement judgement = judgedWithin(times, values);

        assertTrue(judgement.trend() != Rules.Trend.NOT_JUDGED);
    }

    @Test
    void givenTwoHundredThousandSamplesOfOneValue_whenJudged_thenItIsStableWithinTheBound() {
        long[] values = new long[MANY];
        Arrays.fill(values, 123_456_789L);

        Rules.Judgement judgement = judgedWithin(evenTimes(), values);

        assertEquals(Rules.Trend.STABLE, judgement.trend());
        assertEquals(Long.valueOf(0), judgement.ratePerMinute());
    }

    @Test
    void givenValuesThatJumpBetweenZeroAndTheLargestInteger_whenJudged_thenItIsJudgedWithinTheBound() {
        long[] values = new long[MANY];
        for (int i = 0; i < MANY; i++) {
            values[i] = i % 2 == 0 ? 0 : 9_007_199_254_740_991L;
        }

        Rules.Judgement judgement = judgedWithin(evenTimes(), values);

        assertTrue(judgement.trend() != Rules.Trend.NOT_JUDGED);
    }

    // ---- builders ------------------------------------------------------------------------------------------

    private static SessionLog log(long warmup, Resource... resources) {
        return new SessionLog(null, null, null, warmup, List.of(resources));
    }

    private static Resource resource(String id, Kind kind, Unit unit, Long limit, long[] times, long[] values) {
        return new Resource(id, kind, unit, limit, times, values);
    }

    /**
     * A window of 960000 ms with warm-up 0 and 64 samples, two in every bin of 30000 ms, the value of bin {@code k} being
     * {@code level.applyAsLong(k)} at both: the points are exactly {@code (15000 * (2k + 1), level(k))}.
     */
    private static Resource points(String id, Kind kind, Unit unit, Long limit, IntToLongFunction level) {
        long[] times = new long[64];
        long[] values = new long[64];
        for (int k = 0; k < 32; k++) {
            long middle = 15_000L * (2 * k + 1);
            times[2 * k] = k == 0 ? 0 : middle;
            times[2 * k + 1] = k == 31 ? 960_000 : middle + 1;
            values[2 * k] = level.applyAsLong(k);
            values[2 * k + 1] = level.applyAsLong(k);
        }
        return resource(id, kind, unit, limit, times, values);
    }

    /** A line of {@code perMinute} bytes a minute (a multiple of 4: 15000 ms of it is a whole number). */
    private static Resource line(String id, long base, long perMinute) {
        return points(id, Kind.MEMORY, Unit.BYTES, null, k -> base + perMinute * (2L * k + 1) / 4);
    }

    private static Rules.Analysis analyze(SessionLog log) throws InterruptedException {
        return Rules.analyze(log, DEFAULTS, () -> false);
    }

    private static Rules.Judgement judge(Resource resource) throws InterruptedException {
        return analyze(log(0, resource)).resources().get(0);
    }

    private static List<String> codes(Rules.Judgement judgement) {
        return judgement.findings().stream().map(Rules.Finding::code).toList();
    }

    // ---- the bins ---------------------------------------------------------------------------------------------

    @Test
    void givenTheSampleWindow_whenTheBinOfASampleIsAskedAtEveryEdge_thenTheLastSampleIsInBin31AndTheEdgesAreExact() {
        assertEquals(0, Rules.bin(300_000, 300_000, 3_300_000));
        assertEquals(0, Rules.bin(300_000 + 103_124, 300_000, 3_300_000));
        assertEquals(1, Rules.bin(300_000 + 103_125, 300_000, 3_300_000));
        assertEquals(31, Rules.bin(300_000 + 3_300_000 - 1, 300_000, 3_300_000));
        assertEquals(31, Rules.bin(3_600_000, 300_000, 3_300_000), "the last sample of the window, x - a = D, is in bin 31");
        assertEquals(0, Rules.bin(300_000, 300_000, 0), "a window of length 0 puts its one sample in bin 0");
        assertEquals(31, Rules.bin((1L << 40) - 1, 0, (1L << 40) - 1), "the largest times do not overflow");
    }

    @Test
    void givenTheSampleWindow_whenTheCentersAreComputed_thenTheyAreTheOnesOfTheDocument() {
        assertEquals(351_562, Rules.center(300_000, 3_300_000, 0));
        assertEquals(454_687, Rules.center(300_000, 3_300_000, 1));
        assertEquals(1_898_437, Rules.center(300_000, 3_300_000, 15));
        assertEquals(3_548_437, Rules.center(300_000, 3_300_000, 31));
    }

    @Test
    void givenSamplesOfOddAndEvenCount_whenTheLowerMedianIsTaken_thenItIsTheElementAtIndexNMinusOneDivTwo() {
        assertEquals(5, Rules.lowerMedian(new long[] {9, 1, 3, 5, 7}, 0, 5));
        assertEquals(3, Rules.lowerMedian(new long[] {9, 1, 5, 3}, 0, 4), "even count: the lower of the two in the middle");
        assertEquals(1, Rules.lowerMedian(new long[] {1}, 0, 1));
        assertEquals(5, Rules.lowerMedian(new long[] {0, 9, 5, 7, 5, 100}, 1, 5), "a slice of the array");
    }

    @Test
    void givenTheWarmUp_whenTheWindowIsFormed_thenASampleAtExactlyTheWarmUpIsInAndOneMillisecondBeforeIsOut() throws Exception {
        long[] times = {0, 999, 1000, 1001};
        Resource resource = resource("r", Kind.THREADS, Unit.COUNT, null, times, new long[] {1, 2, 3, 4});

        Rules.Judgement judgement = analyze(log(1000, resource)).resources().get(0);

        assertEquals(2, judgement.window().windowSamples());
        assertEquals(1, judgement.window().analyzedMs());
        assertEquals("too_short", judgement.findings().get(0).params().get("notJudgedReason"));
    }

    // ---- evidence ---------------------------------------------------------------------------------------------

    /** 64 or so samples in exactly {@code bins} bins of a window of {@code last} ms (warm-up 0). */
    private static Resource spread(int samples, int bins, long last) {
        long[] times = new long[samples];
        long[] values = new long[samples];
        int[] ids = new int[bins];
        for (int b = 0; b < bins - 1; b++) {
            ids[b] = b;
        }
        ids[bins - 1] = 31;
        int n = 0;
        for (int b = 0; b < bins; b++) {
            int count = samples / bins + (b < samples % bins ? 1 : 0);
            for (int j = 0; j < count; j++) {
                times[n] = b == bins - 1 ? last - (count - 1 - j) : ids[b] * 28_125L + j;
                values[n++] = 100;
            }
        }
        return resource("r", Kind.THREADS, Unit.COUNT, null, times, values);
    }

    @Test
    void givenTheEvidenceMinimums_whenAtTheEdgeAndOneUnderOrOver_thenOnlyTheLastIsNotJudged() throws Exception {
        assertNull(Rules.notJudgedReason(judge(spread(64, 24, 900_000)).window()), "900000 ms, 64 samples, 24 bins");
        assertEquals("too_short", Rules.notJudgedReason(judge(spread(64, 24, 899_999)).window()));
        assertEquals("too_few_samples", Rules.notJudgedReason(judge(spread(63, 24, 900_000)).window()));
        assertEquals("too_few_bins", Rules.notJudgedReason(judge(spread(64, 23, 900_000)).window()));

        Rules.Judgement edge = judge(spread(64, 24, 900_000));
        assertNotNotJudged(edge);
        Rules.Judgement under = judge(spread(64, 23, 900_000));
        assertEquals(Rules.Trend.NOT_JUDGED, under.trend());
        Rules.Finding notJudged = under.findings().stream().filter(f -> f.code().equals(Rules.RESOURCE_NOT_JUDGED)).findFirst().orElseThrow();
        assertEquals(1, under.findings().stream().filter(f -> f.code().equals(Rules.RESOURCE_NOT_JUDGED)).count(), "the samples leave a hole too");
        assertEquals(23L, notJudged.params().get("binsFilled"));
        assertEquals(24L, notJudged.params().get("minBins"));
        assertEquals(64L, notJudged.params().get("minSamples"));
        assertEquals(900_000L, notJudged.params().get("minAnalyzedMs"));
    }

    private static void assertNotNotJudged(Rules.Judgement judgement) {
        assertFalse(judgement.trend() == Rules.Trend.NOT_JUDGED);
        assertEquals(32, judgement.series().size());
    }

    @Test
    void givenSeveralFailingReasons_whenJudged_thenTheFirstOfTheOrderIsReportedAndTheResultHasNoStatistic() throws Exception {
        Rules.Judgement judgement = judge(resource("r", Kind.OTHER, Unit.COUNT, 7L, new long[] {5}, new long[] {1}));

        assertEquals("too_short", judgement.findings().get(0).params().get("notJudgedReason"), "too short, too few samples and bins");
        assertEquals(Rules.Trend.NOT_JUDGED, judgement.trend());
        assertEquals(7L, judgement.limit());
        for (Object statistic : Arrays.asList(
                judgement.startLevel(),
                judgement.endLevel(),
                judgement.peakLevel(),
                judgement.ratePerMinute(),
                judgement.tailRatePerMinute(),
                judgement.stepSize(),
                judgement.stepMs(),
                judgement.series())) {
            assertNull(statistic);
        }
    }

    @Test
    void givenAResourceWithoutAnySample_whenJudged_thenItIsTooShortWithAnalyzedZero() throws Exception {
        Resource empty = resource("empty", Kind.MEMORY, Unit.BYTES, null, new long[0], new long[0]);
        Resource other = resource("other", Kind.MEMORY, Unit.BYTES, null, new long[] {10}, new long[] {1});

        Rules.Judgement judgement = analyze(log(0, empty, other)).resources().get(0);

        assertEquals(0L, judgement.findings().get(0).params().get("analyzedMs"));
        assertEquals(0L, judgement.findings().get(0).params().get("windowSamples"));
        assertEquals(0L, judgement.findings().get(0).params().get("binsFilled"));
    }

    // ---- gaps -------------------------------------------------------------------------------------------------

    @Test
    void givenAnIntervalOf60000And60001_whenJudged_thenOnlyTheSecondIsAGapAndItNamesTheSampleAfterIt() throws Exception {
        Resource exact = resource("exact", Kind.THREADS, Unit.COUNT, null, new long[] {0, 60_000, 120_000}, new long[] {1, 1, 1});
        Resource over = resource("over", Kind.THREADS, Unit.COUNT, null, new long[] {0, 60_000, 120_001, 300_000}, new long[] {1, 1, 1, 1});

        Rules.Analysis analysis = analyze(log(0, exact, over));

        assertEquals(List.of(Rules.RESOURCE_NOT_JUDGED), codes(analysis.resources().get(0)));
        Rules.Finding gap = analysis.resources().get(1).findings().get(0);
        assertEquals(Rules.SERIES_GAP, gap.code());
        assertEquals(Severity.LOW, gap.severity());
        assertEquals(2L, gap.params().get("sampleGaps"));
        assertEquals(179_999L, gap.params().get("longestSampleGapMs"));
        assertEquals(120_001L, gap.params().get("firstGapMs"));
        assertEquals(60_000L, gap.params().get("maxGapMs"));
        assertEquals("over", gap.params().get("resourceId"));
        assertEquals(
                List.of(Rules.RESOURCE_NOT_JUDGED, Rules.SERIES_GAP),
                codes(analysis.resources().get(1)).stream().sorted().toList(),
                "a gap is reported for a resource that is not judged too");
    }

    @Test
    void givenAJudgedResourceWithAHole_whenJudged_thenTheGapIsReportedBesideTheVerdict() throws Exception {
        long[] times = new long[64];
        long[] values = new long[64];
        for (int i = 0; i < 64; i++) {
            times[i] = 14_000L * i + (i >= 32 ? 120_000 : 0);
            values[i] = 50;
        }

        Rules.Judgement judgement = judge(resource("r", Kind.HANDLES, Unit.COUNT, null, times, values));

        assertEquals(List.of(Rules.SERIES_GAP), codes(judgement));
        assertEquals(Rules.Trend.STABLE, judgement.trend());
        assertEquals(14_000L * 32 + 120_000, judgement.findings().get(0).params().get("firstGapMs"));
    }

    // ---- the estimator ----------------------------------------------------------------------------------------

    /** The reference: every slope as a pair of BigIntegers, ordered by cross products, floor of the quotient by BigInteger. */
    private static long reference(long[] c, long[] v, int from, int to) {
        List<BigInteger[]> slopes = new ArrayList<>();
        for (int i = from; i < to; i++) {
            for (int j = i + 1; j < to; j++) {
                slopes.add(new BigInteger[] {BigInteger.valueOf(v[j] - v[i]), BigInteger.valueOf(c[j] - c[i])});
            }
        }
        slopes.sort((a, b) -> a[0].multiply(b[1]).compareTo(b[0].multiply(a[1])));
        BigInteger[] median = slopes.get((slopes.size() - 1) / 2);
        BigInteger scaled = median[0].multiply(BigInteger.valueOf(60_000));
        BigInteger floor = scaled.subtract(scaled.mod(median[1])).divide(median[1]);
        BigInteger limit = BigInteger.valueOf((1L << 53) - 1);
        return floor.min(limit).max(limit.negate()).longValue();
    }

    @Test
    void givenRandomSeriesOfFixedSeed_whenTheRateIsComputed_thenItEqualsTheBigIntegerReference() {
        Random random = new Random(20261218L);
        for (int round = 0; round < 300; round++) {
            long[] c = new long[32];
            long[] v = new long[32];
            long time = random.nextInt(1000);
            for (int k = 0; k < 32; k++) {
                time += 1 + random.nextInt(round % 3 == 0 ? 3 : 100_000);
                c[k] = time;
                v[k] = switch (round % 4) {
                    case 0 -> random.nextInt(1000);
                    case 1 -> (long) k * random.nextInt(50) + random.nextInt(5);
                    case 2 -> random.nextLong(1L << 53);
                    default -> random.nextBoolean() ? 0 : (1L << 53) - 1;
                };
            }
            assertEquals(reference(c, v, 0, 32), Rules.ratePerMinute(c, v, 0, 32), "round " + round);
            assertEquals(reference(c, v, 24, 32), Rules.ratePerMinute(c, v, 24, 32), "the tail of round " + round);
        }
    }

    @Test
    void givenKnownSeries_whenTheRateIsComputed_thenTheFloorGoesTowardMinusInfinityAndTheClampHolds() {
        long[] c = new long[32];
        long[] up = new long[32];
        long[] down = new long[32];
        long[] flat = new long[32];
        long[] wild = new long[32];
        for (int k = 0; k < 32; k++) {
            c[k] = 7L * (k + 1);
            up[k] = k;
            down[k] = 1000 - k;
            flat[k] = 77;
            wild[k] = (k % 2 == 0) ? 0 : (1L << 53) - 1;
        }
        assertEquals(8571, Rules.ratePerMinute(c, up, 0, 32), "60000 / 7 = 8571.43");
        assertEquals(-8572, Rules.ratePerMinute(c, down, 0, 32), "-60000 / 7 = -8571.43 rounds to -8572");
        assertEquals(0, Rules.ratePerMinute(c, flat, 0, 32));
        long[] jump = new long[32];
        for (int k = 0; k < 32; k++) {
            jump[k] = k < 16 ? 0 : (1L << 53) - 1;
        }
        long[] ones = new long[32];
        Arrays.setAll(ones, k -> k + 1);
        assertEquals((1L << 53) - 1, Rules.ratePerMinute(ones, jump, 0, 32), "a rise of 2^53 - 1 in one millisecond is clamped");
        assertEquals(-((1L << 53) - 1), Rules.ratePerMinute(ones, descending(), 0, 32));
        assertEquals(reference(ones, wild, 0, 32), Rules.ratePerMinute(ones, wild, 0, 32));
    }

    private static long[] descending() {
        long[] v = new long[32];
        for (int k = 0; k < 32; k++) {
            v[k] = k < 16 ? (1L << 53) - 1 : 0;
        }
        return v;
    }

    @Test
    void givenSlopesWithEqualValuesAndTheExtremes_whenCompared_thenTheOrderIsExact() {
        assertEquals(0, Rules.compare(1, 2, 2, 4));
        assertTrue(Rules.compare(1, 3, 1, 2) < 0);
        assertTrue(Rules.compare(-1, 3, -1, 2) > 0);
        assertTrue(Rules.compare(-5, 1, 5, 1) < 0);
        long big = (1L << 54) - 2;
        long den = (1L << 40) - 1;
        assertTrue(Rules.compare(big, den, big - 1, den) > 0, "products over 2^64 are compared in 128 bits");
        assertTrue(Rules.compare(-big, den, -big + 1, den) < 0);
        assertEquals(0, Rules.compare(big, den, big, den));
    }

    // ---- the verdict -------------------------------------------------------------------------------------------

    @Test
    void givenALineExactlyAtTheLimitAndOneStepOver_whenJudged_thenOnlyTheSecondIsALeakWithTheLimitInForce() throws Exception {
        Rules.Judgement at = judge(line("m", 100 * MIB, L_BYTES));
        Rules.Judgement over = judge(line("m", 100 * MIB, L_BYTES + 4));

        assertEquals(L_BYTES, at.ratePerMinute());
        assertEquals(List.of(), codes(at));
        assertEquals(Rules.Trend.STABLE, at.trend());
        assertEquals(L_BYTES + 4, over.ratePerMinute());
        assertEquals(List.of(Rules.BYTES_LEAK_SUSPECTED), codes(over));
        Rules.Finding finding = over.findings().get(0);
        assertEquals(Severity.MEDIUM, finding.severity());
        assertEquals(L_BYTES + 4, finding.params().get("trendBytesPerMinute"));
        assertEquals(L_BYTES, finding.params().get("maxTrendBytesPerMinute"));
        assertEquals(960_000L, finding.params().get("analyzedMs"));
        assertEquals("memory", finding.params().get("resourceKind"));
        assertEquals(over.startLevel(), finding.params().get("startBytes"));
        assertEquals(over.endLevel(), finding.params().get("endBytes"));
        assertEquals(Rules.Trend.GROWING, over.trend());
    }

    @Test
    void givenALineAtFourTimesTheLimit_whenJudged_thenMediumAtFourTimesAndHighOneStepOver() throws Exception {
        Rules.Finding medium = judge(line("m", 100 * MIB, 4 * L_BYTES)).findings().get(0);
        Rules.Finding high = judge(line("m", 100 * MIB, 4 * L_BYTES + 4)).findings().get(0);

        assertEquals(Severity.MEDIUM, medium.severity());
        assertEquals(Severity.HIGH, high.severity());
        assertEquals(Rules.BYTES_LEAK_SUSPECTED, high.code());
    }

    @Test
    void givenTheSameShapeInTheTwoUnits_whenJudged_thenTheTwoFamiliesOfCodesAndParamsAreProduced() throws Exception {
        Rules.Judgement bytes = judge(line("m", 0, 8 * MIB));
        Rules.Judgement items = judge(points("h", Kind.HANDLES, Unit.COUNT, null, k -> 1000 + 40L * k));

        Rules.Finding leakBytes = bytes.findings().get(0);
        Rules.Finding leakItems = items.findings().get(0);
        assertEquals(Rules.BYTES_LEAK_SUSPECTED, leakBytes.code());
        assertEquals(Rules.ITEMS_LEAK_SUSPECTED, leakItems.code());
        assertEquals(
                List.of("analyzedMs", "endItems", "maxTrendItemsPerMinute", "resourceId", "resourceKind", "startItems", "trendItemsPerMinute"),
                leakItems.params().keySet().stream().sorted().toList());
        assertEquals(10L, leakItems.params().get("maxTrendItemsPerMinute"));
        assertEquals(80L, leakItems.params().get("trendItemsPerMinute"));
        assertEquals("handles", leakItems.params().get("resourceKind"));
        assertEquals(Severity.HIGH, leakItems.severity(), "80 is over four times 10");
        assertTrue(leakBytes.params().containsKey("trendBytesPerMinute"));
        assertFalse(leakBytes.params().containsKey("trendItemsPerMinute"));
    }

    @Test
    void givenAResourceWithItsOwnLimit_whenJudged_thenItReplacesThePropertyAndIsInTheFinding() throws Exception {
        Resource own = points("t", Kind.THREADS, Unit.COUNT, 12L, k -> 40L * k);
        Resource declared = points("u", Kind.OTHER, Unit.BYTES, 1L << 40, k -> 40L * k);

        Rules.Analysis analysis = analyze(log(0, own, declared));

        assertEquals(12L, analysis.resources().get(0).limit());
        assertEquals(List.of(Rules.ITEMS_LEAK_SUSPECTED), codes(analysis.resources().get(0)));
        assertEquals(12L, analysis.resources().get(0).findings().get(0).params().get("maxTrendItemsPerMinute"));
        assertEquals(1L << 40, analysis.resources().get(1).limit());
        assertEquals(List.of(), codes(analysis.resources().get(1)));
    }

    @Test
    void givenTheTwoProperties_whenTheyChange_thenTheLimitOfEachUnitFollowsAndNothingElse() throws Exception {
        Resource bytes = line("m", 0, 8 * MIB);
        Resource items = points("h", Kind.HANDLES, Unit.COUNT, null, k -> 40L * k);

        Rules.Analysis strict = Rules.analyze(log(0, bytes, items), new Thresholds(1, 1), () -> false);
        Rules.Analysis lax = Rules.analyze(log(0, bytes, items), new Thresholds(1_048_576, 1_000_000), () -> false);

        assertEquals(MIB, strict.resources().get(0).limit());
        assertEquals(1L, strict.resources().get(1).limit());
        assertEquals(1L << 40, lax.resources().get(0).limit());
        assertEquals(1_000_000L, lax.resources().get(1).limit());
        assertEquals(2, strict.findings().size());
        assertEquals(List.of(), lax.findings());
    }

    // ---- step, plateau, recovery -------------------------------------------------------------------------------

    @Test
    void givenAJumpOfNineAndTenTimesTheLimit_whenJudged_thenOnlyTenTimesIsAStepAndTheRateIsOfTheSeriesWithoutIt() throws Exception {
        long base = 1000 * MIB;
        Rules.Judgement nine = judge(points("g", Kind.GPU_MEMORY, Unit.BYTES, null, k -> k < 16 ? base : base + 10 * L_BYTES - 1));
        Rules.Judgement ten = judge(points("g", Kind.GPU_MEMORY, Unit.BYTES, null, k -> k < 16 ? base : base + 10 * L_BYTES));

        assertEquals(List.of(), codes(nine));
        assertNull(nine.stepSize());
        assertEquals(List.of(Rules.BYTES_STEP_UP), codes(ten));
        Rules.Finding step = ten.findings().get(0);
        assertEquals(Severity.LOW, step.severity());
        assertEquals(10 * L_BYTES, step.params().get("stepBytes"));
        assertEquals(10 * L_BYTES, step.params().get("minStepBytes"));
        assertEquals(15_000L * 33, step.params().get("stepMs"), "the middle of the first bin that holds the new level, c_16");
        assertEquals(10 * L_BYTES, ten.stepSize());
        assertEquals(15_000L * 33, ten.stepMs());
        assertEquals(Rules.Trend.STEP, ten.trend());
        assertEquals(0L, ten.ratePerMinute(), "without the step the series is flat");
        assertEquals(base, ten.startLevel(), "the levels are as measured, with the step in them");
        assertEquals(base + 10 * L_BYTES, ten.endLevel());
        assertEquals(base + 10 * L_BYTES, ten.peakLevel());
    }

    @Test
    void givenARiseThatDoesNotStay_whenJudged_thenItIsNotAStep() throws Exception {
        long base = 1000 * MIB;

        Rules.Judgement judgement = judge(points("g", Kind.MEMORY, Unit.BYTES, null, k -> k >= 10 && k < 20 ? base + 100 * MIB : base));

        assertEquals(List.of(), codes(judgement));
        assertEquals(Rules.Trend.STABLE, judgement.trend());
    }

    @Test
    void givenAStepAndALeakInOneSeries_whenJudged_thenTheyAreTwoFindingsAndTheLeakIsOfTheRampOnly() throws Exception {
        long perMinute = 40 * MIB;
        Resource both = points(
                "m", Kind.MEMORY, Unit.BYTES, null, k -> 500 * MIB + perMinute * (2L * k + 1) / 4 + (k >= 16 ? 2000 * MIB : 0));

        Rules.Judgement judgement = judge(both);

        assertEquals(List.of(Rules.BYTES_LEAK_SUSPECTED, Rules.BYTES_STEP_UP), codes(judgement).stream().sorted().toList());
        assertEquals(Rules.Trend.GROWING, judgement.trend());
        assertTrue(Math.abs(judgement.ratePerMinute() - perMinute) <= perMinute / 20, "the rate is of the ramp: " + judgement.ratePerMinute());
        assertTrue(judgement.stepSize() > 1900 * MIB);
    }

    @Test
    void givenAGrowthThatStopped_whenJudged_thenItIsAPlateauWithoutAFindingAndWithItsRateInTheResult() throws Exception {
        Rules.Judgement judgement = judge(points("m", Kind.MEMORY, Unit.BYTES, null, k -> 100 * MIB + 32 * MIB * Math.min(k, 23)));

        assertEquals(List.of(), codes(judgement));
        assertEquals(Rules.Trend.PLATEAU, judgement.trend());
        assertTrue(judgement.ratePerMinute() > L_BYTES);
        assertEquals(0L, judgement.tailRatePerMinute());
    }

    @Test
    void givenAPlateauAtTheEdgeOfTheTailRule_whenJudged_thenFourTimesTheTailEqualToTheLimitClearsAndOneMoreDoesNot() throws Exception {
        // the last 8 points rise by `t` a minute exactly; 4 * t <= L clears the growth, 4 * t > L does not
        long t = L_BYTES / 4;
        IntToLongFunction cleared = k -> k < 24 ? 100 * MIB + 64 * MIB * k : 100 * MIB + 64 * MIB * 23 + t * (2L * (k - 24)) / 4;
        long over = t + 4;
        IntToLongFunction notCleared = k -> k < 24 ? 100 * MIB + 64 * MIB * k : 100 * MIB + 64 * MIB * 23 + over * (2L * (k - 24)) / 4;

        Rules.Judgement clear = judge(points("m", Kind.MEMORY, Unit.BYTES, null, cleared));
        Rules.Judgement leak = judge(points("m", Kind.MEMORY, Unit.BYTES, null, notCleared));

        assertEquals(t, clear.tailRatePerMinute());
        assertEquals(Rules.Trend.PLATEAU, clear.trend());
        assertEquals(over, leak.tailRatePerMinute());
        assertEquals(Rules.Trend.GROWING, leak.trend());
        assertEquals(List.of(Rules.BYTES_LEAK_SUSPECTED), codes(leak));
    }

    @Test
    void givenAGrowthGivenBack_whenJudged_thenItIsRecoveredWithoutAFindingAndTheEdgeIsAtExactlyHalf() throws Exception {
        // four points at 100 MiB, a ramp of 40 MiB a point up to 1060 MiB at point 27, then the last four points at `end`:
        // start 100, peak 1060, so at least half way back is an end level of 580 MiB or lower
        long half = 580 * MIB;
        Rules.Judgement back = judge(points("m", Kind.MEMORY, Unit.BYTES, null, shape(100 * MIB)));
        Rules.Judgement atHalf = judge(points("m", Kind.MEMORY, Unit.BYTES, null, shape(half)));
        Rules.Judgement almost = judge(points("m", Kind.MEMORY, Unit.BYTES, null, shape(half + 2)));

        assertEquals(List.of(), codes(back));
        assertEquals(Rules.Trend.RECOVERED, back.trend());
        assertTrue(back.ratePerMinute() > L_BYTES);
        assertEquals(Rules.Trend.RECOVERED, atHalf.trend(), "2 * (peak - end) = peak - start is recovered");
        assertEquals(List.of(), codes(atHalf));
        assertTrue(almost.ratePerMinute() > L_BYTES);
        assertEquals(Rules.Trend.PLATEAU, almost.trend(), "one unit under half is not recovered, the tail does not grow: a plateau");
        assertEquals(List.of(), codes(almost));
    }

    private static IntToLongFunction shape(long end) {
        return k -> k < 4 ? 100 * MIB : k < 28 ? 100 * MIB + (k - 3) * 40 * MIB : end;
    }

    @Test
    void givenAResourceThatShrinks_whenJudged_thenItIsStableWithANegativeRate() throws Exception {
        Rules.Judgement judgement = judge(line("m", 10_000 * MIB, -40 * MIB));

        assertEquals(List.of(), codes(judgement));
        assertEquals(Rules.Trend.STABLE, judgement.trend());
        assertEquals(-40 * MIB, judgement.ratePerMinute());
    }

    @Test
    void givenAFlatResourceAndAWobble_whenJudged_thenTheRateIsZeroAndTheTrendStable() throws Exception {
        Rules.Judgement flat = judge(points("m", Kind.MEMORY, Unit.BYTES, null, k -> 700 * MIB));
        Rules.Judgement wobble = judge(points("m", Kind.MEMORY, Unit.BYTES, null, k -> 700 * MIB + ((5L * k) % 7 - 3) * MIB));

        assertEquals(0L, flat.ratePerMinute());
        assertEquals(Rules.Trend.STABLE, flat.trend());
        assertEquals(Rules.Trend.STABLE, wobble.trend());
        assertEquals(List.of(), codes(wobble));
    }

    // ---- properties of the rules (4.7) ----------------------------------------------------------------------------

    @Test
    void givenAShiftOfEveryValueOrEveryTime_whenJudged_thenOnlyTheLevelsChange() throws Exception {
        Resource original = points("m", Kind.MEMORY, Unit.BYTES, null, k -> 700 * MIB + 9 * MIB * k);
        long[] shiftedTimes = original.times().clone();
        long[] shiftedValues = original.values().clone();
        for (int i = 0; i < shiftedTimes.length; i++) {
            shiftedTimes[i] += 7_200_000;
            shiftedValues[i] += 123 * MIB;
        }
        Resource shifted = resource("m", Kind.MEMORY, Unit.BYTES, null, shiftedTimes, shiftedValues);

        Rules.Judgement a = judge(original);
        Rules.Judgement b = judge(shifted);

        assertEquals(a.ratePerMinute(), b.ratePerMinute());
        assertEquals(a.tailRatePerMinute(), b.tailRatePerMinute());
        assertEquals(a.trend(), b.trend());
        assertEquals(a.startLevel() + 123 * MIB, b.startLevel());
        assertEquals(a.endLevel() + 123 * MIB, b.endLevel());
        assertEquals(codes(a), codes(b));
    }

    @Test
    void givenAResourceAddedOrRemoved_whenJudged_thenTheOthersKeepTheirFindings() throws Exception {
        Resource leak = line("a", 100 * MIB, 20 * MIB);
        Resource flat = points("b", Kind.THREADS, Unit.COUNT, null, k -> 12);

        List<Rules.Finding> alone = analyze(log(0, leak)).resources().get(0).findings();
        List<Rules.Finding> together = analyze(log(0, flat, leak)).resources().get(1).findings();

        assertEquals(alone, together);
    }

    @Test
    void givenTheWobbleOfTheSamples_whenALeakStartsAtTheMinutesOfTheProperty_thenTheRateIsWithinOnePercentFromTwentySixRampPoints() throws Exception {
        long perSample = 2_621_440L; // 15 MiB a minute at one sample every ten seconds
        for (int start : new int[] {30, 45, 60, 75, 90}) {
            long[] times = new long[361];
            long[] values = new long[361];
            for (int i = 0; i <= 360; i++) {
                times[i] = 7_200_000L + 10_000L * i;
                values[i] = 800 * MIB + ((5L * i) % 7 - 3) * MIB + perSample * Math.max(0, i - start);
            }

            Rules.Judgement judgement = judge2(resource("m", Kind.MEMORY, Unit.BYTES, null, times, values));

            long exact = 15 * MIB;
            assertTrue(
                    Math.abs(judgement.ratePerMinute() - exact) <= exact / 100,
                    "a leak from sample " + start + " gives " + judgement.ratePerMinute() + " against " + exact);
        }
    }

    private static Rules.Judgement judge2(Resource resource) throws InterruptedException {
        return analyze(log(300_000, resource)).resources().get(0);
    }

    @Test
    void givenTheRulesRunUnderAnotherLocaleAndTimeZone_whenJudged_thenTheResultIsIdentical() throws Exception {
        Resource leak = line("a", 100 * MIB, 20 * MIB);
        Rules.Analysis baseline = analyze(log(0, leak));
        Locale locale = Locale.getDefault();
        TimeZone zone = TimeZone.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"));
            assertEquals(baseline, analyze(log(0, leak)));
        } finally {
            Locale.setDefault(locale);
            TimeZone.setDefault(zone);
        }
    }

    // ---- extremes, cancellation ------------------------------------------------------------------------------------

    @Test
    void givenValuesAlternatingBetweenZeroAndTheLargest_whenJudged_thenNothingOverflowsAndTheRateIsOneOfTheExactOnes() throws Exception {
        long[] times = new long[50_000];
        long[] values = new long[50_000];
        for (int i = 0; i < times.length; i++) {
            times[i] = 20L * i;
            values[i] = i % 2 == 0 ? 0 : (1L << 53) - 1;
        }

        Rules.Judgement judgement = judge(resource("r", Kind.OTHER, Unit.COUNT, null, times, values));

        assertEquals(32, judgement.series().size());
        assertTrue(Math.abs(judgement.ratePerMinute()) <= (1L << 53) - 1);
        assertTrue(judgement.peakLevel() <= (1L << 53) - 1);
    }

    @Test
    void givenTheLargestLegalValuesAndTimes_whenJudged_thenTheRateIsClampedAndTheLevelsAreExact() throws Exception {
        long[] times = new long[64];
        long[] values = new long[64];
        for (int i = 0; i < 64; i++) {
            times[i] = i * 15_000L;
            values[i] = i < 32 ? 0 : (1L << 53) - 1;
        }

        Rules.Judgement judgement = judge(resource("r", Kind.OBJECTS, Unit.COUNT, null, times, values));

        assertEquals((1L << 53) - 1, judgement.peakLevel());
        assertTrue(judgement.findings().stream().anyMatch(f -> f.code().equals(Rules.ITEMS_STEP_UP)));
    }

    @Test
    void givenACancelledRun_whenTheRulesRun_thenTheStopIsNotSwallowed() {
        assertThrows(
                InterruptedException.class,
                () -> Rules.analyze(log(0, line("a", 0, 8)), DEFAULTS, () -> true));
    }

    @Test
    void givenALogWithManyResources_whenAnalyzed_thenEachIsJudgedOnItsOwnInTheOrderOfTheFile() throws Exception {
        List<Resource> resources = new ArrayList<>();
        for (int n = 0; n < 16; n++) {
            resources.add(points("r" + n, Kind.THREADS, Unit.COUNT, null, k -> 5));
        }

        Rules.Analysis analysis = analyze(new SessionLog(null, null, null, 0, resources));

        assertEquals(16, analysis.resources().size());
        assertEquals("r15", analysis.resources().get(15).resource().id());
        assertEquals(List.of(), analysis.findings());
    }
}
