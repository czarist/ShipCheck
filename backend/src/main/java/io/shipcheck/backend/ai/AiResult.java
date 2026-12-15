package io.shipcheck.backend.ai;

import java.util.Objects;

/**
 * What a call of the AI service gives back: a value for every failure (the service catches a {@code RuntimeException}
 * of the wire or of the settings; an {@code Error} propagates), so a feature that uses AI has the
 * deterministic result of its own when the answer is anything but {@link Status#OK}. The {@link Cause} is a stable
 * code for logs and tests; nothing the remote said is in it (docs: "the error text of the remote is never echoed").
 */
public record AiResult(Status status, String text, Cause cause) {

    public enum Status {
        /** The answer is in {@link AiResult#text()}. */
        OK,
        /** The user has AI off. */
        DISABLED,
        /** AI is on but the settings cannot be used (a value is missing, or the base URL is not acceptable). */
        NOT_CONFIGURED,
        /** The service did not answer usefully: the network, a server error, an answer that cannot be used. */
        UNAVAILABLE,
        /** The call was not made, or the remote did not accept it: a redirect, an unsafe host, a 4xx, a request that is too large. */
        REFUSED,
        /** The call took longer than its budget. */
        TIMEOUT
    }

    public enum Cause {
        NONE,
        DISABLED,
        MISSING_SETTING,
        URL_INVALID,
        URL_INSECURE,
        URL_UNSAFE,
        REQUEST_TOO_LARGE,
        REDIRECT,
        HTTP_CLIENT_ERROR,
        HTTP_SERVER_ERROR,
        RATE_LIMITED,
        NETWORK,
        DNS,
        BAD_CONTENT_TYPE,
        BAD_ENCODING,
        RESPONSE_TOO_LARGE,
        BAD_JSON,
        EMPTY_ANSWER,
        CANCELLED,
        BUSY,
        CONNECT_TIMEOUT,
        READ_TIMEOUT,
        TOTAL_TIMEOUT,
        INTERNAL
    }

    public AiResult {
        Objects.requireNonNull(status);
        Objects.requireNonNull(cause);
        if ((status == Status.OK) != (text != null)) {
            throw new IllegalArgumentException("the text is there when, and only when, the status is OK");
        }
    }

    public static AiResult ok(String text) {
        return new AiResult(Status.OK, text, Cause.NONE);
    }

    public static AiResult of(Status status, Cause cause) {
        return new AiResult(status, null, cause);
    }

    public boolean isOk() {
        return status == Status.OK;
    }

    /** The text of an answer is the model's, not a diagnostic: it is not in the string form. */
    @Override
    public String toString() {
        return "AiResult[" + status + ", " + cause + (text == null ? "" : ", " + text.length() + " characters") + "]";
    }
}
