package io.shipcheck.backend.api;

/**
 * The error catalogue of docs/api.md ("Error codes"). The HTTP status is derived from the code. A
 * test compares this enum with the {@code ErrorCode} enum of docs/api.openapi.yaml.
 */
public enum ErrorCode {
    AUTH_TOKEN_MISSING("auth.token_missing", 401),
    AUTH_TOKEN_INVALID("auth.token_invalid", 401),
    REQUEST_HOST_NOT_ALLOWED("request.host_not_allowed", 403),
    REQUEST_MALFORMED("request.malformed", 400),
    REQUEST_UNSUPPORTED_MEDIA_TYPE("request.unsupported_media_type", 415),
    REQUEST_TOO_LARGE("request.too_large", 413),
    VALIDATION_FAILED("validation.failed", 400),
    RESOURCE_NOT_FOUND("resource.not_found", 404),
    METHOD_NOT_ALLOWED("method.not_allowed", 405),
    SERVER_INTERNAL("server.internal", 500),
    PROJECT_NOT_FOUND("project.not_found", 404),
    RUN_NOT_FOUND("run.not_found", 404),
    RUN_IN_PROGRESS("run.in_progress", 409),
    INPUT_NOT_FOUND("input.not_found", 422),
    INPUT_NOT_READABLE("input.not_readable", 422),
    INPUT_KIND_MISMATCH("input.kind_mismatch", 422),
    INPUT_ARCHIVE_UNREADABLE("input.archive_unreadable", 422),
    MODULE_RUN_NOT_FOUND("module_run.not_found", 404),
    MODULE_RUN_IN_PROGRESS("module_run.in_progress", 409),
    AI_REPORT_NOT_FOUND("ai_report.not_found", 404),
    AI_REPORT_IN_PROGRESS("ai_report.in_progress", 409),
    AI_NOT_AVAILABLE("ai.not_available", 409);

    private final String wire;
    private final int status;

    ErrorCode(String wire, int status) {
        this.wire = wire;
        this.status = status;
    }

    /** The stable code sent to clients, e.g. {@code auth.token_missing}. */
    public String wire() {
        return wire;
    }

    public int status() {
        return status;
    }
}
