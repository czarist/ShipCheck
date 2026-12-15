package io.shipcheck.backend.ai;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * AI is off until B6 provides the stored settings. B6 replaces this bean with a CDI alternative
 * ({@code @Alternative @Priority(1)} on its provider), the standard way, so no Quarkus-specific annotation is needed.
 */
@ApplicationScoped
public class DisabledAiConfigProvider implements AiConfigProvider {

    @Override
    public AiConfig current() {
        return AiConfig.disabled();
    }
}
