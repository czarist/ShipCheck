package io.shipcheck.backend.settings;

/**
 * The key store could not read, write or clear the key. The message names what failed and never carries the key;
 * the API answers {@code server.internal} and logs it locally (docs/api.md, "PATCH /settings").
 */
public class SecretStoreException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SecretStoreException(String message) {
        super(message);
    }

    public SecretStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
