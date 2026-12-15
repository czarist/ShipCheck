package io.shipcheck.backend.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One problem of a request (docs/api.md, "Violation codes"): a JSON Pointer into the body (or
 * {@code /query/<name>}), a code and parameters. Never the submitted value; the one text of the
 * request that is echoed is a member name in {@code field} of {@link ViolationCode#UNKNOWN_FIELD}.
 */
public record Violation(String field, String code, Map<String, Object> params) {

    /** Longest member name echoed in a pointer, in characters. */
    static final int MAX_ECHOED_NAME = 128;

    public Violation {
        params = Collections.unmodifiableMap(new LinkedHashMap<>(params));
    }

    public static Violation of(String field, ViolationCode code) {
        return new Violation(field, code.wire(), Map.of());
    }

    public static Violation of(String field, ViolationCode code, String name, Object value) {
        return new Violation(field, code.wire(), Map.of(name, value));
    }

    public static Violation expected(String field, String type) {
        return of(field, ViolationCode.INVALID_TYPE, "expected", type);
    }

    public static Violation tooLong(String field, int max) {
        return of(field, ViolationCode.TOO_LONG, "max", max);
    }

    /**
     * A member the contract does not define: its name goes into the pointer, cut at 128 characters (code
     * points). The one text of a request that is echoed, so a control character or an unpaired surrogate in it
     * becomes U+FFFD: the answer stays valid JSON and plain text.
     */
    public static Violation unknownField(String parentPointer, String member) {
        StringBuilder name = new StringBuilder();
        member.codePoints().limit(MAX_ECHOED_NAME).forEach(codePoint -> {
            int type = Character.getType(codePoint);
            name.appendCodePoint(type == Character.CONTROL || type == Character.SURROGATE ? 0xFFFD : codePoint);
        });
        return of(parentPointer + "/" + escape(name.toString()), ViolationCode.UNKNOWN_FIELD);
    }

    /** RFC 6901: {@code ~} becomes {@code ~0} and {@code /} becomes {@code ~1}. */
    static String escape(String token) {
        return token.replace("~", "~0").replace("/", "~1");
    }

    /** The error {@code validation.failed} with these violations. */
    public static ApiException failed(List<Violation> violations) {
        return new ApiException(ErrorCode.VALIDATION_FAILED, Map.of("violations", List.copyOf(violations)));
    }
}
