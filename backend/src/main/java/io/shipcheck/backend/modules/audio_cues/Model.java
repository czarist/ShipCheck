package io.shipcheck.backend.modules.audio_cues;

import io.shipcheck.backend.modules.audio_cues.AudioLog.AudioEvents;
import io.shipcheck.backend.modules.audio_cues.AudioLog.Cue;
import io.shipcheck.backend.modules.audio_cues.AudioLog.VisualEvents;
import java.util.List;

/**
 * Rule AC3 (docs/audio-cues.md, 2.8 and 4.2): a valid log made ready for the rules, in integers only. It holds the origin
 * of the clock, the span, the number of occurrences of each cue and the index of 4.2, so that a later question "is some
 * alternative of this cue in time of this sound, and does it say where" costs one binary search per list and never a
 * scan of the events of a window.
 *
 * <p>The index is built in one pass over the visual events (they are in time order): per visual id the positions of its
 * events in time order, and per visual id and direction 1 to 8 the same for the events with that direction. The two
 * lists of a visual event are two {@code int}s, 8 bytes per event.
 */
final class Model {

    /** The eight sectors and the none of 2.7. */
    static final int SECTORS = 8;

    private final AudioLog log;
    private final long originUs;
    private final long spanUs;
    private final int[] occurrences;
    private final long flavorOccurrences;

    /** Positions in {@code VisualEvents} grouped by visual id; {@code byVisualStart[v]} to {@code byVisualStart[v + 1]}. */
    private final int[] byVisual;

    private final int[] byVisualStart;

    /** Positions grouped by (visual id, direction 1 to 8); group {@code v * 8 + d - 1}. */
    private final int[] byDirection;

    private final int[] byDirectionStart;

    private Model(
            AudioLog log,
            long originUs,
            long spanUs,
            int[] occurrences,
            long flavorOccurrences,
            int[] byVisual,
            int[] byVisualStart,
            int[] byDirection,
            int[] byDirectionStart) {
        this.log = log;
        this.originUs = originUs;
        this.spanUs = spanUs;
        this.occurrences = occurrences;
        this.flavorOccurrences = flavorOccurrences;
        this.byVisual = byVisual;
        this.byVisualStart = byVisualStart;
        this.byDirection = byDirection;
        this.byDirectionStart = byDirectionStart;
    }

    /** @param log a valid log (an invalid one never reaches the model) */
    static Model of(AudioLog log) {
        AudioEvents audio = log.audio();
        VisualEvents visual = log.visual();
        List<Cue> cues = log.cues();
        int[] counts = new int[cues.size()];
        long flavor = 0;
        for (int i = 0; i < audio.size; i++) {
            counts[audio.cue[i]]++;
            if (!cues.get(audio.cue[i]).gameplay()) {
                flavor++;
            }
        }
        long origin = 0;
        long span = 0;
        if (audio.size > 0) {
            origin = visual.size > 0 ? Math.min(audio.time[0], visual.time[0]) : audio.time[0];
            long last = audio.time[audio.size - 1];
            if (visual.size > 0) {
                last = Math.max(last, visual.time[visual.size - 1]);
            }
            span = last - origin;
        }

        int visuals = log.visuals().size();
        int[] byVisualStart = new int[visuals + 1];
        int[] byDirectionStart = new int[visuals * SECTORS + 1];
        for (int i = 0; i < visual.size; i++) {
            byVisualStart[visual.visual[i] + 1]++;
            if (visual.direction[i] > 0) {
                byDirectionStart[visual.visual[i] * SECTORS + visual.direction[i]]++;
            }
        }
        for (int g = 0; g < visuals; g++) {
            byVisualStart[g + 1] += byVisualStart[g];
        }
        for (int g = 0; g < visuals * SECTORS; g++) {
            byDirectionStart[g + 1] += byDirectionStart[g];
        }
        int[] byVisual = new int[visual.size];
        int[] byDirection = new int[byDirectionStart[visuals * SECTORS]];
        int[] nextVisual = new int[visuals];
        int[] nextDirection = new int[visuals * SECTORS];
        for (int i = 0; i < visual.size; i++) {
            int v = visual.visual[i];
            byVisual[byVisualStart[v] + nextVisual[v]++] = i;
            int d = visual.direction[i];
            if (d > 0) {
                int group = v * SECTORS + d - 1;
                byDirection[byDirectionStart[group] + nextDirection[group]++] = i;
            }
        }
        return new Model(log, origin, span, counts, flavor, byVisual, byVisualStart, byDirection, byDirectionStart);
    }

    AudioLog log() {
        return log;
    }

    /** The origin of the clock (2.8): the smaller of the first audio and the first visual time; 0 without an audio event. */
    long originUs() {
        return originUs;
    }

    /** From the origin to the last event of either array, in microseconds; 0 without an audio event. */
    long spanUs() {
        return spanUs;
    }

    /** How many times the cue of this index occurs. */
    int occurrences(int cue) {
        return occurrences[cue];
    }

    /** How many audio events are of cues declared {@code flavor}. */
    long flavorOccurrences() {
        return flavorOccurrences;
    }

    /** A time of an event in whole milliseconds from the origin, rounded half up (2.8). */
    long milliseconds(long timeUs) {
        return Summary.milliseconds(timeUs - originUs);
    }

    // ---- the lookups of 4.2 --------------------------------------------------------------------

    /**
     * The sector distance of two directions, both 1 to 8 (2.7): {@code min((a - b) mod 8, (b - a) mod 8)}, from 0 to 4.
     */
    static int sectorDistance(int a, int b) {
        int forward = Math.floorMod(a - b, SECTORS);
        int backward = Math.floorMod(b - a, SECTORS);
        return Math.min(forward, backward);
    }

    /**
     * Whether some event of the visual is in time of a sound at {@code timeUs}: its time is within {@code windowUs} of it,
     * before or after, the edges included (4.2). One binary search.
     */
    boolean visualInTime(int visual, long timeUs, long windowUs) {
        return anyInTime(byVisual, byVisualStart[visual], byVisualStart[visual + 1], timeUs, windowUs);
    }

    /**
     * Whether some event of the visual is in time of a sound at {@code timeUs} and conveys the direction {@code d} (1 to 8):
     * it has a direction of the same sector or of the next one on either side (4.2). Three binary searches, one per sector
     * list; an event of direction 0 never conveys it.
     */
    boolean visualConveys(int visual, long timeUs, long windowUs, int d) {
        for (int step = -1; step <= 1; step++) {
            int sector = Math.floorMod(d - 1 + step, SECTORS) + 1;
            int group = visual * SECTORS + sector - 1;
            if (anyInTime(byDirection, byDirectionStart[group], byDirectionStart[group + 1], timeUs, windowUs)) {
                return true;
            }
        }
        return false;
    }

    /** Is some position of {@code positions[from, to)} (in time order) at a time in [t - w, t + w]? */
    private boolean anyInTime(int[] positions, int from, int to, long timeUs, long windowUs) {
        if (from == to) {
            return false;
        }
        long[] times = log.visual().time;
        long low = timeUs - windowUs;
        int lo = from;
        int hi = to;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (times[positions[mid]] < low) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo < to && times[positions[lo]] <= timeUs + windowUs;
    }
}
