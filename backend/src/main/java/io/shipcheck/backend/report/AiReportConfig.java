package io.shipcheck.backend.report;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;

/**
 * The configuration properties {@code shipcheck.ai-report.*} of the report worker. Like {@code shipcheck.run.*} they are
 * settings of the backend, set with a system property or in {@code application.properties}, and not among the supported
 * environment variables of {@code DECISIONS.md} #23.
 */
@ConfigMapping(prefix = "shipcheck.ai-report")
public interface AiReportConfig {

    /** Whether the worker runs. The tests that insert reports by hand turn it off, so that nothing takes them. */
    @WithDefault("true")
    boolean enabled();

    /** How long the worker gets to end the report in progress when the backend stops (the call is abandoned, then). */
    @WithDefault("5s")
    Duration stopGrace();

    /** How often an idle worker looks for a pending report on its own, besides being woken by a new request. */
    @WithDefault("2s")
    Duration pollInterval();
}
