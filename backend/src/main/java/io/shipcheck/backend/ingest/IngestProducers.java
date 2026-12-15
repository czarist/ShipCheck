package io.shipcheck.backend.ingest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/** Turns the configuration into the {@link IngestLimits} the ingestion (and the pipeline of B4b) uses. */
@ApplicationScoped
public class IngestProducers {

    @Produces
    @Singleton
    IngestLimits ingestLimits(IngestConfig config) {
        return new IngestLimits(
                config.maxFiles(),
                config.maxTotalBytes(),
                config.maxPathLength(),
                config.maxDepth(),
                config.maxFileBytes(),
                config.maxCompressionRatio(),
                config.ratioThresholdBytes(),
                config.timeout(),
                config.minFreeBytes(),
                config.listingChunk(),
                config.batchSize());
    }

    /** The platform whose branch of the path grammar the request check runs (docs/api.md, "Path grammar"). */
    @Produces
    @Singleton
    InputPath.Platform inputPathPlatform() {
        return InputPath.Platform.current();
    }
}
