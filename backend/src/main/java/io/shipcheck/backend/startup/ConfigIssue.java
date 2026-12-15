package io.shipcheck.backend.startup;

/**
 * One problem found in the startup configuration. It names the variable and the rule, never the
 * submitted value, so the token cannot leak through an error message.
 */
public record ConfigIssue(String variable, String rule) {

    /** Single-line text for stderr. */
    public String describe() {
        return variable + ": " + rule;
    }
}
