package io.shipcheck.backend.ai;

/**
 * The AI settings as the service reads them (docs/api.md, "Settings"): what B6 stores and what the user sets.
 *
 * @param enabled the user turned AI on
 * @param baseUrl the base URL of the OpenAI-compatible endpoint, as stored; the service checks it again, because the
 *     value of a settings row is not the same thing as a value that passed the API of today
 * @param model the model name
 * @param apiKey the user's key, or null; its {@code toString} never prints it
 * @param language the language of the user interface (a BCP 47 tag): the answer is asked for in it
 */
public record AiConfig(boolean enabled, String baseUrl, String model, AiSecret apiKey, String language) {

    /** AI off, nothing set: what the backend has until the user configures it. */
    public static AiConfig disabled() {
        return new AiConfig(false, null, null, null, "en");
    }
}
