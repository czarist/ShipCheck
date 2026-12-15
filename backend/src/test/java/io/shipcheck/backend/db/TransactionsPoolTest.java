package io.shipcheck.backend.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agroal.api.AgroalDataSource;
import io.agroal.api.configuration.supplier.AgroalDataSourceConfigurationSupplier;
import io.agroal.api.security.NamePrincipal;
import io.agroal.api.security.SimplePassword;
import io.shipcheck.backend.http.Failures;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@link Transactions} on the real Agroal pool, with one connection only, so every borrower gets the very connection
 * the previous work used: whatever the wrapper does not put back (auto-commit, read-only, isolation) is seen by the
 * next one. The call-sequence test ({@code TransactionsTest}) shows what is called; this one shows the result on a
 * real driver and a real database, including what a database failure leaves in the exception.
 */
@Tag("integration")
class TransactionsPoolTest {

    private static final String MARKER = "secret-path-marker/ü.bin";

    private static ThrowawayDatabase db;
    private static AgroalDataSource pool;
    private static Transactions transactions;

    @BeforeAll
    static void openThePool() throws SQLException {
        db = ThrowawayDatabase.create();
        pool = AgroalDataSource.from(new AgroalDataSourceConfigurationSupplier()
                .connectionPoolConfiguration(cp -> cp.initialSize(0)
                        .minSize(0)
                        .maxSize(1)
                        .acquisitionTimeout(Duration.ofSeconds(3))
                        .connectionFactoryConfiguration(factory -> factory.jdbcUrl(db.jdbcUrl())
                                .credential(new NamePrincipal(db.user()))
                                .credential(new SimplePassword(db.password())))));
        transactions = new Transactions(pool);
    }

    @AfterAll
    static void closeThePool() {
        pool.close();
        db.close();
    }

    /** What the next borrower of the only connection finds. */
    private static void assertConnectionIsAsFound() throws SQLException {
        try (Connection connection = pool.getConnection()) {
            assertTrue(connection.getAutoCommit(), "auto-commit is on again");
            assertFalse(connection.isReadOnly(), "the connection is read-write again");
            assertEquals(Connection.TRANSACTION_READ_COMMITTED, connection.getTransactionIsolation());
        }
    }

    /**
     * The Agroal pool resets a connection itself when it takes it back (removing the call from {@code Transactions}
     * leaves the tests above green), so this is the pool that does not: one real connection handed out again and
     * again, close() doing nothing. What the wrapper leaves on it is what the next work finds.
     */
    @Test
    void givenAPoolThatNeverResetsTheConnection_whenWorkReturnsOrFails_thenTheWrapperLeavesItAutoCommitReadWriteAndReadCommitted()
            throws SQLException {
        try (Connection physical = db.dataSource().getConnection()) {
            Transactions shared = new Transactions(handingOut(physical));

            shared.read(connection -> 1);
            assertAsFound(physical);
            shared.write(connection -> 1);
            assertAsFound(physical);
            assertThrows(IllegalStateException.class, () -> shared.read(connection -> {
                throw new IllegalStateException("the work failed");
            }));
            assertAsFound(physical);
            assertThrows(DatabaseException.class, () -> shared.write(connection -> {
                try (PreparedStatement statement = connection.prepareStatement("SELECT 1/0")) {
                    return statement.executeQuery();
                }
            }));
            assertAsFound(physical);
        }
    }

    /**
     * A close() that fails after the commit (a pool that cannot take the connection back) must not turn a committed
     * write into a failure: the client would repeat a POST that had worked. The row is there and the result is
     * returned, on a real driver.
     */
    @Test
    void givenACloseThatFailsAfterTheCommit_whenAWriteReturns_thenTheRowIsCommittedAndTheResultIsReturned() throws SQLException {
        try (Connection physical = db.dataSource().getConnection()) {
            Transactions failingToClose = new Transactions(handingOut(physical, true));

            int inserted = failingToClose.write(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO module (id, version, state, updated_at) VALUES ('closed_late', '0.1.0', 'ready', now())")) {
                    return statement.executeUpdate();
                }
            });

