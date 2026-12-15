package io.shipcheck.backend.modules.build_integrity;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;

/**
 * The configuration properties {@code shipcheck.build-integrity.*} (docs/manifest.md, 4.4): the two limits of hashing.
 * They are properties of the backend, like {@code shipcheck.ingest.*}, not among its supported environment variables
 * (the four of {@code DECISIONS.md} #23 are the only ones that are).
 */
@ConfigMapping(prefix = "shipcheck.build-integrity")
public interface BuildIntegrityConfig {

    /** At most this many bytes are hashed in one run (8 GiB). At least 1: the value is part of {@code hashing_limited}. */
    @WithDefault("8589934592")
    long maxHashedBytes();

    /** After this long since the start of the module no further file is started (200 s). */
    @WithDefault("200s")
    Duration hashTimeLimit();
}
