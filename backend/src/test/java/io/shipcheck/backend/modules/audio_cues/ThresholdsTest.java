package io.shipcheck.backend.modules.audio_cues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The two properties of docs/audio-cues.md 3.3: defaults, ranges at their edges, the message that names the property. */
@Tag("unit")
class ThresholdsTest {

    @Test
    void theDefaultsAreTheOnesOfTheFormatAndTheDocumentHasThemByName() {
        Thresholds defaults = Thresholds.defaults();

        assertEquals(200, defaults.windowMs());
        assertEquals(0, defaults.maxUncoveredPermille());
        assertEquals(Map.of("windowMs", 200L, "maxUncoveredPermille", 0L), defaults.toDocument());
    }

    @ParameterizedTest
    @CsvSource({"1, 0", "10000, 999", "200, 500"})
    void aValueInItsRange_isAccepted(int window, int permille) {
        assertEquals(window, new Thresholds(window, permille).windowMs());
    }

    @ParameterizedTest
    @CsvSource({
        "0, 0, shipcheck.audio-cues.window-ms",
        "10001, 0, shipcheck.audio-cues.window-ms",
        "200, -1, shipcheck.audio-cues.max-uncovered-permille",
        "200, 1000, shipcheck.audio-cues.max-uncovered-permille",
    })
    void aValueOutsideItsRange_isRefusedWithTheNameOfTheProperty(int window, int permille, String property) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> new Thresholds(window, permille));

        assertTrue(error.getMessage().startsWith(property + " must be from "), error.getMessage());
    }

    @Test
    void theModuleBuiltFromAConfigurationRefusesAWrongValueAndHoldsAGoodOne() {
        AudioCuesConfig good = config(300, 10);
        AudioCuesConfig bad = config(0, 10);

        assertEquals(new Thresholds(300, 10), new AudioCuesModule(good).thresholds());
        assertThrows(IllegalArgumentException.class, () -> new AudioCuesModule(bad));
    }

    private static AudioCuesConfig config(int window, int permille) {
        return new AudioCuesConfig() {
            @Override
            public int windowMs() {
                return window;
            }

            @Override
            public int maxUncoveredPermille() {
                return permille;
            }
        };
    }
}
