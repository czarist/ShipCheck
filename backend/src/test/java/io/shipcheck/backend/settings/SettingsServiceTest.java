package io.shipcheck.backend.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ai.AiConfig;
import io.shipcheck.backend.ai.AiSecret;
import io.shipcheck.backend.settings.SettingsChange.Field;
import io.shipcheck.backend.settings.SettingsFakes.MemoryRepository;
import io.shipcheck.backend.settings.SettingsFakes.MemoryStore;
import io.shipcheck.backend.settings.SettingsService.Applied;
import io.shipcheck.backend.settings.SettingsService.Incomplete;
import io.shipcheck.backend.settings.SettingsService.Outcome;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The rules of {@code PATCH /settings} that need the stored state: the merge, the key that a new address clears,
 * {@code settings.ai_incomplete}, and the order in which the database and the key store are written.
 */
@Tag("unit")
class SettingsServiceTest {

    private static final String URL = "https://api.example.com/v1";
    private static final String OTHER_URL = "https://api.other.example.org/v1";
    private static final String KEY = "sk-live-0123456789abcdef";

    List<String> log;
    MemoryRepository repository;
    MemoryStore store;
    SettingsService service;

    @BeforeEach
    void aFreshInstall() {
        log = SettingsFakes.newLog();
        repository = new MemoryRepository(log);
        store = new MemoryStore(log);
        service = new SettingsService(repository, store);
    }

    private static SettingsChange change(
            Field<String> language, Field<Boolean> enabled, Field<String> baseUrl, Field<String> model, Field<String> apiKey) {
        return new SettingsChange(language, enabled, baseUrl, model, apiKey);
    }

    private static SettingsChange ai(Field<Boolean> enabled, Field<String> baseUrl, Field<String> model, Field<String> apiKey) {
        return change(Field.absent(), enabled, baseUrl, model, apiKey);
    }

    private Settings applied(SettingsChange change) {
        Outcome outcome = service.apply(change);
        return ((Applied) outcome).settings();
    }

    private List<String> missing(SettingsChange change) {
        return ((Incomplete) service.apply(change)).missing();
    }

    /** AI configured and enabled, with the key in the store, as after the {@code enableAi} example. */
    private void enabledWithAKey() {
        applied(ai(Field.of(true), Field.of(URL), Field.of("glm-4.6"), Field.of(KEY)));
        log.clear();
    }

    // ---- reading ---------------------------------------------------------------------------------

    @Test
    void givenAFreshInstall_whenRead_thenItIsEnglishWithAiOffAndTheKeyStoreIsNotTouched() {
        store.readsForbidden = true;

        Settings settings = service.current();

        assertEquals(Settings.defaults(), settings);
        assertEquals("en", settings.language());
        assertEquals(List.of(), log, "reading is not a call of the key store");
    }

    // ---- the merge -------------------------------------------------------------------------------

    @Test
    void givenAnEmptyChange_whenApplied_thenNothingIsWrittenAnywhere() {
        enabledWithAKey();

        assertEquals(service.current(), applied(SettingsChange.none()));
        assertEquals(List.of(), log);
    }

    @Test
    void givenOnlyTheLanguage_whenApplied_thenOnlyTheRowIsWrittenAndTheKeyStaysWhereItWas() {
        enabledWithAKey();

        Settings settings = applied(change(Field.of("pt-BR"), Field.absent(), Field.absent(), Field.absent(), Field.absent()));

        assertEquals("pt-BR", settings.language());
        assertTrue(settings.ai().enabled());
        assertTrue(settings.ai().apiKeyConfigured());
        assertEquals(List.of("save"), log);
        assertEquals(KEY, store.key);
    }

    @Test
    void givenEverythingForAi_whenApplied_thenTheKeyIsWrittenFirstAndTheRowLast() {
        Settings settings = applied(ai(Field.of(true), Field.of(URL), Field.of("glm-4.6"), Field.of(KEY)));

        assertEquals(new Settings("en", new Settings.Ai(true, URL, "glm-4.6", true)), settings);
        assertEquals(List.of("put", "save"), log, "a flag is never set before its key is there");
        assertEquals(settings, repository.stored);
        assertEquals(KEY, store.key);
    }

    @Test
    void givenTheModelCleared_whenAiIsOff_thenItIsAClearOfThatMemberAlone() {
        enabledWithAKey();
        applied(ai(Field.of(false), Field.absent(), Field.absent(), Field.absent()));
        log.clear();

        Settings settings = applied(ai(Field.absent(), Field.absent(), Field.of(null), Field.absent()));

        assertNull(settings.ai().model());
        assertEquals(URL, settings.ai().baseUrl());
        assertTrue(settings.ai().apiKeyConfigured(), "only the address and the key command change the key");
        assertEquals(List.of("save"), log);
    }

