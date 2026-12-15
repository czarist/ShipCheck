package io.shipcheck.backend.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ai.AiConfig;
import io.shipcheck.backend.ai.AiSecret;
import io.shipcheck.backend.settings.SettingsFakes.MemoryRepository;
import io.shipcheck.backend.settings.SettingsFakes.MemoryStore;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Alternative;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** What the AI service reads (B6): the stored settings, and the key only for an AI that is on. */
@Tag("unit")
class StoredAiConfigProviderTest {

    private static final String KEY = "sk-live-0123456789abcdef";

    List<String> log;
    MemoryRepository repository;
    MemoryStore store;
    StoredAiConfigProvider provider;

    @BeforeEach
    void aFreshInstall() {
        log = SettingsFakes.newLog();
        repository = new MemoryRepository(log);
        store = new MemoryStore(log);
        provider = new StoredAiConfigProvider(new SettingsService(repository, store));
    }

    private void enabled() {
        repository.stored = new Settings("pt-BR", new Settings.Ai(true, "https://api.example.com/v1", "glm-4.6", true));
        store.key = KEY;
    }

    @Test
    void givenTheProviderClass_whenItsAnnotationsAreRead_thenItIsAnAlternativeWithPriorityOneAsTheTaskSays() {
        assertNotNull(StoredAiConfigProvider.class.getAnnotation(Alternative.class));
        assertEquals(1, StoredAiConfigProvider.class.getAnnotation(Priority.class).value());
    }

    @Test
    void givenAFreshInstall_whenRead_thenAiIsOffWithNoKeyAndTheStoreIsNotRead() {
        store.readsForbidden = true;

        AiConfig config = provider.current();

        assertFalse(config.enabled());
        assertNull(config.apiKey());
        assertNull(config.baseUrl());
        assertNull(config.model());
        assertEquals("en", config.language());
        assertEquals(List.of(), log);
    }

    @Test
    void givenAiTurnedOffAfterBeingConfigured_whenRead_thenTheKeyIsNotReadEvenThoughItIsStillStored() {
        enabled();
        repository.stored = new Settings("pt-BR", new Settings.Ai(false, "https://api.example.com/v1", "glm-4.6", true));
        store.readsForbidden = true;

        AiConfig config = provider.current();

        assertFalse(config.enabled());
        assertNull(config.apiKey(), "the key is not in memory when it is not in use");
        assertEquals("https://api.example.com/v1", config.baseUrl());
        assertEquals("glm-4.6", config.model());
        assertEquals("pt-BR", config.language());
        assertEquals(List.of(), log);
    }

    @Test
    void givenAnEnabledAi_whenRead_thenTheStoredSettingsAndTheKeyAreReturned() {
        enabled();

        AiConfig config = provider.current();

        assertTrue(config.enabled());
        assertEquals("https://api.example.com/v1", config.baseUrl());
        assertEquals("glm-4.6", config.model());
        assertEquals("pt-BR", config.language());
        assertEquals(AiSecret.of(KEY), config.apiKey());
        assertFalse(config.toString().contains(KEY));
        assertEquals(List.of("read"), log);
    }

    @Test
    void givenASnapshotWithAKey_whenPrinted_thenTheKeyIsNeverShown() {
        enabled();

        SettingsService.AiSnapshot snapshot = new SettingsService(repository, store).snapshotForAi();

        assertEquals(Optional.of(KEY), snapshot.key());
        assertFalse(snapshot.toString().contains(KEY));
        assertTrue(snapshot.toString().contains("key=present"));
        assertTrue(new SettingsService(repository, store).snapshotForAi().toString().contains("glm-4.6"));
        repository.stored = Settings.defaults();
        assertTrue(new SettingsService(repository, store).snapshotForAi().toString().contains("key=absent"));
    }

    @Test
    void givenAKeyThatChangedInTheStoreAfterwards_whenReadAgain_thenTheNextCallSeesIt() {
        enabled();
        provider.current();
        store.key = "sk-rotated-key";

        assertEquals(AiSecret.of("sk-rotated-key"), provider.current().apiKey());
    }

    @Test
    void givenAFlagWithNoKeyInTheStore_whenRead_thenThereIsNoKeyAndTheServiceWillSayItIsIncomplete() {
        enabled();
        store.key = null;

        assertNull(provider.current().apiKey());
    }

    @Test
    void givenAKeyFileThatWasEditedByHand_whenItIsNotAKey_thenItIsTreatedAsNoKey() {
        enabled();
        store.key = "has a space";

        assertNull(provider.current().apiKey());
    }

    @Test
    void givenAStoreOrADatabaseThatCannotBeRead_whenRead_thenTheProviderThrowsAndNeverShowsTheKey() {
        enabled();
        store.failOnRead = true;
        SecretStoreException locked = assertThrows(SecretStoreException.class, provider::current);
        assertFalse(locked.getMessage().contains(KEY));

        store.failOnRead = false;
        repository.failOnLoad = true;
        assertThrows(IllegalStateException.class, provider::current);
    }
}
