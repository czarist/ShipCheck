package io.shipcheck.backend.ai;

/**
 * Where the AI service gets the settings of the user. The application binds it to the stored settings
 * ({@code io.shipcheck.backend.settings.StoredAiConfigProvider}, a CDI alternative); the default bean
 * ({@link DisabledAiConfigProvider}) says that AI is off, and unit tests use a fixed one. It is read at every call, so a
 * change of the settings applies to the next call and never to one in flight.
 */
public interface AiConfigProvider {

    /**
     * The settings now; never null. A provider that cannot read them throws, and the call is then unavailable.
     *
     * <p>The key is part of the value and is returned eagerly: a provider (B6) must not read or decrypt the stored key
     * when AI is disabled, and returns {@code null} for it then, so the key is not in memory when it is not in use.
     */
    AiConfig current();
}
