package io.shipcheck.backend.modules.session_stability;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.session_stability.SessionLog.Resource;
import io.shipcheck.backend.modules.session_stability.SessionLog.Unit;
import io.shipcheck.backend.modules.session_stability.SessionLog.Window;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The rules SS4 to SS7 of docs/session-stability.md (section 4), on the model of a valid file: the evidence and the gaps
 * (4.2, 4.4), the 32 bins and their lower medians (4.2), the exact Theil-Sen rate (4.3), the step (4.5) and the verdict with
 * its plateau and recovery (4.6). All arithmetic is on integers: the pairwise slopes are fractions ordered exactly with 128-bit
 * products, the rate is {@code floor(60000 * num / den)} in arbitrary precision, and nothing here is a float, a clock, a
 * random number, a locale or a thread. The same file and the same limits give the same findings and the same numbers.
 *
 * <p>A rate is held clamped to plus or minus 2^53 - 1 (the range of the result and of the findings); the rules compare it
 * only with {@code L}, {@code 4 * L} and {@code 4 * t} against a limit of at most 2^40, so the clamp never changes a verdict:
 * every value over 2^53 - 1 is over every limit, as the exact value is. The class holds no state.
 */
final class Rules {

    static final String RESOURCE_NOT_JUDGED = "session_stability.resource_not_judged";
    static final String SERIES_GAP = "session_stability.series_gap";
    static final String BYTES_STEP_UP = "session_stability.bytes_step_up";
    static final String ITEMS_STEP_UP = "session_stability.items_step_up";
    static final String BYTES_LEAK_SUSPECTED = "session_stability.bytes_leak_suspected";
    static final String ITEMS_LEAK_SUSPECTED = "session_stability.items_leak_suspected";

    /** The window to judge a resource, in milliseconds (4.4). */
    static final long MIN_ANALYZED_MS = 900_000;
    /** The window samples to judge a resource (4.4). */
    static final int MIN_SAMPLES = 64;
    /** The non-empty bins to judge a resource (4.4). */
    static final int MIN_BINS = 24;
    /** The points that give the start and the end levels (4.2). */
    static final int LEVEL_POINTS = 4;
    /** The points of the tail rate: the last quarter of the window (4.3, 4.6). */
    static final int TAIL_POINTS = 8;
    /** A step is at least this many times the limit (4.5). */
    static final long STEP_TIMES_LIMIT = 10;
    /** A leak is {@code high} above this many times the limit (4.6). */
    static final long SEVERE_TIMES_LIMIT = 4;

    private static final long CLAMP = (1L << 53) - 1;
    private static final BigInteger MINUTE_MS = BigInteger.valueOf(60_000);
    private static final int CHECK_EVERY = 8192;

    private Rules() {}

    /** The trend of a resource (4.6), by its wire name in the result document. */
    enum Trend {
        GROWING,
        STEP,
        RECOVERED,
        PLATEAU,
        STABLE,
        NOT_JUDGED;

        String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** A finding of the rules; the module adds the path. */
    record Finding(String code, Severity severity, Map<String, Object> params) {}

    /**
     * What the rules say about one resource: the findings it has, its trend and the statistics of the result document
     * (5.2); the statistics are null where 4 says so ({@code not_judged}; no step).
     *
     * @param limit the limit in force, in the unit per minute (3.2)
     * @param series the 32 bin medians, null for an empty bin; null when not judged
     */
    record Judgement(
            Resource resource,
            Window window,
            long limit,
            Trend trend,
            List<Finding> findings,
            Long startLevel,
            Long endLevel,
            Long peakLevel,
            Long ratePerMinute,
            Long tailRatePerMinute,
            Long stepSize,
            Long stepMs,
            List<Long> series) {}

    /** The judgement of every resource of a file, in the order of the file. */
    record Analysis(List<Judgement> resources) {

        /** The findings of the file, in the order of the resources. */
        List<Finding> findings() {
            List<Finding> all = new ArrayList<>();
            for (Judgement judgement : resources) {
                all.addAll(judgement.findings());
            }
            return all;
        }
    }

    /** Judges every resource of a file that has at least one sample (SS4 to SS7). */
    static Analysis analyze(SessionLog log, Thresholds thresholds, Cancellation cancellation) throws InterruptedException {
        long origin = log.origin();
        List<Judgement> judgements = new ArrayList<>();
        for (Resource resource : log.resources()) {
            cancellation.throwIfCancelled();
            judgements.add(judge(log, origin, resource, thresholds, cancellation));
        }
        return new Analysis(List.copyOf(judgements));
    }

    /** The limit in force of a resource (3.2): its own, or the property of its unit. */
    static long limit(Resource resource, Thresholds thresholds) {
        if (resource.maxGrowthPerMinute() != null) {
            return resource.maxGrowthPerMinute();
        }
        return resource.unit() == Unit.BYTES ? thresholds.bytesPerMinute() : thresholds.itemsPerMinute();
    }

