package io.shipcheck.backend.http;

import io.shipcheck.backend.db.DatabaseException;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * What the log says about an unexpected failure: the classes of the failure and of its causes, the SQLState of a
 * database error, and the first frames of the stack. Never an exception message, because a message can quote
 * what the request or an analyzed file contained (a path, a project name, a fragment of a body, a row of the
 * database), and the log must not hold such text ({@code SECURITY.md}, "Analyzed inputs").
 */
public final class Failures {

    private static final int CAUSES = 5;
    private static final int FRAMES = 6;

    private Failures() {}

    public static String describe(Throwable failure) {
        StringBuilder text = new StringBuilder();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = failure;
        for (int depth = 0; current != null && depth < CAUSES && seen.add(current); depth++) {
            if (depth > 0) {
                text.append(" <- ");
            }
            text.append(current.getClass().getName());
            if (current instanceof DatabaseException database) {
                // its message is the SQLState and the name of a constraint of the schema, and nothing else
                text.append(" [").append(database.getMessage()).append(']');
            } else if (current instanceof SQLException sql) {
                text.append(" [SQLState ").append(sql.getSQLState()).append(']');
            }
            current = current.getCause();
        }
        StackTraceElement[] frames = failure.getStackTrace();
        if (frames.length > 0) {
            text.append("; at ");
            for (int i = 0; i < Math.min(FRAMES, frames.length); i++) {
                text.append(i == 0 ? "" : ", ").append(frames[i]);
            }
        }
        return text.toString();
    }
}
