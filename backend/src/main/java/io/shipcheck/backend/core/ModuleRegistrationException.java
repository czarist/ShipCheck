package io.shipcheck.backend.core;

/**
 * A descriptor that breaks a rule of docs/module-interface.md ("Registration and validation"). A
 * descriptor is code, so this is a defect, and the application does not start. The message names the
 * rule, the module and the code or param involved.
 */
public class ModuleRegistrationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String rule;

    public ModuleRegistrationException(String rule, String message) {
        super(rule + ": " + message);
        this.rule = rule;
    }

    /** {@code R1} to {@code R9}, or {@code E1} to {@code E3} for the engine registry. */
    public String rule() {
        return rule;
    }
}
