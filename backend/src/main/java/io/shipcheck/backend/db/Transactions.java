package io.shipcheck.backend.db;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * Runs a piece of JDBC work on one pooled connection in one transaction. A read sees one snapshot (so a
 * list and its counts agree while a run is being processed); a write commits or rolls back as a whole. An
 * {@link SQLException} becomes a {@link DatabaseException}, which the API answers as {@code server.internal}
 * and logs locally.
 */
@ApplicationScoped
public class Transactions {

    /** A unit of JDBC work. */
    @FunctionalInterface
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private final DataSource dataSource;

    @Inject
    public Transactions(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** A read-only transaction with a repeatable snapshot. */
    public <T> T read(Work<T> work) {
        return run(work, true);
    }

    /** A read-write transaction (read committed): committed when the work returns, rolled back when it throws. */
    public <T> T write(Work<T> work) {
        return run(work, false);
    }

    private <T> T run(Work<T> work, boolean readOnly) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            connection.setReadOnly(readOnly);
            if (readOnly) {
                connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            }
            boolean ended = false;
            try {
                T result = work.run(connection);
                connection.commit();
                ended = true;
                return result;
            } catch (SQLException | RuntimeException e) {
                ended = rollback(connection, e);
                throw e;
            } finally {
                restore(connection, ended);
            }
        } catch (SQLException e) {
            throw new DatabaseException(e);
        }
    }

    /**
     * The pool hands the connection out again: leave it as it was found, which includes auto-commit (a statement
     * that the next borrower runs on its own must commit by itself). Auto-commit is switched back on only when the
     * transaction has ended by a commit or a rollback, because switching it on commits what is still open. A dead
     * connection is the pool's to drop.
     */
    private static void restore(Connection connection, boolean ended) {
        try {
            if (ended) {
                connection.setAutoCommit(true);
            }
            connection.setReadOnly(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        } catch (SQLException e) {
            // nothing to add: the failure that matters, if any, is already on its way
        }
    }

    /** True when the transaction was rolled back; a failure to do so is added to the failure that caused it. */
    private static boolean rollback(Connection connection, Exception cause) {
        try {
            connection.rollback();
            return true;
        } catch (SQLException e) {
            cause.addSuppressed(e);
            return false;
        }
    }
}
