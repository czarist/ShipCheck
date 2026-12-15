package io.shipcheck.backend.ai;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * The default bean: AI is off. The application replaces it with the stored settings of the user
 * ({@code StoredAiConfigProvider}, {@code @Alternative @Priority(1)}), the standard CDI way, so no Quarkus-specific
 * annotation is needed; this one stays as what a build without that alternative would have.
 */
@ApplicationScoped
public class DisabledAiConfigProvider implements AiConfigProvider {

    @Override
    public AiConfig current() {
        return AiConfig.disabled();
    }
}
