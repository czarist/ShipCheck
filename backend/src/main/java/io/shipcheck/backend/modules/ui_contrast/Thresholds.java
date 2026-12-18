package io.shipcheck.backend.modules.ui_contrast;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The property of docs/ui-contrast.md 3.3: the level in force and the three requirements it gives, in hundredths. A value
 * that no run could use is refused when the module is built, with a message that names the property, so a wrong
 * property stops the start.
 */
record Thresholds(Level level) {

    static final String PROPERTY = "shipcheck.ui-contrast.level";

    /** The rows of the table of 3.3. A component keeps 3:1 at both levels (WCAG has no AAA for non-text contrast). */
    enum Level {
        AA(450, 300, 300),
        AAA(700, 450, 300);

        private final int text;
        private final int largeText;
        private final int component;

        Level(int text, int largeText, int component) {
            this.text = text;
            this.largeText = largeText;
            this.component = component;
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
    static Thresholds of(UiContrastConfig config) {
        String value = config.level();
        for (Level level : Level.values()) {
            if (level.name().equals(value)) {
                return new Thresholds(level);
            }
        }
        throw new IllegalArgumentException(PROPERTY + " must be AA or AAA (it is " + value + ")");
    }

    int text() {
        return level.text;
    }

    int largeText() {
        return level.largeText;
    }

    int component() {
        return level.component;
    }

    /** The level and its three requirements by their names in the result document. */
    Map<String, Object> toDocument() {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("level", level.name());
        document.put("textHundredths", (long) level.text);
        document.put("largeTextHundredths", (long) level.largeText);
        document.put("componentHundredths", (long) level.component);
        return document;
    }
}
