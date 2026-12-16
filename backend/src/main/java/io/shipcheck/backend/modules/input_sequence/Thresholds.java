package io.shipcheck.backend.modules.input_sequence;

/**
 * The eight thresholds of docs/input-sequence.md 4.7 with their ranges. A value that no run could use is refused when
 * the module is built, with a message that names the property, so a wrong property stops the start (as the limits of
 * hashing do). B10 only validates and holds them: the rules that use them are B11's, and so is {@code thresholds} of the
 * result document (it is {@code null} until then).
 */
record Thresholds(
        int maxDeadZonePermille,
        int severeDeadZonePermille,
        int restNoisePermille,
        int maxAsymmetryPermille,
        int maxAxisGapPermille,
        int maxDeadZoneGapPermille,
        int maxResponseMs,
        int maxUnansweredPermille) {

    static final String PREFIX = "shipcheck.input-sequence.";

    /** The defaults of docs/input-sequence.md 4.7. */
    static Thresholds defaults() {
        return new Thresholds(150, 250, 50, 100, 150, 50, 100, 200);
    }

    /** @throws IllegalArgumentException for a value outside its range, naming the property */
    Thresholds {
        permille("max-dead-zone-permille", maxDeadZonePermille, 1, 1000);
        permille("severe-dead-zone-permille", severeDeadZonePermille, maxDeadZonePermille, 1000);
        permille("rest-noise-permille", restNoisePermille, 1, 1000);
        permille("max-asymmetry-permille", maxAsymmetryPermille, 1, 1000);
        permille("max-axis-gap-permille", maxAxisGapPermille, 1, 1000);
        permille("max-dead-zone-gap-permille", maxDeadZoneGapPermille, 1, 1000);
        permille("max-response-ms", maxResponseMs, 1, 500);
        permille("max-unanswered-permille", maxUnansweredPermille, 1, 1000);
    }

    static Thresholds of(InputSequenceConfig config) {
        return new Thresholds(
                config.maxDeadZonePermille(),
                config.severeDeadZonePermille(),
                config.restNoisePermille(),
                config.maxAsymmetryPermille(),
                config.maxAxisGapPermille(),
                config.maxDeadZoneGapPermille(),
                config.maxResponseMs(),
                config.maxUnansweredPermille());
    }

    private static void permille(String property, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    PREFIX + property + " must be from " + min + " to " + max + " (it is " + value + ")");
        }
    }
}
