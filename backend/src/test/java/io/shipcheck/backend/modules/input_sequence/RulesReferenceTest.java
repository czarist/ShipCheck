package io.shipcheck.backend.modules.input_sequence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.modules.input_sequence.Recording.Control;
import io.shipcheck.backend.modules.input_sequence.Recording.ControlType;
import io.shipcheck.backend.modules.input_sequence.Recording.Device;
import io.shipcheck.backend.modules.input_sequence.Recording.DeviceKind;
import io.shipcheck.backend.modules.input_sequence.Recording.Rows;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * An independent check of {@link Rules}: a second implementation written from the words of docs/input-sequence.md 4.2 to
 * 4.5 in the most direct way (lists, a scan of every row for each question, no pointer, no index, quadratic), compared
 * with the production code on the three sample recordings and on a few hundred random recordings built to sit on the
 * edges of the rules (values at the band, the active level, the onset level; holds of zero length; equal times; answers
 * on both sides of the window). The model shares no code with the module apart from the {@link Recording} that it reads.
 */
@Tag("unit")
class RulesReferenceTest {

    private static final Thresholds DEFAULTS = Thresholds.defaults();

    // ---- the model ----------------------------------------------------------------------------------

    /** A row: time and value. */
    private record Row(long t, long v) {}

    private static List<Row> rows(Rows rows, int control) {
        List<Row> list = new ArrayList<>();
        for (int i = 0; i < rows.size; i++) {
            if (rows.device[i] == 0 && rows.control[i] == control) {
                list.add(new Row(rows.time[i], rows.value[i]));
            }
        }
        return list;
    }

    private static long last(Recording recording) {
        long last = Long.MIN_VALUE;
        for (Rows rows : List.of(recording.events(), recording.applied())) {
            for (int i = 0; i < rows.size; i++) {
                last = Math.max(last, rows.time[i]);
            }
        }
        return last;
    }

