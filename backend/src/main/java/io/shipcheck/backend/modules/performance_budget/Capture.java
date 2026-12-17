package io.shipcheck.backend.modules.performance_budget;

import java.util.List;
import java.util.Map;

/**
 * A capture that was read and is valid (docs/performance-budget.md, 2): the labels, the scene ids, the declared
 * metrics, the budget the capture carries, the markers and the frames as primitive arrays in file order (D5: integers
 * only, microseconds and bytes). It is never built from a capture that has a problem. The budget is kept as the
 * capture wrote it; the budget in force of a scene (3.2 and 3.3) is resolved by the rules, not here.
 *
 * @param name the label {@code capture.name}, or null
 * @param engine the label {@code capture.engine}, or null
 * @param hardware the label {@code capture.hardware}, or null
 * @param scenes the scene ids, in the order of the file (an index is a position)
 * @param metrics the columns that follow {@code t} and {@code ft} in every frame row, in order
 */
record Capture(
        String name,
        String engine,
        String hardware,
        List<String> scenes,
        List<Metric> metrics,
        Budget budget,
        Markers markers,
        Frames frames) {

    /** An optional column of a frame row (2.5). */
    enum Metric {
        DRAW_CALLS("drawCalls"),
        MEMORY_BYTES("memoryBytes");

        private final String wire;

        Metric(String wire) {
            this.wire = wire;
        }

        String wire() {
            return wire;
        }

        static Metric fromWire(String text) {
            for (Metric metric : values()) {
                if (metric.wire.equals(text)) {
                    return metric;
                }
            }
            return null;
        }
    }

    /** The members of a budget entry (3.2) as written; null for a member the entry does not have. */
    record BudgetEntry(
            Integer minFps,
            Integer sustainMs,
            Integer spikeMs,
            Integer maxSpikes,
            Integer maxDrawCalls,
            Integer maxMemoryMiB,
            Integer maxMemoryGrowthMiBPerMin) {}

    /**
     * @param defaults the entry {@code budget.default}, or null
     * @param scenes the entry of {@code budget.scenes} of each scene, by the index of the scene
     */
    record Budget(BudgetEntry defaults, Map<Integer, BudgetEntry> scenes) {

        static final Budget NONE = new Budget(null, Map.of());
    }

    /** The markers: parallel primitive arrays, {@code size} of them in use. */
    static final class Markers {
        long[] time = new long[0];
        int[] scene = new int[0];
        int size;

        void allocate(int capacity) {
            time = new long[capacity];
            scene = new int[capacity];
        }

        void add(long t, int s) {
            time[size] = t;
            scene[size] = s;
            size++;
        }
    }

    /** The frames: parallel primitive arrays, {@code size} of them in use; a metric that is not declared has a null array. */
    static final class Frames {
        long[] time = new long[0];
        int[] frameTime = new int[0];
        int[] drawCalls;
        long[] memory;
        int size;

        void allocate(int capacity, boolean withDrawCalls, boolean withMemory) {
            time = new long[capacity];
            frameTime = new int[capacity];
            drawCalls = withDrawCalls ? new int[capacity] : null;
            memory = withMemory ? new long[capacity] : null;
        }

        void add(long t, int ft, int draws, long bytes) {
            time[size] = t;
            frameTime[size] = ft;
            if (drawCalls != null) {
                drawCalls[size] = draws;
            }
            if (memory != null) {
                memory[size] = bytes;
            }
            size++;
        }
    }

}
