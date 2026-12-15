package io.shipcheck.backend.http;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks {@code Authorization: Bearer <token>} against the session token (docs/api.md,
 * Authentication). Both sides are hashed first and the digests compared with
 * {@link MessageDigest#isEqual}, which takes constant time, so neither the content nor the length
 * of the token shows in the timing. The token itself is not kept, only its digest.
 */
public final class TokenVerifier {

    /** Result of a check. */
    public enum Outcome {
        OK,
        /** No {@code Authorization} header. */
        MISSING,
        /** A header that is not the session token. */
        INVALID
    }

    private static final Pattern BEARER = Pattern.compile("(?i)Bearer +([A-Za-z0-9._~+/-]+=*)");

    private final byte[] expectedDigest;

    public TokenVerifier(String sessionToken) {
        this.expectedDigest = sha256(sessionToken);
    }

    public Outcome check(List<String> authorizationHeaders) {
        if (authorizationHeaders.isEmpty()) {
            return Outcome.MISSING;
        }
        if (authorizationHeaders.size() > 1) {
            return Outcome.INVALID;
        }
        Matcher matcher = BEARER.matcher(authorizationHeaders.get(0));
        if (!matcher.matches()) {
            return Outcome.INVALID;
        }
        return MessageDigest.isEqual(expectedDigest, sha256(matcher.group(1))) ? Outcome.OK : Outcome.INVALID;
    }

    private static byte[] sha256(String value) {
        return digest("SHA-256", value);
    }

    /** The algorithm is a parameter only so that the impossible failure can be tested. */
    static byte[] digest(String algorithm, String value) {
        try {
            return MessageDigest.getInstance(algorithm).digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(algorithm + " is required by the Java platform", e);
        }
    }
}