    /** The row in force at {@code t}: the last row of the list (array order) whose time is at or before it; -1 if none. */
    private static int inForce(List<Row> rows, long t) {
        int found = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).t() <= t) {
                found = i;
            }
        }
        return found;
    }

    /** What the model says about a recording of the shape {@link #recording}: one line per control, then the findings. */
    private static List<String> model(Recording recording) {
        List<String> out = new ArrayList<>();
        List<String> findings = new ArrayList<>();
        Device pad = recording.devices().get(0);
        Long[] dz = new Long[4];
        long[] activeRows = new long[4];
        long[] reach = new long[4];
        for (int c = 0; c < 4; c++) {
            Control control = pad.controls().get(c);
            List<Row> r = rows(recording.events(), c);
            List<Row> a = rows(recording.applied(), c);
            if (r.isEmpty() && a.isEmpty()) {
                out.add("control " + c + " none");
                continue;
            }
            StringBuilder line = new StringBuilder("control " + c + " samples=" + r.size() + "/" + a.size());
            boolean statistic = control.type() != ControlType.BUTTON;
            if (statistic) {
                reachOf(c, control, r, line, findings, activeRows, reach);
                dz[c] = deadZoneOf(c, control, r, a, last(recording), line, findings);
            } else {
                line.append(" reach=- steady=- dz=- curve=-");
            }
            responseOf(c, control, r, a, line, findings);
            out.add(line.toString());
        }
        // the stick of the two axes
        if (activeRows[0] >= 20 && activeRows[1] >= 20 && Math.abs(reach[0] - reach[1]) > DEFAULTS.maxAxisGapPermille()) {
            findings.add(finding(
                    Rules.AXES_RANGE_MISMATCH,
                    "low",
                    Map.of("deviceId", "pad", "stickName", "left", "xReachPermille", reach[0], "yReachPermille", reach[1],
                            "maxAxisGapPermille", 150L)));
        }
        if (dz[0] != null && dz[1] != null && Math.abs(dz[0] - dz[1]) > DEFAULTS.maxDeadZoneGapPermille()) {
            findings.add(finding(
                    Rules.AXES_DEAD_ZONE_MISMATCH,
                    "medium",
                    Map.of("deviceId", "pad", "stickName", "left", "xDeadZonePermille", dz[0], "yDeadZonePermille", dz[1],
                            "maxDeadZoneGapPermille", 50L)));
        }
        Collections.sort(findings);
        out.addAll(findings);
        return out;
    }

    private static String finding(String code, String severity, Map<String, ?> params) {
        return code + "|" + severity + "|" + new TreeMap<>(params);
    }

    private static void reachOf(
            int c, Control control, List<Row> r, StringBuilder line, List<String> findings, long[] active, long[] reach) {
        if (r.isEmpty()) {
            line.append(" reach=-");
            return;
        }
        long maxPositive = 0;
        long maxNegative = 0;
        long activePositive = 0;
        long activeNegative = 0;
        for (Row row : r) {
            if (row.v() > 0) {
                maxPositive = Math.max(maxPositive, row.v());
            }
            if (row.v() < 0) {
                maxNegative = Math.max(maxNegative, -row.v());
            }
            if (row.v() >= 100_000) {
                activePositive++;
            }
            if (row.v() <= -100_000) {
                activeNegative++;
            }
        }
        long positive = maxPositive / 1000;
        if (control.type() == ControlType.TRIGGER) {
            line.append(" reach=").append(positive).append("/-");
            return;
        }
        long negative = maxNegative / 1000;
        line.append(" reach=").append(positive).append('/').append(negative);
        active[c] = activePositive + activeNegative;
        reach[c] = Math.max(positive, negative);
        if (activePositive >= 20 && activeNegative >= 20 && Math.abs(positive - negative) > 100) {
            findings.add(finding(
                    Rules.AXIS_ASYMMETRIC,
                    "low",
                    Map.of("deviceId", "pad", "controlName", control.name(), "reachPositivePermille", positive,
                            "reachNegativePermille", negative, "maxAsymmetryPermille", 100L)));
        }
    }

    /** The steady pairs {raw magnitude, applied magnitude} of 4.2, found the slow way. */
    private static List<long[]> pairs(List<Row> r, List<Row> a, long last) {
        List<long[]> pairs = new ArrayList<>();
        // the holds
        List<int[]> holds = new ArrayList<>();
        int i = 0;
        while (i < r.size()) {
            long base = r.get(i).v();
            int j = i + 1;
            while (j < r.size() && Math.abs(r.get(j).v() - base) <= 20_000) {
                j++;
            }
            holds.add(new int[] {i, j});
            i = j;
        }
        for (int[] hold : holds) {
            long start = r.get(hold[0]).t();
            long end = hold[1] < r.size() ? r.get(hold[1]).t() : last + 1;
            long duration = end - start;
            for (int k = 1; k <= 40 && (long) k * 250_000 < duration; k++) {
                long t = start + (long) k * 250_000;
                int raw = inForce(r, t);
                int applied = inForce(a, t);
                if (applied < 0) {
                    continue;
                }
                pairs.add(new long[] {Math.abs(r.get(raw).v()), Math.abs(a.get(applied).v())});
            }
        }
        return pairs;
    }

    private static Long deadZoneOf(
            int c, Control control, List<Row> r, List<Row> a, long last, StringBuilder line, List<String> findings) {
        List<long[]> pairs = pairs(r, a, last);
        List<long[]> nz = pairs.stream().filter(p -> p[0] > 0).toList();
        line.append(" steady=").append(pairs.size());
        if (nz.size() < 20) {
            line.append(" dz=- curve=-");
            return null;
        }
        // the curve
        long[] sum = new long[16];
        long[] count = new long[16];
        for (long[] p : nz) {
            int bucket = (int) Math.min(15, (p[0] / 1000) * 16 / 1000);
            sum[bucket] += p[1] / 1000;
            count[bucket]++;
        }
        StringBuilder curve = new StringBuilder("[");
        for (int b = 0; b < 16; b++) {
            curve.append(b == 0 ? "" : ",").append(count[b] == 0 ? "-" : String.valueOf(Math.floorDiv(sum[b], count[b])));
        }
        curve.append(']');
        Long smallestAnswered = null;
        for (long[] p : nz) {
            if (p[1] > 0 && (smallestAnswered == null || p[0] < smallestAnswered)) {
                smallestAnswered = p[0];
            }
        }
        if (smallestAnswered == null) {
            line.append(" dz=- curve=").append(curve);
            return null;
        }
        long ignored = 0;
        long leaked = 0;
        long leakedMost = 0;
        for (long[] p : nz) {
            if (p[1] == 0 && p[0] < smallestAnswered) {
                ignored = Math.max(ignored, p[0]);
            }
            if (p[0] <= 50_000 && p[1] > 0) {
                leaked++;
                leakedMost = Math.max(leakedMost, p[0]);
            }
        }
        long deadZone = ignored / 1000;
        line.append(" dz=").append(deadZone).append(" curve=").append(curve);
        if (deadZone > 150) {
            findings.add(finding(
                    Rules.DEAD_ZONE_LARGE,
                    deadZone > 250 ? "high" : "medium",
                    Map.of("deviceId", "pad", "controlName", control.name(), "deadZonePermille", deadZone,
                            "maxDeadZonePermille", 150L)));
        }
        if (leaked >= 10) {
            findings.add(finding(
                    Rules.DEAD_ZONE_SMALL,
                    "medium",
                    Map.of("deviceId", "pad", "controlName", control.name(), "leakPermille", leakedMost / 1000,
                            "restNoisePermille", 50L)));
        }
        return deadZone;
    }

    private static void responseOf(int c, Control control, List<Row> r, List<Row> a, StringBuilder line, List<String> findings) {
        List<Long> latencies = new ArrayList<>();
        long unanswered = 0;
        if (!r.isEmpty() && !a.isEmpty()) {
            for (int k = 0; k < r.size(); k++) {
                boolean onset = Math.abs(r.get(k).v()) >= 500_000 && (k == 0 || Math.abs(r.get(k - 1).v()) < 100_000);
                if (!onset) {
                    continue;
                }
                long t = r.get(k).t();
                int force = inForce(a, t);
                if (force >= 0 && Math.abs(a.get(force).v()) >= 100_000) {
                    continue;
                }
                Long latency = null;
                for (Row row : a) {
                    if (row.t() >= t && Math.abs(row.v()) >= 100_000) {
                        latency = row.t() - t;
                        break;
                    }
                }
                if (latency == null || latency > 500_000) {
                    unanswered++;
                } else {
                    latencies.add(latency);
                }
            }
        }
        long onsets = latencies.size() + unanswered;
        if (onsets == 0) {
            line.append(" response=-");
            return;
        }
        Collections.sort(latencies);
        String p50 = "-";
        String p95 = "-";
        Long p95Value = null;
        if (latencies.size() >= 5) {
            int n = latencies.size();
            p50 = String.valueOf((latencies.get((int) Math.ceil(50.0 * n / 100) - 1) + 500) / 1000);
            p95Value = (latencies.get((int) Math.ceil(95.0 * n / 100) - 1) + 500) / 1000;
            p95 = String.valueOf(p95Value);
        }
        line.append(" response=").append(onsets).append('/').append(unanswered).append('/').append(p50).append('/').append(p95);
        if (p95Value != null && p95Value > 100) {
            findings.add(finding(
                    Rules.RESPONSE_SLOW,
                    p95Value > 200 ? "high" : "medium",
                    Map.of("deviceId", "pad", "controlName", control.name(), "responseP95Ms", p95Value, "maxResponseMs", 100L)));
        }
        if (onsets >= 5 && unanswered * 1000 / onsets >= 200) {
            findings.add(finding(
                    Rules.INPUT_IGNORED,
                    "high",
                    Map.of("deviceId", "pad", "controlName", control.name(), "onsets", onsets, "unansweredOnsets", unanswered,
                            "maxUnansweredPermille", 200L)));
        }
    }

    // ---- what the production code says, in the same words -------------------------------------------

    private static List<String> actual(Recording recording) throws InterruptedException {
        Rules.Analysis analysis = Rules.analyze(recording, DEFAULTS, () -> false);
        List<String> out = new ArrayList<>();
        for (int c = 0; c < 4; c++) {
            Rules.Stats stats = analysis.stats(0, c);
            if (stats == null) {
                out.add("control " + c + " none");
                continue;
            }
            StringBuilder line = new StringBuilder("control " + c + " samples=" + stats.samples + "/" + stats.appliedSamples);
            if (c == 3) {
                line.append(" reach=- steady=- dz=- curve=-");
            } else {
                String reach;
                if (stats.reachPositive == null) {
                    reach = "-";
                } else if (c == 2) {
                    reach = stats.reachPositive + "/-";
                } else {
                    reach = stats.reachPositive + "/" + stats.reachNegative;
                }
                line.append(" reach=").append(reach).append(" steady=").append(stats.steadySamples).append(" dz=").append(stats.deadZone == null ? "-" : stats.deadZone);
                line.append(" curve=");
                if (stats.curve == null) {
                    line.append('-');
                } else {
                    StringBuilder curve = new StringBuilder("[");
                    for (int b = 0; b < 16; b++) {
                        curve.append(b == 0 ? "" : ",").append(stats.curve.get(b) == null ? "-" : stats.curve.get(b));
                    }
                    line.append(curve).append(']');
                }
            }
            if (stats.response == null) {
                line.append(" response=-");
            } else {
                line.append(" response=")
                        .append(stats.response.onsets())
                        .append('/')
                        .append(stats.response.unanswered())
                        .append('/')
                        .append(stats.response.p50Ms() == null ? "-" : stats.response.p50Ms())
                        .append('/')
                        .append(stats.response.p95Ms() == null ? "-" : stats.response.p95Ms());
            }
            out.add(line.toString());
        }
        List<String> findings = new ArrayList<>();
        for (Rules.Finding finding : analysis.findings()) {
            findings.add(finding.code() + "|" + finding.severity().wire() + "|" + new TreeMap<>(finding.params()));
        }
        Collections.sort(findings);
        out.addAll(findings);
        return out;
    }

    // ---- the recordings --------------------------------------------------------------------------------

    private static Device pad() {
        return new Device(
                "pad",
                DeviceKind.GAMEPAD,
                List.of(
                        new Control("left_x", ControlType.AXIS, "left"),
                        new Control("left_y", ControlType.AXIS, "left"),
                        new Control("trigger_r", ControlType.TRIGGER, null),
                        new Control("button_a", ControlType.BUTTON, null)));
    }

    private static Recording sample(SampleRecordings.Profile profile) {
        RecordingReader.Result result = RecordingReader.read(SampleRecordings.session(profile));
        assertTrue(result.valid());
        return result.recording();
    }

    private static final long[] POOL = {
        0, 3_000, 12_000, 25_000, 50_000, 60_000, 99_999, 100_000, 250_000, 499_999, 500_000, 800_000, 1_000_000,
        -3_000, -12_000, -25_000, -50_000, -60_000, -99_999, -100_000, -250_000, -499_999, -500_000, -800_000, -1_000_000
    };
    private static final long[] STEPS = {0, 0, 100_000, 250_000, 250_001, 300_000, 600_000, 1_000_000, 5_000_000};
    private static final long[] LATENCIES = {0, 1, 32_000, 130_000, 499_999, 500_000, 500_001, 900_000};

    /** A random recording that sits on the edges of the rules; the same seed gives the same recording. */
    private static Recording random(long seed) {
        Random random = new Random(seed);
        Rows events = new Rows();
        List<long[]> pending = new ArrayList<>(); // applied rows: {t, control, value}
        long[] current = new long[4];
        long[] lastApplied = new long[4];
        long deadZone = new long[] {0, 100_000, 200_000, 300_000}[random.nextInt(4)];
        long t = random.nextInt(3) * 1_000_000L;
        int rows = 40 + random.nextInt(360);
        for (int i = 0; i < rows; i++) {
            t += STEPS[random.nextInt(STEPS.length)];
            int control = random.nextInt(4);
            long value;
            if (random.nextInt(3) == 0) {
                value = POOL[random.nextInt(POOL.length)];
            } else {
                // stay in the band of the previous value, so that holds form
                value = Math.max(-1_000_000, Math.min(1_000_000, current[control] + random.nextInt(40_001) - 20_000));
            }
            if (control == 3) {
                value = value > 0 ? 1_000_000 : 0;
            }
            current[control] = value;
            events.add(t, 0, control, (int) value);
            if (random.nextInt(10) < 8) {
                long answer = Math.abs(value) <= deadZone ? 0 : value;
                if (answer != lastApplied[control] || random.nextBoolean()) {
                    pending.add(new long[] {t + LATENCIES[random.nextInt(LATENCIES.length)], control, answer});
                    lastApplied[control] = answer;
                }
            }
        }
        pending.sort((x, y) -> Long.compare(x[0], y[0]));
        Rows applied = new Rows();
        for (long[] row : pending) {
            applied.add(row[0], 0, (int) row[1], (int) row[2]);
        }
        return new Recording(null, null, List.of(pad()), events, applied);
    }

    // ---- the tests ----------------------------------------------------------------------------------------

    @Test
    void givenTheThreeSampleRecordings_whenTheModelAndTheModuleAreAsked_thenTheyAgree() throws Exception {
        for (SampleRecordings.Profile profile : List.of(SampleRecordings.COMPLETE, SampleRecordings.A, SampleRecordings.B)) {
            Recording recording = sample(profile);

            assertEquals(model(recording), actual(recording), profile.label());
        }
    }

    @Test
    void givenSampleAAndB_whenTheModelIsAsked_thenItFindsTheEightFindingsOfSection84() {
        List<String> a = model(sample(SampleRecordings.A));
        List<String> b = model(sample(SampleRecordings.B));

        // the model is written from the words, and the contract says: four findings in A, four in B, none in the complete
        assertEquals(4, a.stream().filter(line -> line.startsWith("input_sequence.")).count(), a.toString());
        assertEquals(4, b.stream().filter(line -> line.startsWith("input_sequence.")).count(), b.toString());
        assertEquals(0, model(sample(SampleRecordings.COMPLETE)).stream().filter(line -> line.startsWith("input_sequence.")).count());
    }

    @Test
    void givenFourHundredRandomRecordingsOnTheEdgesOfTheRules_whenTheModelAndTheModuleAreAsked_thenTheyAgree() throws Exception {
        long withFindings = 0;
        long withDeadZone = 0;
        long withResponse = 0;
        for (long seed = 1; seed <= 400; seed++) {
            Recording recording = random(seed);
            List<String> expected = model(recording);

            assertEquals(expected, actual(recording), "seed " + seed);
            withFindings += expected.stream().anyMatch(line -> line.startsWith("input_sequence.")) ? 1 : 0;
            withDeadZone += expected.stream().anyMatch(line -> line.contains(" dz=") && !line.contains(" dz=-")) ? 1 : 0;
            withResponse += expected.stream().anyMatch(line -> line.contains("response=") && !line.contains("response=-")) ? 1 : 0;
        }
        // the generator must reach the rules, or agreement would prove nothing
        assertTrue(withFindings > 20, "recordings with a finding: " + withFindings);
        assertTrue(withDeadZone > 20, "recordings with a dead zone: " + withDeadZone);
        assertTrue(withResponse > 100, "recordings with a response: " + withResponse);
    }

    @Test
    void givenTheSameRecordingTwice_whenAnalyzed_thenTheStatisticsAndFindingsAreTheSame() throws Exception {
        Recording recording = random(7);

        assertEquals(actual(recording), actual(recording));
    }
}
