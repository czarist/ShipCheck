package io.shipcheck.backend.modules.session_stability;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * The configuration properties {@code shipcheck.session-stability.*} (docs/session-stability.md, 3.3): the two growth limits
 * of the rules. Properties of the backend, not environment variables. The values are validated at start
 * ({@link Thresholds}).
 */
@ConfigMapping(prefix = "shipcheck.session-stability")
public interface SessionStabilityConfig {

    /** The growth a {@code bytes} resource may show, in MiB per minute, after the warm-up (5). 1 to 1048576. */
    @WithDefault("5")
    int maxGrowthBytesMibPerMin();

    /** The growth a {@code count} resource may show, in units per minute, after the warm-up (10). 1 to 1000000. */
    @WithDefault("10")
    int maxGrowthItemsPerMin();
}
