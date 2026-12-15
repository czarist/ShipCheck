package io.shipcheck.backend.module;

/**
 * A result document that breaks the rules of docs/module-interface.md ("The result document"). A defect of the
 * module, so the module fails. The message names the rule, never the submitted value.
 */
public class InvalidResultException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public InvalidResultException(String message) {
        super(message);
    }
}
