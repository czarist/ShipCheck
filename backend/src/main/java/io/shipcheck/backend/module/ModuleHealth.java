package io.shipcheck.backend.module;

/** The answer of a module's start-up self check. */
public record ModuleHealth(boolean ready, String reason) {

    public static final ModuleHealth READY = new ModuleHealth(true, "");

    /** @param reason for the local log only; never shown to the user */
    public static ModuleHealth unavailable(String reason) {
        return new ModuleHealth(false, reason == null ? "" : reason);
    }
}
