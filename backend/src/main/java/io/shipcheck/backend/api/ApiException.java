package io.shipcheck.backend.api;

import java.util.Map;

/**
 * Thrown by resource code to answer with a catalogue error. Carries a code and parameters only: the
 * message is the wire code, so it is safe to log.
 */
public class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ErrorCode code;
    private final transient Map<String, Object> params;

    public ApiException(ErrorCode code) {
        this(code, Map.of());
    }

    public ApiException(ErrorCode code, Map<String, Object> params) {
        super(code.wire());
        this.code = code;
        this.params = params;
    }

    public ErrorCode code() {
        return code;
    }

    public ErrorBody body() {
        return new ErrorBody(code.wire(), params);
    }
}