    private static Judgement judge(SessionLog log, long origin, Resource resource, Thresholds thresholds, Cancellation cancellation)
            throws InterruptedException {
        Window window = log.window(resource);
        long limit = limit(resource, thresholds);
        long warmup = log.warmupMs();
        long[] times = resource.times();
        int first = 0;
        while (first < times.length && times[first] - origin < warmup) {
            first++;
        }
        List<Finding> findings = new ArrayList<>();
        if (window.gaps() > 0) {
            long firstGap = 0;
            for (int i = first + 1; i < times.length; i++) {
                if (times[i] - times[i - 1] > SessionLog.GAP_MS) {
                    firstGap = times[i] - origin;
                    break;
                }
            }
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("resourceId", resource.id());
            params.put("sampleGaps", (long) window.gaps());
            params.put("longestSampleGapMs", window.longestGapMs());
            params.put("firstGapMs", firstGap);
            params.put("maxGapMs", SessionLog.GAP_MS);
            findings.add(new Finding(SERIES_GAP, Severity.LOW, params));
        }
        String reason = notJudgedReason(window);
        if (reason != null) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("resourceId", resource.id());
            params.put("notJudgedReason", reason);
            params.put("analyzedMs", window.analyzedMs());
            params.put("minAnalyzedMs", MIN_ANALYZED_MS);
            params.put("windowSamples", (long) window.windowSamples());
            params.put("minSamples", (long) MIN_SAMPLES);
            params.put("binsFilled", (long) window.binsFilled());
            params.put("minBins", (long) MIN_BINS);
            findings.add(new Finding(RESOURCE_NOT_JUDGED, Severity.LOW, params));
            return new Judgement(
                    resource, window, limit, Trend.NOT_JUDGED, List.copyOf(findings), null, null, null, null, null, null, null, null);
        }

        // SS5: the 32 bins, each the lower median of its samples; the points are the non-empty bins in order
        long start = warmup;
        long length = window.analyzedMs();
        long[] pointTimes = new long[SessionLog.BINS];
        long[] points = new long[SessionLog.BINS];
        Long[] series = new Long[SessionLog.BINS];
        int m = 0;
        int sinceCheck = 0;
        long[] values = resource.values();
        for (int i = first; i < times.length; ) {
            int bin = bin(times[i] - origin, start, length);
            int j = i + 1;
            while (j < times.length && bin(times[j] - origin, start, length) == bin) {
                j++;
            }
            long[] slice = Arrays.copyOfRange(values, i, j);
            Arrays.sort(slice);
            pointTimes[m] = center(start, length, bin);
            points[m] = slice[(slice.length - 1) / 2];
            series[bin] = points[m];
            m++;
            sinceCheck += j - i;
            if (sinceCheck >= CHECK_EVERY) {
                sinceCheck = 0;
                cancellation.throwIfCancelled();
            }
            i = j;
        }
        long[] measured = Arrays.copyOf(points, m);
        long[] c = Arrays.copyOf(pointTimes, m);
        long startLevel = lowerMedian(measured, 0, LEVEL_POINTS);
        long endLevel = lowerMedian(measured, m - LEVEL_POINTS, m);
        long peakLevel = max(measured);

        // SS6: the step (4.5), on the increments between neighbouring points
        long[] increments = new long[m - 1];
        for (int j = 0; j < m - 1; j++) {
            increments[j] = measured[j + 1] - measured[j];
        }
        long typical = lowerMedian(increments, 0, increments.length);
        long excess = Long.MIN_VALUE;
        int at = -1;
        for (int j = 0; j < increments.length; j++) {
            if (increments[j] - typical > excess) {
                excess = increments[j] - typical;
                at = j;
            }
        }
        boolean step = excess >= STEP_TIMES_LIMIT * limit && 2 * (endLevel - measured[at]) >= excess;
        long stepMs = step ? c[at + 1] : 0;
        long[] judged = measured;
        if (step) {
            judged = measured.clone();
            for (int k = at + 1; k < m; k++) {
                judged[k] -= excess;
            }
        }
        boolean bytes = resource.unit() == Unit.BYTES;
        if (step) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("resourceId", resource.id());
            params.put("resourceKind", resource.kind().wire());
            params.put(bytes ? "stepBytes" : "stepItems", excess);
            params.put(bytes ? "minStepBytes" : "minStepItems", STEP_TIMES_LIMIT * limit);
            params.put("stepMs", stepMs);
            findings.add(new Finding(bytes ? BYTES_STEP_UP : ITEMS_STEP_UP, Severity.LOW, params));
        }

