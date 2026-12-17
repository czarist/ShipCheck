package io.shipcheck.backend.modules.audio_cues;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * The configuration properties {@code shipcheck.audio-cues.*} (docs/audio-cues.md, 3.3): the two quality bars of the
 * rules. Properties of the backend, not environment variables. The values are validated at start ({@link Thresholds}).
 */
@ConfigMapping(prefix = "shipcheck.audio-cues")
public interface AudioCuesConfig {

    /** The window, in milliseconds, of a cue that has no {@code windowMs} of its own (200). 1 to 10000. */
    @WithDefault("200")
    int windowMs();

    /** The share of the occurrences of a cue, in permille, that may be missed or lose their direction (0). 0 to 999. */
    @WithDefault("0")
    int maxUncoveredPermille();
}
