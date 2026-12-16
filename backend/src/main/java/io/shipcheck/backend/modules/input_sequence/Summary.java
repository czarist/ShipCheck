package io.shipcheck.backend.modules.input_sequence;

import io.shipcheck.backend.modules.input_sequence.Recording.Control;
import io.shipcheck.backend.modules.input_sequence.Recording.Device;
import io.shipcheck.backend.modules.input_sequence.Recording.Rows;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The result document {@code input_sequence.summary/1} (docs/input-sequence.md, 5.2): the state, the labels, the devices,
 * the number of rows, the span, the activity strip and, per control, the number of rows and the statistics of the rules
 * ({@link Rules}), with the thresholds in force. A statistic that was not computed or has not enough data is
 * {@code null}: the document never says 0 or "fine" for it.
 */
final class Summary {

    /** The slots of {@code activity}. */
    static final int ACTIVITY_SLOTS = 48;

    /** The controls described per recording; the others are counted in {@code controlsOmitted}. */
    static final int MAX_CONTROLS = 8;

    enum State {
        OK,
        EMPTY,
        INVALID;

        String wire() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private Summary() {}

    /**
     * The whole document of a run: {@code entries} are the judged recordings, in the order of the path, and
     * {@code thresholds} the eight properties in force.
     */
    static Map<String, Object> document(int total, List<Map<String, Object>> entries, Map<String, Object> thresholds) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("sequencesTotal", (long) total);
        document.put("sequencesAnalyzed", (long) entries.size());
        document.put("thresholds", thresholds);
        document.put("sequences", List.copyOf(entries));
        return document;
    }

    /** A recording that has a problem: {@code recording} is {@code null} and everything else is empty or 0. */
    static Map<String, Object> invalid(String path) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", State.INVALID.wire());
        entry.put("recording", null);
        entry.put("devices", List.of());
        entry.put("events", 0L);
        entry.put("applied", 0L);
        entry.put("durationMs", 0L);
        entry.put("activity", List.of());
        entry.put("controls", List.of());
        entry.put("controlsOmitted", 0L);
        return entry;
    }

    /**
     * A recording that was read: {@code ok}, or {@code empty} when it has no row in either array. {@code analysis} holds
     * the measurements of its controls ({@link Rules#analyze}); an empty recording has none.
     */
    static Map<String, Object> of(String path, Recording recording, Rules.Analysis analysis) {
        boolean empty = recording.events().size == 0 && recording.applied().size == 0;
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", (empty ? State.EMPTY : State.OK).wire());
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("name", recording.name());
        labels.put("profile", recording.profile());
        entry.put("recording", labels);
        List<Object> devices = new ArrayList<>();
        for (Device device : recording.devices()) {
            Map<String, Object> described = new LinkedHashMap<>();
            described.put("id", device.id());
            described.put("kind", device.kind().wire());
            described.put("controls", (long) device.controls().size());
            devices.add(described);
        }
        entry.put("devices", devices);
        entry.put("events", (long) recording.events().size);
        entry.put("applied", (long) recording.applied().size);
        if (empty) {
            entry.put("durationMs", 0L);
            entry.put("activity", List.of());
            entry.put("controls", List.of());
            entry.put("controlsOmitted", 0L);
            return entry;
        }
        long origin = Long.MAX_VALUE;
        long last = Long.MIN_VALUE;
        for (Rows rows : List.of(recording.events(), recording.applied())) {
            if (rows.size > 0) {
                origin = Math.min(origin, rows.time[0]);
                last = Math.max(last, rows.time[rows.size - 1]);
            }
        }
        long span = last - origin;
        entry.put("durationMs", (span + 500) / 1000);
        entry.put("activity", activity(recording.events(), origin, span));
        controls(entry, recording, analysis);
        return entry;
    }

    /** The rows of {@code events} per slot of the span: a row at {@code t} is in slot {@code min(47, (t - origin) * 48 / (span + 1))}. */
    private static List<Object> activity(Rows events, long origin, long span) {
        long[] slots = new long[ACTIVITY_SLOTS];
        for (int i = 0; i < events.size; i++) {
            long slot = Math.min(ACTIVITY_SLOTS - 1, (events.time[i] - origin) * ACTIVITY_SLOTS / (span + 1));
            slots[(int) slot]++;
        }
        List<Object> list = new ArrayList<>(ACTIVITY_SLOTS);
        for (long count : slots) {
            list.add(count);
        }
        return list;
    }

    private static void controls(Map<String, Object> entry, Recording recording, Rules.Analysis analysis) {
        List<Object> controls = new ArrayList<>();
        long omitted = 0;
        for (int d = 0; d < recording.devices().size(); d++) {
            Device device = recording.devices().get(d);
            for (int c = 0; c < device.controls().size(); c++) {
                Rules.Stats stats = analysis.stats(d, c);
                if (stats == null) {
                    continue; // no row in either array
                }
                if (controls.size() >= MAX_CONTROLS) {
                    omitted++;
                    continue;
                }
                Control control = device.controls().get(c);
                Map<String, Object> described = new LinkedHashMap<>();
                described.put("device", device.id());
                described.put("control", control.name());
                described.put("type", control.type().wire());
                described.put("samples", stats.samples);
                described.put("appliedSamples", stats.appliedSamples);
                described.put("reachPositivePermille", stats.reachPositive);
                described.put("reachNegativePermille", stats.reachNegative);
                described.put("steadySamples", stats.steadySamples);
                described.put("deadZonePermille", stats.deadZone);
                described.put("response", response(stats.response));
                described.put("curve", stats.curve == null ? null : new ArrayList<Object>(stats.curve));
                controls.add(described);
            }
        }
        entry.put("controls", controls);
        entry.put("controlsOmitted", omitted);
    }

    private static Map<String, Object> response(Rules.Response response) {
        if (response == null) {
            return null;
        }
        Map<String, Object> described = new LinkedHashMap<>();
        described.put("onsets", response.onsets());
        described.put("unanswered", response.unanswered());
        described.put("p50Ms", response.p50Ms());
        described.put("p95Ms", response.p95Ms());
        return described;
    }
}
