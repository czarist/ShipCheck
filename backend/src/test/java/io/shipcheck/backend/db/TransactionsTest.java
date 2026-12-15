package io.shipcheck.backend.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.support.LogCapture;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The transaction wrapper with a connection that records what it is told: a read is a repeatable-read snapshot,
 * a write commits or rolls back as a whole, the connection is left as it was found, and a database failure is a
 * {@link DatabaseException} (answered {@code server.internal}).
 */
@Tag("unit")
class TransactionsTest {

    /** A connection and a data source that only record the calls; {@code failing} names the calls that throw. */
    private static final class Recording {
        final List<String> calls = new ArrayList<>();
        final Set<String> failing;
        final Set<String> failingAfterWork;
        boolean afterWork;
        final Connection connection;
        final DataSource dataSource;

        Recording(String... failing) {
            this(Set.of(failing), Set.of());
        }

        /** Calls that only fail once the work has set {@code afterWork}: the restore at the end. */
        static Recording failingAfterWork(String... names) {
            return new Recording(Set.of(), Set.of(names));
        }

        private Recording(Set<String> failing, Set<String> failingAfterWork) {
            this.failing = failing;
            this.failingAfterWork = failingAfterWork;
            InvocationHandler handler = (proxy, method, args) -> {
                String call = method.getName() + (args != null && args.length == 1 ? "(" + args[0] + ")" : "");
                calls.add(call);
                if (this.failing.contains(method.getName()) || (afterWork && this.failingAfterWork.contains(method.getName()))) {
                    throw new SQLException("boom " + method.getName(), "08006");
                }
                Class<?> type = method.getReturnType();
                if (type == boolean.class) {
                    return false;
                }
                return type == int.class ? 0 : null;
            };
            connection = (Connection) Proxy.newProxyInstance(
                    Recording.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
            dataSource = (DataSource) Proxy.newProxyInstance(
                    Recording.class.getClassLoader(), new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                        calls.add(method.getName());
                        if (this.failing.contains("getConnection")) {
                            throw new SQLException("no connection", "08001");
                        }
                        return connection;
                    });
        }
    }

    @Test
    void givenARead_whenItRuns_thenItIsAReadOnlyRepeatableReadTransactionThatIsRestoredAndClosed() {
        Recording recording = new Recording();

        String result = new Transactions(recording.dataSource).read(connection -> {
            assertSame(recording.connection, connection);
            recording.calls.add("work");
            return "answer";
        });

        assertEquals("answer", result);
        assertEquals(
                List.of(
                        "getConnection", "setAutoCommit(false)", "setReadOnly(true)", "setTransactionIsolation(4)", "work",
                        "commit", "setAutoCommit(true)", "setReadOnly(false)", "setTransactionIsolation(2)", "close"),
                recording.calls);
    }

    @Test
    void givenAWrite_whenItRuns_thenItIsReadWriteAtTheDefaultIsolationAndCommits() {
        Recording recording = new Recording();

        int result = new Transactions(recording.dataSource).write(connection -> {
            recording.calls.add("work");
            return 7;
        });

        assertEquals(7, result);
        assertEquals(
                List.of(
                        "getConnection", "setAutoCommit(false)", "setReadOnly(false)", "work", "commit",
                        "setAutoCommit(true)", "setReadOnly(false)", "setTransactionIsolation(2)", "close"),
                recording.calls);
    }

    @Test
    void givenWorkThatThrowsAnUncheckedException_whenItRuns_thenItRollsBackAndRethrowsTheSameException() {
        Recording recording = new Recording();
        IllegalStateException failure = new IllegalStateException("bug");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> new Transactions(recording.dataSource).write(connection -> {
            throw failure;
        }));

