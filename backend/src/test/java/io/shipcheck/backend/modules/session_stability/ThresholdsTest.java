package io.shipcheck.backend.modules.session_stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The two properties of docs/session-stability.md 3.3: the defaults, the ranges at their edge and one over, the error that
 * names the property, the limits in bytes and units per minute and the document that carries them.
 */
@Tag("unit")
class ThresholdsTest {

    private static SessionStabilityConfig config(int bytesMib, int items) {
        return new SessionStabilityConfig() {
            @Override
            public int maxGrowthBytesMibPerMin() {
                return bytesMib;
            }

            @Override
            public int maxGrowthItemsPerMin() {
                return items;
            }
        };
    }

    @Test
    void givenTheDefaults_whenRead_thenTheyAreFiveMibAndTenUnitsPerMinute() {
        Thresholds defaults = Thresholds.defaults();

        assertEquals(5, defaults.maxGrowthBytesMibPerMin());
        assertEquals(10, defaults.maxGrowthItemsPerMin());
        assertEquals(5_242_880L, defaults.bytesPerMinute());
        assertEquals(10L, defaults.itemsPerMinute());
        assertEquals(Map.of("maxGrowthBytesPerMinute", 5_242_880L, "maxGrowthItemsPerMinute", 10L), defaults.toDocument());
        assertEquals(List.of("maxGrowthBytesPerMinute", "maxGrowthItemsPerMinute"), List.copyOf(defaults.toDocument().keySet()));
    }

    @Test
    void givenTheEdgesOfTheRanges_whenBuilt_thenTheyAreAcceptedAndTheLargestBytesLimitIs2To40() {
        assertEquals(1L << 20, new Thresholds(1, 1).bytesPerMinute());
        assertEquals(1L << 40, new Thresholds(1_048_576, 1_000_000).bytesPerMinute());
        assertEquals(1_000_000L, new Thresholds(1, 1_000_000).itemsPerMinute());
        assertEquals(new Thresholds(7, 9), Thresholds.of(config(7, 9)));
    }

    @Test
    void givenAValueOutsideItsRange_whenBuilt_thenTheErrorNamesThePropertyAndTheRange() {
        for (int bad : new int[] {0, -1, 1_048_577, Integer.MAX_VALUE}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> new Thresholds(bad, 10));
            assertTrue(error.getMessage().contains("shipcheck.session-stability.max-growth-bytes-mib-per-min"), error.getMessage());
            assertTrue(error.getMessage().contains("1 to 1048576"), error.getMessage());
            assertTrue(error.getMessage().contains("(it is " + bad + ")"), error.getMessage());
        }
        for (int bad : new int[] {0, -5, 1_000_001}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> new Thresholds(5, bad));
            assertTrue(error.getMessage().contains("shipcheck.session-stability.max-growth-items-per-min"), error.getMessage());
            assertTrue(error.getMessage().contains("1 to 1000000"), error.getMessage());
        }
    }

    @Test
    void givenAConfigurationOutOfRange_whenTheModuleIsBuilt_thenTheStartIsRefusedWithTheProperty() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> new SessionStabilityModule(config(0, 10)));
        assertTrue(error.getMessage().contains("shipcheck.session-stability.max-growth-bytes-mib-per-min"));

        SessionStabilityModule module = new SessionStabilityModule(config(8, 20));
        assertEquals(new Thresholds(8, 20), module.thresholds());
    }
}
