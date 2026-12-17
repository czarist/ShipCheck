package io.shipcheck.backend.modules.audio_cues;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.audio_cues.AudioLog.AudioEvents;
import io.shipcheck.backend.modules.audio_cues.AudioLog.Cue;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The rules AC4 to AC7 of docs/audio-cues.md (section 4) on one log that is {@code ok}: every occurrence of a
 * {@code gameplay} cue is classed covered, direction lost or missed (4.2) with the lookups of the {@link Model}, and the
 * counts become the findings and the statistics of the result document. Integers only, in 64 bits; nothing depends on
 * the order of the events but their time, and nothing on the clock or the environment, so the same log and thresholds
 * give the same findings.
 */
final class Rules {

    static final String WITHOUT_ALTERNATIVE = "audio_cues.cue_without_alternative";
    static final String NEVER_COVERED = "audio_cues.cue_never_covered";
    static final String SOMETIMES_MISSED = "audio_cues.cue_sometimes_missed";
    static final String DIRECTION_LOST = "audio_cues.cue_direction_lost";
    static final String NOT_EXERCISED = "audio_cues.cue_not_exercised";

    /** Occurrences needed before a share can be a finding (4.8). */
    static final int EVIDENCE = 3;
    /** Uncovered times listed per cue, and slots of the timeline (4.8). */
    static final int MAX_UNCOVERED_TIMES = 8;
    static final int SLOTS = 16;
    /** How often the run is asked whether it was cancelled (4.9). */
    private static final int CANCEL_EVERY = 10_000;

    private Rules() {}

    /** A finding without its place: the module adds the path. */
    record Finding(String code, Severity severity, Map<String, Object> params) {}

    /** What the rules found out about one cue: the three classes and the first uncovered times. */
    record CueStat(
            int cue, long windowMs, long occurrences, long covered, long directionLost, long missed, List<Long> uncoveredMs) {}

    /** The findings of a log in the order of the cues, the statistics of the {@code gameplay} cues and the timeline. */
    record Analysis(List<Finding> findings, Map<Integer, CueStat> stats, long[] audio, long[] uncovered) {

        /** The ids of the cues that have a finding. */
        Set<String> flagged() {
            Set<String> ids = new HashSet<>();
            for (Finding finding : findings) {
                ids.add(String.valueOf(finding.params().get("cueId")));
            }
            return ids;
        }
    }

    /** A log with nothing to say: no finding, no statistic, no timeline. */
    static Analysis none() {
        return new Analysis(List.of(), Map.of(), new long[SLOTS], new long[SLOTS]);
    }

