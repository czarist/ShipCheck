package io.shipcheck.backend.ingest;

import java.time.Duration;

/**
 * The limits and budgets of an ingestion (docs/api.md, "Limits and budgets"). The defaults are the numbers of
 * the contract; they come from the configuration properties {@code shipcheck.ingest.*} ({@link IngestConfig}),
 * never from environment variables, so tests lower them and stay fast. {@code listingChunk} and
 * {@code batchSize} are not part of the contract: they bound the memory of a walk and the size of one
 * transaction.
 *
 * @param maxFiles aggregate: entries seen (files and skipped entries, directories excluded)
 * @param maxTotalBytes aggregate: bytes written by the extraction of a zip
 * @param maxPathLength per entry: code points of a relative path
 * @param maxDepth per entry: directory levels above an entry
 * @param maxFileBytes per entry: bytes of one extracted file
 * @param maxCompressionRatio per entry: uncompressed bytes per compressed byte
 * @param ratioThresholdBytes the ratio is checked only once an entry has produced more than this
 * @param timeout the wall clock budget of the ingestion
 * @param minFreeBytes reserve that must stay free on top of the declared sizes before an extraction
 * @param listingChunk names of one directory held in memory at a time
 * @param batchSize artifacts stored per transaction
 */
public record IngestLimits(
        long maxFiles,
        long maxTotalBytes,
        int maxPathLength,
        int maxDepth,
        long maxFileBytes,
        long maxCompressionRatio,
        long ratioThresholdBytes,
        Duration timeout,
        long minFreeBytes,
        int listingChunk,
        int batchSize) {

    /** A walk recurses once per directory level, so the depth limit has a ceiling. */
    public static final int DEPTH_CEILING = 1000;

    public static final IngestLimits DEFAULTS = new IngestLimits(
            200_000L,
            21_474_836_480L,
            1024,
            64,
            8_589_934_592L,
            200L,
            64L * 1024 * 1024,
            Duration.ofMinutes(30),
            1024L * 1024 * 1024,
            10_000,
            500);

    public IngestLimits {
        require(maxFiles >= 1, "maxFiles");
        require(maxTotalBytes >= 1, "maxTotalBytes");
        require(maxPathLength >= 1, "maxPathLength");
        require(maxDepth >= 0 && maxDepth <= DEPTH_CEILING, "maxDepth");
        require(maxFileBytes >= 1, "maxFileBytes");
        require(maxCompressionRatio >= 1, "maxCompressionRatio");
        require(ratioThresholdBytes >= 0, "ratioThresholdBytes");
        require(timeout != null && !timeout.isNegative() && !timeout.isZero(), "timeout");
        require(minFreeBytes >= 0, "minFreeBytes");
        require(listingChunk >= 1, "listingChunk");
        require(batchSize >= 1, "batchSize");
    }

    private static void require(boolean valid, String name) {
        if (!valid) {
            throw new IllegalArgumentException("shipcheck.ingest: the value of " + name + " is out of range");
        }
    }

    public IngestLimits withMaxFiles(long value) {
        return new IngestLimits(value, maxTotalBytes, maxPathLength, maxDepth, maxFileBytes, maxCompressionRatio,
                ratioThresholdBytes, timeout, minFreeBytes, listingChunk, batchSize);
    }

    public IngestLimits withMaxTotalBytes(long value) {
        return new IngestLimits(maxFiles, value, maxPathLength, maxDepth, maxFileBytes, maxCompressionRatio,
                ratioThresholdBytes, timeout, minFreeBytes, listingChunk, batchSize);
    }

    public IngestLimits withMaxPathLength(int value) {
        return new IngestLimits(maxFiles, maxTotalBytes, value, maxDepth, maxFileBytes, maxCompressionRatio,
                ratioThresholdBytes, timeout, minFreeBytes, listingChunk, batchSize);
    }

    public IngestLimits withMaxDepth(int value) {
        return new IngestLimits(maxFiles, maxTotalBytes, maxPathLength, value, maxFileBytes, maxCompressionRatio,
                ratioThresholdBytes, timeout, minFreeBytes, listingChunk, batchSize);
    }

    public IngestLimits withMaxFileBytes(long value) {
        return new IngestLimits(maxFiles, maxTotalBytes, maxPathLength, maxDepth, value, maxCompressionRatio,
                ratioThresholdBytes, timeout, minFreeBytes, listingChunk, batchSize);
    }

    public IngestLimits withMaxCompressionRatio(long value) {
        return new IngestLimits(maxFiles, maxTotalBytes, maxPathLength, maxDepth, maxFileBytes, value,
                ratioThresholdBytes, timeout, minFreeBytes, listingChunk, batchSize);
    }

    public IngestLimits withRatioThresholdBytes(long value) {
        return new IngestLimits(maxFiles, maxTotalBytes, maxPathLength, maxDepth, maxFileBytes, maxCompressionRatio,
                value, timeout, minFreeBytes, listingChunk, batchSize);
    }

    public IngestLimits withTimeout(Duration value) {
        return new IngestLimits(maxFiles, maxTotalBytes, maxPathLength, maxDepth, maxFileBytes, maxCompressionRatio,
                ratioThresholdBytes, value, minFreeBytes, listingChunk, batchSize);
    }

    public IngestLimits withMinFreeBytes(long value) {
        return new IngestLimits(maxFiles, maxTotalBytes, maxPathLength, maxDepth, maxFileBytes, maxCompressionRatio,
                ratioThresholdBytes, timeout, value, listingChunk, batchSize);
    }

    public IngestLimits withListingChunk(int value) {
        return new IngestLimits(maxFiles, maxTotalBytes, maxPathLength, maxDepth, maxFileBytes, maxCompressionRatio,
                ratioThresholdBytes, timeout, minFreeBytes, value, batchSize);
    }

    public IngestLimits withBatchSize(int value) {
        return new IngestLimits(maxFiles, maxTotalBytes, maxPathLength, maxDepth, maxFileBytes, maxCompressionRatio,
                ratioThresholdBytes, timeout, minFreeBytes, listingChunk, value);
    }
}
