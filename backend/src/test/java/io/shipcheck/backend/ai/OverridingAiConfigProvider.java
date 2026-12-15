package io.shipcheck.backend.ai;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;

/**
 * What the provider of B6 will look like to CDI: an alternative with a priority, which replaces
 * {@link DisabledAiConfigProvider} without any Quarkus-specific annotation. Test code only; the profile of
 * {@code AiWiringTest} excludes it so that the default can be seen too.
 */
@Alternative
@Priority(1)
@ApplicationScoped
public class OverridingAiConfigProvider implements AiConfigProvider {

    static final String BASE_URL = "ftp://override.test/v1";

    @Override
    public AiConfig current() {
        return new AiConfig(true, BASE_URL, "stored-model", AiSecret.of("sk-stored-key"), "pt-BR");
    }
}
