package io.shipcheck.backend.modules.performance_budget;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.performance_budget.Capture.BudgetEntry;
import io.shipcheck.backend.modules.performance_budget.Capture.Frames;
import io.shipcheck.backend.modules.performance_budget.Model.Visit;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The rules PB4 to PB8 of docs/performance-budget.md (section 4) over one capture that was read and has frames: sustained
 * low FPS on a 500 ms window, frame-time spikes, the draw-call ceiling, the memory ceiling and growth, and the structure
 * over time (gaps, scenes without frames). Pure and deterministic: integers only, no clock, no locale, no randomness. Every
 * pass is linear in the frames (the percentiles sort a copy of at most 250000 integers); cancellation is checked at least
 * every 10000 frames.
 */
final class Rules {

    static final String LOW_FPS_SUSTAINED = "performance_budget.low_fps_sustained";
    static final String FRAME_SPIKES = "performance_budget.frame_spikes";
    static final String DRAW_CALLS_OVER = "performance_budget.draw_calls_over";
    static final String MEMORY_OVER = "performance_budget.memory_over";
    static final String MEMORY_GROWTH = "performance_budget.memory_growth";
    static final String CAPTURE_GAP = "performance_budget.capture_gap";
    static final String SCENE_NOT_CAPTURED = "performance_budget.scene_not_captured";

    /** The smoothing window, in microseconds of frame time (4.8). */
    static final long WINDOW_US = 500_000;
    /** A gap is more than this between the end of a frame and the start of the next (4.8). */
    static final long GAP_US = 250_000;
    static final int MIN_DRAW_FRAMES = 30;
    static final int MIN_GROWTH_FRAMES = 300;
    static final long MIN_GROWTH_US = 30_000_000L;
    /** A spike this long is a freeze: {@code high} (4.4). */
    static final long FREEZE_US = 500_000;
    static final int SLOTS = 16;
    static final int SPANS = 4;
    static final long MIB = 1_048_576L;
    static final long WIDEST = (1L << 53) - 1;
    private static final int CHECK_EVERY = 10_000;

    private Rules() {}

    record Finding(String code, Severity severity, Map<String, Object> params) {}

    /**
     * @param findings in rule order, scene by scene
     * @param scenes the entry of the result document of each scene by its index, null for a scene without a frame
     * @param withFindings the ids of the scenes that have a finding
     */
    record Analysis(List<Finding> findings, List<Map<String, Object>> scenes, Set<String> withFindings) {}

    /** The budget in force of a scene (3.2 and 3.3): null where the rule is off. */
    record Budget(
            Integer minFps,
            Integer sustainMs,
            Integer spikeMs,
            Integer maxSpikes,
            Integer maxDrawCalls,
            Integer maxMemoryMiB,
            Integer maxGrowthMiBPerMin) {

        Map<String, Object> toDocument() {
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("minFps", number(minFps));
            document.put("sustainMs", number(sustainMs));
            document.put("spikeMs", number(spikeMs));
            document.put("maxSpikes", number(maxSpikes));
            document.put("maxDrawCalls", number(maxDrawCalls));
            document.put("maxMemoryBytes", maxMemoryMiB == null ? null : (Object) (maxMemoryMiB * MIB));
            document.put("maxGrowthBytesPerMinute", maxGrowthMiBPerMin == null ? null : (Object) (maxGrowthMiBPerMin * MIB));
            return document;
        }

        private static Long number(Integer value) {
            return value == null ? null : (long) value;
        }
    }

    /** Scene entry over {@code default} over the property over none, member by member. */
    static Budget resolve(Capture capture, int scene, Thresholds thresholds) {
        BudgetEntry own = capture.budget().scenes().get(scene);
        BudgetEntry def = capture.budget().defaults();
        return new Budget(
                pick(BudgetEntry::minFps, own, def, thresholds.minFps()),
                pick(BudgetEntry::sustainMs, own, def, thresholds.sustainMs()),
                pick(BudgetEntry::spikeMs, own, def, thresholds.spikeMs()),
                pick(BudgetEntry::maxSpikes, own, def, thresholds.maxSpikes()),
                pick(BudgetEntry::maxDrawCalls, own, def, null),
                pick(BudgetEntry::maxMemoryMiB, own, def, null),
                pick(BudgetEntry::maxMemoryGrowthMiBPerMin, own, def, null));
    }

