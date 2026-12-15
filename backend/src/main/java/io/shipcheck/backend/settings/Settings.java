package io.shipcheck.backend.settings;

/**
 * The local settings of the user, in the shape of {@code GET /settings} (docs/api.md): what is stored in the database
 * row. The key is not in it, only whether one is stored in the key store ({@code apiKeyConfigured}); the key itself
 * never leaves the {@link SecretStore} except for the one call that uses it (the AI service).
 *
 * @param language a BCP 47 tag, {@code en} on a fresh install
 */
public record Settings(String language, Ai ai) {

    /**
     * The AI part of the settings.
     *
     * @param enabled the user turned AI on; true only with an address, a model and a key
     * @param baseUrl the address of the endpoint as the user wrote it, or null
     * @param model the model name, or null
     * @param apiKeyConfigured a key is stored in the key store
     */
    public record Ai(boolean enabled, String baseUrl, String model, boolean apiKeyConfigured) {}

    /** A fresh install: English, AI off, nothing configured. */
    public static Settings defaults() {
        return new Settings("en", new Ai(false, null, null, false));
    }
}