    // ---- the key --------------------------------------------------------------------------------

    @Test
    void givenAStoredKey_whenTheKeyIsSetToNull_thenTheRowIsWrittenFirstAndTheStoreIsClearedLast() {
        enabledWithAKey();

        Settings settings = applied(ai(Field.of(false), Field.absent(), Field.absent(), Field.of(null)));

        assertFalse(settings.ai().apiKeyConfigured());
        assertEquals(List.of("save", "clear"), log, "the flag goes false before the key goes");
        assertNull(store.key);
    }

    @Test
    void givenNoKeyAccordingToTheFlag_whenTheKeyIsSetToNull_thenTheStoreIsClearedAnyway() {
        store.key = KEY; // something a failed clear left behind: the flag does not know about it

        applied(ai(Field.absent(), Field.absent(), Field.absent(), Field.of(null)));

        assertEquals(List.of("clear"), log.stream().filter("clear"::equals).toList());
        assertNull(store.key);
    }

    @Test
    void givenAStoredKey_whenANewKeyIsSent_thenItReplacesTheOldOne() {
        enabledWithAKey();

        applied(ai(Field.absent(), Field.absent(), Field.absent(), Field.of("sk-another-key")));

        assertEquals("sk-another-key", store.key);
        assertEquals(List.of("put", "save"), log);
    }

    // ---- a new address clears the key -----------------------------------------------------------------

    @Test
    void givenAStoredKey_whenTheAddressChangesAndAiIsTurnedOff_thenTheKeyIsClearedAndTheFlagIsFalse() {
        enabledWithAKey();

        Settings settings = applied(ai(Field.of(false), Field.of(OTHER_URL), Field.absent(), Field.absent()));

        assertEquals(OTHER_URL, settings.ai().baseUrl());
        assertFalse(settings.ai().apiKeyConfigured());
        assertEquals(List.of("save", "clear"), log);
        assertNull(store.key);
    }

    @Test
    void givenAStoredKey_whenTheAddressChangesTogetherWithAKey_thenTheNewKeyIsStoredAndAiStaysOn() {
        enabledWithAKey();

        Settings settings = applied(ai(Field.absent(), Field.of(OTHER_URL), Field.absent(), Field.of("sk-for-the-other")));

        assertEquals(new Settings("en", new Settings.Ai(true, OTHER_URL, "glm-4.6", true)), settings);
        assertEquals("sk-for-the-other", store.key);
        assertEquals(
                List.of("save", "put", "save"),
                log,
                "a key flagged for the old address is replaced with the flag down: row, key, row");
    }

    @Test
    void givenAnEnabledAiWithAKey_whenTheAddressChangesWithoutAKey_thenItIsIncompleteAndNothingIsCleared() {
        enabledWithAKey();

        assertEquals(List.of("apiKey"), missing(ai(Field.absent(), Field.of(OTHER_URL), Field.absent(), Field.absent())));

        assertEquals(List.of(), log, "a refused change writes and clears nothing");
        assertEquals(KEY, store.key);
        assertEquals(URL, repository.stored.ai().baseUrl());
        assertTrue(repository.stored.ai().apiKeyConfigured());
    }

    @Test
    void givenAStoredKey_whenTheSameAddressIsSentAgain_thenNothingChangesAndTheKeyStays() {
        enabledWithAKey();

        Settings settings = applied(ai(Field.absent(), Field.of(URL), Field.absent(), Field.absent()));

        assertTrue(settings.ai().apiKeyConfigured());
        assertEquals(KEY, store.key);
        assertEquals(List.of(), log, "the same string is not a new address");
    }

    @Test
    void givenAStoredKey_whenTheAddressDiffersOnlyInCase_thenItIsAnotherStringAndTheKeyIsCleared() {
        enabledWithAKey();

        Settings settings = applied(ai(Field.of(false), Field.of("HTTPS://API.EXAMPLE.COM/v1"), Field.absent(), Field.absent()));

        assertFalse(settings.ai().apiKeyConfigured());
        assertNull(store.key);
    }

    @Test
    void givenAStoredKey_whenTheAddressIsClearedWhileAiIsOn_thenItIsIncompleteForTheAddressAndTheKey() {
        enabledWithAKey();

        assertEquals(
                List.of("baseUrl", "apiKey"), missing(ai(Field.absent(), Field.of(null), Field.absent(), Field.absent())));
        assertEquals(List.of(), log);
    }