    static Analysis analyze(AudioLog log, Model model, Thresholds thresholds, Cancellation cancellation)
            throws InterruptedException {
        List<Cue> cues = log.cues();
        AudioEvents audio = log.audio();
        int count = cues.size();
        long[] covered = new long[count];
        long[] lost = new long[count];
        long[] missed = new long[count];
        int[] firstMissed = new int[count];
        int[] firstLost = new int[count];
        List<List<Long>> times = new ArrayList<>();
        for (int c = 0; c < count; c++) {
            firstMissed[c] = -1;
            firstLost[c] = -1;
            times.add(new ArrayList<>());
        }
        long[] timelineAudio = new long[SLOTS];
        long[] timelineUncovered = new long[SLOTS];
        long durationMs = Summary.milliseconds(model.spanUs());
        for (int i = 0; i < audio.size; i++) {
            if (i % CANCEL_EVERY == 0) {
                cancellation.throwIfCancelled();
            }
            int c = audio.cue[i];
            Cue cue = cues.get(c);
            long timeUs = audio.time[i];
            int slot = slot(model.milliseconds(timeUs), durationMs);
            timelineAudio[slot]++;
            if (!cue.gameplay()) {
                continue;
            }
            Kind kind = classify(cue, model, timeUs, audio.direction[i], windowUs(cue, thresholds));
            switch (kind) {
                case COVERED -> covered[c]++;
                case LOST -> {
                    lost[c]++;
                    firstLost[c] = firstLost[c] < 0 ? i : firstLost[c];
                }
                case MISSED -> {
                    missed[c]++;
                    firstMissed[c] = firstMissed[c] < 0 ? i : firstMissed[c];
                }
            }
            if (kind != Kind.COVERED) {
                timelineUncovered[slot]++;
                if (times.get(c).size() < MAX_UNCOVERED_TIMES) {
                    times.get(c).add(model.milliseconds(timeUs));
                }
            }
        }

        List<Finding> findings = new ArrayList<>();
        Map<Integer, CueStat> stats = new LinkedHashMap<>();
        for (int c = 0; c < count; c++) {
            Cue cue = cues.get(c);
            if (!cue.gameplay()) {
                continue;
            }
            long n = model.occurrences(c);
            long window = windowMs(cue, thresholds);
            stats.put(c, new CueStat(c, window, n, covered[c], lost[c], missed[c], List.copyOf(times.get(c))));
            if (cue.alternatives().length == 0) {
                findings.add(new Finding(WITHOUT_ALTERNATIVE, Severity.HIGH, params(cue, "occurrences", n)));
                continue;
            }
            if (n == 0) {
                findings.add(new Finding(NOT_EXERCISED, Severity.LOW, params(cue)));
                continue;
            }
            long permille = thresholds.maxUncoveredPermille();
            if (missed[c] == n) {
                findings.add(new Finding(
                        NEVER_COVERED,
                        Severity.HIGH,
                        first(params(cue, "windowMs", window, "occurrences", n), model, audio, firstMissed[c])));
            } else if (n >= EVIDENCE && missed[c] >= 1 && missed[c] * 1000 > permille * n) {
                Map<String, Object> params = params(
                        cue, "windowMs", window, "occurrences", n, "missed", missed[c], "maxUncoveredPermille", permille);
                findings.add(new Finding(
                        SOMETIMES_MISSED,
                        missed[c] * 2 > n ? Severity.HIGH : Severity.MEDIUM,
                        first(params, model, audio, firstMissed[c])));
            }
            if (cue.directional() && n >= EVIDENCE && lost[c] >= 1 && lost[c] * 1000 > permille * n) {
                Map<String, Object> params = params(
                        cue, "windowMs", window, "occurrences", n, "directionLost", lost[c], "maxUncoveredPermille", permille);
                findings.add(new Finding(
                        DIRECTION_LOST,
                        lost[c] * 2 > n ? Severity.HIGH : Severity.MEDIUM,
                        first(params, model, audio, firstLost[c])));
            }
        }
        return new Analysis(List.copyOf(findings), stats, timelineAudio, timelineUncovered);
    }

    /** The three classes of an occurrence of a cue that has at least one alternative (4.2). */
    enum Kind {
        COVERED,
        LOST,
        MISSED
    }

    static Kind classify(Cue cue, Model model, long timeUs, int direction, long windowUs) {
        boolean inTime = false;
        for (int alternative : cue.alternatives()) {
            if (model.visualInTime(alternative, timeUs, windowUs)) {
                inTime = true;
                break;
            }
        }
        if (!inTime) {
            return Kind.MISSED;
        }
        if (!cue.directional()) {
            return Kind.COVERED;
        }
        for (int alternative : cue.alternatives()) {
            if (model.visualConveys(alternative, timeUs, windowUs, direction)) {
                return Kind.COVERED;
            }
        }
        return Kind.LOST;
    }

    private static long windowMs(Cue cue, Thresholds thresholds) {
        return cue.windowMs() > 0 ? cue.windowMs() : thresholds.windowMs();
    }

    private static long windowUs(Cue cue, Thresholds thresholds) {
        return windowMs(cue, thresholds) * 1000L;
    }

    /** {@code min(15, x * 16 / durationMs)} with floor division; slot 0 when the log has no duration (5.2). */
    static int slot(long millisecondsFromOrigin, long durationMs) {
        if (durationMs <= 0) {
            return 0;
        }
        return (int) Math.min(SLOTS - 1, millisecondsFromOrigin * SLOTS / durationMs);
    }

    private static Map<String, Object> params(Cue cue, Object... more) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("cueId", cue.id());
        for (int i = 0; i < more.length; i += 2) {
            params.put((String) more[i], more[i + 1]);
        }
        return params;
    }

    private static Map<String, Object> first(Map<String, Object> params, Model model, AudioEvents audio, int index) {
        params.put("firstOccurrenceIndex", (long) index);
        params.put("firstOccurrenceMs", model.milliseconds(audio.time[index]));
        return params;
    }
}
