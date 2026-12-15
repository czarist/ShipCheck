package io.shipcheck.backend.db;

import java.sql.SQLException;
import org.postgresql.util.PSQLException;

/**
 * A failure of the database. Unchecked, so it reaches the error mappers and is answered as
 * {@code server.internal}.
 *
 * <p>It carries the SQLState and, for a violated constraint, the name of the constraint (a name of the schema),
 * and nothing else of the driver's exception: that one holds the offending row (a path of an analyzed file, a
 * project name) in its message, and what is logged must not hold text that comes from a file or from the user. The
 * driver's exception is therefore not chained as the cause.
 */
public class DatabaseException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String sqlState;
    private final String constraint;

    public DatabaseException(SQLException cause) {
        this(cause.getSQLState(), constraintOf(cause));
    }

    DatabaseException(String sqlState, String constraint) {
        super("The database failed (SQLState " + sqlState + (constraint == null ? "" : ", constraint " + constraint) + ")");
        this.sqlState = sqlState;
        this.constraint = constraint;
    }

    /** The five characters of the standard SQLState, or {@code null} when the driver gave none. */
    public String sqlState() {
        return sqlState;
    }

    /** The constraint or unique index that the statement violated, or {@code null}. */
    public String constraint() {
        return constraint;
    }

    private static String constraintOf(SQLException cause) {
        if (cause instanceof PSQLException postgres && postgres.getServerErrorMessage() != null) {
            return postgres.getServerErrorMessage().getConstraint();
        }
        return null;
    }
}
