package io.shipcheck.backend.modules.input_sequence;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * The configuration properties {@code shipcheck.input-sequence.*} (docs/input-sequence.md, 4.7): the eight quality bars
 * that a project may move. They are properties of the backend, like {@code shipcheck.build-integrity.*}, not among its
 * supported environment variables. The evidence minima and the definitions of the rules are constants of the module
 * version, not properties. The values are validated at start ({@link Thresholds}); B11 applies them.
 */
@ConfigMapping(prefix = "shipcheck.input-sequence")
public interface InputSequenceConfig {

    /** {@code dead_zone_large} above this dead zone, in permille (150). 1 to 1000. */
    @WithDefault("150")
    int maxDeadZonePermille();

    /** The dead zone, in permille, above which {@code dead_zone_large} is {@code high} (250). At least the one above. */
    @WithDefault("250")
    int severeDeadZonePermille();

    /** The resting noise that should not move the game, in permille (50). 1 to 1000. */
    @WithDefault("50")
    int restNoisePermille();

    /** {@code axis_asymmetric} above this difference of reaches, in permille (100). 1 to 1000. */
    @WithDefault("100")
    int maxAsymmetryPermille();

    /** {@code axes_range_mismatch} above this difference of reaches, in permille (150). 1 to 1000. */
    @WithDefault("150")
    int maxAxisGapPermille();

    /** {@code axes_dead_zone_mismatch} above this difference of dead zones, in permille (50). 1 to 1000. */
    @WithDefault("50")
    int maxDeadZoneGapPermille();

    /** {@code response_slow} above this 95th percentile, in milliseconds (100). 1 to 500. */
    @WithDefault("100")
    int maxResponseMs();

    /** {@code input_ignored} from this share of unanswered presses, in permille (200). 1 to 1000. */
    @WithDefault("200")
    int maxUnansweredPermille();
}
