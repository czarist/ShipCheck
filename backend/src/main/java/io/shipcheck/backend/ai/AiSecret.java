package io.shipcheck.backend.ai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * The API key of the user's AI endpoint (docs/api.md: write-only; SECURITY.md, "AI"). The value is reachable by one
 * package-private method, which only the HTTP client calls to build the {@code Authorization} header. Everything
 * else that an object can do with a value is closed: {@link #toString()} prints a constant, the class is not
 * {@code Serializable}, it has no accessor that a JSON mapper could use, and {@link #of(String)} never puts the
 * rejected value in its message (the message of an exception is the first thing that reaches a log).
 */
public final class AiSecret {

    private static final String REDACTED = "AiSecret[redacted]";
    private static final int MAX_LENGTH = 4096;

    private final String value;

    private AiSecret(String value) {
        this.value = value;
    }

    /**
     * A key is a run of printable ASCII (a header value that cannot carry a line break, so a key cannot add a header)
     * of at most 4096 characters, the limit of {@code ai.apiKey} in docs/api.md.
     *
     * @throws IllegalArgumentException when the key is empty, too long or has a character outside 0x21 to 0x7E; the
     *     message names the rule, never the value
     */
    public static AiSecret of(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("the AI key is empty");
        }
        if (value.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("the AI key is longer than " + MAX_LENGTH + " characters");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                throw new IllegalArgumentException("the AI key has a character that is not printable ASCII");
            }
        }
        return new AiSecret(value);
    }

    /** The key, for the {@code Authorization} header of the one request that needs it. */
    String reveal() {
        return value;
    }

    @Override
    public String toString() {
        return REDACTED;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof AiSecret secret
                && MessageDigest.isEqual(
                        value.getBytes(StandardCharsets.UTF_8), secret.value.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public int hashCode() {
        // a hash of the value would be a function of the key that a log line could carry
        return 0;
    }
}
