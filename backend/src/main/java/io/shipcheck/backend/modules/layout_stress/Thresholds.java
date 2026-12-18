package io.shipcheck.backend.modules.layout_stress;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The property of docs/layout-stress.md 3.3: the level in force and the minimum hit target it gives, in the layout's own
 * pixels. A value that no run could use is refused when the module is built, with a message that names the property, so a
 * wrong property stops the start. The overlap constant (4.6, 4.8) belongs to the module version, not to a property.
 */
record Thresholds(Level level) {

    static final String PROPERTY = "shipcheck.layout-stress.level";

    /** The overlap that makes a conflict, in percent of the smaller visible region (4.6, 4.8). */
    static final int OVERLAP_MIN_PERCENT = 10;

    /** The rows of the table of 3.3: WCAG 2.2 success criteria 2.5.8 (24 px) and 2.5.5 (44 px). */
    enum Level {
        AA(24),
        AAA(44);

        private final int minTargetPx;

        Level(int minTargetPx) {
            this.minTargetPx = minTargetPx;
        }
    }

    Thresholds {
        if (level == null) {
            throw new IllegalArgumentException(PROPERTY + " must be AA or AAA (it is missing)");
        }
    }

    static Thresholds defaults() {
        return new Thresholds(Level.AA);
    }

    /** @throws IllegalArgumentException for a value other than {@code AA} and {@code AAA}, naming the property */
    static Thresholds of(LayoutStressConfig config) {
        String value = config.level();
        for (Level level : Level.values()) {
            if (level.name().equals(value)) {
                return new Thresholds(level);
            }
        }
        throw new IllegalArgumentException(PROPERTY + " must be AA or AAA (it is " + value + ")");
    }

    int minTargetPx() {
        return level.minTargetPx;
    }

    /** The level, the minimum it gives and the overlap constant by their names in the result document (5.2). */
    Map<String, Object> toDocument() {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("level", level.name());
        document.put("minTargetPx", (long) level.minTargetPx);
        document.put("overlapMinPercent", (long) OVERLAP_MIN_PERCENT);
        return document;
    }
}
