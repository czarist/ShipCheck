package io.shipcheck.backend.modules.layout_stress;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * The configuration property {@code shipcheck.layout-stress.level} (docs/layout-stress.md, 3.3): the quality bar of the
 * hit-target rule. A property of the backend, not an environment variable. The value is validated at start
 * ({@link Thresholds}).
 */
@ConfigMapping(prefix = "shipcheck.layout-stress")
public interface LayoutStressConfig {

    /** The WCAG 2.2 target-size level whose minimum applies: {@code AA} (default, 24 px) or {@code AAA} (44 px). */
    @WithDefault("AA")
    String level();
}
