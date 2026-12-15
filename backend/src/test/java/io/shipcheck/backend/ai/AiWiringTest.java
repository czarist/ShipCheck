package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.shipcheck.backend.ai.AiResult.Cause;
import io.shipcheck.backend.ai.AiResult.Status;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The beans as the application wires them: AI is off until the settings of the user (B6) say otherwise. */
@QuarkusTest
@TestProfile(AiWiringTest.WithoutTheOverride.class)
@Tag("functional")
class AiWiringTest {

    /** The test alternative of {@link AiProviderOverrideTest} is left out, so that what the application ships is seen. */
    public static class WithoutTheOverride implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("quarkus.arc.exclude-types", OverridingAiConfigProvider.class.getName());
        }
    }

    @Inject
    AiAnalysisService service;

    @Inject
    AiConfigProvider provider;

    @Inject
    AiSettings settings;

    @Test
    void aiIsDisabledByDefaultAndNothingIsCalled() {
        AiConfig config = provider.current();
        assertFalse(config.enabled());
        assertNull(config.apiKey());
        AiResult result = service.complete(UUID.randomUUID(), AiPrompt.of("Explain."), () -> false);
        assertEquals(Status.DISABLED, result.status());
        assertEquals(Cause.DISABLED, result.cause());
    }

    @Test
    void thePropertiesHaveTheDocumentedDefaults() {
        assertEquals(Duration.ofSeconds(5), settings.connectTimeout());
        assertEquals(Duration.ofSeconds(30), settings.readTimeout());
        assertEquals(Duration.ofSeconds(60), settings.totalTimeout());
        assertEquals(262144, settings.maxResponseBytes());
        assertEquals(65536, settings.maxRequestBytes());
        assertEquals(800, settings.maxTokens());
        assertEquals(4000, settings.maxOutputChars());
        assertEquals(500, settings.maxValueChars());
        assertEquals(50, settings.maxFacts());
        assertEquals(12000, settings.maxDataChars());
        assertEquals(Duration.ofMillis(500), settings.retryDelay());
        assertEquals(2, settings.maxConcurrent());
    }
}
