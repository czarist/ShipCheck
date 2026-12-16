package io.shipcheck.backend.core;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;

/**
 * The account the owner-only access lists of Windows name: the user of the process, looked up by name, not the owner
 * Windows records on a new file.
 *
 * <p>An administrator running elevated creates files owned by the group BUILTIN\Administrators. A list that grants
 * "the owner" then grants that group, and PostgreSQL ({@code initdb}, {@code pg_ctl}) drops administrator rights with
 * a restricted token, in which the group is deny-only: the entry grants nothing the child can use, and it fails with
 * "Permission denied" on its own password file. The user account itself stays enabled in that token, so the list
 * names it. Where the lookup fails, the given owner is used (the former behaviour).
 */
public final class ProcessUser {

    private ProcessUser() {}

    /** The user of this process by {@code user.name}, or {@code fallback} when the file system does not know it. */
    public static UserPrincipal of(Path path, UserPrincipal fallback) {
        return of(path, System.getProperty("user.name"), fallback);
    }

    /** As {@link #of(Path, UserPrincipal)} with the name given (a seam for tests). */
    public static UserPrincipal of(Path path, String name, UserPrincipal fallback) {
        return of(path.getFileSystem().getUserPrincipalLookupService(), name, fallback);
    }

    /** As above with the lookup service given (a seam for tests). */
    public static UserPrincipal of(UserPrincipalLookupService lookup, String name, UserPrincipal fallback) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        try {
            return lookup.lookupPrincipalByName(name);
        } catch (IOException | RuntimeException e) {
            return fallback;
        }
    }
}