    /**
     * A clear that failed after the flag went false leaves a key file that the flag does not mention. The next change of
     * the address retries the clear, although the flag says there is nothing to clear.
     */
    @Test
    void regression_aStrayKeyFileIsRemovedByTheNextChangeOfTheAddressEvenWithTheFlagFalse() {
        store.key = KEY; // what a failed clear left behind; the flag is false

        Settings settings = applied(ai(Field.absent(), Field.of(URL), Field.absent(), Field.absent()));

        assertEquals(List.of("save", "clear"), log);
        assertNull(store.key, "the stray key is gone");
        assertFalse(settings.ai().apiKeyConfigured());
    }

    @Test
    void givenAnAddressThatDoesNotChange_whenSentAgainWithNoFlag_thenTheStoreIsNotAsked() {
        applied(ai(Field.absent(), Field.of(URL), Field.absent(), Field.absent()));
        log.clear();
        store.readsForbidden = true;

        applied(ai(Field.absent(), Field.of(URL), Field.absent(), Field.absent()));

        assertEquals(List.of(), log);
    }

    // ---- a key bound to the wrong address (review finding 3) ---------------------------------------

    /**
     * AI on with URL1 and K1; a request with URL2 and K2 whose last write fails. The provider must never return K2 for
     * URL1: the row went down first, so AI is off and the key is not used.
     */
    @Test
    void regression_aNewKeyIsNeverBoundToTheOldAddressWhenTheFinalSaveFails() {
        enabledWithAKey();
        StoredAiConfigProvider provider = new StoredAiConfigProvider(service);
        repository.saveCalls = 0;
        repository.failSaveAt = 2; // 1: the flag goes down, 2: the final row

        assertThrows(
                IllegalStateException.class,
                () -> service.apply(ai(Field.absent(), Field.of(OTHER_URL), Field.absent(), Field.of("sk-for-the-other"))));

        assertEquals(List.of("save", "put", "save"), log);
        assertEquals("sk-for-the-other", store.key, "the new key is in the store, unused");
        AiConfig config = provider.current();
        assertFalse(config.enabled());
        assertNull(config.apiKey(), "K2 is not returned for URL1");
        assertEquals(URL, config.baseUrl());
        assertFalse(repository.stored.ai().apiKeyConfigured());
    }

    @Test
    void givenAFlaggedKey_whenTheFirstSaveOfAReplacementFails_thenNothingWasWrittenAndTheKeyIsTheOldOne() {
        enabledWithAKey();
        Settings before = repository.stored;
        repository.saveCalls = 0;
        repository.failSaveAt = 1;

        assertThrows(
                IllegalStateException.class,
                () -> service.apply(ai(Field.absent(), Field.of(OTHER_URL), Field.absent(), Field.of("sk-for-the-other"))));

        assertEquals(List.of("save"), log, "the key was not written");
        assertEquals(KEY, store.key);
        assertEquals(before, repository.stored);
    }

    @Test
    void givenAFlaggedKey_whenTheKeyStoreFailsOnAReplacement_thenThePreviousRowIsPutBack() {
        enabledWithAKey();
        Settings before = repository.stored;
        store.failOnPut = true;

        assertThrows(
                SecretStoreException.class,
                () -> service.apply(ai(Field.absent(), Field.of(OTHER_URL), Field.absent(), Field.of("sk-for-the-other"))));

        assertEquals(List.of("save", "put", "save"), log);
        assertEquals(before, repository.stored, "the old address, the old key and AI on, as before the request");
        assertEquals(KEY, store.key);
    }

    @Test
    void givenAFlaggedKey_whenTheKeyStoreAndThePuttingBackBothFail_thenTheFirstFailureIsThrownWithTheSecondAttached() {
        enabledWithAKey();
        store.failOnPut = true;
        repository.saveCalls = 0;
        repository.failSaveAt = 2; // the put back

        SecretStoreException failure = assertThrows(
                SecretStoreException.class,
                () -> service.apply(ai(Field.absent(), Field.of(OTHER_URL), Field.absent(), Field.of("sk-for-the-other"))));

        assertEquals(1, failure.getSuppressed().length);
        assertFalse(repository.stored.ai().enabled(), "AI stays off: the key is not used");
        assertFalse(repository.stored.ai().apiKeyConfigured());
    }

