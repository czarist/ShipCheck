package io.shipcheck.backend.modules.layout_stress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The property of docs/layout-stress.md 3.3: the two levels, their minimum, and the refusal of any other value. */
@Tag("unit")
class ThresholdsTest {

    private static LayoutStressConfig config(String level) {
        return () -> level;
    }

    @Test
    void givenTheDefaults_whenRead_thenTheLevelIsAAAndTheMinimumIsTwentyFour() {
        assertEquals(24, Thresholds.defaults().minTargetPx());
        assertEquals(Map.of("level", "AA", "minTargetPx", 24L, "overlapMinPercent", 10L), Thresholds.defaults().toDocument());
        assertEquals(List.of("level", "minTargetPx", "overlapMinPercent"), List.copyOf(Thresholds.defaults().toDocument().keySet()));
    }

    @Test
    void givenLevelAAA_whenRead_thenTheMinimumIsFortyFour() {
        Thresholds thresholds = Thresholds.of(config("AAA"));

        assertEquals(44, thresholds.minTargetPx());
        assertEquals(Map.of("level", "AAA", "minTargetPx", 44L, "overlapMinPercent", 10L), thresholds.toDocument());
        assertEquals(24, Thresholds.of(config("AA")).minTargetPx());
    }

    @Test
    void givenAValueThatIsNeitherLevel_whenRead_thenTheErrorNamesTheProperty() {
        for (String value : new String[] {"A", "aa", "AAAA", "banana", "", " AA"}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> Thresholds.of(config(value)), value);

            assertTrue(error.getMessage().contains("shipcheck.layout-stress.level"), error.getMessage());
            assertTrue(error.getMessage().contains("(it is " + value + ")"), error.getMessage());
        }
        assertThrows(IllegalArgumentException.class, () -> Thresholds.of(config(null)));
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class, () -> new Thresholds(null));
        assertTrue(missing.getMessage().contains("shipcheck.layout-stress.level"));
    }

    @Test
    void givenTheModuleBuiltWithAConfig_whenAskedForItsThresholds_thenItHoldsTheLevel() {
        assertEquals(44, new LayoutStressModule(config("AAA")).thresholds().minTargetPx());
        assertEquals(24, new LayoutStressModule().thresholds().minTargetPx());
        assertThrows(IllegalArgumentException.class, () -> new LayoutStressModule(config("nope")));
    }
}
