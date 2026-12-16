package io.shipcheck.backend.modules.input_sequence;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The sample recordings of docs/input-sequence.md, section 8.2, built in memory byte for byte (the file sizes and the
 * SHA-256 of the three sessions are asserted by {@code SampleRecordingsTest}). The generator is the one of the text:
 * integers only, a value written as the shortest decimal.
 */
public final class SampleRecordings {

    /** The levels of a sweep, in permille. */
    private static final List<Integer> LEVELS = levels();

    /** One session: the game's dead zones and reaches, its latencies and the presses it never answers. */
    public record Profile(
            String label,
            int dzx,
            int dzy,
            int xpos,
            int xneg,
            int ypos,
            int yneg,
            long latMicros,
            long buttonLatMicros,
            Set<Integer> unanswered) {}

    public static final Profile COMPLETE =
            new Profile("calibrated", 100, 100, 1000, 1000, 1000, 1000, 32_000, 32_000, Set.of());
    public static final Profile A =
            new Profile("aggressive dead zone", 200, 100, 1000, 800, 700, 700, 32_000, 32_000, Set.of());
    public static final Profile B =
            new Profile("zero dead zone, laggy button", 0, 0, 1000, 1000, 1000, 1000, 32_000, 130_000, Set.of(2, 5));

    public static final String COMPLETE_NAME = "session1.input-sequence.json";
    public static final String A_NAME = "session-a.input-sequence.json";
    public static final String B_NAME = "session-b.input-sequence.json";

    private SampleRecordings() {}

    private record Row(long t, int control, String text) {}

    /** The recording of a profile: the bytes of the file, one LF at the end. */
    public static byte[] session(Profile profile) {
        return text(profile).getBytes(StandardCharsets.UTF_8);
    }

    static String text(Profile profile) {
        long t0 = 1_000_000;
        long hold = 300_000;
        List<Row> events = new ArrayList<>();
        List<Row> applied = new ArrayList<>();
        Map<Integer, String> lastApplied = new HashMap<>();

        for (int control = 0; control < 4; control++) {
            events.add(new Row(t0, control, "0"));
            apply(applied, lastApplied, t0, control, "0");
        }
        long t = t0 + hold;
        t = sweep(events, applied, lastApplied, 0, profile.dzx(), profile.xpos(), profile.xneg(), t, hold, profile.latMicros());
        t = sweep(events, applied, lastApplied, 1, profile.dzy(), profile.ypos(), profile.yneg(), t, hold, profile.latMicros());
        t += hold;
        for (int i = 0; i < 6; i++) {
            long ti = t + 600_000L * i;
            events.add(new Row(ti, 2, "1"));
            apply(applied, lastApplied, ti + profile.latMicros(), 2, "1");
            events.add(new Row(ti + 300_000, 2, "0"));
            apply(applied, lastApplied, ti + 300_000 + profile.latMicros(), 2, "0");
        }
        t = t + 600_000L * 6 + hold;
        for (int i = 0; i < 8; i++) {
            long ti = t + 600_000L * i;
            events.add(new Row(ti, 3, "1"));
            events.add(new Row(ti + 200_000, 3, "0"));
            if (!profile.unanswered().contains(i)) {
                apply(applied, lastApplied, ti + profile.buttonLatMicros(), 3, "1");
                apply(applied, lastApplied, ti + 200_000 + profile.buttonLatMicros(), 3, "0");
            }
        }
        events.sort((a, b) -> Long.compare(a.t(), b.t()));
        applied.sort((a, b) -> Long.compare(a.t(), b.t()));

        return "{\n"
                + "\"format\": \"shipcheck.input-sequence\",\n"
                + "\"formatVersion\": 1,\n"
                + "\"recording\": { \"name\": \"Racer calibration\", \"profile\": \"" + profile.label() + "\" },\n"
                + "\"devices\": [ { \"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": [\n"
                + "{ \"name\": \"left_x\", \"type\": \"axis\", \"stick\": \"left\" },\n"
                + "{ \"name\": \"left_y\", \"type\": \"axis\", \"stick\": \"left\" },\n"
                + "{ \"name\": \"trigger_r\", \"type\": \"trigger\" },\n"
                + "{ \"name\": \"button_a\", \"type\": \"button\" } ] } ],\n"
                + "\"events\": [\n" + rows(events) + "\n],\n"
                + "\"applied\": [\n" + rows(applied) + "\n]\n}\n";
    }

    /** The shortest decimal of a permille: {@code 0}, {@code 0.005}, {@code 0.625}, {@code -0.8}, {@code 1}. */
    static String fmt(int permille) {
        int abs = Math.abs(permille);
        int whole = abs / 1000;
        int fraction = abs % 1000;
        StringBuilder text = new StringBuilder();
        if (permille < 0) {
            text.append('-');
        }
        text.append(whole);
        if (fraction != 0) {
            String digits = String.format("%03d", fraction);
            int end = digits.length();
            while (digits.charAt(end - 1) == '0') {
                end--;
            }
            text.append('.').append(digits, 0, end);
        }
        return text.toString();
    }

    /** What the game answers to a permille, given its dead zone (a lower bound re-scaled over the rest of the range). */
    static int answer(int permille, int deadZone) {
        int magnitude = Math.abs(permille);
        if (magnitude <= deadZone) {
            return 0;
        }
        int scaled = (magnitude - deadZone) * 1000 / (1000 - deadZone);
        return permille > 0 ? scaled : -scaled;
    }

    private static long sweep(
            List<Row> events,
            List<Row> applied,
            Map<Integer, String> lastApplied,
            int control,
            int deadZone,
            int positive,
            int negative,
            long start,
            long hold,
            long latency) {
        List<Integer> stages = new ArrayList<>();
        for (int level : LEVELS) {
            if (level <= positive) {
                stages.add(level);
            }
        }
        stages.add(0);
        for (int level : LEVELS) {
            if (level <= negative) {
                stages.add(-level);
            }
        }
        stages.add(0);
        long t = start;
        for (int permille : stages) {
            events.add(new Row(t, control, fmt(permille)));
            apply(applied, lastApplied, t + latency, control, fmt(answer(permille, deadZone)));
            t += hold;
        }
        return t;
    }

    private static void apply(List<Row> applied, Map<Integer, String> lastApplied, long t, int control, String text) {
        if (!text.equals(lastApplied.get(control))) {
            applied.add(new Row(t, control, text));
            lastApplied.put(control, text);
        }
    }

    private static String rows(List<Row> rows) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (i > 0) {
                text.append(",\n");
            }
            text.append('[').append(row.t()).append(",0,").append(row.control()).append(',').append(row.text()).append(']');
        }
        return text.toString();
    }

    private static List<Integer> levels() {
        List<Integer> levels = new ArrayList<>(List.of(5, 10, 15, 20, 25, 30, 35, 40, 45, 50));
        for (int level = 75; level <= 1000; level += 25) {
            levels.add(level);
        }
        return List.copyOf(levels);
    }
}
