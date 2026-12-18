package io.shipcheck.backend.modules.session_stability;

import java.util.List;
import java.util.Locale;

/**
 * A resource series file that was read and is valid (docs/session-stability.md, 2 and 4.2): the labels, the warm-up in
 * force and the declared resources with their samples as primitives (an 8-byte time and an 8-byte value a row; no tree).
 * Everything here is an integer the producer wrote; nothing is a path, a command or a number that was converted before it
 * was checked.
 *
 * @param name a label of 1 to 120 code points, or null
 * @param engine a label, or null
 * @param build a label, or null
 * @param warmupMs the warm-up in force: the declared one, or 300000
 * @param resources 1 to 16 resources, in the order of the file
 */
record SessionLog(String name, String engine, String build, long warmupMs, List<Resource> resources) {

    /** What a resource measures (docs/session-stability.md, 2.5). */
    enum Kind {
        MEMORY,
        GPU_MEMORY,
        HANDLES,
        THREADS,
        OBJECTS,
        OTHER;

        String wire() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Kind of(String wire) {
            for (Kind kind : values()) {
                if (kind.wire().equals(wire)) {
                    return kind;
                }
            }
            return null;
        }
    }

    /** The unit of a resource's values (docs/session-stability.md, 2.5). */
    enum Unit {
        BYTES,
        COUNT;

        String wire() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Unit of(String wire) {
            for (Unit unit : values()) {
                if (unit.wire().equals(wire)) {
                    return unit;
                }
            }
            return null;
        }
    }

    /** Kind and unit agree: memory and GPU memory are bytes, handles, threads and objects are counts, other is either (2.5). */
    static boolean agree(Kind kind, Unit unit) {
        return switch (kind) {
            case MEMORY, GPU_MEMORY -> unit == Unit.BYTES;
            case HANDLES, THREADS, OBJECTS -> unit == Unit.COUNT;
            case OTHER -> true;
        };
    }

    /**
     * One declared resource. {@code times} are the producer's own milliseconds, strictly increasing; {@code values} are in
     * the declared unit. The two arrays have the same length (possibly 0).
     *
     * @param maxGrowthPerMinute the limit the resource declares for itself, or null
     */
    record Resource(String id, Kind kind, Unit unit, Long maxGrowthPerMinute, long[] times, long[] values) {

        int samples() {
            return times.length;
        }
    }

    /** The smallest time of any sample of any resource (2.7), or 0 for a file with no sample. */
    long origin() {
        long smallest = Long.MAX_VALUE;
        for (Resource resource : resources) {
            if (resource.samples() > 0) {
                smallest = Math.min(smallest, resource.times()[0]);
            }
        }
        return smallest == Long.MAX_VALUE ? 0 : smallest;
    }

    /** The largest {@code x} of the file: the last sample of the latest resource, from the origin (0 with no sample). */
    long durationMs() {
        long origin = origin();
        long largest = 0;
        for (Resource resource : resources) {
            if (resource.samples() > 0) {
                largest = Math.max(largest, resource.times()[resource.samples() - 1] - origin);
            }
        }
        return largest;
    }

    /** The samples of every resource. */
    long samplesTotal() {
        long total = 0;
        for (Resource resource : resources) {
            total += resource.samples();
        }
        return total;
    }

    /**
     * The window of one resource (docs/session-stability.md, 4.2), as far as the file alone tells: its samples from the
     * warm-up on, its length, how many of the 32 bins of equal length hold a sample and the gaps between consecutive window
     * samples. The medians, the rate and the rules are the task that judges.
     *
     * @param analyzedMs the length of the window, {@code e - a} (0 when it is empty)
     * @param gaps how many consecutive window samples are more than {@value #GAP_MS} ms apart
     * @param longestGapMs the longest interval between consecutive window samples, a statistic even below the gap (0 with fewer
     *     than two)
     */
    record Window(int windowSamples, long analyzedMs, int binsFilled, int gaps, long longestGapMs) {}

    /** More than this many milliseconds between two consecutive window samples is a gap (4.2). */
    static final long GAP_MS = 60_000;

    /** The bins of the window (4.2). */
    static final int BINS = 32;

    Window window(Resource resource) {
        long origin = origin();
        long[] times = resource.times();
        int first = 0;
        while (first < times.length && times[first] - origin < warmupMs) {
            first++;
        }
        int count = times.length - first;
        if (count == 0) {
            return new Window(0, 0, 0, 0, 0);
        }
        long start = warmupMs;
        long length = times[times.length - 1] - origin - start;
        boolean[] filled = new boolean[BINS];
        int bins = 0;
        int gaps = 0;
        long longest = 0;
        for (int i = first; i < times.length; i++) {
            long x = times[i] - origin;
            // (x - a) * 32 is below 2^46: no overflow. With a window of length 0 the one sample is in bin 0.
            int bin = length == 0 ? 0 : (int) Math.min(BINS - 1, (x - start) * BINS / length);
            if (!filled[bin]) {
                filled[bin] = true;
                bins++;
            }
            if (i > first) {
                long gap = times[i] - times[i - 1];
                longest = Math.max(longest, gap);
                if (gap > GAP_MS) {
                    gaps++;
                }
            }
        }
        return new Window(count, length, bins, gaps, longest);
    }
}
