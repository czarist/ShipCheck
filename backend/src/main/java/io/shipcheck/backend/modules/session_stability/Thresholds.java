package io.shipcheck.backend.modules.session_stability;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The two properties of docs/session-stability.md 3.3 with their ranges. A value that no run could use is refused when the
 * module is built, with a message that names the property, so a wrong property stops the start. The amounts of evidence and
 * the definitions of the rules (4.8) are constants of the module version, not properties.
 *
 * @param maxGrowthBytesMibPerMin the growth a {@code bytes} resource may show, in MiB per minute
 * @param maxGrowthItemsPerMin the growth a {@code count} resource may show, in units per minute
 */
record Thresholds(int maxGrowthBytesMibPerMin, int maxGrowthItemsPerMin) {

    static final String PREFIX = "shipcheck.session-stability.";
    private static final long MIB = 1_048_576L;

    static Thresholds defaults() {
        return new Thresholds(5, 10);
    }

    /** @throws IllegalArgumentException for a value outside its range, naming the property */
    Thresholds {
        check("max-growth-bytes-mib-per-min", maxGrowthBytesMibPerMin, 1, 1_048_576);
        check("max-growth-items-per-min", maxGrowthItemsPerMin, 1, 1_000_000);
    }

    static Thresholds of(SessionStabilityConfig config) {
        return new Thresholds(config.maxGrowthBytesMibPerMin(), config.maxGrowthItemsPerMin());
    }

    /** The limit of a {@code bytes} resource that declares none, in bytes per minute (3.2). */
    long bytesPerMinute() {
        return maxGrowthBytesMibPerMin * MIB;
    }

    /** The limit of a {@code count} resource that declares none, in units per minute (3.2). */
    long itemsPerMinute() {
        return maxGrowthItemsPerMin;
    }

    /** The two limits in force by their names in the result document (5.2), in bytes and in units per minute. */
    Map<String, Object> toDocument() {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("maxGrowthBytesPerMinute", bytesPerMinute());
        document.put("maxGrowthItemsPerMinute", itemsPerMinute());
        return document;
    }

    private static void check(String property, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    PREFIX + property + " must be from " + min + " to " + max + " (it is " + value + ")");
        }
    }
}
