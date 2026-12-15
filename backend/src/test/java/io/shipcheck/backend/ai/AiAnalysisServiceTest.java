package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ai.AiResult.Cause;
import io.shipcheck.backend.ai.AiResult.Status;
import io.shipcheck.backend.ai.AiPrompt.Fact;
import io.shipcheck.backend.support.LogCapture;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The service with a fake wire: what it checks, limits and cleans, with no socket. */
@Tag("unit")
class AiAnalysisServiceTest {

    private static final String BASE = "https://api.example.com/v1";
    private static final BooleanSupplier NEVER = () -> false;
    private static final AiPrompt PROMPT = AiPrompt.of("Explain the finding.", new Fact("file", "Assets/a.png"));

    private final FixedAiConfigProvider config = new FixedAiConfigProvider(FixedAiConfigProvider.working(BASE));
    private final FakeChatClient client = FakeChatClient.answering("The texture is missing.");

    private AiAnalysisService service() {
        return service(TestAiSettings.defaults());
    }

    private AiAnalysisService service(TestAiSettings settings) {
        return new AiAnalysisService(config, client, settings);
    }

    private AiResult complete() {
        return service().complete(UUID.randomUUID(), PROMPT, NEVER);
    }

    private static void assertResult(Status status, Cause cause, AiResult result) {
        assertEquals(status, result.status(), result.toString());
        assertEquals(cause, result.cause(), result.toString());
        assertNull(result.text());
    }

    @Test
    void anAnswerIsReturnedAsPlainText() {
        AiResult result = complete();
        assertTrue(result.isOk());
        assertEquals("The texture is missing.", result.text());
        assertEquals(1, client.calls.size());
        FakeChatClient.Call call = client.calls.get(0);
        assertEquals(URI.create(BASE), call.baseUrl());
        assertEquals("test-model", call.model());
        assertEquals("sk-test-secret-0123456789", call.key().reveal());
        assertTrue(call.messages().get(0).content().contains("BCP 47 tag pt-BR"));
        assertTrue(call.messages().get(1).content().contains("Assets/a.png"));
    }

    @Test
    void whenAiIsOffNothingIsCalled() {
        config.config = AiConfig.disabled();
        assertResult(Status.DISABLED, Cause.DISABLED, complete());
        config.config = new AiConfig(false, BASE, "m", AiSecret.of("k"), "en");
        assertResult(Status.DISABLED, Cause.DISABLED, complete());
        assertTrue(client.calls.isEmpty());
    }

    @Test
    void aMissingSettingIsNotConfigured() {
        AiSecret key = AiSecret.of("k");
        for (AiConfig missing : List.of(
                new AiConfig(true, null, "m", key, "en"),
                new AiConfig(true, " ", "m", key, "en"),
                new AiConfig(true, BASE, null, key, "en"),
                new AiConfig(true, BASE, "  ", key, "en"),
                new AiConfig(true, BASE, "m", null, "en"),
                new AiConfig(true, BASE, "m".repeat(201), key, "en"),
                new AiConfig(true, BASE, "m\nx", key, "en"),
                new AiConfig(true, BASE, "m\ud800x", key, "en"),
                new AiConfig(true, BASE, "m‮x", key, "en"),
                new AiConfig(true, BASE, "m​x", key, "en"))) {
            config.config = missing;
            assertResult(Status.NOT_CONFIGURED, Cause.MISSING_SETTING, complete());
        }
        assertTrue(client.calls.isEmpty());
    }

    @Test
    void aBaseUrlThatIsNotAcceptableIsNotConfiguredAndNothingIsSent() {
        AiSecret key = AiSecret.of("k");
        config.config = new AiConfig(true, "ftp://example.com", "m", key, "en");
        assertResult(Status.NOT_CONFIGURED, Cause.URL_INVALID, complete());
        config.config = new AiConfig(true, "http://example.com/v1", "m", key, "en");
        assertResult(Status.NOT_CONFIGURED, Cause.URL_INSECURE, complete());
        config.config = new AiConfig(true, "https://169.254.169.254/v1", "m", key, "en");
        assertResult(Status.NOT_CONFIGURED, Cause.URL_UNSAFE, complete());
        config.config = new AiConfig(true, "https://user:pw@example.com/v1", "m", key, "en");
        assertResult(Status.NOT_CONFIGURED, Cause.URL_INVALID, complete());
        assertTrue(client.calls.isEmpty());
    }

