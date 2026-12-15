package io.shipcheck.backend.api;

import static io.shipcheck.backend.support.Api.BASE;
import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.ai.AiAnalysisService;
import io.shipcheck.backend.ai.AiConfig;
import io.shipcheck.backend.ai.AiConfigProvider;
import io.shipcheck.backend.ai.AiPrompt;
import io.shipcheck.backend.ai.AiResult;
import io.shipcheck.backend.ai.AiSecret;
import io.shipcheck.backend.settings.SecretStore;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.LogCapture;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET} and {@code PATCH /settings} through HTTP, against the database and the real key store (a folder of the
 * test run): the examples of the contract, the key that never leaves, the key that a new address clears, and what a
 * failure leaves behind.
 */
@QuarkusTest
@Tag("functional")
class SettingsApiTest {

    private static final String MERGE_PATCH = "application/merge-patch+json";
    private static final String SETTINGS = BASE + "/settings";
    private static final String KEY = "sk-live-0123456789abcdef";

    @Inject
    DataSource dataSource;

    @Inject
    SecretStore secrets;

    @Inject
    AiConfigProvider provider;

    @Inject
    AiAnalysisService ai;

    @ConfigProperty(name = "shipcheck.secrets-dir")
    String secretsDir;

    Fixtures fixtures;

    @BeforeEach
    void aFreshInstallWithNoKey() throws IOException {
        fixtures = new Fixtures(dataSource);
        fixtures.resetSettings();
        removeTheKeyStoreFolder();
    }

    /** What a test leaves is never seen by the next one, nor by the tests of other classes that read the settings. */
    @AfterEach
    void leaveAFreshInstallWithNoKey() throws IOException {
        fixtures.resetSettings();
        removeTheKeyStoreFolder();
    }

