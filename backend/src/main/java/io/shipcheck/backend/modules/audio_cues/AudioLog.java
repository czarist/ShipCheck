package io.shipcheck.backend.modules.audio_cues;

import java.util.List;

/**
 * An audio cue log that was read and is valid (docs/audio-cues.md, 2): the labels, the catalogue of cues and visuals and
 * the two series of events as primitive arrays in file order (D5: integers only, microseconds). It is never built from a
 * log that has a problem.
 *
 * @param name the label {@code log.name}, or null
 * @param engine the label {@code log.engine}, or null
 * @param build the label {@code log.build}, or null
 * @param cues the catalogue, in the order of the file (an index is a position)
 * @param visuals the visual ids, in the order of the file (an index is a position)
 */
record AudioLog(
        String name, String engine, String build, List<Cue> cues, List<String> visuals, AudioEvents audio, VisualEvents visual) {

    /**
     * A declared cue (3.1).
     *
     * @param gameplay true for {@code role} {@code gameplay}, false for {@code flavor}
     * @param windowMs the cue's own window in milliseconds, or 0 when it has none
     * @param alternatives the indexes in {@code visuals} of the declared alternatives
     */
    record Cue(String id, boolean gameplay, boolean directional, int windowMs, int[] alternatives) {}

    /** The audio events: parallel primitive arrays, {@code size} of them in use. */
    static final class AudioEvents {
        long[] time = new long[0];
        byte[] cue = new byte[0];
        byte[] direction = new byte[0];
        int size;

        void allocate(int capacity) {
            time = new long[capacity];
            cue = new byte[capacity];
            direction = new byte[capacity];
        }

        void add(long t, int c, int d) {
            time[size] = t;
            cue[size] = (byte) c;
            direction[size] = (byte) d;
            size++;
        }
    }

    /** The visual events: parallel primitive arrays, {@code size} of them in use. */
    static final class VisualEvents {
        long[] time = new long[0];
        byte[] visual = new byte[0];
        byte[] direction = new byte[0];
        int size;

        void allocate(int capacity) {
            time = new long[capacity];
            visual = new byte[capacity];
            direction = new byte[capacity];
        }

        void add(long t, int v, int d) {
            time[size] = t;
            visual[size] = (byte) v;
            direction[size] = (byte) d;
            size++;
        }
    }
}
