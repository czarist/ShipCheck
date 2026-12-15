package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.BASE;
import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.ai.AiConfig;
import io.shipcheck.backend.ai.AiConfigProvider;
import io.shipcheck.backend.ai.AiSecret;
import io.shipcheck.backend.settings.ProtectedFileSecretStore;
import io.shipcheck.backend.settings.SecretStore;
import io.shipcheck.backend.settings.StoredAiConfigProvider;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.LogCapture;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * B6, as a user sees it: a fresh install has English and AI off; the user configures an AI endpoint, the key goes in
 * and never comes out (not in an answer, not in the log); a new address takes the key with it; AI can be turned off
 * and the key cleared; and what the AI service reads is exactly what was saved. The details are in
 * {@code api/SettingsApiTest}, {@code settings/*Test} and the contract tests.
 */
@QuarkusTest
@Tag("functional")
class B6AcceptanceTest {

    private static final String MERGE_PATCH = "application/merge-patch+json";
    private static final String KEY = "sk-acceptance-0123456789";

    @Inject
    DataSource dataSource;

    @Inject
    SecretStore secrets;

    @Inject
    AiConfigProvider provider;

    @ConfigProperty(name = "shipcheck.secrets-dir")
    String secretsDir;

    @BeforeEach
    void aFreshInstall() throws IOException {
        new Fixtures(dataSource).resetSettings();
        removeTheKeyStoreFolder();
    }

    @AfterEach
    void leaveAFreshInstall() throws IOException {
        aFreshInstall();
    }

    private void removeTheKeyStoreFolder() throws IOException {
        Path folder = Path.of(secretsDir);
        if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> tree = Files.walk(folder)) {
                for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    private static Response patch(String body) {
        return authed().contentType(MERGE_PATCH).body(body).patch(BASE + "/settings");
    }

    @Test
    void givenAFreshInstall_whenTheUserConfiguresAiMovesItAndTurnsItOff_thenEveryStepIsAsTheContractSays() throws IOException {
        try (LogCapture log = new LogCapture()) {
            // a fresh install: English, AI off, nothing configured, and the AI service is told so
            Response fresh = authed().get(BASE + "/settings");
            assertEquals("en", fresh.jsonPath().getString("language"));
            assertFalse(fresh.jsonPath().getBoolean("ai.enabled"));
            assertFalse(fresh.jsonPath().getBoolean("ai.apiKeyConfigured"));
            assertTrue(provider instanceof StoredAiConfigProvider);
            assertFalse(provider.current().enabled());

            // AI cannot be switched on by halves
            Errors.assertError(
                    patch("{\"ai\":{\"enabled\":true,\"baseUrl\":\"https://api.example.com/v1\"}}"),
                    400,
                    "validation.failed",
                    Map.of("violations", List.of(Map.of(
                            "field", "/ai/enabled",
                            "code", "settings.ai_incomplete",
                            "params", Map.of("missing", List.of("model", "apiKey"))))));

            // configure and enable: the key is stored, the answer says only that it is
            Response enabled = patch("{\"language\":\"pt-BR\",\"ai\":{\"enabled\":true,\"baseUrl\":\"https://api.example.com/v1\","
                    + "\"model\":\"glm-4.6\",\"apiKey\":\"" + KEY + "\"}}");
            assertEquals(200, enabled.statusCode());
            assertTrue(enabled.jsonPath().getBoolean("ai.apiKeyConfigured"));
            assertFalse(enabled.asString().contains(KEY));
            AiConfig config = provider.current();
            assertTrue(config.enabled());
            assertEquals("pt-BR", config.language());
            assertEquals(AiSecret.of(KEY), config.apiKey());

            // the key survives a restart: a new store over the same folder reads it
            assertEquals(Optional.of(KEY), new ProtectedFileSecretStore(secretsDir).read());

            // a new address takes the key with it
            Response moved = patch("{\"ai\":{\"enabled\":false,\"baseUrl\":\"https://api.other.example.org/v1\"}}");
            assertEquals(200, moved.statusCode());
            assertFalse(moved.jsonPath().getBoolean("ai.apiKeyConfigured"));
            assertEquals(Optional.empty(), secrets.read());

            // and a key can be sent with the new address, then cleared on its own
            patch("{\"ai\":{\"enabled\":true,\"model\":\"m\",\"apiKey\":\"" + KEY + "\"}}");
            Response cleared = patch("{\"ai\":{\"enabled\":false,\"apiKey\":null}}");
            assertFalse(cleared.jsonPath().getBoolean("ai.apiKeyConfigured"));
            assertEquals(Optional.empty(), secrets.read());
            assertNull(provider.current().apiKey());

            assertFalse(log.contains(KEY), "the key is in no log line");
        }
    }
}
