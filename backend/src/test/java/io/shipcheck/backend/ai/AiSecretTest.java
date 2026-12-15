package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@Tag("unit")
class AiSecretTest {

    private static final String KEY = "sk-live-VERY-secret-value-123";

    @Test
    void toStringNeverPrintsTheKey() {
        AiSecret secret = AiSecret.of(KEY);
        assertFalse(secret.toString().contains("secret"));
        assertFalse(secret.toString().contains(KEY));
        assertEquals("AiSecret[redacted]", secret.toString());
    }

    @Test
    void theKeyIsNotInTheStringFormOfAnythingThatHoldsIt() {
        AiConfig config = new AiConfig(true, "https://api.example.com/v1", "m", AiSecret.of(KEY), "en");
        assertFalse(config.toString().contains(KEY));
        assertFalse(Map.of("k", AiSecret.of(KEY)).toString().contains(KEY));
    }

    @Test
    void jacksonCannotWriteTheKeyEither() {
        JsonMapper json = JsonMapper.builder().build();
        String written;
        try {
            written = json.writeValueAsString(AiSecret.of(KEY));
        } catch (RuntimeException refused) {
            // refusing to serialize is as good as redacting
            assertFalse(String.valueOf(refused.getMessage()).contains(KEY));
            return;
        }
        assertFalse(written.contains(KEY));
    }

    @Test
    void equalityIsByValueAndTheHashCodeGivesNothingAway() {
        assertEquals(AiSecret.of(KEY), AiSecret.of(KEY));
        assertNotEquals(AiSecret.of(KEY), AiSecret.of(KEY + "x"));
        assertNotEquals(AiSecret.of(KEY), null);
        assertNotEquals(AiSecret.of(KEY), KEY);
        assertEquals(0, AiSecret.of(KEY).hashCode());
    }

    @Test
    void revealGivesTheValueInThePackageOnly() {
        assertEquals(KEY, AiSecret.of(KEY).reveal());
    }

    @Test
    void anInvalidKeyIsRefusedWithoutEchoingIt() {
        for (String bad : new String[] {"", "has space", "tab\there", "line\nbreak", "café", "x".repeat(4097)}) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> AiSecret.of(bad));
            assertFalse(refused.getMessage().contains(bad) && !bad.isEmpty());
        }
        assertThrows(RuntimeException.class, () -> AiSecret.of(null));
        assertTrue(AiSecret.of("x".repeat(4096)).reveal().length() == 4096);
    }

    @Test
    void disabledConfigHasNothing() {
        AiConfig disabled = AiConfig.disabled();
        assertFalse(disabled.enabled());
        assertEquals(null, disabled.apiKey());
        assertEquals("en", disabled.language());
    }
}
