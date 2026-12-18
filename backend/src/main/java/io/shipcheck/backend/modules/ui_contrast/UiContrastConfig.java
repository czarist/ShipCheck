package io.shipcheck.backend.modules.ui_contrast;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * The configuration property {@code shipcheck.ui-contrast.level} (docs/ui-contrast.md, 3.3): the quality bar of the
 * rules. A property of the backend, not an environment variable. The value is validated at start ({@link Thresholds}).
 */
@ConfigMapping(prefix = "shipcheck.ui-contrast")
public interface UiContrastConfig {

    /** The WCAG level whose requirements apply: {@code AA} (default) or {@code AAA}. */
    @WithDefault("AA")
    String level();
}
