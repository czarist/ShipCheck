package io.shipcheck.backend.db;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Runs a piece of JDBC work on one pooled connection in one transaction. A read sees one snapshot (so a
 * list and its counts agree while a run is being processed); a write commits or rolls back as a whole. An
 * {@link SQLException} becomes a {@link DatabaseException}, which the API answers as {@code server.internal}
 * and logs locally.
 *
 * <p>The outcome of the transaction is the outcome of the call: a connection that cannot be closed or restored
 * afterwards is logged by class and never turns a committed write into a failure (the client would retry a
 * {@code POST} that had worked), and never hides the failure of a rolled back one.
 */
@ApplicationScoped
public class Transactions {

    private static final Logger LOG = Logger.getLogger(Transactions.class);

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
        Connection connection;
        try {
            connection = dataSource.getConnection();
        } catch (SQLException e) {
            throw new DatabaseException(e);
        }
        try {
            return inTransaction(connection, readOnly, work);
        } finally {
            close(connection);
        }
    }

    /**
     * The transaction on a connection that the caller owns (and closes with {@link #close}): begin, the work, then a
     * commit, or a rollback when the work or the commit fails, and in every case the connection is left as it was
     * found, also when switching to the transaction settings is what failed. An {@link Error} rolls back and
     * restores too, and is rethrown as it is.
     */
    public static <T> T inTransaction(Connection connection, boolean readOnly, Work<T> work) {
        boolean started = false;
        boolean ended = false;
        try {
            connection.setAutoCommit(false);
            started = true;
            connection.setReadOnly(readOnly);
            if (readOnly) {
                connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            }
            T result = work.run(connection);
            connection.commit();
            ended = true;
            return result;
        } catch (SQLException e) {
            ended = !started || rollback(connection, e);
            throw new DatabaseException(e);
        } catch (RuntimeException | Error e) {
            ended = !started || rollback(connection, e);
            throw e;
        } finally {
            restore(connection, ended);
        }
    }

    /**
     * The pool hands the connection out again: leave it as it was found, which includes auto-commit (a statement
     * that the next borrower runs on its own must commit by itself). Auto-commit is switched back on only when the
     * transaction has ended by a commit or a rollback, because switching it on commits what is still open. Each
     * setting is restored on its own, so one that fails does not leave the others as the work set them. A dead
     * connection is the pool's to drop.
     */
    private static void restore(Connection connection, boolean ended) {
        if (ended) {
            try {
                connection.setAutoCommit(true);
            } catch (SQLException | RuntimeException e) {
                // nothing to add: the failure that matters, if any, is already on its way
            }
        }
        try {
            connection.setReadOnly(false);
        } catch (SQLException | RuntimeException e) {
            // see above
        }
        try {
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        } catch (SQLException | RuntimeException e) {
            // see above
        }
    }

    /** True when the transaction was rolled back; a failure to do so is added to the failure that caused it. */
    private static boolean rollback(Connection connection, Throwable cause) {
        try {
            connection.rollback();
            return true;
        } catch (SQLException | RuntimeException e) {
            cause.addSuppressed(e);
            return false;
        }
    }

    /** Gives the connection back. A failure is logged by class: what the work did is already decided. */
    public static void close(Connection connection) {
        try {
            connection.close();
        } catch (SQLException | RuntimeException e) {
            LOG.warnf("A database connection could not be closed: %s", e.getClass().getSimpleName());
        }
    }
}