        assertSame(failure, thrown);
        assertTrue(recording.calls.contains("rollback"));
        assertTrue(!recording.calls.contains("commit"));
        assertEquals("close", recording.calls.get(recording.calls.size() - 1));
    }

    @Test
    void givenWorkThatFailsInTheDatabase_whenItRuns_thenItRollsBackAndIsADatabaseExceptionWithTheSqlStateOnly() {
        Recording recording = new Recording();
        SQLException failure = new SQLException("Failing row contains (secret-path-marker, -1)", "23514");

        DatabaseException thrown = assertThrows(DatabaseException.class, () -> new Transactions(recording.dataSource).read(connection -> {
            throw failure;
        }));

        assertEquals("The database failed (SQLState 23514)", thrown.getMessage());
        assertEquals("23514", thrown.sqlState());
        assertNull(thrown.constraint());
        assertNull(thrown.getCause(), "the driver's exception, which quotes the row, is not chained");
        assertEquals(0, thrown.getSuppressed().length);
        assertTrue(recording.calls.contains("rollback"));
        assertTrue(!recording.calls.contains("commit"));
    }

    @Test
    void givenARollbackThatFails_whenTheWorkThrows_thenTheOriginalExceptionIsKeptAndTheOtherIsSuppressed() {
        Recording recording = new Recording("rollback");
        IllegalStateException failure = new IllegalStateException("bug");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> new Transactions(recording.dataSource).write(connection -> {
            throw failure;
        }));

        assertSame(failure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertEquals("boom rollback", thrown.getSuppressed()[0].getMessage());
        assertFalse(
                recording.calls.contains("setAutoCommit(true)"),
                "switching auto-commit on would commit what the failed rollback left open");
    }

    @Test
    void givenACommitThatFails_whenTheWorkIsDone_thenItIsADatabaseExceptionAndTheConnectionIsRolledBackAndRestored() {
        Recording recording = new Recording("commit");

        DatabaseException thrown = assertThrows(DatabaseException.class, () -> new Transactions(recording.dataSource).write(connection -> "done"));

        assertEquals("08006", thrown.sqlState());
        assertNull(thrown.getCause());
        assertTrue(recording.calls.contains("rollback"));
        assertTrue(recording.calls.contains("setAutoCommit(true)"), "the rollback ended the transaction");
    }

    @Test
    void givenARestoreThatFails_whenTheWorkSucceeded_thenTheResultIsStillReturned() {
        Recording recording = Recording.failingAfterWork("setReadOnly", "setTransactionIsolation");

        String result = new Transactions(recording.dataSource).read(connection -> {
            recording.afterWork = true;
            return "done";
        });

        assertEquals("done", result);
        assertTrue(recording.calls.contains("commit"));
        assertEquals("close", recording.calls.get(recording.calls.size() - 1));
    }

    @Test
    void givenASettingThatTheConnectionRefusesBeforeTheWork_whenStarted_thenItIsADatabaseExceptionAndTheConnectionIsClosed() {
        Recording recording = new Recording("setTransactionIsolation");

        assertThrows(DatabaseException.class, () -> new Transactions(recording.dataSource).read(connection -> "done"));

        assertEquals("close", recording.calls.get(recording.calls.size() - 1));
    }

    @Test
    void givenAConnectionThatCannotBeClosed_whenAWriteHasCommitted_thenTheResultIsReturnedAndTheClassIsLoggedWithoutTheMessage() {
        Recording recording = new Recording("close");

        try (LogCapture log = new LogCapture()) {
            String result = new Transactions(recording.dataSource).write(connection -> "created");

            assertEquals("created", result, "the write committed: a 500 here would make the client repeat it");
            assertTrue(recording.calls.contains("commit"));
            assertTrue(log.contains("A database connection could not be closed: SQLException"), log.lines().toString());
            assertFalse(log.contains("boom close"), "the message of the failure is not logged");
        }
    }

    @Test
    void givenAConnectionThatCannotBeClosed_whenTheWorkFails_thenTheFailureOfTheWorkIsTheOneThatIsThrown() {
        Recording recording = new Recording("close");
        IllegalStateException failure = new IllegalStateException("bug");

        try (LogCapture log = new LogCapture()) {
            IllegalStateException thrown = assertThrows(
                    IllegalStateException.class, () -> new Transactions(recording.dataSource).write(connection -> {
                        throw failure;
                    }));

            assertSame(failure, thrown);
            assertEquals(0, thrown.getSuppressed().length, "the close failure is logged, not attached");
            assertTrue(recording.calls.contains("rollback"));
            assertTrue(log.contains("A database connection could not be closed: SQLException"), log.lines().toString());
        }
    }

    @Test
    void givenAConnectionThatCannotBeClosedWithARuntimeException_whenAReadEnds_thenTheResultIsReturned() {
        Connection connection = (Connection) Proxy.newProxyInstance(
                Recording.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("close")) {
                        throw new IllegalStateException("pool is gone");
                    }
                    return method.getReturnType() == boolean.class ? Boolean.FALSE : method.getReturnType() == int.class ? 0 : null;
                });
        DataSource dataSource = (DataSource) Proxy.newProxyInstance(
                Recording.class.getClassLoader(), new Class<?>[] {DataSource.class}, (proxy, method, args) -> connection);

        try (LogCapture log = new LogCapture()) {
            assertEquals("answer", new Transactions(dataSource).read(work -> "answer"));

            assertTrue(log.contains("A database connection could not be closed: IllegalStateException"), log.lines().toString());
        }
    }

    @Test
    void givenAutoCommitThatCannotBeSwitchedOff_whenAWorkStarts_thenTheOtherSettingsAreStillRestoredAndNothingIsRolledBack() {
        Recording recording = new Recording("setAutoCommit");
        boolean[] ran = {false};

        DatabaseException thrown = assertThrows(DatabaseException.class, () -> new Transactions(recording.dataSource).read(connection -> {
            ran[0] = true;
            return null;
        }));

        assertEquals("08006", thrown.sqlState());
        assertFalse(ran[0]);
        assertFalse(recording.calls.contains("rollback"), "no transaction had started");
        assertTrue(recording.calls.contains("setReadOnly(false)"), recording.calls.toString());
        assertTrue(recording.calls.contains("setTransactionIsolation(2)"), recording.calls.toString());
        assertEquals("close", recording.calls.get(recording.calls.size() - 1));
    }

    @Test
    void givenReadOnlyThatCannotBeSet_whenAWorkStarts_thenItRollsBackAndRestoresTheRest() {
        Recording recording = new Recording("setReadOnly");

        DatabaseException thrown = assertThrows(DatabaseException.class, () -> new Transactions(recording.dataSource).read(connection -> "never"));

        assertEquals("08006", thrown.sqlState());
        assertTrue(recording.calls.contains("rollback"));
        assertTrue(recording.calls.contains("setAutoCommit(true)"), "the rollback ended the transaction");
        assertTrue(recording.calls.contains("setTransactionIsolation(2)"), recording.calls.toString());
        assertEquals("close", recording.calls.get(recording.calls.size() - 1));
    }

    @Test
    void givenIsolationThatCannotBeSet_whenAReadStarts_thenItRollsBackAndRestoresTheRest() {
        Recording recording = new Recording("setTransactionIsolation");

        assertThrows(DatabaseException.class, () -> new Transactions(recording.dataSource).read(connection -> "never"));

        assertTrue(recording.calls.contains("rollback"));
        assertTrue(recording.calls.contains("setAutoCommit(true)"));
        assertTrue(recording.calls.contains("setReadOnly(false)"));
        assertEquals("close", recording.calls.get(recording.calls.size() - 1));
    }

    @Test
    void givenAnErrorFromTheWork_whenItRuns_thenItRollsBackRestoresAndRethrowsTheSameError() {
        for (Error error : new Error[] {new AssertionError("broken invariant"), new LinkageError("class gone"), new StackOverflowError()}) {
            Recording recording = new Recording();

            Error thrown = assertThrows(Error.class, () -> new Transactions(recording.dataSource).write(connection -> {
                throw error;
            }));

            assertSame(error, thrown);
            assertTrue(recording.calls.contains("rollback"), error.getClass().getSimpleName());
            assertFalse(recording.calls.contains("commit"), error.getClass().getSimpleName());
            assertTrue(recording.calls.contains("setAutoCommit(true)"), error.getClass().getSimpleName());
            assertTrue(recording.calls.contains("setTransactionIsolation(2)"), error.getClass().getSimpleName());
            assertEquals("close", recording.calls.get(recording.calls.size() - 1));
        }
    }

    @Test
    void givenAnErrorAndARollbackThatFails_whenItRuns_thenTheErrorIsThrownWithTheFailureSuppressedAndAutoCommitStaysOff() {
        Recording recording = new Recording("rollback");
        AssertionError error = new AssertionError("broken invariant");

        AssertionError thrown = assertThrows(AssertionError.class, () -> new Transactions(recording.dataSource).write(connection -> {
            throw error;
        }));

        assertSame(error, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertFalse(recording.calls.contains("setAutoCommit(true)"));
    }

    @Test
    void givenAConnectionOwnedByTheCaller_whenTheTransactionEnds_thenItIsNotClosedByTheTransaction() {
        Recording recording = new Recording();

        assertEquals("kept", Transactions.inTransaction(recording.connection, false, connection -> "kept"));

        assertFalse(recording.calls.contains("close"), "closing is the caller's: Transactions.close");
        Transactions.close(recording.connection);
        assertEquals("close", recording.calls.get(recording.calls.size() - 1));
    }

    @Test
    void givenNoConnection_whenAWorkIsStarted_thenItIsADatabaseExceptionAndTheWorkNeverRuns() {
        Recording recording = new Recording("getConnection");
        boolean[] ran = {false};

        DatabaseException thrown = assertThrows(DatabaseException.class, () -> new Transactions(recording.dataSource).read(connection -> {
            ran[0] = true;
            return null;
        }));

        assertEquals("08001", thrown.sqlState());
        assertTrue(!ran[0]);
    }
}
