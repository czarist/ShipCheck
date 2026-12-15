package io.shipcheck.backend.startup;

import io.quarkus.runtime.configuration.ConfigUtils;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.Collection;
import java.util.function.Function;
import org.jboss.logging.Logger;

/**
 * Builds the validated {@link RuntimeSettings} inside the application. In production the same rules
 * already ran in {@link Bootstrap} before Quarkus started; this second pass is what makes every
 * profile (tests included) fail at startup, before the first request, with the same rules. Both
 * passes read the process environment and nothing else (DECISIONS.md #23).
 */
@ApplicationScoped
public class SettingsProducer {

    private static final Logger LOG = Logger.getLogger(SettingsProducer.class);

    private final ProcessEnvironment environment;

    @Inject
    SettingsProducer(ProcessEnvironment environment) {
        this.environment = environment;
    }

    @Produces
    @Singleton
    RuntimeSettings settings() {
        return settings(environment::get, ConfigUtils.getProfiles());
    }

    static RuntimeSettings settings(Function<String, String> environment, Collection<String> profiles) {
        EnvironmentValidator.Result result = EnvironmentValidator.validate(environment, profiles);
        result.warnings().forEach(LOG::warn);
        if (!result.valid()) {
            String problems = String.join("; ", result.issues().stream().map(ConfigIssue::describe).toList());
            throw new IllegalStateException("Invalid configuration: " + problems);
        }
        return result.settings();
    }
}
