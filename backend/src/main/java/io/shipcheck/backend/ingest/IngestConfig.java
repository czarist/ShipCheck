package io.shipcheck.backend.ingest;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;

/**
 * The configuration properties {@code shipcheck.ingest.*} (docs/api.md, "Limits and budgets"): the names are the
 * property names of the contract. They are properties of the backend, not part of its supported environment
 * variables (the four of {@code DECISIONS.md} #23 are the only ones that are): the configuration library would also
 * read an environment variable of the matching name, and that is neither supported nor a contract.
 */
@ConfigMapping(prefix = "shipcheck.ingest")
public interface IngestConfig {

    @WithDefault("200000")
    long maxFiles();

    @WithDefault("21474836480")
    long maxTotalBytes();

    @WithDefault("1024")
    int maxPathLength();

    @WithDefault("64")
    int maxDepth();

    @WithDefault("8589934592")
    long maxFileBytes();

    @WithDefault("200")
    long maxCompressionRatio();

    @WithDefault("67108864")
    long ratioThresholdBytes();

    @WithDefault("30m")
    Duration timeout();

    @WithDefault("1073741824")
    long minFreeBytes();

    @WithDefault("10000")
    int listingChunk();

    @WithDefault("500")
    int batchSize();
}
