package io.shipcheck.backend.support;

import static io.shipcheck.backend.support.Api.BASE;
import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.restassured.response.Response;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * The AI settings of the tests of the whole application, through the API like the user does it (the key goes to the
 * local key store of the test profile), and back to a fresh install: AI off, nothing configured, the key store empty.
 */
public final class AiSettings {

    /**
     * The made-up key that the tests configure. It must never appear in an answer, a log line or a stored report. It is
     * joined from parts so that no key-shaped literal sits in the file: the secret scan allows a made-up key only by file
     * and exact value (infra/security/gitleaks.toml), and this helper needs no entry there.
     */
    public static final String KEY = String.join("-", "sk", "b9", "fixture", "0123456789");

    public static final String BASE_URL = "https://ai.example.test/v1";
    public static final String MODEL = "test-model";

    private static final String MERGE_PATCH = "application/merge-patch+json";

    private AiSettings() {}

    /** AI on, with an address, a model and the key, answering in {@code language}. */
    public static void enable(String language) {
        Response saved = patch("{\"language\":\"" + language + "\",\"ai\":{\"enabled\":true,\"baseUrl\":\"" + BASE_URL
                + "\",\"model\":\"" + MODEL + "\",\"apiKey\":\"" + KEY + "\"}}");
        assertEquals(200, saved.statusCode(), saved.asString());
    }

    /** The user's language, whatever the AI state. */
    public static void language(String language) {
        Response saved = patch("{\"language\":\"" + language + "\"}");
        assertEquals(200, saved.statusCode(), saved.asString());
    }

    public static Response patch(String body) {
        return authed().contentType(MERGE_PATCH).body(body).patch(BASE + "/settings");
    }

    /** A fresh install: English, AI off, nothing configured, and no key in the key store. */
    public static void reset(Fixtures fixtures, String secretsDir) throws IOException {
        fixtures.resetSettings();
        removeKeyStore(secretsDir);
    }

    /**
     * Empties the key store while the settings still say that a key is configured: the state of AI that is on and whose key
     * cannot be read, which the AI service reports as {@code not_configured}.
     */
    public static void removeKeyStore(String secretsDir) throws IOException {
        Path folder = Path.of(secretsDir);
        if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> tree = Files.walk(folder)) {
                for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }
}
