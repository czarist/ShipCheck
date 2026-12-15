package io.shipcheck.backend.module;

/**
 * A draft that breaks the rules of docs/module-interface.md ("What a module emits"). A defect of the
 * module, so the module fails. The message names the rule and the field, never the submitted value.
 */
public class InvalidFindingException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public InvalidFindingException(String message) {
        super(message);
    }
}
