package io.shipcheck.backend.modules.audio_cues;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The two properties of docs/audio-cues.md 3.3 with their ranges. A value that no run could use is refused when the
 * module is built, with a message that names the property, so a wrong property stops the start.
 */
record Thresholds(int windowMs, int maxUncoveredPermille) {

    static final String PREFIX = "shipcheck.audio-cues.";

    static Thresholds defaults() {
        return new Thresholds(200, 0);
    }

    /** @throws IllegalArgumentException for a value outside its range, naming the property */
    Thresholds {
        check("window-ms", windowMs, 1, 10_000);
        check("max-uncovered-permille", maxUncoveredPermille, 0, 999);
    }

    static Thresholds of(AudioCuesConfig config) {
        return new Thresholds(config.windowMs(), config.maxUncoveredPermille());
    }

    /** The two values by their names in the result document. */
    Map<String, Object> toDocument() {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("windowMs", (long) windowMs);
        document.put("maxUncoveredPermille", (long) maxUncoveredPermille);
        return document;
    }

    private static void check(String property, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    PREFIX + property + " must be from " + min + " to " + max + " (it is " + value + ")");
        }
    }
}
