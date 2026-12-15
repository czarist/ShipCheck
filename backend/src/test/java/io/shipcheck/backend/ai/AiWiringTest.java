package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.shipcheck.backend.ai.AiResult.Cause;
import io.shipcheck.backend.ai.AiResult.Status;
import io.shipcheck.backend.settings.StoredAiConfigProvider;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The beans as the application wires them: the stored settings of the user (B6) are what the AI service reads, and a
 * fresh install has AI off.
 */
@QuarkusTest
@Tag("functional")
class AiWiringTest {

    @Inject
    AiAnalysisService service;

    @Inject
    AiConfigProvider provider;

    @Inject
    AiSettings settings;

    @Inject
    DataSource dataSource;

    @BeforeEach
    void freshInstall() {
        new Fixtures(dataSource).resetSettings();
    }

    @Test
    void theStoredSettingsReplaceTheDisabledDefault() {
        assertTrue(provider instanceof StoredAiConfigProvider, "the alternative of B6 wins over the default bean");
    }

    @Test
    void aiIsDisabledOnAFreshInstallAndNothingIsCalled() {
        AiConfig config = provider.current();
        assertFalse(config.enabled());
        assertNull(config.apiKey());
        assertEquals("en", config.language());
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
