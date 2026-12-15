package io.shipcheck.backend.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class JdbcDatabaseProbeTest {

    private final AtomicInteger closed = new AtomicInteger();
    private final AtomicInteger validityTimeout = new AtomicInteger();

    private Connection connection(boolean valid, boolean failsToValidate) {
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "isValid" -> {
                    validityTimeout.set((Integer) args[0]);
                    if (failsToValidate) {
                        throw new SQLException("connection reset");
                    }
                    return valid;
                }
                case "close" -> {
                    closed.incrementAndGet();
                    return null;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            }
        });
    }

    private static DataSource source(ConnectionSupplier supplier) {
        return (DataSource) Proxy.newProxyInstance(
                JdbcDatabaseProbeTest.class.getClassLoader(), new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getConnection")) {
                        return supplier.get();
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    @FunctionalInterface
    private interface ConnectionSupplier {
        Connection get() throws SQLException;
    }

    @Test
    void givenAValidConnection_whenProbed_thenTheDatabaseIsUpAndTheConnectionIsReturned() {
        JdbcDatabaseProbe probe = new JdbcDatabaseProbe(source(() -> connection(true, false)));

        assertTrue(probe.isUp());
        assertEquals(1, closed.get());
        assertEquals(JdbcDatabaseProbe.VALIDITY_TIMEOUT_SECONDS, validityTimeout.get());
    }

    @Test
    void givenAConnectionTheServerCallsInvalid_whenProbed_thenTheDatabaseIsDown() {
        JdbcDatabaseProbe probe = new JdbcDatabaseProbe(source(() -> connection(false, false)));

        assertFalse(probe.isUp());
        assertEquals(1, closed.get());
    }

    @Test
    void givenAValidityCheckThatFails_whenProbed_thenTheDatabaseIsDownAndTheConnectionIsStillReturned() {
        JdbcDatabaseProbe probe = new JdbcDatabaseProbe(source(() -> connection(true, true)));

        assertFalse(probe.isUp());
        assertEquals(1, closed.get());
    }

    @Test
    void givenAPoolThatCannotConnect_whenProbed_thenTheDatabaseIsDown() {
        JdbcDatabaseProbe probe = new JdbcDatabaseProbe(source(() -> {
            throw new SQLException("connection refused");
        }));

        assertFalse(probe.isUp());
    }

    @Test
    void givenAPoolThatThrowsARuntimeException_whenProbed_thenTheDatabaseIsDownToo() {
        JdbcDatabaseProbe probe = new JdbcDatabaseProbe(source(() -> {
            throw new IllegalStateException("acquisition timeout");
        }));

        assertFalse(probe.isUp());
    }
}