    private void removeTheKeyStoreFolder() throws IOException {
        Path folder = Path.of(secretsDir);
        if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> tree = Files.walk(folder)) {
            for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    private static Response patch(String body) {
        return authed().contentType(MERGE_PATCH).body(body).patch(SETTINGS);
    }

    private static Response patch(JsonNode body) {
        return patch(body.toString());
    }

    private static JsonNode request(String name) {
        return Contract.requestExample("/settings", "patch", name, MERGE_PATCH);
    }

    private static JsonNode ok(String name) {
        return Contract.operationExample("/settings", "patch", "200", name);
    }

    private static JsonNode bad(String name) {
        return Contract.operationExample("/settings", "patch", "400", name);
    }

    private static void assertIsError(Response response, JsonNode example) {
        Errors.assertError(response, 400, example.get("code").asString());
        assertEquals(example, Contract.json(response.asString()));
        Contract.assertConforms(response, "Error");
    }

    private void enableAi() {
        Contract.assertConforms(patch(request("enableAi")), "Settings");
    }

    // ---- reading -----------------------------------------------------------------------------------------

    @Test
    void givenAFreshInstall_whenSettingsAreRead_thenTheyAreTheDefaultsOfTheContractAndTheKeyStoreWasNotTouched() {
        Response response = authed().get(SETTINGS);

        Contract.assertIsExample(response, Contract.operationExample("/settings", "get", "200", "fresh"), "Settings");
        assertFalse(Files.exists(Path.of(secretsDir)), "reading the settings never creates the key store");
    }

    @Test
    void givenConfiguredSettings_whenRead_thenTheyAreTheExampleAndTheKeyIsNotInTheAnswer() {
        enableAi();
        patch("{\"language\":\"pt-BR\"}");

        Response response = authed().get(SETTINGS);

        Contract.assertIsExample(response, Contract.operationExample("/settings", "get", "200", "aiEnabled"), "Settings");
        assertFalse(response.asString().contains("<api-key>"));
        assertFalse(response.headers().toString().contains("<api-key>"));
    }

    @Test
    void givenTheFlagInTheDatabase_whenSettingsAreRead_thenApiKeyConfiguredIsTheFlagAndNeverTheKeyStore() throws IOException {
        // a flag with no key behind it, and a key with no flag: GET reports the flag and does not look
        fixtures.execute("UPDATE settings SET ai_api_key_configured = true WHERE id = 1");
        assertTrue(authed().get(SETTINGS).jsonPath().getBoolean("ai.apiKeyConfigured"));
        assertFalse(Files.exists(Path.of(secretsDir)), "no key store was looked at");

        fixtures.resetSettings();
        secrets.put(KEY);
        assertFalse(authed().get(SETTINGS).jsonPath().getBoolean("ai.apiKeyConfigured"));
    }

    // ---- the examples of the contract ----------------------------------------------------------------------

    @Test
    void givenAFreshInstall_whenTheLanguageExampleIsPatched_thenItIsTheExampleResponse() {
        Response response = patch(request("languageOnly"));

        Contract.assertIsExample(response, ok("languageOnly"), "Settings");
    }

    @Test
    void givenAFreshInstall_whenAiIsConfiguredAndEnabledInOneRequest_thenTheKeyIsStoredAndOnlyTheFlagIsReturned() throws IOException {
        Response response = patch(request("enableAi"));

        Contract.assertIsExample(response, ok("enableAi"), "Settings");
        assertFalse(response.asString().contains("<api-key>"));
        assertEquals(Optional.of("<api-key>"), secrets.read());
        assertEquals(response.asString(), authed().get(SETTINGS).asString(), "GET answers the same body");
    }

    @Test
    void givenAnEnabledAi_whenTheAddressChangesWithAKey_thenTheExampleResponseAndTheNewKeyIsStored() {
        enableAi();

        Response response = patch("{\"ai\":{\"baseUrl\":\"https://api.other.example.org/v1\",\"apiKey\":\"sk-for-the-other-provider\"}}");

        Contract.assertIsExample(response, ok("changeBaseUrl"), "Settings");
        assertEquals(Optional.of("sk-for-the-other-provider"), secrets.read());
        assertEquals(response.asString(), authed().get(SETTINGS).asString());
    }

    @Test
    void givenAnEnabledAi_whenTheClearKeyExampleIsPatched_thenTheKeyIsGoneAndAiIsOff() {
        enableAi();

        Response response = patch(request("clearKey"));

        Contract.assertIsExample(response, ok("clearKey"), "Settings");
        assertEquals(Optional.empty(), secrets.read());
    }

    // ---- the key that a new address clears ----------------------------------------------------------------------

    @Test
    void givenAnEnabledAi_whenTheAddressChangesWithoutAKey_thenItIsIncompleteAndNothingChanged() {
        enableAi();

        Response response = patch("{\"ai\":{\"baseUrl\":\"https://api.other.example.org/v1\"}}");

        assertIsError(response, bad("settingsAiIncomplete"));
        assertEquals(Optional.of("<api-key>"), secrets.read(), "a refused request clears nothing");
        assertEquals("https://api.example.com/v1", authed().get(SETTINGS).jsonPath().getString("ai.baseUrl"));
        assertTrue(authed().get(SETTINGS).jsonPath().getBoolean("ai.apiKeyConfigured"));
    }

    @Test
    void givenAnEnabledAi_whenItIsTurnedOffAndTheAddressChanges_thenTheKeyIsClearedAndTheFlagFalse() {
        enableAi();

        Response response = patch("{\"ai\":{\"enabled\":false,\"baseUrl\":\"https://api.other.example.org/v1\"}}");

        assertEquals(200, response.statusCode());
        assertEquals("https://api.other.example.org/v1", response.jsonPath().getString("ai.baseUrl"));
        assertFalse(response.jsonPath().getBoolean("ai.apiKeyConfigured"));
        assertEquals(Optional.empty(), secrets.read(), "a key entered for one address is never sent to another");
    }

    @Test
    void givenAnEnabledAi_whenTheStoredAddressIsSentAgain_thenTheKeyStays() {
        enableAi();

        Response response = patch("{\"ai\":{\"baseUrl\":\"https://api.example.com/v1\"}}");

        assertEquals(200, response.statusCode());
        assertTrue(response.jsonPath().getBoolean("ai.apiKeyConfigured"));
        assertEquals(Optional.of("<api-key>"), secrets.read());
    }

    @Test
    void givenAnEnabledAi_whenTheAddressIsSetToNullWithAiOff_thenTheKeyIsCleared() {
        enableAi();

        Response response = patch("{\"ai\":{\"enabled\":false,\"baseUrl\":null}}");

        assertEquals(200, response.statusCode());
        assertNull(response.jsonPath().get("ai.baseUrl"));
        assertEquals(Optional.empty(), secrets.read());
    }

    // ---- the error examples of the contract --------------------------------------------------------------------

    @Test
    void givenAnEmptyBody_whenPatched_thenItIsMalformed() {
        Response response = authed().contentType(MERGE_PATCH).patch(SETTINGS);

        assertIsError(response, bad("malformed"));
    }

    @Test
    void givenAnUnacceptableAddress_whenPatched_thenItIsTheOneViolationExample() {
        assertIsError(patch("{\"ai\":{\"baseUrl\":\"ftp://api.example.com/v1\"}}"), bad("validationOneViolation"));
    }

    @Test
    void givenTheBodyOfTheSeveralViolationsExample_whenPatched_thenEveryViolationComesBackAndNothingIsSaved() {
        Response response = patch(
                "{\"language\":\"pt_BR\",\"ai\":{\"enabled\":\"yes\",\"baseUrl\":\"http://api.example.com/v1\",\"model\":\"\",\"extra\":1}}");

        assertIsError(response, bad("validationSeveralViolations"));
        Contract.assertIsExample(authed().get(SETTINGS), Contract.operationExample("/settings", "get", "200", "fresh"), "Settings");
    }

    @Test
    void givenAModelOverTheLimit_whenPatched_thenItIsTheTooLongExample() {
        assertIsError(patch("{\"ai\":{\"model\":\"" + "m".repeat(201) + "\"}}"), bad("validationTooLong"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"x\"", "1", "true", "null"})
    void givenABodyThatIsNotAnObject_whenPatched_thenItIsTheRootExample(String body) {
        assertIsError(patch(body), bad("validationBodyNotObject"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "\"x\"", "1"})
    void givenAnAiThatIsNotAnObject_whenPatched_thenItIsTheAiExample(String ai) {
        assertIsError(patch("{\"ai\":" + ai + "}"), bad("validationAiNotObject"));
    }

    @Test
    void givenAValidLanguageAndAnInvalidModel_whenPatched_thenNothingIsSaved() {
        Response response = patch("{\"language\":\"pt-BR\",\"ai\":{\"model\":\"\",\"apiKey\":\"" + KEY + "\"}}");

        Errors.assertError(response, 400, "validation.failed");
        assertEquals("en", authed().get(SETTINGS).jsonPath().getString("language"));
        assertEquals(Optional.empty(), secrets.read(), "the key of a refused request is not stored");
    }

    @Test
    void givenAnEnabledAiWithOtherViolations_whenPatched_thenIncompleteIsWithheld() {
        Response response = patch("{\"ai\":{\"enabled\":true,\"model\":\"\"}}");

        Errors.assertError(response, 400, "validation.failed", Map.of(
                "violations", List.of(Map.of("field", "/ai/model", "code", "validation.empty", "params", Map.of()))));
    }

    @Test
    void givenAnEnabledAiWithNothingElseSet_whenPatched_thenIncompleteListsEverythingMissing() {
        Response response = patch("{\"ai\":{\"enabled\":true}}");

        Errors.assertError(response, 400, "validation.failed", Map.of(
                "violations", List.of(Map.of(
                        "field", "/ai/enabled",
                        "code", "settings.ai_incomplete",
                        "params", Map.of("missing", List.of("baseUrl", "model", "apiKey"))))));
    }

    @Test
    void givenNoChange_whenPatched_thenItIsA200WithTheCurrentSettings() {
        enableAi();

        Contract.assertIsExample(patch("{}"), ok("enableAi"), "Settings");
        Contract.assertIsExample(patch("{\"ai\":{}}"), ok("enableAi"), "Settings");
        assertEquals(Optional.of("<api-key>"), secrets.read());
    }

    @Test
    void givenTheGate_whenTheMediaTypeIsPlainJson_thenItIs415AndWhenTheBodyIsMissingItIs400() {
        Errors.assertError(
                authed().contentType("application/json").body("{}").patch(SETTINGS),
                415,
                "request.unsupported_media_type",
                Map.of("expected", MERGE_PATCH));
        Errors.assertError(authed().patch(SETTINGS), 400, "request.malformed", Map.of());
        assertTrue(authed().contentType(MERGE_PATCH + "; charset=utf-8").body("{}").patch(SETTINGS).statusCode() == 200);
    }

    // ---- UNSAFE addresses are invalid_url ---------------------------------------------------------------------

    /** The mapping of the task: the address that the AI service would call "unsafe" is {@code validation.invalid_url}. */
    @ParameterizedTest
    @ValueSource(strings = {
        "https://169.254.169.254/latest/meta-data", "http://169.254.169.254/", "https://[fe80::1]/v1",
        "https://0.0.0.0/v1", "https://224.0.0.1/v1", "https://metadata.google.internal/v1", "https://100.100.100.200/v1"})
    void givenAMetadataOrLinkLocalAddress_whenPatched_thenItIsInvalidUrl(String url) {
        Response response = patch("{\"ai\":{\"baseUrl\":\"" + url + "\"}}");

        Errors.assertError(response, 400, "validation.failed", Map.of(
                "violations", List.of(Map.of("field", "/ai/baseUrl", "code", "validation.invalid_url", "params", Map.of()))));
        assertNull(authed().get(SETTINGS).jsonPath().get("ai.baseUrl"));
    }

    @Test
    void givenPlainHttpOnAnotherHost_whenPatched_thenItIsInsecureUrlAndLoopbackIsAccepted() {
        Errors.assertError(
                patch("{\"ai\":{\"baseUrl\":\"http://api.example.com/v1\"}}"),
                400,
                "validation.failed",
                Map.of("violations", List.of(Map.of("field", "/ai/baseUrl", "code", "validation.insecure_url", "params", Map.of()))));

        Response local = patch("{\"ai\":{\"baseUrl\":\"http://127.0.0.1:11434/v1\"}}");
        assertEquals(200, local.statusCode());
        assertEquals("http://127.0.0.1:11434/v1", local.jsonPath().getString("ai.baseUrl"));
    }

    @Test
    void givenAKeyThatCannotBeAHeader_whenPatched_thenItIsInvalidCharactersAndNothingOfItIsEchoed() {
        Response response = patch("{\"ai\":{\"apiKey\":\"sk-secret with space\"}}");

        Errors.assertError(response, 400, "validation.failed", Map.of(
                "violations", List.of(Map.of("field", "/ai/apiKey", "code", "validation.invalid_characters", "params", Map.of()))));
        assertFalse(response.asString().contains("sk-secret"));
    }

    // ---- the key never leaves ------------------------------------------------------------------------------------

    @Test
    void givenAKey_whenItIsWrittenReadAndRefused_thenItIsInNoResponseNoHeaderAndNoLogLine() throws IOException {
        try (LogCapture log = new LogCapture()) {
            Response enabled = patch("{\"ai\":{\"enabled\":true,\"baseUrl\":\"https://api.example.com/v1\",\"model\":\"m\",\"apiKey\":\"" + KEY + "\"}}");
            Response read = authed().get(SETTINGS);
            Response refused = patch("{\"ai\":{\"apiKey\":\"" + KEY + " \",\"model\":\"\"}}");
            Response wrongType = patch("{\"ai\":{\"apiKey\":[\"" + KEY + "\"]}}");
            Response malformed = patch("{\"ai\":{\"apiKey\":\"" + KEY);

            for (Response response : List.of(enabled, read, refused, wrongType, malformed)) {
                assertFalse(response.asString().contains(KEY), response.asString());
                assertFalse(response.headers().toString().contains(KEY));
            }
            assertFalse(log.contains(KEY), log.linesWith(KEY).toString());
            assertEquals(200, enabled.statusCode());
        }
        assertEquals(Optional.of(KEY), secrets.read());
    }

    @Test
    void givenTheKeyStoreFolder_whenAKeyIsWritten_thenItIsOwnerOnlyOnDisk() throws IOException {
        enableAi();

        Path folder = Path.of(secretsDir);
        Path file = folder.resolve("ai-api-key");
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(folder, LinkOption.NOFOLLOW_LINKS)));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS)));
        assertEquals("<api-key>", Files.readString(file));
    }

    // ---- failures -------------------------------------------------------------------------------------------------

    @Test
    void givenAKeyStoreThatCannotBeWritten_whenAKeyIsPatched_thenItIs500AndNothingIsSaved() throws IOException {
        // a file where the folder of the key store goes
        Path folder = Path.of(secretsDir);
        Files.createDirectories(folder.getParent());
        Files.writeString(folder, "not a folder");
        try (LogCapture log = new LogCapture()) {
            Response response = patch(request("enableAi"));

            Errors.assertError(response, 500, "server.internal", Map.of());
            assertFalse(log.contains("<api-key>"), log.linesWith("<api-key>").toString());
        } finally {
            Files.delete(folder);
        }
        Contract.assertIsExample(authed().get(SETTINGS), Contract.operationExample("/settings", "get", "200", "fresh"), "Settings");
    }

    @Test
    void givenTwoPatchesAtTheSameTime_whenBothChangeTheAddressAndTheKey_thenOneWinsWholeAndNeverAMixOfBoth() throws Exception {
        String keyA = "sk-aaaaaaaaaaaaaaaa";
        String keyB = "sk-bbbbbbbbbbbbbbbb";
        String bodyA = "{\"ai\":{\"enabled\":true,\"baseUrl\":\"https://a.example.com/v1\",\"model\":\"model-a\",\"apiKey\":\"" + keyA + "\"}}";
        String bodyB = "{\"ai\":{\"enabled\":true,\"baseUrl\":\"https://b.example.com/v1\",\"model\":\"model-b\",\"apiKey\":\"" + keyB + "\"}}";
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 12; round++) {
                CountDownLatch go = new CountDownLatch(1);
                Future<Integer> a = pool.submit(() -> {
                    go.await();
                    return patch(bodyA).statusCode();
                });
                Future<Integer> b = pool.submit(() -> {
                    go.await();
                    return patch(bodyB).statusCode();
                });
                go.countDown();
                assertEquals(200, a.get(30, TimeUnit.SECONDS));
                assertEquals(200, b.get(30, TimeUnit.SECONDS));

                JsonNode settings = Contract.json(authed().get(SETTINGS).asString());
                AiConfig seen = provider.current();
                boolean winnerA = "https://a.example.com/v1".equals(settings.get("ai").get("baseUrl").asString());
                assertEquals(winnerA ? "model-a" : "model-b", settings.get("ai").get("model").asString(), "one request, whole");
                assertEquals(winnerA ? "https://a.example.com/v1" : "https://b.example.com/v1", seen.baseUrl());
                assertEquals(AiSecret.of(winnerA ? keyA : keyB), seen.apiKey(), "the key of the request that owns the address");
                assertEquals(Optional.of(winnerA ? keyA : keyB), secrets.read());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- what the AI service reads (the provider of B6) ----------------------------------------------------------

    @Test
    void givenSettingsWrittenThroughTheApi_whenTheAiServiceAsks_thenItGetsThemAndTheKeyOnlyWhileAiIsOn() {
        enableAi();
        patch("{\"language\":\"pt-BR\"}");

        AiConfig on = provider.current();
        assertTrue(on.enabled());
        assertEquals("https://api.example.com/v1", on.baseUrl());
        assertEquals("glm-4.6", on.model());
        assertEquals("pt-BR", on.language());
        assertEquals(AiSecret.of("<api-key>"), on.apiKey());
        assertFalse(on.toString().contains("<api-key>"));

        patch("{\"ai\":{\"enabled\":false}}");

        AiConfig off = provider.current();
        assertFalse(off.enabled());
        assertNull(off.apiKey(), "AI is off: the key is not read");
        assertEquals(Optional.of("<api-key>"), secrets.read(), "turning AI off does not delete the key");
        AiResult result = ai.complete(UUID.randomUUID(), AiPrompt.of("Explain."), () -> false);
        assertEquals(AiResult.Status.DISABLED, result.status());
    }

    @Test
    void givenAKeyThatWasCleared_whenAiIsTurnedBackOnWithoutOne_thenItIsIncomplete() {
        enableAi();
        patch(request("clearKey"));

        Response response = patch("{\"ai\":{\"enabled\":true}}");

        Errors.assertError(response, 400, "validation.failed", Map.of(
                "violations", List.of(Map.of(
                        "field", "/ai/enabled",
                        "code", "settings.ai_incomplete",
                        "params", Map.of("missing", List.of("apiKey"))))));
    }
}
