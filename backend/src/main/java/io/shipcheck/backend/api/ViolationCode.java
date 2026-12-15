package io.shipcheck.backend.api;

/**
 * The violation codes of docs/api.md ("Violation codes"). A test compares this enum with the
 * {@code ViolationCode} enum of docs/api.openapi.yaml. The ones for settings are used by B6 and for the
 * input path by B4; they are listed here so the comparison covers the whole contract.
 */
public enum ViolationCode {
    REQUIRED("validation.required"),
    EMPTY("validation.empty"),
    TOO_LONG("validation.too_long"),
    INVALID_TYPE("validation.invalid_type"),
    UNKNOWN_FIELD("validation.unknown_field"),
    INVALID_URL("validation.invalid_url"),
    INSECURE_URL("validation.insecure_url"),
    INVALID_LANGUAGE("validation.invalid_language"),
    SETTINGS_AI_INCOMPLETE("settings.ai_incomplete"),
    INVALID_VALUE("validation.invalid_value"),
    OUT_OF_RANGE("validation.out_of_range"),
    INVALID_PATH("validation.invalid_path"),
    INVALID_CHARACTERS("validation.invalid_characters");

    private final String wire;

    ViolationCode(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }
}