    @Test
    void aLoopbackBaseUrlOverPlainHttpIsAccepted() {
        config.config = FixedAiConfigProvider.working("http://127.0.0.1:11434/v1");
        assertTrue(complete().isOk());
        assertEquals(URI.create("http://127.0.0.1:11434/v1"), client.calls.get(0).baseUrl());
    }

    @Test
    void theSettingsAreReadAtEveryCall() {
        AiAnalysisService service = service();
        assertTrue(service.complete(UUID.randomUUID(), PROMPT, NEVER).isOk());
        config.config = AiConfig.disabled();
        assertEquals(Status.DISABLED, service.complete(UUID.randomUUID(), PROMPT, NEVER).status());
    }

    @Test
    void aCancelledRunMakesNoCall() {
        AiResult result = service().complete(UUID.randomUUID(), PROMPT, () -> true);
        assertResult(Status.UNAVAILABLE, Cause.CANCELLED, result);
        assertTrue(client.calls.isEmpty());
    }

    @Test
    void theAnswerOfTheModelIsCleanedAndCut() {
        FakeChatClient dirty = FakeChatClient.answering("  Hello\u0007 ‮world\r\nline two\u0000  ");
        AiResult result = new AiAnalysisService(config, dirty, TestAiSettings.defaults()).complete(UUID.randomUUID(), PROMPT, NEVER);
        assertEquals("Hello world\nline two", result.text());

        FakeChatClient long_ = FakeChatClient.answering("a".repeat(100));
        AiResult cut = new AiAnalysisService(config, long_, TestAiSettings.defaults().withOutputChars(10))
                .complete(UUID.randomUUID(), PROMPT, NEVER);
        assertEquals("a".repeat(10), cut.text());
    }

    @Test
    void anAnswerThatIsEmptyAfterCleaningIsUnavailable() {
        FakeChatClient empty = FakeChatClient.answering("\u0000 \u0007 \n");
        AiResult result = new AiAnalysisService(config, empty, TestAiSettings.defaults()).complete(UUID.randomUUID(), PROMPT, NEVER);
        assertResult(Status.UNAVAILABLE, Cause.EMPTY_ANSWER, result);
    }

    @Test
    void aFailureOfTheClientIsPassedOnUntouched() {
        for (AiResult failure : List.of(
                AiResult.of(Status.TIMEOUT, Cause.TOTAL_TIMEOUT),
                AiResult.of(Status.REFUSED, Cause.REDIRECT),
                AiResult.of(Status.UNAVAILABLE, Cause.NETWORK))) {
            AiResult result = new AiAnalysisService(config, FakeChatClient.answering(failure), TestAiSettings.defaults())
                    .complete(UUID.randomUUID(), PROMPT, NEVER);
            assertEquals(failure, result);
        }
    }

    @Test
    void anExceptionOfTheClientIsInternalAndItsMessageIsNotLogged() {
        FakeChatClient broken = new FakeChatClient();
        broken.answer = () -> {
            throw new IllegalStateException("the key sk-test-secret-0123456789 and https://api.example.com");
        };
        try (LogCapture log = new LogCapture()) {
            AiResult result = new AiAnalysisService(config, broken, TestAiSettings.defaults())
                    .complete(UUID.randomUUID(), PROMPT, NEVER);
            assertResult(Status.UNAVAILABLE, Cause.INTERNAL, result);
            assertFalse(log.contains("sk-test-secret"));
            assertFalse(log.contains("api.example.com"));
            assertTrue(log.contains("IllegalStateException"));
        }
    }

