package io.shipcheck.backend.modules.performance_budget;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The four properties of docs/performance-budget.md 3.3 with their ranges. A value that no run could use is refused when
 * the module is built, with a message that names the property, so a wrong property stops the start.
 */
record Thresholds(int minFps, int sustainMs, int spikeMs, int maxSpikes) {

    static final String PREFIX = "shipcheck.performance-budget.";

    static Thresholds defaults() {
        return new Thresholds(30, 1000, 100, 0);
    }

    /** @throws IllegalArgumentException for a value outside its range, naming the property */
    Thresholds {
        check("min-fps", minFps, 1, 1000);
        check("sustain-ms", sustainMs, 0, 600_000);
        check("spike-ms", spikeMs, 1, 60_000);
        check("max-spikes", maxSpikes, 0, 1_000_000);
    }

    static Thresholds of(PerformanceBudgetConfig config) {
        return new Thresholds(config.minFps(), config.sustainMs(), config.spikeMs(), config.maxSpikes());
    }

    /** The four values by their names in the result document. */
    Map<String, Object> toDocument() {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("minFps", (long) minFps);
        document.put("sustainMs", (long) sustainMs);
        document.put("spikeMs", (long) spikeMs);
        document.put("maxSpikes", (long) maxSpikes);
        return document;
    }

    private static void check(String property, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    PREFIX + property + " must be from " + min + " to " + max + " (it is " + value + ")");
        }
    }
}
