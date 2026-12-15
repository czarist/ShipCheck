package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.shipcheck.backend.ai.AiResult.Cause;
import io.shipcheck.backend.ai.AiResult.Status;
import jakarta.inject.Inject;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** B6's way of providing the settings: a CDI alternative with a priority replaces the disabled default. */
@QuarkusTest
@Tag("functional")
class AiProviderOverrideTest {

    @Inject
    AiConfigProvider provider;

    @Inject
    AiAnalysisService service;

    @Test
    void anAlternativeWithAPriorityReplacesTheDisabledDefaultAndTheServiceReadsIt() {
        AiConfig config = provider.current();
        assertTrue(config.enabled());
        assertEquals(OverridingAiConfigProvider.BASE_URL, config.baseUrl());
        assertFalse(config.toString().contains("sk-stored-key"));
        // the service uses it: AI is on, and the base URL of the override is refused before anything is sent
        AiResult result = service.complete(UUID.randomUUID(), AiPrompt.of("Explain."), () -> false);
        assertEquals(Status.NOT_CONFIGURED, result.status());
        assertEquals(Cause.URL_INVALID, result.cause());
    }
}
