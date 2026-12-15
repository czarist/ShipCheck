package io.shipcheck.backend.module;

/** Where a module's results go. */
public interface FindingSink {

    /** @throws InvalidFindingException when the draft violates the module's descriptor (a defect of the module) */
    void emit(FindingDraft draft);
}
