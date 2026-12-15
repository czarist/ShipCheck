package io.shipcheck.backend.ingest;

import io.shipcheck.backend.module.Severity;

/**
 * Why an entry was not read: the values of {@code skipReason} of {@code core.entry_skipped} and the severity the
 * catalogue of docs/api.md gives each one. The declaration order is the order of the rules of "Entry names".
 */
enum SkipReason {
    ABSOLUTE_PATH("absolute_path", Severity.HIGH),
    PATH_TRAVERSAL("path_traversal", Severity.HIGH),
    INVALID_NAME("invalid_name", Severity.MEDIUM),
    DUPLICATE_NAME("duplicate_name", Severity.MEDIUM),
    PATH_TOO_LONG("path_too_long", Severity.MEDIUM),
    TOO_DEEP("too_deep", Severity.MEDIUM),
    SYMLINK("symlink", Severity.LOW),
    SPECIAL_FILE("special_file", Severity.LOW),
    ENCRYPTED("encrypted", Severity.MEDIUM),
    UNSUPPORTED_COMPRESSION("unsupported_compression", Severity.MEDIUM),
    TOO_LARGE("too_large", Severity.MEDIUM),
    RATIO_EXCEEDED("ratio_exceeded", Severity.HIGH),
    UNREADABLE("unreadable", Severity.MEDIUM);

    private final String wire;
    private final Severity severity;

    SkipReason(String wire, Severity severity) {
        this.wire = wire;
        this.severity = severity;
    }

    String wire() {
        return wire;
    }

    Severity severity() {
        return severity;
    }

    /** The reasons for which the finding has no path: the name is absolute or climbs out of the root. */
    boolean hidesTheName() {
        return this == ABSOLUTE_PATH || this == PATH_TRAVERSAL;
    }
}