    private static Integer pick(Function<BudgetEntry, Integer> member, BudgetEntry own, BudgetEntry def, Integer property) {
        if (own != null && member.apply(own) != null) {
            return member.apply(own);
        }
        if (def != null && member.apply(def) != null) {
            return member.apply(def);
        }
        return property;
    }

    static Analysis analyze(Capture capture, Model model, Thresholds thresholds, Cancellation cancellation)
            throws InterruptedException {
        int count = capture.scenes().size();
        List<List<Visit>> visitsOf = new ArrayList<>();
        for (int s = 0; s < count; s++) {
            visitsOf.add(new ArrayList<>());
        }
        for (Visit visit : model.visitList()) {
            visitsOf.get(visit.scene()).add(visit);
        }
        List<Finding> findings = new ArrayList<>();
        List<Map<String, Object>> scenes = new ArrayList<>();
        Set<String> with = new HashSet<>();
        for (int s = 0; s < count; s++) {
            cancellation.throwIfCancelled();
            String id = capture.scenes().get(s);
            int before = findings.size();
            if (model.scenes().get(s).frames() == 0) {
                scenes.add(null);
                findings.add(new Finding(SCENE_NOT_CAPTURED, Severity.MEDIUM, params("sceneId", id)));
            } else {
                scenes.add(scene(capture, model, s, visitsOf.get(s), resolve(capture, s, thresholds), findings, cancellation));
            }
            if (findings.size() > before) {
                with.add(id);
            }
        }
        return new Analysis(List.copyOf(findings), java.util.Collections.unmodifiableList(scenes), Set.copyOf(with));
    }

    // ---- one scene ---------------------------------------------------------------------------------

    private static Map<String, Object> scene(
            Capture capture,
            Model model,
            int index,
            List<Visit> visits,
            Budget budget,
            List<Finding> findings,
            Cancellation cancellation)
            throws InterruptedException {
        Frames frames = capture.frames();
        String id = capture.scenes().get(index);
        int[] set = frameSet(visits, model.scenes().get(index).frames(), cancellation);
        long origin = model.originUs();
        Map<String, Object> scene = new LinkedHashMap<>();
        scene.put("id", id);
        scene.put("visits", (long) visits.size());
        scene.put("frames", (long) set.length);
        scene.put("durationMs", Summary.milliseconds(model.scenes().get(index).sumFrameTimeUs()));
        scene.put("budget", budget.toDocument());

        int[] sortedFt = new int[set.length];
        for (int k = 0; k < set.length; k++) {
            check(k, cancellation);
            sortedFt[k] = frames.frameTime[set[k]];
        }
        cancellation.throwIfCancelled();
        Arrays.sort(sortedFt);
        Map<String, Object> times = new LinkedHashMap<>();
        times.put("p50", (long) sortedFt[rank(50, set.length) - 1]);
        times.put("p95", (long) sortedFt[rank(95, set.length) - 1]);
        times.put("p99", (long) sortedFt[rank(99, set.length) - 1]);
        times.put("max", (long) sortedFt[set.length - 1]);
        scene.put("frameTimeUs", times);

        Windows windows = windows(frames, visits, origin, budget, cancellation);
        if (windows.runs > 0) {
            long startMs = Summary.milliseconds(frames.time[windows.longestFirst] - origin);
            Map<String, Object> low = new LinkedHashMap<>();
            low.put("runs", (long) windows.runs);
            low.put("longestMs", Summary.milliseconds(windows.longestUs));
            low.put("lowestFps", windows.lowestFps);
            low.put("firstFrameIndex", (long) windows.longestFirst);
            low.put("startMs", startMs);
            low.put("spans", windows.spans);
            scene.put("lowFps", low);
            Map<String, Object> params = params("sceneId", id);
            params.put("minFps", (long) budget.minFps());
            params.put("sustainMs", (long) budget.sustainMs());
            params.put("lowFpsRuns", (long) windows.runs);
            params.put("longestLowFpsMs", Summary.milliseconds(windows.longestUs));
            params.put("lowestFps", windows.lowestFps);
            params.put("firstFrameIndex", (long) windows.longestFirst);
            params.put("startMs", startMs);
            findings.add(new Finding(
                    LOW_FPS_SUSTAINED,
                    2 * windows.lowestFps < budget.minFps() ? Severity.HIGH : Severity.MEDIUM,
                    params));
        } else {
            scene.put("lowFps", null);
        }

        spikes(frames, set, origin, id, budget, scene, findings, cancellation);
        drawCalls(frames, set, origin, id, budget, scene, findings, cancellation);
        memory(frames, set, visits, origin, id, budget, scene, findings, cancellation);

        if (windows.gaps > 0) {
            Map<String, Object> gaps = new LinkedHashMap<>();
            gaps.put("count", (long) windows.gaps);
            gaps.put("longestMs", Summary.milliseconds(windows.longestGapUs));
            scene.put("gaps", gaps);
            Map<String, Object> params = params("sceneId", id);
            params.put("gaps", (long) windows.gaps);
            params.put("longestGapMs", Summary.milliseconds(windows.longestGapUs));
            params.put("firstFrameIndex", (long) windows.firstGapFrame);
            params.put("startMs", Summary.milliseconds(frames.time[windows.firstGapFrame] - origin));
            findings.add(new Finding(CAPTURE_GAP, Severity.MEDIUM, params));
        } else {
            scene.put("gaps", null);
        }
        scene.put("strip", strip(frames, set, cancellation));
        return scene;
    }

