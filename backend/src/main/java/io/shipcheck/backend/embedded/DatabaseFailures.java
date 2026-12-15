package io.shipcheck.backend.embedded;

import java.sql.SQLException;

/** Tells a failure of the database (the pool, a query, a migration) from any other failure of the start. */
final class DatabaseFailures {

    private static final int MAX_DEPTH = 25;

    private DatabaseFailures() {}

    /** True when a cause in the chain is a database error, a Flyway error, an Agroal error or {@link DatabaseStartException}. */
    static boolean isDatabaseFailure(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
            String name = current.getClass().getName();
            if (current instanceof SQLException
                    || current instanceof DatabaseStartException
                    || name.startsWith("org.flywaydb.")
                    || name.startsWith("io.agroal.")) {
                return true;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return false;
    }
}