            assertEquals(1, inserted);
            assertEquals(1, db.count("SELECT count(*) FROM module WHERE id = 'closed_late'"));
            assertEquals("answer", failingToClose.read(connection -> "answer"));
            assertAsFound(physical);
        }
    }

    /** An Error of the work: the insert is rolled back, the Error is the same one, and the connection is as found. */
    @Test
    void givenAnErrorFromTheWork_whenItRollsBack_thenNoRowStaysTheErrorIsRethrownAndTheConnectionIsAsFound() throws SQLException {
        try (Connection physical = db.dataSource().getConnection()) {
            Transactions shared = new Transactions(handingOut(physical));
            AssertionError error = new AssertionError("broken invariant");

            AssertionError thrown = assertThrows(AssertionError.class, () -> shared.write(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO module (id, version, state, updated_at) VALUES ('error_rolled_back', '0.1.0', 'ready', now())")) {
                    statement.executeUpdate();
                }
                throw error;
            }));

            assertSame(error, thrown);
            assertEquals(0, db.count("SELECT count(*) FROM module WHERE id = 'error_rolled_back'"));
            assertAsFound(physical);
        }
    }

    private static void assertAsFound(Connection connection) throws SQLException {
        assertTrue(connection.getAutoCommit(), "auto-commit is on again");
        assertFalse(connection.isReadOnly(), "the connection is read-write again");
        assertEquals(Connection.TRANSACTION_READ_COMMITTED, connection.getTransactionIsolation());
    }

    /** A data source that always hands out the same connection and ignores close(). */
    private static DataSource handingOut(Connection physical) {
        return handingOut(physical, false);
    }

    /** The same, with a close() that throws when {@code failingClose} is set. */
    private static DataSource handingOut(Connection physical, boolean failingClose) {
        ClassLoader loader = TransactionsPoolTest.class.getClassLoader();
        Connection shared = (Connection) Proxy.newProxyInstance(loader, new Class<?>[] {Connection.class}, (proxy, method, args) -> {
            if (method.getName().equals("close")) {
                if (failingClose) {
                    throw new SQLException("the pool cannot take the connection back", "08006");
                }
                return null;
            }
            try {
                return method.invoke(physical, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
        return (DataSource) Proxy.newProxyInstance(loader, new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
            if (method.getName().equals("getConnection")) {
                return shared;
            }
            throw new UnsupportedOperationException(method.getName());
        });
    }

    @Test
    void givenARead_whenItReturns_thenTheNextBorrowerFindsAutoCommitReadWriteAndReadCommitted() throws SQLException {
        long answer = transactions.read(connection -> {
            assertFalse(connection.getAutoCommit());
            assertTrue(connection.isReadOnly());
            assertEquals(Connection.TRANSACTION_REPEATABLE_READ, connection.getTransactionIsolation());
            return 42L;
        });

        assertEquals(42L, answer);
        assertConnectionIsAsFound();
    }

    @Test
    void givenAWrite_whenItReturns_thenTheNextStatementOnTheSameConnectionCommitsByItself() throws SQLException {
        transactions.write(connection -> {
            assertFalse(connection.getAutoCommit());
            try (PreparedStatement statement = connection.prepareStatement("INSERT INTO module (id, version, state, updated_at) VALUES ('first', '0.1.0', 'ready', now())")) {
                return statement.executeUpdate();
            }
        });
        assertConnectionIsAsFound();

        // a statement of the next borrower, on its own, without a commit: it must be visible to every other session
        try (Connection connection = pool.getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO module (id, version, state, updated_at) VALUES ('second', '0.1.0', 'ready', now())")) {
            statement.executeUpdate();
        }

        assertEquals(2, db.count("SELECT count(*) FROM module WHERE id IN ('first', 'second')"));
    }

    @Test
    void givenAWriteThatFails_whenItIsRolledBack_thenNothingStaysAndTheConnectionIsAsFound() throws SQLException {
        assertThrows(IllegalStateException.class, () -> transactions.write(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("INSERT INTO module (id, version, state, updated_at) VALUES ('rolled_back', '0.1.0', 'ready', now())")) {
                statement.executeUpdate();
            }
            throw new IllegalStateException("the work failed after its insert");
        }));

        assertEquals(0, db.count("SELECT count(*) FROM module WHERE id = 'rolled_back'"));
        assertConnectionIsAsFound();
    }

    @Test
    void givenACheckViolationThatQuotesAPath_whenItFails_thenTheDatabaseExceptionHoldsTheSqlStateAndTheConstraintOnly() throws SQLException {
        DatabaseException failure = assertThrows(DatabaseException.class, () -> transactions.write(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO artifact (id, run_id, path, size_bytes) VALUES (gen_random_uuid(), gen_random_uuid(), ?, -1)")) {
                statement.setString(1, MARKER);
                return statement.executeUpdate();
            }
        }));

        assertEquals("23514", failure.sqlState());
        assertEquals("artifact_size_not_negative", failure.constraint());
        assertEquals("The database failed (SQLState 23514, constraint artifact_size_not_negative)", failure.getMessage());
        assertNull(failure.getCause(), "the driver's exception quotes the row and is not chained");
        assertEquals(0, failure.getSuppressed().length);
        assertFalse(Failures.describe(failure).contains("secret-path-marker"));
        assertConnectionIsAsFound();
    }

    @Test
    void givenAUniqueViolationThatQuotesAPath_whenItFails_thenTheConstraintIsTheNameOfTheIndex() throws SQLException {
        db.execute("INSERT INTO project (id, name, created_at) VALUES ('018f0000-0000-7000-8000-000000000001', 'P', now())");
        db.execute("INSERT INTO analysis_run (id, project_id, status, input_kind, input_path, created_at)"
                + " VALUES ('018f0000-0000-7000-8000-000000000002', '018f0000-0000-7000-8000-000000000001', 'queued', 'folder', '/b', now())");
        String insert = "INSERT INTO artifact (id, run_id, path, size_bytes) VALUES (gen_random_uuid(), '018f0000-0000-7000-8000-000000000002', ?, 1)";
        transactions.write(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(insert)) {
                statement.setString(1, MARKER);
                return statement.executeUpdate();
            }
        });

        DatabaseException failure = assertThrows(DatabaseException.class, () -> transactions.write(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(insert)) {
                statement.setString(1, MARKER);
                return statement.executeUpdate();
            }
        }));

        assertEquals("The database failed (SQLState 23505, constraint artifact_path_once)", failure.getMessage());
        assertFalse(failure.getMessage().contains("secret-path-marker"));
    }

    @Test
    void givenADriverErrorWithoutServerDetail_whenItFails_thenTheDatabaseExceptionHasNoConstraint() {
        DatabaseException failure = assertThrows(DatabaseException.class, () -> transactions.read(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM table_that_does_not_exist")) {
                return statement.executeQuery();
            }
        }));

        assertEquals("42P01", failure.sqlState());
        assertNull(failure.constraint());
        assertEquals("The database failed (SQLState 42P01)", failure.getMessage());
    }
}