    private static Map<String, Object> params(String name, Object value) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(name, value);
        return params;
    }

    /** The frames of the scene over all its visits, in order. */
    private static int[] frameSet(List<Visit> visits, long frames, Cancellation cancellation)
            throws InterruptedException {
        int[] set = new int[(int) frames];
        int k = 0;
        for (Visit visit : visits) {
            for (int i = visit.from(); i < visit.to(); i++) {
                check(k, cancellation);
                set[k++] = i;
            }
        }
        return set;
    }

    /** Looks at the stop request every {@link #CHECK_EVERY} items of a per-frame loop (4.9). */
    private static void check(int index, Cancellation cancellation) throws InterruptedException {
        if (index % CHECK_EVERY == CHECK_EVERY - 1) {
            cancellation.throwIfCancelled();
        }
    }

    /** 1-based nearest rank: {@code ceil(p * n / 100)}. */
    static int rank(int percent, int n) {
        return (int) (((long) percent * n + 99) / 100);
    }

    // ---- PB4 and PB8: windows, stretches and gaps ------------------------------------------------------

    private static final class Windows {
        int runs;
        long longestUs;
        int longestFirst;
        long lowestFps = Long.MAX_VALUE;
        final List<Object> spans = new ArrayList<>();
        int gaps;
        long longestGapUs;
        int firstGapFrame;

        // the stretch being followed
        boolean in;
        int first;
        long duration;
        long lowest;
    }

    private static Windows windows(Frames frames, List<Visit> visits, long origin, Budget budget, Cancellation cancellation)
            throws InterruptedException {
        Windows w = new Windows();
        long sustainUs = budget.sustainMs() * 1000L;
        long minFps = budget.minFps();
        int seen = 0;
        for (Visit visit : visits) {
            int l = visit.from();
            long window = 0;
            long total = 0;
            for (int i = visit.from(); i < visit.to(); i++) {
                if (++seen % CHECK_EVERY == 0) {
                    cancellation.throwIfCancelled();
                }
                if (i > visit.from()) {
                    long gap = frames.time[i] - frames.time[i - 1] - frames.frameTime[i - 1];
                    if (gap > GAP_US) {
                        close(w, frames, origin, sustainUs);
                        l = i;
                        window = 0;
                        total = 0;
                        if (w.gaps++ == 0) {
                            w.firstGapFrame = i;
                        }
                        w.longestGapUs = Math.max(w.longestGapUs, gap);
                    }
                }
                window += frames.frameTime[i];
                total += frames.frameTime[i];
                boolean slow = false;
                long fps = 0;
                if (total >= WINDOW_US) {
                    while (window - frames.frameTime[l] >= WINDOW_US) {
                        window -= frames.frameTime[l];
                        l++;
                    }
                    long n = i - l + 1;
                    slow = n * 1_000_000L < minFps * window;
                    fps = n * 1_000_000L / window;
                }
                if (slow) {
                    if (!w.in) {
                        w.in = true;
                        w.first = i;
                        w.duration = 0;
                        w.lowest = Long.MAX_VALUE;
                    }
                    w.duration += frames.frameTime[i];
                    w.lowest = Math.min(w.lowest, fps);
                } else {
                    close(w, frames, origin, sustainUs);
                }
            }
            close(w, frames, origin, sustainUs);
        }
        return w;
    }

    /** Ends the stretch being followed; it counts when it lasted more than {@code sustainMs}. */
    private static void close(Windows w, Frames frames, long origin, long sustainUs) {
        if (!w.in) {
            return;
        }
        w.in = false;
        if (w.duration <= sustainUs) {
            return;
        }
        w.runs++;
        if (w.duration > w.longestUs) {
            w.longestUs = w.duration;
            w.longestFirst = w.first;
        }
        w.lowestFps = Math.min(w.lowestFps, w.lowest);
        if (w.spans.size() < SPANS) {
            w.spans.add(List.of(Summary.milliseconds(frames.time[w.first] - origin), Summary.milliseconds(w.duration)));
        }
    }

    // ---- PB5 -------------------------------------------------------------------------------------------

    private static void spikes(
            Frames frames,
            int[] set,
            long origin,
            String id,
            Budget budget,
            Map<String, Object> scene,
            List<Finding> findings,
            Cancellation cancellation)
            throws InterruptedException {
        long limit = budget.spikeMs() * 1000L;
        long count = 0;
        int first = -1;
        long worst = 0;
        for (int k = 0; k < set.length; k++) {
            check(k, cancellation);
            int i = set[k];
            long ft = frames.frameTime[i];
            worst = Math.max(worst, ft);
            if (ft > limit && count++ == 0) {
                first = i;
            }
        }
        Map<String, Object> statistic = new LinkedHashMap<>();
        statistic.put("frames", count);
        statistic.put("worstMs", count == 0 ? null : (Object) Summary.milliseconds(worst));
        scene.put("spikes", statistic);
        if (count > budget.maxSpikes()) {
            Map<String, Object> params = params("sceneId", id);
            params.put("spikeMs", (long) budget.spikeMs());
            params.put("maxSpikes", (long) budget.maxSpikes());
            params.put("spikeFrames", count);
            params.put("worstFrameMs", Summary.milliseconds(worst));
            params.put("firstFrameIndex", (long) first);
            params.put("startMs", Summary.milliseconds(frames.time[first] - origin));
            findings.add(new Finding(FRAME_SPIKES, worst >= FREEZE_US ? Severity.HIGH : Severity.MEDIUM, params));
        }
    }

    // ---- PB6 -------------------------------------------------------------------------------------------

    private static void drawCalls(
            Frames frames,
            int[] set,
            long origin,
            String id,
            Budget budget,
            Map<String, Object> scene,
            List<Finding> findings,
            Cancellation cancellation)
            throws InterruptedException {
        if (frames.drawCalls == null || set.length < MIN_DRAW_FRAMES) {
            scene.put("drawCalls", null);
            return;
        }
        int[] sorted = new int[set.length];
        for (int k = 0; k < set.length; k++) {
            check(k, cancellation);
            sorted[k] = frames.drawCalls[set[k]];
        }
        cancellation.throwIfCancelled();
        Arrays.sort(sorted);
        long p50 = sorted[rank(50, set.length) - 1];
        long p95 = sorted[rank(95, set.length) - 1];
        long peak = sorted[set.length - 1];
        Map<String, Object> statistic = new LinkedHashMap<>();
        statistic.put("p50", p50);
        statistic.put("p95", p95);
        statistic.put("peak", peak);
        scene.put("drawCalls", statistic);
        if (budget.maxDrawCalls() != null && p95 > budget.maxDrawCalls()) {
            long max = budget.maxDrawCalls();
            int first = -1;
            for (int k = 0; k < set.length; k++) {
                check(k, cancellation);
                int i = set[k];
                if (frames.drawCalls[i] > max) {
                    first = i;
                    break;
                }
            }
            Map<String, Object> params = params("sceneId", id);
            params.put("maxDrawCalls", max);
            params.put("drawCallsP95", p95);
            params.put("peakDrawCalls", peak);
            params.put("firstFrameIndex", (long) first);
            params.put("startMs", Summary.milliseconds(frames.time[first] - origin));
            findings.add(new Finding(DRAW_CALLS_OVER, p95 * 2 > max * 3 ? Severity.HIGH : Severity.MEDIUM, params));
        }
    }

    // ---- PB7 -------------------------------------------------------------------------------------------

    private static void memory(
            Frames frames,
            int[] set,
            List<Visit> visits,
            long origin,
            String id,
            Budget budget,
            Map<String, Object> scene,
            List<Finding> findings,
            Cancellation cancellation)
            throws InterruptedException {
        if (frames.memory == null) {
            scene.put("memory", null);
            return;
        }
        long peak = 0;
        for (int k = 0; k < set.length; k++) {
            check(k, cancellation);
            peak = Math.max(peak, frames.memory[set[k]]);
        }
        if (budget.maxMemoryMiB() != null) {
            long ceiling = budget.maxMemoryMiB() * MIB;
            if (peak > ceiling) {
                int first = -1;
                for (int k = 0; k < set.length; k++) {
                    check(k, cancellation);
                    int i = set[k];
                    if (frames.memory[i] > ceiling) {
                        first = i;
                        break;
                    }
                }
                Map<String, Object> params = params("sceneId", id);
                params.put("maxMemoryBytes", ceiling);
                params.put("peakMemoryBytes", peak);
                params.put("firstFrameIndex", (long) first);
                params.put("startMs", Summary.milliseconds(frames.time[first] - origin));
                findings.add(new Finding(MEMORY_OVER, peak * 4 > ceiling * 5 ? Severity.HIGH : Severity.MEDIUM, params));
            }
        }
        // growth within one visit: the largest rate among the visits that have the evidence (4.6)
        BigInteger best = null;
        long bestStart = 0;
        long bestEnd = 0;
        int bestFirst = -1;
        for (Visit visit : visits) {
            int m = visit.to() - visit.from();
            if (m < MIN_GROWTH_FRAMES) {
                continue;
            }
            long sumUs = 0;
            for (int i = visit.from(); i < visit.to(); i++) {
                check(i - visit.from(), cancellation);
                sumUs += frames.frameTime[i];
            }
            if (sumUs < MIN_GROWTH_US) {
                continue;
            }
            int h = m / 10;
            cancellation.throwIfCancelled();
            long start = median(frames.memory, visit.from(), h);
            long end = median(frames.memory, visit.to() - h, h);
            if (end <= start) {
                continue;
            }
            long dt = frames.time[visit.from() + m - h + h / 2] - frames.time[visit.from() + h / 2];
            BigInteger rate = rate(end - start, dt);
            if (best == null || rate.compareTo(best) > 0) {
                best = rate;
                bestStart = start;
                bestEnd = end;
                bestFirst = visit.from();
            }
        }
        Map<String, Object> statistic = new LinkedHashMap<>();
        statistic.put("peakBytes", peak);
        statistic.put("startBytes", best == null ? null : (Object) bestStart);
        statistic.put("endBytes", best == null ? null : (Object) bestEnd);
        long written = best == null ? 0 : best.min(BigInteger.valueOf(WIDEST)).longValueExact();
        statistic.put("growthBytesPerMinute", best == null ? null : (Object) written);
        scene.put("memory", statistic);
        if (best != null && budget.maxGrowthMiBPerMin() != null) {
            BigInteger limit = BigInteger.valueOf(budget.maxGrowthMiBPerMin() * MIB);
            if (best.compareTo(limit) > 0) {
                Map<String, Object> params = params("sceneId", id);
                params.put("maxGrowthBytesPerMinute", limit.longValueExact());
                params.put("growthBytesPerMinute", written);
                params.put("memoryStartBytes", bestStart);
                params.put("memoryEndBytes", bestEnd);
                params.put("firstFrameIndex", (long) bestFirst);
                params.put("startMs", Summary.milliseconds(frames.time[bestFirst] - origin));
                boolean severe = best.compareTo(limit.multiply(BigInteger.valueOf(4))) > 0;
                findings.add(new Finding(MEMORY_GROWTH, severe ? Severity.HIGH : Severity.MEDIUM, params));
            }
        }
    }

    /** Bytes per minute, exact: {@code diff * 60000000 / dt}, floor (the product can pass 2^63). */
    static BigInteger rate(long diff, long dt) {
        return BigInteger.valueOf(diff).multiply(BigInteger.valueOf(60_000_000L)).divide(BigInteger.valueOf(dt));
    }

    /**
     * The start-up proof of the three numeric helpers on constants: the nearest-rank percentile, the exact rate and the
     * window rule (a constant capture of twenty frames of 40000 microseconds is slow from its thirteenth frame).
     */
    static boolean selfTest(Capture capture, Model model, Cancellation cancellation) throws InterruptedException {
        if (rank(95, 30) != 29 || rank(50, 1) != 1 || rank(99, 100) != 99) {
            return false;
        }
        if (!rate((1L << 40) - 1, 1).equals(BigInteger.valueOf((1L << 40) - 1).multiply(BigInteger.valueOf(60_000_000L)))) {
            return false;
        }
        Analysis analysis = analyze(capture, model, new Thresholds(30, 0, 100, 0), cancellation);
        if (analysis.findings().size() != 1 || !LOW_FPS_SUSTAINED.equals(analysis.findings().get(0).code())) {
            return false;
        }
        Map<String, Object> params = analysis.findings().get(0).params();
        return Long.valueOf(25).equals(params.get("lowestFps"))
                && Long.valueOf(12).equals(params.get("firstFrameIndex"))
                && Long.valueOf(320).equals(params.get("longestLowFpsMs"));
    }

    /** The nearest-rank median of {@code count} values from {@code from}. */
    static long median(long[] values, int from, int count) {
        long[] copy = Arrays.copyOfRange(values, from, from + count);
        Arrays.sort(copy);
        return copy[rank(50, count) - 1];
    }

    // ---- the strip -------------------------------------------------------------------------------------

    private static Map<String, Object> strip(Frames frames, int[] set, Cancellation cancellation)
            throws InterruptedException {
        long[] sum = new long[SLOTS];
        long[] max = new long[SLOTS];
        long[] n = new long[SLOTS];
        for (int k = 0; k < set.length; k++) {
            check(k, cancellation);
            int slot = (int) Math.min(SLOTS - 1, (long) k * SLOTS / set.length);
            long ft = frames.frameTime[set[k]];
            sum[slot] += ft;
            max[slot] = Math.max(max[slot], ft);
            n[slot]++;
        }
        List<Object> avg = new ArrayList<>();
        List<Object> peak = new ArrayList<>();
        for (int slot = 0; slot < SLOTS; slot++) {
            avg.add(n[slot] == 0 ? null : (Object) (sum[slot] / n[slot]));
            peak.add(n[slot] == 0 ? null : (Object) max[slot]);
        }
        Map<String, Object> strip = new LinkedHashMap<>();
        strip.put("avgUs", avg);
        strip.put("maxUs", peak);
        return strip;
    }
}