        // SS7: the verdict on the series without the step (4.6)
        long rate = ratePerMinute(c, judged, 0, m);
        long tail = ratePerMinute(c, judged, m - TAIL_POINTS, m);
        long startJudged = lowerMedian(judged, 0, LEVEL_POINTS);
        long endJudged = lowerMedian(judged, m - LEVEL_POINTS, m);
        long peakJudged = max(judged);
        boolean growing = rate > limit;
        boolean plateau = 4 * tail <= limit;
        boolean recovered = peakJudged > startJudged && 2 * (peakJudged - endJudged) >= peakJudged - startJudged;
        Trend trend;
        if (growing && !plateau && !recovered) {
            trend = Trend.GROWING;
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("resourceId", resource.id());
            params.put("resourceKind", resource.kind().wire());
            params.put(bytes ? "trendBytesPerMinute" : "trendItemsPerMinute", rate);
            params.put(bytes ? "maxTrendBytesPerMinute" : "maxTrendItemsPerMinute", limit);
            params.put(bytes ? "startBytes" : "startItems", startLevel);
            params.put(bytes ? "endBytes" : "endItems", endLevel);
            params.put("analyzedMs", length);
            Severity severity = rate > SEVERE_TIMES_LIMIT * limit ? Severity.HIGH : Severity.MEDIUM;
            findings.add(new Finding(bytes ? BYTES_LEAK_SUSPECTED : ITEMS_LEAK_SUSPECTED, severity, params));
        } else if (step) {
            trend = Trend.STEP;
        } else if (growing && recovered) {
            trend = Trend.RECOVERED;
        } else if (growing && plateau) {
            trend = Trend.PLATEAU;
        } else {
            trend = Trend.STABLE;
        }
        List<Long> described = new ArrayList<>(SessionLog.BINS);
        for (Long value : series) {
            described.add(value);
        }
        return new Judgement(
                resource,
                window,
                limit,
                trend,
                List.copyOf(findings),
                startLevel,
                endLevel,
                peakLevel,
                rate,
                tail,
                step ? excess : null,
                step ? stepMs : null,
                Collections.unmodifiableList(described));
    }

    /** The first failing reason of 4.4, or null when the resource has the evidence to be judged. */
    static String notJudgedReason(Window window) {
        if (window.analyzedMs() < MIN_ANALYZED_MS) {
            return "too_short";
        }
        if (window.windowSamples() < MIN_SAMPLES) {
            return "too_few_samples";
        }
        if (window.binsFilled() < MIN_BINS) {
            return "too_few_bins";
        }
        return null;
    }

    /**
     * The bin of a window sample at {@code x}: {@code min(31, floor((x - a) * 32 / D))}, or 0 for a window of length 0
     * (4.2). {@code (x - a) * 32} is below 2^46.
     */
    static int bin(long x, long start, long length) {
        if (length == 0) {
            return 0;
        }
        return (int) Math.min(SessionLog.BINS - 1, (x - start) * SessionLog.BINS / length);
    }

    /** The time of the middle of a bin: {@code a + floor((2k + 1) * D / 64)} (4.2). */
    static long center(long start, long length, int bin) {
        return start + (2L * bin + 1) * length / (2L * SessionLog.BINS);
    }

    /** The lower median of {@code values[from..to)}: sorted ascending, the element at index {@code (n - 1) div 2}. */
    static long lowerMedian(long[] values, int from, int to) {
        long[] sorted = Arrays.copyOfRange(values, from, to);
        Arrays.sort(sorted);
        return sorted[(sorted.length - 1) / 2];
    }

    private static long max(long[] values) {
        long largest = Long.MIN_VALUE;
        for (long value : values) {
            largest = Math.max(largest, value);
        }
        return largest;
    }

    /**
     * The Theil-Sen rate of the points {@code from} to {@code to - 1} (4.3): the lower median of the slopes of every pair,
     * ordered exactly, as {@code floor(60000 * num / den)} (toward minus infinity), clamped to plus or minus 2^53 - 1. The
     * times must be strictly increasing and at least two points are needed.
     */
    static long ratePerMinute(long[] c, long[] v, int from, int to) {
        int count = to - from;
        int pairs = count * (count - 1) / 2;
        long[] nums = new long[pairs];
        long[] dens = new long[pairs];
        Integer[] order = new Integer[pairs];
        int n = 0;
        for (int i = from; i < to; i++) {
            for (int j = i + 1; j < to; j++) {
                nums[n] = v[j] - v[i];
                dens[n] = c[j] - c[i];
                order[n] = n;
                n++;
            }
        }
        Arrays.sort(order, (a, b) -> compare(nums[a], dens[a], nums[b], dens[b]));
        int median = order[(pairs - 1) / 2];
        BigInteger[] quotient = BigInteger.valueOf(nums[median])
                .multiply(MINUTE_MS)
                .divideAndRemainder(BigInteger.valueOf(dens[median]));
        BigInteger rate = quotient[1].signum() < 0 ? quotient[0].subtract(BigInteger.ONE) : quotient[0];
        if (rate.compareTo(BigInteger.valueOf(CLAMP)) > 0) {
            return CLAMP;
        }
        if (rate.compareTo(BigInteger.valueOf(-CLAMP)) < 0) {
            return -CLAMP;
        }
        return rate.longValue();
    }

    /**
     * {@code a/b} against {@code c/d} for positive {@code b} and {@code d}: the signs of {@code a * d} and {@code c * b} in
     * 128 bits, no division and no rounding.
     */
    static int compare(long a, long b, long c, long d) {
        long highLeft = Math.multiplyHigh(a, d);
        long highRight = Math.multiplyHigh(c, b);
        if (highLeft != highRight) {
            return Long.compare(highLeft, highRight);
        }
        return Long.compareUnsigned(a * d, c * b);
    }
}
