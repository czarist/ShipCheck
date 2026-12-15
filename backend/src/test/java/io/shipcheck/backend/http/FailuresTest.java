package io.shipcheck.backend.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.db.DatabaseException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.SQLException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** What the log may say about a failure: classes, SQLState and the first frames; never a message. */
@Tag("unit")
class FailuresTest {

    @Test
    void givenAFailureWithACauseChain_whenDescribed_thenEveryClassIsNamedAndNoMessageIsQuoted() {
        Throwable failure = new RuntimeException("outer secret", new UncheckedIOException("inner secret", new IOException("root secret")));

        String text = Failures.describe(failure);

        assertTrue(text.startsWith("java.lang.RuntimeException <- java.io.UncheckedIOException <- java.io.IOException; at "), text);
        assertFalse(text.contains("secret"), text);
    }

    @Test
    void givenADatabaseException_whenDescribed_thenItsSafeMessageIsKeptAndTheDriverRowIsNot() {
        DatabaseException failure = new DatabaseException(new SQLException("Failing row contains (secret)", "23505"));

        String text = Failures.describe(failure);

        assertTrue(text.startsWith("io.shipcheck.backend.db.DatabaseException [The database failed (SQLState 23505)]; at "), text);
        assertFalse(text.contains("secret"), text);
    }

    @Test
    void givenASqlException_whenDescribed_thenOnlyTheSqlStateIsKept() {
        String text = Failures.describe(new RuntimeException("x", new SQLException("Failing row contains (secret)", "23514")));

        assertTrue(text.contains("java.sql.SQLException [SQLState 23514]"), text);
        assertFalse(text.contains("secret"), text);
    }

    @Test
    void givenAFailureWhoseCauseIsItself_whenDescribed_thenTheLoopIsBroken() {
        RuntimeException failure = new RuntimeException("loop") {
            @Override
            public synchronized Throwable getCause() {
                return this;
            }
        };

        assertEquals(1, Failures.describe(failure).split(" <- ").length);
    }

    @Test
    void givenAVeryDeepChain_whenDescribed_thenOnlyTheFirstFiveCausesAreNamed() {
        Throwable failure = new IOException("0");
        for (int i = 1; i < 12; i++) {
            failure = new RuntimeException(Integer.toString(i), failure);
        }

        String chain = Failures.describe(failure).split("; at ")[0];

        assertEquals(5, chain.split(" <- ").length, chain);
    }

    @Test
    void givenAFailureWithoutAStackTrace_whenDescribed_thenThereIsNoPlace() {
        RuntimeException failure = new RuntimeException("x");
        failure.setStackTrace(new StackTraceElement[0]);

        assertEquals("java.lang.RuntimeException", Failures.describe(failure));
    }
}