    @Test
    void givenAFlaggedKey_whenANewKeyComesWithTheSameAddress_thenItIsTheShortOrderKeyThenRow() {
        enabledWithAKey();

        applied(ai(Field.absent(), Field.of(URL), Field.absent(), Field.of("sk-rotated")));

        assertEquals(List.of("put", "save"), log, "the same address: the key is only a rotation");
    }

    // ---- one change at a time, and the AI service never sees half of one (review findings 4 and 7) -------

    private static <T> T get(Future<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("a latch was not released");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    @Test
    void givenTwoChangesAtOnce_whenTheFirstIsInTheMiddleOfWritingTheKey_thenTheSecondWaitsAndMergesOnTopOfIt() throws Exception {
        CountDownLatch inPut = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        store.duringPut = () -> {
            inPut.countDown();
            await(release);
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Outcome> first = pool.submit(() -> service.apply(ai(Field.of(true), Field.of(URL), Field.of("m"), Field.of(KEY))));
            assertTrue(inPut.await(10, TimeUnit.SECONDS));
            Future<Outcome> second = pool.submit(
                    () -> service.apply(change(Field.of("pt-BR"), Field.absent(), Field.absent(), Field.absent(), Field.absent())));

            Thread.sleep(300);
            assertFalse(second.isDone(), "the second change waits for the first");
            assertEquals(List.of("put"), log, "and has read and written nothing yet");
            release.countDown();
            get(first);
            get(second);

            assertEquals(List.of("put", "save", "save"), log, "one change after the other, never interleaved");
            assertEquals(
                    new Settings("pt-BR", new Settings.Ai(true, URL, "m", true)),
                    repository.stored,
                    "the second change was merged on top of the first, no update was lost");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void givenAChangeInTheMiddleOfReplacingTheKey_whenTheAiServiceAsks_thenItWaitsAndSeesTheFinishedChange() throws Exception {
        enabledWithAKey();
        StoredAiConfigProvider provider = new StoredAiConfigProvider(service);
        CountDownLatch inPut = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        store.duringPut = () -> {
            inPut.countDown();
            await(release);
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Outcome> patch = pool.submit(
                    () -> service.apply(ai(Field.absent(), Field.of(OTHER_URL), Field.absent(), Field.of("sk-for-the-other"))));
            assertTrue(inPut.await(10, TimeUnit.SECONDS));
            Future<AiConfig> read = pool.submit(provider::current);

            Thread.sleep(300);
            assertFalse(read.isDone(), "the read waits for the change in progress");
            release.countDown();
            get(patch);
            AiConfig seen = get(read);

            assertTrue(seen.enabled());
            assertEquals(OTHER_URL, seen.baseUrl());
            assertEquals(AiSecret.of("sk-for-the-other"), seen.apiKey());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /** The address and the key that a call sees always belong together, whatever the interleaving. */
    @Test
    void givenChangesThatMoveTheKeyBetweenTwoAddresses_whenTheAiServiceAsksAllTheTime_thenItNeverSeesTheKeyOfTheOtherAddress()
            throws Exception {
        String url1 = "https://one.example.com/v1";
        String url2 = "https://two.example.com/v1";
        applied(ai(Field.of(true), Field.of(url1), Field.of("m"), Field.of("sk-one")));
        StoredAiConfigProvider provider = new StoredAiConfigProvider(service);
        AtomicBoolean done = new AtomicBoolean();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> writer = pool.submit(() -> {
                for (int i = 0; i < 1500; i++) {
                    boolean one = i % 2 == 1;
                    service.apply(ai(Field.of(true), Field.of(one ? url1 : url2), Field.of("m"), Field.of(one ? "sk-one" : "sk-two")));
                }
                done.set(true);
                return null;
            });
            Future<Integer> reader = pool.submit(() -> {
                int seen = 0;
                while (!done.get()) {
                    AiConfig config = provider.current();
                    if (config.enabled()) {
                        AiSecret expected = AiSecret.of(url1.equals(config.baseUrl()) ? "sk-one" : "sk-two");
                        assertEquals(expected, config.apiKey(), "the key of another address was returned");
                        seen++;
                    }
                }
                return seen;
            });
            get(writer);
            assertTrue(get(reader) >= 0);
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- settings.ai_incomplete ---------------------------------------------------------------------

    @Test
    void givenAFreshInstall_whenAiIsEnabledAlone_thenEverythingIsMissingInTheOrderOfTheContract() {
        assertEquals(
                List.of("baseUrl", "model", "apiKey"),
                missing(ai(Field.of(true), Field.absent(), Field.absent(), Field.absent())));
        assertEquals(List.of(), log);
        assertEquals(Settings.defaults(), repository.stored);
    }

    @Test
    void givenAnAddressAndAModelButNoKey_whenAiIsEnabled_thenOnlyTheKeyIsMissing() {
        assertEquals(
                List.of("apiKey"), missing(ai(Field.of(true), Field.of(URL), Field.of("glm-4.6"), Field.absent())));
    }

    @Test
    void givenAKeyAndAnAddressButNoModel_whenAiIsEnabled_thenOnlyTheModelIsMissing() {
        assertEquals(List.of("model"), missing(ai(Field.of(true), Field.of(URL), Field.absent(), Field.of(KEY))));
        assertEquals(List.of(), log, "the key was not stored for a request that was refused");
        assertNull(store.key);
    }

    @Test
    void givenAnEnabledAi_whenTheModelOrTheKeyIsClearedWithoutTurningAiOff_thenItIsIncomplete() {
        enabledWithAKey();

        assertEquals(List.of("model"), missing(ai(Field.absent(), Field.absent(), Field.of(null), Field.absent())));
        assertEquals(List.of("apiKey"), missing(ai(Field.absent(), Field.absent(), Field.absent(), Field.of(null))));
        assertEquals(List.of(), log);
    }

    @Test
    void givenAnEnabledAi_whenItIsTurnedOffAndTheKeyIsCleared_thenItIsAllowed() {
        enabledWithAKey();

        Settings settings = applied(ai(Field.of(false), Field.absent(), Field.absent(), Field.of(null)));

        assertEquals(new Settings("en", new Settings.Ai(false, URL, "glm-4.6", false)), settings);
    }

    // ---- failures, and what each leaves behind -----------------------------------------------------------

    @Test
    void givenAKeyStoreThatFailsWhileWritingTheKey_whenApplied_thenTheRowIsNotWritten() {
        store.failOnPut = true;

        assertThrows(SecretStoreException.class, () -> service.apply(ai(Field.of(true), Field.of(URL), Field.of("m"), Field.of(KEY))));

        assertEquals(List.of("put"), log);
        assertEquals(Settings.defaults(), repository.stored, "the flag was never set");
    }

    @Test
    void givenADatabaseThatFailsAfterTheKeyWasWritten_whenApplied_thenTheFlagIsStillFalse() {
        repository.failOnSave = true;

        assertThrows(IllegalStateException.class, () -> service.apply(ai(Field.of(true), Field.of(URL), Field.of("m"), Field.of(KEY))));

        assertEquals(List.of("put", "save"), log);
        assertFalse(repository.stored.ai().apiKeyConfigured(), "a key without a flag is harmless, a flag without a key is not");
        assertFalse(repository.stored.ai().enabled());
    }

    @Test
    void givenADatabaseThatFailsWhileClearing_whenApplied_thenTheKeyIsStillThere() {
        enabledWithAKey();
        repository.failOnSave = true;

        assertThrows(IllegalStateException.class, () -> service.apply(ai(Field.of(false), Field.absent(), Field.absent(), Field.of(null))));

        assertEquals(List.of("save"), log, "the key is cleared only after the flag went false");
        assertEquals(KEY, store.key);
        assertTrue(repository.stored.ai().apiKeyConfigured(), "flag and key still agree");
    }

    @Test
    void givenAKeyStoreThatFailsWhileClearing_whenApplied_thenTheFlagIsAlreadyFalse() {
        enabledWithAKey();
        store.failOnClear = true;

        assertThrows(SecretStoreException.class, () -> service.apply(ai(Field.of(false), Field.absent(), Field.absent(), Field.of(null))));

        assertEquals(List.of("save", "clear"), log);
        assertFalse(repository.stored.ai().apiKeyConfigured(), "the key that is left is never used: its flag is false");
    }

    @Test
    void givenADatabaseThatCannotBeRead_whenApplied_thenNothingIsDone() {
        repository.failOnLoad = true;

        assertThrows(IllegalStateException.class, () -> service.apply(SettingsChange.none()));
        assertEquals(List.of(), log);
    }

    // ---- the value of a change --------------------------------------------------------------------------

    @Test
    void givenAChangeThatCarriesAKey_whenPrintedOrCompared_thenTheKeyIsNeverShown() {
        SettingsChange change = ai(Field.absent(), Field.absent(), Field.absent(), Field.of(KEY));

        assertFalse(change.toString().contains(KEY));
        assertFalse(change.apiKey().toString().contains(KEY));
        assertEquals("Field[absent]", Field.absent().toString());
        assertEquals("Field[present]", Field.of(null).toString());
    }
}