    @Test
    void aProviderThatFailsOrGivesNothingIsInternal() {
        AiConfigProvider failing = () -> {
            throw new IllegalStateException("the database is down");
        };
        assertResult(Status.UNAVAILABLE, Cause.INTERNAL, new AiAnalysisService(failing, client, TestAiSettings.defaults())
                .complete(UUID.randomUUID(), PROMPT, NEVER));
        AiConfigProvider nothing = () -> null;
        assertResult(Status.UNAVAILABLE, Cause.INTERNAL, new AiAnalysisService(nothing, client, TestAiSettings.defaults())
                .complete(UUID.randomUUID(), PROMPT, NEVER));
        assertTrue(client.calls.isEmpty());
    }

    @Test
    void theKeyIsNotInTheResultTheLogOrTheExceptionOfAFailedCall() {
        FakeChatClient refusing = FakeChatClient.answering(AiResult.of(Status.REFUSED, Cause.HTTP_CLIENT_ERROR));
        try (LogCapture log = new LogCapture()) {
            AiResult result = new AiAnalysisService(config, refusing, TestAiSettings.defaults()).complete(UUID.randomUUID(), PROMPT, NEVER);
            assertFalse(result.toString().contains("sk-test"));
            assertFalse(log.contains("sk-test"));
        }
    }

    @Test
    void theSecondCallOfTheSameRunWhileOneIsInFlightIsBusy() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeChatClient slow = new FakeChatClient();
        slow.answer = () -> {
            inside.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return AiResult.ok("done");
        };
        AiAnalysisService service = new AiAnalysisService(config, slow, TestAiSettings.defaults());
        UUID run = UUID.randomUUID();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AiResult> first = pool.submit(() -> service.complete(run, PROMPT, NEVER));
            assertTrue(inside.await(10, TimeUnit.SECONDS));
            assertResult(Status.UNAVAILABLE, Cause.BUSY, service.complete(run, PROMPT, NEVER));
            // another run is another matter
            release.countDown();
            assertEquals("done", first.get(10, TimeUnit.SECONDS).text());
            // and the run can call again once it ended
            assertEquals("done", service.complete(run, PROMPT, NEVER).text());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void theCallsInFlightAtOnceAreLimitedForAllRuns() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeChatClient slow = new FakeChatClient();
        slow.answer = () -> {
            inside.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return AiResult.ok("done");
        };
        AiAnalysisService service = new AiAnalysisService(config, slow, TestAiSettings.defaults().withMaxConcurrent(1));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AiResult> first = pool.submit(() -> service.complete(UUID.randomUUID(), PROMPT, NEVER));
            assertTrue(inside.await(10, TimeUnit.SECONDS));
            assertResult(Status.UNAVAILABLE, Cause.BUSY, service.complete(UUID.randomUUID(), PROMPT, NEVER));
            release.countDown();
            assertNotNull(first.get(10, TimeUnit.SECONDS).text());
            assertEquals("done", service.complete(UUID.randomUUID(), PROMPT, NEVER).text());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void theSlotIsGivenBackWhenTheClientThrows() {
        FakeChatClient broken = new FakeChatClient();
        broken.answer = () -> {
            throw new IllegalStateException("x");
        };
        AiAnalysisService service = new AiAnalysisService(config, broken, TestAiSettings.defaults().withMaxConcurrent(1));
        UUID run = UUID.randomUUID();
        assertEquals(Cause.INTERNAL, service.complete(run, PROMPT, NEVER).cause());
        broken.answer = () -> AiResult.ok("fine");
        assertEquals("fine", service.complete(run, PROMPT, NEVER).text());
    }

    @Test
    void theDefaultProviderReportsDisabled() {
        AiConfig config = new DisabledAiConfigProvider().current();
        assertFalse(config.enabled());
        assertNull(config.baseUrl());
        assertNull(config.apiKey());
    }

    @Test
    void theResultTypeKeepsItsInvariantAndHidesTheText() {
        assertEquals(Status.OK, AiResult.ok("t").status());
        assertTrue(AiResult.ok("secret text").toString().contains("11 characters"));
        assertFalse(AiResult.ok("secret text").toString().contains("secret"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> new AiResult(Status.OK, null, Cause.NONE));
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> new AiResult(Status.TIMEOUT, "text", Cause.TOTAL_TIMEOUT));
    }
}
