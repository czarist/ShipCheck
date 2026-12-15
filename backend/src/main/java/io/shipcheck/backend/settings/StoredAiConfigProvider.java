package io.shipcheck.backend.settings;

import io.shipcheck.backend.ai.AiConfig;
import io.shipcheck.backend.ai.AiConfigProvider;
import io.shipcheck.backend.ai.AiSecret;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Inject;

/**
 * The AI settings of the user, as stored: replaces the disabled default ({@code DisabledAiConfigProvider}) with a CDI
 * alternative, the standard way. Read at every call, so a change of the settings applies to the next call.
 *
 * <p>The row and the key are read as one step under the lock of {@link SettingsService#apply}
 * ({@link SettingsService#snapshotForAi()}), so a call that races a {@code PATCH} gets the address and the key of one
 * state, never the address of one change and the key of another. The key is read from the key store only for an
 * enabled AI; for a disabled one the value has {@code null} for the key, so the key is not in memory when it is not in
 * use. A key that the store holds but that is not a valid key (the file was edited by hand) is treated as no key: the
 * AI service then says the settings are incomplete. A store or database that cannot be read throws, and the AI call is
 * then unavailable.
 */
@Alternative
@Priority(1)
@ApplicationScoped
public class StoredAiConfigProvider implements AiConfigProvider {

    private final SettingsService settings;

    @Inject
    public StoredAiConfigProvider(SettingsService settings) {
        this.settings = settings;
    }

    @Override
    public AiConfig current() {
        SettingsService.AiSnapshot snapshot = settings.snapshotForAi();
        Settings stored = snapshot.settings();
        Settings.Ai ai = stored.ai();
        AiSecret key = snapshot.key().map(StoredAiConfigProvider::secret).orElse(null);
        return new AiConfig(ai.enabled(), ai.baseUrl(), ai.model(), key, stored.language());
    }

    private static AiSecret secret(String stored) {
        try {
            return AiSecret.of(stored);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
