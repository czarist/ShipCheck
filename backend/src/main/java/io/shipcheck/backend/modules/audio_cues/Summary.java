package io.shipcheck.backend.modules.audio_cues;

import io.shipcheck.backend.modules.audio_cues.AudioLog.Cue;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The result document {@code audio_cues.summary/1} (docs/audio-cues.md, 5.2): the state of each log, its labels, the sizes
 * of the catalogue and of the event arrays, the flavor occurrences, the span and up to twelve of the cues that the game
 * declares {@code gameplay}, each with its declaration, its window in force, the three classes of its occurrences and the
 * first uncovered times; the {@code timeline} of 16 slots and the two {@code thresholds}. An {@code empty} or
 * {@code invalid} log has no statistic: its {@code timeline} is {@code null}.
 */
final class Summary {

    /** The cues described per log; the others that are {@code gameplay} are counted in {@code cuesOmitted}. */
    static final int MAX_CUES = 12;

    enum State {
        OK,
        EMPTY,
        INVALID;

        String wire() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private Summary() {}

    /** The whole document of a run: {@code entries} are the judged logs, in the order of the path. */
    static Map<String, Object> document(int total, List<Map<String, Object>> entries, Map<String, Object> thresholds) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("logsTotal", (long) total);
        document.put("logsAnalyzed", (long) entries.size());
        document.put("thresholds", thresholds);
        document.put("logs", List.copyOf(entries));
        return document;
    }

    /** A log that has a problem, or a file that could not be read: no labels, no timeline, everything else empty or 0. */
    static Map<String, Object> invalid(String path) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", State.INVALID.wire());
        entry.put("log", null);
        entry.put("declaredCues", 0L);
        entry.put("declaredVisuals", 0L);
        entry.put("audioEvents", 0L);
        entry.put("visualEvents", 0L);
        entry.put("flavorOccurrences", 0L);
        entry.put("durationMs", 0L);
        entry.put("timeline", null);
        entry.put("cues", List.of());
        entry.put("cuesOmitted", 0L);
        return entry;
    }

    /**
     * A log that was read: {@code ok}, or {@code empty} when it has no audio event (then there is no statistic, no cue
     * and no timeline). {@code analysis} are the results of the rules (4): the cues that have a finding are described
     * first, then the other {@code gameplay} cues, each group in the order of the log.
     */
    static Map<String, Object> of(String path, AudioLog log, Model model, Rules.Analysis analysis) {
        boolean empty = log.audio().size == 0;
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", (empty ? State.EMPTY : State.OK).wire());
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("name", log.name());
        labels.put("engine", log.engine());
        labels.put("build", log.build());
        entry.put("log", labels);
        entry.put("declaredCues", (long) log.cues().size());
        entry.put("declaredVisuals", (long) log.visuals().size());
        entry.put("audioEvents", (long) log.audio().size);
        entry.put("visualEvents", (long) log.visual().size);
        entry.put("flavorOccurrences", model.flavorOccurrences());
        entry.put("durationMs", milliseconds(model.spanUs()));
        entry.put("timeline", empty ? null : timeline(analysis));
        List<Object> cues = new ArrayList<>();
        long omitted = 0;
        if (!empty) {
            Set<String> flagged = analysis.flagged();
            for (int pass = 0; pass < 2; pass++) {
                for (int c = 0; c < log.cues().size(); c++) {
                    Cue cue = log.cues().get(c);
                    boolean first = flagged.contains(cue.id());
                    if (!cue.gameplay() || first != (pass == 0)) {
                        continue;
                    }
                    if (cues.size() >= MAX_CUES) {
                        omitted++;
                        continue;
                    }
                    cues.add(cue(cue, analysis.stats().get(c)));
                }
            }
        }
        entry.put("cues", cues);
        entry.put("cuesOmitted", omitted);
        return entry;
    }

    private static Map<String, Object> timeline(Rules.Analysis analysis) {
        Map<String, Object> timeline = new LinkedHashMap<>();
        timeline.put("audio", boxed(analysis.audio()));
        timeline.put("uncovered", boxed(analysis.uncovered()));
        return timeline;
    }

    private static List<Long> boxed(long[] values) {
        List<Long> list = new ArrayList<>(values.length);
        for (long value : values) {
            list.add(value);
        }
        return list;
    }

    private static Map<String, Object> cue(Cue cue, Rules.CueStat stat) {
        Map<String, Object> described = new LinkedHashMap<>();
        described.put("id", cue.id());
        described.put("directional", cue.directional());
        described.put("windowMs", stat.windowMs());
        described.put("alternatives", (long) cue.alternatives().length);
        described.put("occurrences", stat.occurrences());
        described.put("covered", stat.covered());
        described.put("directionLost", stat.directionLost());
        described.put("missed", stat.missed());
        described.put("uncoveredMs", stat.uncoveredMs());
        return described;
    }

    /** Whole milliseconds, rounded half up (docs/audio-cues.md, 2.8). */
    static long milliseconds(long microseconds) {
        return (microseconds + 500) / 1000;
    }
}
