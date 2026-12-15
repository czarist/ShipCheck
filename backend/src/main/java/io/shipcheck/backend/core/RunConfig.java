package io.shipcheck.backend.core;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;

/**
 * The configuration properties {@code shipcheck.run.*} of the worker and the pipeline. Like the ingestion limits they
 * are settings of the backend, set with a system property or in {@code application.properties}, and not part of its
 * supported environment variables (the four of {@code DECISIONS.md} #23 are the only ones that are).
 */
@ConfigMapping(prefix = "shipcheck.run")
public interface RunConfig {

    /** Whether the worker runs. The tests that insert runs by hand turn it off, so that nothing claims them. */
    @WithDefault("true")
    boolean enabled();

    /** The wall-clock budget of one module in one run (docs/module-interface.md, "Time budget and stopping"). */
    @WithDefault("300s")
    Duration moduleTimeout();

    /** How long a module that was asked to stop gets to return before it is abandoned. */
    @WithDefault("10s")
    Duration moduleGrace();

    /** How long the worker gets to end the run in progress when the backend stops. */
    @WithDefault("5s")
    Duration stopGrace();

    /** How often an idle worker looks for a queued run on its own, besides being woken by a new one. */
    @WithDefault("2s")
    Duration pollInterval();
}
