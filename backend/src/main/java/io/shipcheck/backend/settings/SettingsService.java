package io.shipcheck.backend.settings;

import io.shipcheck.backend.model.Timestamps;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The rules of {@code PATCH /settings} that need the stored state (docs/api.md): the merge, the rule that a new
 * address clears the key, the cross-field check of {@code settings.ai_incomplete}, and the order in which the
 * database and the key store are written.
 *
 * <p><b>Order.</b> A key that is written for an address that stays the same (or where no key was flagged) is written
 * first and the database last, so a failure in between never leaves the flag set ({@code apiKeyConfigured}) with no
 * key behind it. A key that arrives with a <em>new</em> address while the flag says a key is stored is a replacement
 * for the old one: the row goes first, with the flag false and AI off (the key is not in use), then the key is
 * written, then the final row; so at no moment, a crash included, does the stored flag name the new key with the old
 * address or the old key with the new one. If the write of the key fails the previous row is put back (best effort;
 * the previous key is still stored); if the final row fails, AI stays off and the new key is in the store, unused,
 * until the user sends the settings again. A key is cleared in the other order, the database first (the flag goes
 * false) and the key store last, for the same reason. A failure of any is an exception, which the API answers
 * {@code server.internal}. What a failure can leave behind is a key in the store that the flag does not mention (it
 * is never used: the AI service reads the key only for an enabled AI, and an enabled AI needs the flag), which the
 * next clear or write removes or replaces.
 *
 * <p>One change at a time: the read of the stored state, the key store and the writes are one step under the lock of
 * this object, and {@link #snapshotForAi()} (what the AI service reads) takes the same lock, so a call never sees an
 * address from one change and a key from another.
 */
@ApplicationScoped
public class SettingsService {

    /** What a change led to. */
    public sealed interface Outcome {}

    /** The change was applied (or was a no-op): these are the settings now. */
    public record Applied(Settings settings) implements Outcome {}

    /** AI would be enabled without everything it needs: nothing was written. {@code missing}: baseUrl, model, apiKey. */
    public record Incomplete(List<String> missing) implements Outcome {}

    private enum KeyAction {
        KEEP,
        PUT,
        CLEAR
    }

    private final SettingsRepository repository;
    private final SecretStore secrets;

    @Inject
    public SettingsService(SettingsRepository repository, SecretStore secrets) {
        this.repository = repository;
        this.secrets = secrets;
    }

    /** The stored settings. Never touches the key store. */
    public Settings current() {
        return repository.load();
    }

    /**
     * What the AI service needs, read as one step under the lock of {@link #apply}: the stored settings, and the key
     * only when AI is on and a key is flagged. A disabled AI never reads the key store.
     */
    public synchronized AiSnapshot snapshotForAi() {
        Settings stored = repository.load();
        Optional<String> key = Optional.empty();
        if (stored.ai().enabled() && stored.ai().apiKeyConfigured()) {
            key = secrets.read();
        }
        return new AiSnapshot(stored, key);
    }

    /** The settings and the key that were stored together; its {@code toString} never prints the key. */
    public record AiSnapshot(Settings settings, Optional<String> key) {

        @Override
        public String toString() {
            return "AiSnapshot[settings=" + settings + ", key=" + (key.isPresent() ? "present" : "absent") + "]";
        }
    }

    public synchronized Outcome apply(SettingsChange change) {
        Settings stored = repository.load();
        Settings.Ai ai = stored.ai();
        String baseUrl = change.baseUrl().present() ? change.baseUrl().value() : ai.baseUrl();
        String model = change.model().present() ? change.model().value() : ai.model();
        boolean enabled = change.enabled().present() ? change.enabled().value() : ai.enabled();

        boolean addressChanged = change.baseUrl().present() && !Objects.equals(change.baseUrl().value(), ai.baseUrl());
        KeyAction action = keyAction(change, addressChanged);
        boolean keyConfigured = switch (action) {
            case PUT -> true;
            case CLEAR -> false;
            case KEEP -> ai.apiKeyConfigured();
        };

        if (enabled) {
            List<String> missing = new ArrayList<>();
            if (baseUrl == null) {
                missing.add("baseUrl");
            }
            if (model == null) {
                missing.add("model");
            }
            if (!keyConfigured) {
                missing.add("apiKey");
            }
            if (!missing.isEmpty()) {
                return new Incomplete(List.copyOf(missing));
            }
        }

        Settings next = new Settings(
                change.language().present() ? change.language().value() : stored.language(),
                new Settings.Ai(enabled, baseUrl, model, keyConfigured));
        switch (action) {
            case PUT -> {
                if (addressChanged && ai.apiKeyConfigured()) {
                    replaceKeyForANewAddress(stored, next, change.apiKey().value());
                } else {
                    secrets.put(change.apiKey().value());
                    repository.save(next, Timestamps.now());
                }
            }
            case CLEAR -> {
                repository.save(next, Timestamps.now());
                // always reaches the store, also when the flag says no key is stored: a leftover of an earlier clear
                // that failed is removed by the next change of the address, not only by an explicit null key
                secrets.clear();
            }
            case KEEP -> {
                if (!next.equals(stored)) {
                    repository.save(next, Timestamps.now());
                }
            }
        }
        return new Applied(next);
    }

    /**
     * A key and a new address arrive while a key is flagged: the flag goes false first (AI off, nothing in use), then
     * the key is written, then the final row, so the old address and the new key are never stored together as a key
     * in use. A failure of the key store puts the previous row back, because the previous key is still stored.
     */
    private void replaceKeyForANewAddress(Settings stored, Settings next, String key) {
        Settings.Ai ai = stored.ai();
        repository.save(new Settings(stored.language(), new Settings.Ai(false, ai.baseUrl(), ai.model(), false)), Timestamps.now());
        try {
            secrets.put(key);
        } catch (RuntimeException e) {
            try {
                repository.save(stored, Timestamps.now());
            } catch (RuntimeException restoreFailure) {
                e.addSuppressed(restoreFailure);
            }
            throw e;
        }
        repository.save(next, Timestamps.now());
    }

    /** A new key wins; otherwise a {@code null} key or a new address clears the key; otherwise it stays. */
    private static KeyAction keyAction(SettingsChange change, boolean addressChanged) {
        if (change.apiKey().present() && change.apiKey().value() != null) {
            return KeyAction.PUT;
        }
        if (change.apiKey().present() || addressChanged) {
            return KeyAction.CLEAR;
        }
        return KeyAction.KEEP;
    }
}
