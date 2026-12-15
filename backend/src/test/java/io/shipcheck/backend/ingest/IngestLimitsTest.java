package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The numbers of docs/api.md, "Limits and budgets", and the sets that remember names within them. */
@Tag("unit")
class IngestLimitsTest {

    @Test
    void givenTheDefaults_whenRead_thenTheyAreTheNumbersOfTheContract() {
        IngestLimits defaults = IngestLimits.DEFAULTS;

        assertEquals(200_000, defaults.maxFiles());
        assertEquals(20L * 1024 * 1024 * 1024, defaults.maxTotalBytes());
        assertEquals(1024, defaults.maxPathLength());
        assertEquals(64, defaults.maxDepth());
        assertEquals(8L * 1024 * 1024 * 1024, defaults.maxFileBytes());
        assertEquals(200, defaults.maxCompressionRatio());
        assertEquals(64L * 1024 * 1024, defaults.ratioThresholdBytes());
        assertEquals(Duration.ofMinutes(30), defaults.timeout());
        assertEquals(1024L * 1024 * 1024, defaults.minFreeBytes());
    }

    @Test
    void givenEachWither_whenUsed_thenOnlyThatLimitChanges() {
        IngestLimits base = IngestLimits.DEFAULTS;
        IngestLimits changed = base.withMaxFiles(1)
                .withMaxTotalBytes(2)
                .withMaxPathLength(3)
                .withMaxDepth(4)
                .withMaxFileBytes(5)
                .withMaxCompressionRatio(6)
                .withRatioThresholdBytes(7)
                .withTimeout(Duration.ofSeconds(8))
                .withMinFreeBytes(9)
                .withListingChunk(10)
                .withBatchSize(11);

        assertEquals(new IngestLimits(1, 2, 3, 4, 5, 6, 7, Duration.ofSeconds(8), 9, 10, 11), changed);
        assertEquals(base.withMaxFiles(1).maxTotalBytes(), base.maxTotalBytes());
    }

    @Test
    void givenValuesOutOfRange_whenBuilt_thenTheLimitsAreRefused() {
        IngestLimits base = IngestLimits.DEFAULTS;

        assertThrows(IllegalArgumentException.class, () -> base.withMaxFiles(0));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxTotalBytes(0));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxPathLength(0));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxDepth(-1));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxDepth(IngestLimits.DEPTH_CEILING + 1));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxFileBytes(0));
        assertThrows(IllegalArgumentException.class, () -> base.withMaxCompressionRatio(0));
        assertThrows(IllegalArgumentException.class, () -> base.withRatioThresholdBytes(-1));
        assertThrows(IllegalArgumentException.class, () -> base.withTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> base.withTimeout(Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class, () -> base.withTimeout(null));
        assertThrows(IllegalArgumentException.class, () -> base.withMinFreeBytes(-1));
        assertThrows(IllegalArgumentException.class, () -> base.withListingChunk(0));
        assertThrows(IllegalArgumentException.class, () -> base.withBatchSize(0));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> base.withMaxFiles(0)).getMessage().contains("maxFiles"));
        assertEquals(0, base.withMaxDepth(0).maxDepth());
        assertEquals(IngestLimits.DEPTH_CEILING, base.withMaxDepth(IngestLimits.DEPTH_CEILING).maxDepth());
    }

    @Test
    void givenTheTimeBudget_whenTheDeadlineIsComputed_thenItIsTheStartPlusTheTimeout() {
        java.time.Instant start = java.time.Instant.parse("2026-12-15T12:00:00Z");

        assertEquals(
                java.time.Instant.parse("2026-12-15T12:30:00Z"),
                IngestService.deadline(start, IngestLimits.DEFAULTS));
    }

    @Test
    void givenNames_whenAddedToTheDigestSet_thenOnlyTheFirstOfEachIsNew() {
        DigestSet set = new DigestSet();

        assertTrue(set.add("a"));
        assertFalse(set.add("a"));
        assertTrue(set.add("b"));
        assertTrue(set.add(""));
        assertFalse(set.add(""));
        assertEquals(3, set.size());
    }

    @Test
    void givenManyNames_whenAddedToTheDigestSet_thenItGrowsAndKeepsEveryName() {
        DigestSet set = new DigestSet();
        Set<String> expected = new HashSet<>();
        for (int i = 0; i < 50_000; i++) {
            String name = "dir" + (i % 97) + "/file-" + i + ".bin";
            assertTrue(set.add(name), name);
            expected.add(name);
        }
        for (String name : expected) {
            assertFalse(set.add(name), name);
        }

        assertEquals(50_000, set.size());
    }
}
