package io.shipcheck.backend.modules.performance_budget;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * The configuration properties {@code shipcheck.performance-budget.*} (docs/performance-budget.md, 3.3): the four values
 * that judge a scene whose capture carries no budget. Properties of the backend, not environment variables. There is no
 * default draw-call, memory or growth ceiling. The values are validated at start ({@link Thresholds}).
 */
@ConfigMapping(prefix = "shipcheck.performance-budget")
public interface PerformanceBudgetConfig {

    /** The frames per second a scene must not average below (30). 1 to 1000. */
    @WithDefault("30")
    int minFps();

    /** How long a stretch under the minimum may last, in milliseconds (1000). 0 to 600000. */
    @WithDefault("1000")
    int sustainMs();

    /** A frame longer than this, in milliseconds, is a spike (100). 1 to 60000. */
    @WithDefault("100")
    int spikeMs();

    /** How many spike frames a scene may have (0). 0 to 1000000. */
    @WithDefault("0")
    int maxSpikes();
}
