package io.shipcheck.backend.modules.input_sequence;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.input_sequence.Recording.Control;
import io.shipcheck.backend.modules.input_sequence.Recording.ControlType;
import io.shipcheck.backend.modules.input_sequence.Recording.Device;
import io.shipcheck.backend.modules.input_sequence.Recording.DeviceKind;
import io.shipcheck.backend.modules.input_sequence.Recording.Rows;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The rules IS4 to IS6 of docs/input-sequence.md, section 4: axis consistency (reach, asymmetry, the two axes of a
 * stick), the dead zone (the steady samples of the greedy partition into holds) and the response (the latency between a
 * step of the raw input and the game's answer). Pure and deterministic: integers only (D5), no clock, no randomness, no
 * locale; the same recording and thresholds give the same statistics and findings in the same order.
 *
 * <p>Every loop is linear in the rows of the control: the holds partition the rows, a hold gives at most 40 samples, the
 * row of {@code applied} in force at a sample is found by a pointer that only moves forward, and the answer to an onset
 * by an index of the next active row built in one pass. The stop request is looked at every {@value #CHECK_EVERY}
 * steps, so at least every 10000 rows.
 */
final class Rules {

    /** Steps between two looks at the stop request. */
    static final int CHECK_EVERY = 8192;

    /** The steady band around the base of a hold, in millionths (20 permille, 4.2). */
    static final int STEADY_BAND = 20_000;

    /** The settle time of a steady sample, in microseconds (250 ms), and the most samples of one hold (4.2). */
    static final long SETTLE = 250_000L;

    static final int MAX_SAMPLES_PER_HOLD = 40;

    /** An active row (reach), the rest level and the answer level, in millionths (100 permille). */
    static final int ACTIVE = 100_000;

    /** The onset level, in millionths (500 permille). */
    static final int ONSET = 500_000;

    /** The response window in microseconds (500 ms). */
    static final long WINDOW = 500_000L;

    /** The evidence of 4.3 to 4.5. */
    static final int MIN_ACTIVE_ROWS = 20;

    static final int MIN_PAIRS = 20;
    static final int MIN_LEAKED = 10;
    static final int MIN_ONSETS = 5;

    /** The buckets of the transfer curve (4.4). */
    static final int CURVE_BUCKETS = 16;

    private static final int WIDTH = RecordingReader.MAX_CONTROLS;

    static final String DEAD_ZONE_LARGE = "input_sequence.dead_zone_large";
    static final String DEAD_ZONE_SMALL = "input_sequence.dead_zone_small";
    static final String AXES_DEAD_ZONE_MISMATCH = "input_sequence.axes_dead_zone_mismatch";
    static final String AXIS_ASYMMETRIC = "input_sequence.axis_asymmetric";
    static final String AXES_RANGE_MISMATCH = "input_sequence.axes_range_mismatch";
    static final String RESPONSE_SLOW = "input_sequence.response_slow";
    static final String INPUT_IGNORED = "input_sequence.input_ignored";

    /** A finding of a rule: the code, the severity and the params; the module adds the path. */
    record Finding(String code, Severity severity, Map<String, Object> params) {}

    /** {@code response} of 5.2: the measured onsets, the unanswered ones and the percentiles (null under five answers). */
    record Response(long onsets, long unanswered, Long p50Ms, Long p95Ms) {}

    /**
     * What is known of one control that has at least one row (5.2). A member that is {@code null} is "not computed or not
     * enough data", never a zero.
     */
    static final class Stats {
        final long samples;
        final long appliedSamples;
        Long reachPositive;
        Long reachNegative;
        Long steadySamples;
        Long deadZone;
        Response response;
        /** 16 integers, a bucket without a pair is {@code null}; {@code null} as a whole under the evidence of 4.4. */
        List<Long> curve;

        int activePositive;
        int activeNegative;

        Stats(long samples, long appliedSamples) {
            this.samples = samples;
            this.appliedSamples = appliedSamples;
        }
    }

    /** The outcome for one recording: the statistics by slot ({@code device * 64 + control}) and the findings. */
    static final class Analysis {

        /** A recording without rows: nothing is measured. */
        static final Analysis NONE = new Analysis(new Stats[0], List.of());

        private final Stats[] stats;
        private final List<Finding> findings;

        Analysis(Stats[] stats, List<Finding> findings) {
            this.stats = stats;
            this.findings = List.copyOf(findings);
        }

        /** The statistics of a control, or {@code null} when it has no row in either array. */
        Stats stats(int device, int control) {
            int slot = device * WIDTH + control;
            return slot < stats.length ? stats[slot] : null;
        }

        List<Finding> findings() {
            return findings;
        }
    }

    /** The rows of one array grouped by control, each group in array order (a counting sort: linear, no objects per row). */
    private static final class Index {

        private final Rows rows;
        private final int[] start;
        private final int[] order;
        private final int largest;

        Index(Rows rows, int slots, Stop stop) throws InterruptedException {
            this.rows = rows;
            start = new int[slots + 1];
            for (int i = 0; i < rows.size; i++) {
                stop.tick();
                start[rows.device[i] * WIDTH + rows.control[i] + 1]++;
            }
            int most = 0;
            for (int s = 0; s < slots; s++) {
                most = Math.max(most, start[s + 1]);
                start[s + 1] += start[s];
            }
            largest = most;
            int[] fill = Arrays.copyOf(start, slots);
            order = new int[rows.size];
            for (int i = 0; i < rows.size; i++) {
                stop.tick();
                order[fill[rows.device[i] * WIDTH + rows.control[i]]++] = i;
            }
        }

        int size(int slot) {
            return start[slot + 1] - start[slot];
        }

        long time(int slot, int k) {
            return rows.time[order[start[slot] + k]];
        }

        int value(int slot, int k) {
            return rows.value[order[start[slot] + k]];
        }

        int largest() {
            return largest;
        }
    }

    /** The cooperative stop: a look every {@value #CHECK_EVERY} calls. */
    private static final class Stop {
        private final Cancellation cancellation;
        private int count;

        Stop(Cancellation cancellation) {
            this.cancellation = cancellation;
        }

        void tick() throws InterruptedException {
            if ((++count & (CHECK_EVERY - 1)) == 0) {
                cancellation.throwIfCancelled();
            }
        }
    }

    /**
     * The steady samples of one control (4.2) as a cursor: the greedy partition of {@code events} into holds, and for each
     * hold the samples at {@code start + k * 250 ms}, at most 40, each a pair (raw, applied) when {@code applied} has a row
     * at or before the sample time. {@link #raw} and {@link #answer} are the magnitudes in millionths.
     */
    private static final class Pairs {

        private final Index events;
        private final Index applied;
        private final int slot;
        private final long last;
        private final Stop stop;
        private final int n;
        private final int m;

        private int next; // the first row of the next hold
        private int holdEnd; // the first row after the current hold
        private int forced; // the row of events in force at the current sample
        private int appliedRows; // the rows of applied at or before the current sample
        private long holdStart;
        private long duration;
        private int k;
        private boolean inHold;

        long raw;
        long answer;

        Pairs(Index events, Index applied, int slot, long last, Stop stop) {
            this.events = events;
            this.applied = applied;
            this.slot = slot;
            this.last = last;
            this.stop = stop;
            this.n = events.size(slot);
            this.m = applied.size(slot);
        }

        boolean next() throws InterruptedException {
            while (true) {
                stop.tick();
                if (inHold) {
                    k++;
                    if (k <= MAX_SAMPLES_PER_HOLD && (long) k * SETTLE < duration) {
                        long sample = holdStart + (long) k * SETTLE;
                        while (forced + 1 < holdEnd && events.time(slot, forced + 1) <= sample) {
                            stop.tick();
                            forced++;
                        }
                        while (appliedRows < m && applied.time(slot, appliedRows) <= sample) {
                            stop.tick();
                            appliedRows++;
                        }
                        if (appliedRows == 0) {
                            continue; // not a pair: applied has no row at or before the sample
                        }
                        raw = Math.abs((long) events.value(slot, forced));
                        answer = Math.abs((long) applied.value(slot, appliedRows - 1));
                        return true;
                    }
                    inHold = false;
                }
                if (next >= n) {
                    return false;
                }
                int first = next;
                int base = events.value(slot, first);
                int j = first + 1;
                while (j < n && Math.abs((long) events.value(slot, j) - base) <= STEADY_BAND) {
                    stop.tick();
                    j++;
                }
                holdStart = events.time(slot, first);
                long end = j < n ? events.time(slot, j) : last + 1;
                duration = end - holdStart;
                forced = first;
                holdEnd = j;
                next = j;
                k = 0;
                inHold = true;
            }
        }
    }

    private final Thresholds thresholds;
    private final Index events;
    private final Index applied;
    private final long last;
    private final int[] nextActive;
    private final Stop stop;
    private final List<Finding> findings = new ArrayList<>();

    private Rules(Thresholds thresholds, Index events, Index applied, long last, Stop stop) {
        this.thresholds = thresholds;
        this.events = events;
        this.applied = applied;
        this.last = last;
        this.stop = stop;
        this.nextActive = new int[applied.largest() + 1];
    }

    /**
     * Measures a recording that was read and has at least one row, and applies the rules to it.
     *
     * @throws InterruptedException the run was asked to stop
     */
    static Analysis analyze(Recording recording, Thresholds thresholds, Cancellation cancellation)
            throws InterruptedException {
        Stop stop = new Stop(cancellation);
        int slots = recording.devices().size() * WIDTH;
        Index events = new Index(recording.events(), slots, stop);
        Index applied = new Index(recording.applied(), slots, stop);
        long last = Math.max(lastTime(recording.events()), lastTime(recording.applied()));
        Rules rules = new Rules(thresholds, events, applied, last, stop);
        Stats[] stats = new Stats[slots];
        for (int d = 0; d < recording.devices().size(); d++) {
            Device device = recording.devices().get(d);
            for (int c = 0; c < device.controls().size(); c++) {
                int slot = d * WIDTH + c;
                if (events.size(slot) == 0 && applied.size(slot) == 0) {
                    continue;
                }
                cancellation.throwIfCancelled();
                stats[slot] = rules.control(device, device.controls().get(c), slot);
            }
        }
        for (int d = 0; d < recording.devices().size(); d++) {
            rules.sticks(recording.devices().get(d), d, stats);
        }
        return new Analysis(stats, rules.findings);
    }

    private static long lastTime(Rows rows) {
        return rows.size == 0 ? Long.MIN_VALUE : rows.time[rows.size - 1];
    }

    /** {@code pm}: a value in millionths as permille, truncated (4.3). */
    private static long permille(long millionths) {
        return Math.abs(millionths) / 1000;
    }

    private Stats control(Device device, Control control, int slot) throws InterruptedException {
        Stats stats = new Stats(events.size(slot), applied.size(slot));
        boolean pad = device.kind() == DeviceKind.GAMEPAD && control.type() != ControlType.BUTTON;
        if (pad) {
            reach(device, control, slot, stats);
            deadZone(device, control, slot, stats);
        }
        response(device, control, slot, stats);
        return stats;
    }

    // ---- IS4: reach and asymmetry (4.3) ---------------------------------------------------------------

    private void reach(Device device, Control control, int slot, Stats stats) throws InterruptedException {
        int n = events.size(slot);
        if (n == 0) {
            return;
        }
        long maxPositive = 0;
        long maxNegative = 0;
        for (int k = 0; k < n; k++) {
            stop.tick();
            int value = events.value(slot, k);
            if (value > 0) {
                maxPositive = Math.max(maxPositive, value);
                if (value >= ACTIVE) {
                    stats.activePositive++;
                }
            } else if (value < 0) {
                maxNegative = Math.max(maxNegative, -(long) value);
                if (-(long) value >= ACTIVE) {
                    stats.activeNegative++;
                }
            }
        }
        stats.reachPositive = permille(maxPositive);
        if (control.type() == ControlType.TRIGGER) {
            return;
        }
        stats.reachNegative = permille(maxNegative);
        if (stats.activePositive >= MIN_ACTIVE_ROWS
                && stats.activeNegative >= MIN_ACTIVE_ROWS
                && Math.abs(stats.reachPositive - stats.reachNegative) > thresholds.maxAsymmetryPermille()) {
            Map<String, Object> params = identity(device, control);
            params.put("reachPositivePermille", stats.reachPositive);
            params.put("reachNegativePermille", stats.reachNegative);
            params.put("maxAsymmetryPermille", (long) thresholds.maxAsymmetryPermille());
            findings.add(new Finding(AXIS_ASYMMETRIC, Severity.LOW, params));
        }
    }

    // ---- IS5: the dead zone (4.4) ----------------------------------------------------------------------

    private void deadZone(Device device, Control control, int slot, Stats stats) throws InterruptedException {
        long pairs = 0;
        long withInput = 0;
        long smallestAnswered = Long.MAX_VALUE;
        long[] sum = new long[CURVE_BUCKETS];
        long[] count = new long[CURVE_BUCKETS];
        Pairs cursor = new Pairs(events, applied, slot, last, stop);
        while (cursor.next()) {
            pairs++;
            if (cursor.raw > 0) {
                withInput++;
                int bucket = (int) Math.min(CURVE_BUCKETS - 1, permille(cursor.raw) * CURVE_BUCKETS / 1000);
                sum[bucket] += permille(cursor.answer);
                count[bucket]++;
                if (cursor.answer > 0) {
                    smallestAnswered = Math.min(smallestAnswered, cursor.raw);
                }
            }
        }
        stats.steadySamples = pairs;
        if (withInput < MIN_PAIRS) {
            return;
        }
        List<Long> curve = new ArrayList<>(CURVE_BUCKETS);
        for (int i = 0; i < CURVE_BUCKETS; i++) {
            curve.add(count[i] == 0 ? null : sum[i] / count[i]);
        }
        stats.curve = curve;
        if (smallestAnswered == Long.MAX_VALUE) {
            return; // the game never answered a steady input: a lower bound of the dead zone does not exist
        }
        long ignored = 0;
        long leaked = 0;
        long leakedMost = 0;
        long noise = (long) thresholds.restNoisePermille() * 1000;
        cursor = new Pairs(events, applied, slot, last, stop);
        while (cursor.next()) {
            if (cursor.raw <= 0) {
                continue;
            }
            if (cursor.answer == 0 && cursor.raw < smallestAnswered) {
                ignored = Math.max(ignored, cursor.raw);
            }
            if (cursor.raw <= noise && cursor.answer > 0) {
                leaked++;
                leakedMost = Math.max(leakedMost, cursor.raw);
            }
        }
        long deadZone = permille(ignored);
        stats.deadZone = deadZone;
        if (deadZone > thresholds.maxDeadZonePermille()) {
            Map<String, Object> params = identity(device, control);
            params.put("deadZonePermille", deadZone);
            params.put("maxDeadZonePermille", (long) thresholds.maxDeadZonePermille());
            Severity severity = deadZone > thresholds.severeDeadZonePermille() ? Severity.HIGH : Severity.MEDIUM;
            findings.add(new Finding(DEAD_ZONE_LARGE, severity, params));
        }
        if (leaked >= MIN_LEAKED) {
            Map<String, Object> params = identity(device, control);
            params.put("leakPermille", permille(leakedMost));
            params.put("restNoisePermille", (long) thresholds.restNoisePermille());
            findings.add(new Finding(DEAD_ZONE_SMALL, Severity.MEDIUM, params));
        }
    }

    // ---- IS6: the response (4.5) ------------------------------------------------------------------------

    private void response(Device device, Control control, int slot, Stats stats) throws InterruptedException {
        int n = events.size(slot);
        int m = applied.size(slot);
        if (n == 0 || m == 0) {
            return;
        }
        nextActive[m] = m;
        for (int k = m - 1; k >= 0; k--) {
            stop.tick();
            nextActive[k] = Math.abs((long) applied.value(slot, k)) >= ACTIVE ? k : nextActive[k + 1];
        }
        int[] latencies = new int[16];
        int answered = 0;
        long unanswered = 0;
        int firstAtOrAfter = 0; // the first row of applied at or after the onset
        int firstAfter = 0; // the first row of applied after the onset: the one before it is in force
        for (int k = 0; k < n; k++) {
            stop.tick();
            if (Math.abs((long) events.value(slot, k)) < ONSET) {
                continue;
            }
            if (k > 0 && Math.abs((long) events.value(slot, k - 1)) >= ACTIVE) {
                continue; // the predecessor is not at rest: not an onset
            }
            long t = events.time(slot, k);
            while (firstAtOrAfter < m && applied.time(slot, firstAtOrAfter) < t) {
                stop.tick();
                firstAtOrAfter++;
            }
            while (firstAfter < m && applied.time(slot, firstAfter) <= t) {
                stop.tick();
                firstAfter++;
            }
            if (firstAfter > 0 && Math.abs((long) applied.value(slot, firstAfter - 1)) >= ACTIVE) {
                continue; // the answer is already up: unmeasured
            }
            int answer = nextActive[firstAtOrAfter];
            if (answer == m || applied.time(slot, answer) - t > WINDOW) {
                unanswered++;
                continue;
            }
            if (answered == latencies.length) {
                latencies = Arrays.copyOf(latencies, answered * 2);
            }
            latencies[answered++] = (int) (applied.time(slot, answer) - t);
        }
        long onsets = answered + unanswered;
        if (onsets == 0) {
            return;
        }
        Long p50 = null;
        Long p95 = null;
        if (answered >= MIN_ONSETS) {
            Arrays.sort(latencies, 0, answered);
            p50 = millis(latencies[rank(50, answered) - 1]);
            p95 = millis(latencies[rank(95, answered) - 1]);
        }
        stats.response = new Response(onsets, unanswered, p50, p95);
        if (p95 != null && p95 > thresholds.maxResponseMs()) {
            Map<String, Object> params = identity(device, control);
            params.put("responseP95Ms", p95);
            params.put("maxResponseMs", (long) thresholds.maxResponseMs());
            Severity severity = p95 > 2L * thresholds.maxResponseMs() ? Severity.HIGH : Severity.MEDIUM;
            findings.add(new Finding(RESPONSE_SLOW, severity, params));
        }
        if (onsets >= MIN_ONSETS && unanswered * 1000 / onsets >= thresholds.maxUnansweredPermille()) {
            Map<String, Object> params = identity(device, control);
            params.put("onsets", onsets);
            params.put("unansweredOnsets", unanswered);
            params.put("maxUnansweredPermille", (long) thresholds.maxUnansweredPermille());
            findings.add(new Finding(INPUT_IGNORED, Severity.HIGH, params));
        }
    }

    /** Nearest rank: {@code ceil(p * n / 100)}, 1-based. */
    private static int rank(int percentile, int n) {
        return (percentile * n + 99) / 100;
    }

    /** Microseconds as milliseconds, rounded half up. */
    private static long millis(long micros) {
        return (micros + 500) / 1000;
    }

    // ---- the two axes of a stick (4.3, 4.4) ------------------------------------------------------------

    private void sticks(Device device, int d, Stats[] stats) {
        if (device.kind() != DeviceKind.GAMEPAD) {
            return;
        }
        Map<String, List<Integer>> sticks = new LinkedHashMap<>();
        for (int c = 0; c < device.controls().size(); c++) {
            String stick = device.controls().get(c).stick();
            if (stick != null) {
                sticks.computeIfAbsent(stick, name -> new ArrayList<>()).add(c);
            }
        }
        for (Map.Entry<String, List<Integer>> stick : sticks.entrySet()) {
            if (stick.getValue().size() != 2) {
                continue; // the reader refuses a label that is not used exactly twice
            }
            Stats x = stats[d * WIDTH + stick.getValue().get(0)];
            Stats y = stats[d * WIDTH + stick.getValue().get(1)];
            if (x == null || y == null) {
                continue;
            }
            rangeMismatch(device, stick.getKey(), x, y);
            deadZoneMismatch(device, stick.getKey(), x, y);
        }
    }

    private void rangeMismatch(Device device, String stick, Stats x, Stats y) {
        if (x.reachPositive == null
                || y.reachPositive == null
                || x.activePositive + x.activeNegative < MIN_ACTIVE_ROWS
                || y.activePositive + y.activeNegative < MIN_ACTIVE_ROWS) {
            return;
        }
        long reachX = Math.max(x.reachPositive, x.reachNegative == null ? 0 : x.reachNegative);
        long reachY = Math.max(y.reachPositive, y.reachNegative == null ? 0 : y.reachNegative);
        if (Math.abs(reachX - reachY) > thresholds.maxAxisGapPermille()) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("deviceId", device.id());
            params.put("stickName", stick);
            params.put("xReachPermille", reachX);
            params.put("yReachPermille", reachY);
            params.put("maxAxisGapPermille", (long) thresholds.maxAxisGapPermille());
            findings.add(new Finding(AXES_RANGE_MISMATCH, Severity.LOW, params));
        }
    }

    private void deadZoneMismatch(Device device, String stick, Stats x, Stats y) {
        if (x.deadZone == null || y.deadZone == null) {
            return;
        }
        if (Math.abs(x.deadZone - y.deadZone) > thresholds.maxDeadZoneGapPermille()) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("deviceId", device.id());
            params.put("stickName", stick);
            params.put("xDeadZonePermille", x.deadZone);
            params.put("yDeadZonePermille", y.deadZone);
            params.put("maxDeadZoneGapPermille", (long) thresholds.maxDeadZoneGapPermille());
            findings.add(new Finding(AXES_DEAD_ZONE_MISMATCH, Severity.MEDIUM, params));
        }
    }

    private static Map<String, Object> identity(Device device, Control control) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("deviceId", device.id());
        params.put("controlName", control.name());
        return params;
    }
}
