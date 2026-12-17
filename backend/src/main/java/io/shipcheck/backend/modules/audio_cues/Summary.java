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
 * declares {@code gameplay}, each with its declaration and its occurrences. The members that the rules of AC4 to AC7 will
 * fill (the window in force, the three classes of the occurrences, the uncovered times of each cue and the
 * {@code timeline}) and {@code thresholds} are {@code null} until then: the document never says 0 or "fine" for a
 * statistic that was not computed.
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

    /** A log that was read: {@code ok}, or {@code empty} when it has no audio event. */
    static Map<String, Object> of(String path, AudioLog log, Model model) {
        return of(path, log, model, Set.of());
    }

    /**
     * As above; {@code flagged} are the ids of the cues that have a finding in this log, which are described first (none
     * until the rules of AC4 to AC7 exist).
     */
    static Map<String, Object> of(String path, AudioLog log, Model model, Set<String> flagged) {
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
        entry.put("timeline", null);
        List<Object> cues = new ArrayList<>();
        long omitted = 0;
        if (!empty) {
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
                    cues.add(cue(cue, model.occurrences(c)));
                }
            }
        }
        entry.put("cues", cues);
        entry.put("cuesOmitted", omitted);
        return entry;
    }

    private static Map<String, Object> cue(Cue cue, int occurrences) {
        Map<String, Object> described = new LinkedHashMap<>();
        described.put("id", cue.id());
        described.put("directional", cue.directional());
        described.put("windowMs", null);
        described.put("alternatives", (long) cue.alternatives().length);
        described.put("occurrences", (long) occurrences);
        described.put("covered", null);
        described.put("directionLost", null);
        described.put("missed", null);
        described.put("uncoveredMs", null);
        return described;
    }

    /** Whole milliseconds, rounded half up (docs/audio-cues.md, 2.8). */
    static long milliseconds(long microseconds) {
        return (microseconds + 500) / 1000;
    }
}
