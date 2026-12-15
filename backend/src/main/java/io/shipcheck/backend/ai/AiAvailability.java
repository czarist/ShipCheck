package io.shipcheck.backend.ai;

/**
 * Whether a call would be made now, from the settings alone (nothing is sent to find out): the answer of {@code POST
 * .../ai-report} before it stores anything ({@code ai.not_available}, docs/api.md).
 */
public enum AiAvailability {
    /** AI is on and the endpoint, the model and the key can be used. */
    AVAILABLE,
    /** The user has AI off. */
    DISABLED,
    /** AI is on but a value is missing or the base URL is not acceptable. */
    NOT_CONFIGURED
}
