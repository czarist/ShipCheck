package io.shipcheck.backend.modules.ui_contrast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The property of docs/ui-contrast.md 3.3: the default, the two levels, the message that names the property. */
@Tag("unit")
class ThresholdsTest {

    private static UiContrastConfig config(String level) {
        return () -> level;
    }

    @Test
    void theDefaultIsAAAndTheDocumentHasTheLevelAndTheThreeRequirementsByName() {
        Thresholds defaults = Thresholds.defaults();

        assertEquals(Thresholds.Level.AA, defaults.level());
        assertEquals(
                Map.of("level", "AA", "textHundredths", 450L, "largeTextHundredths", 300L, "componentHundredths", 300L),
                defaults.toDocument());
    }

    @Test
    void levelAAAGivesSevenFourPointFiveAndThreeForTheComponent() {
        Thresholds aaa = Thresholds.of(config("AAA"));

        assertEquals(
                Map.of("level", "AAA", "textHundredths", 700L, "largeTextHundredths", 450L, "componentHundredths", 300L),
                aaa.toDocument());
        assertEquals(700, aaa.text());
        assertEquals(450, aaa.largeText());
        assertEquals(300, aaa.component());
    }

    @ParameterizedTest
    @ValueSource(strings = {"A", "aa", "Aaa", "AAAA", "", " AA", "AA ", "none"})
    void aValueOtherThanAAAndAAAIsRefusedWithTheNameOfTheProperty(String value) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> Thresholds.of(config(value)));

        assertTrue(error.getMessage().startsWith("shipcheck.ui-contrast.level must be AA or AAA"), error.getMessage());
        assertTrue(error.getMessage().contains("(it is " + value + ")"), error.getMessage());
    }

    @Test
    void aMissingLevelAndAMissingConfigurationAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new Thresholds(null));
        assertThrows(IllegalArgumentException.class, () -> Thresholds.of(config(null)));
    }

    @Test
    void theModuleBuiltFromAConfigurationRefusesAWrongValueAndHoldsAGoodOne() {
        assertEquals(new Thresholds(Thresholds.Level.AAA), new UiContrastModule(config("AAA")).thresholds());
        assertEquals(Thresholds.defaults(), new UiContrastModule().thresholds());
        assertThrows(IllegalArgumentException.class, () -> new UiContrastModule(config("AAAA")));
    }
}
