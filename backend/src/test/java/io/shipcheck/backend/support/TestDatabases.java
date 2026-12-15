package io.shipcheck.backend.support;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Which databases a test may touch. Tests empty tables, insert rows and run raw SQL, so they fail closed: a
 * database is one that a test created ({@link ThrowawayDatabase#PREFIX}), or the one that nothing listens on
 * ({@link #UNREACHABLE_URL}, the profile of {@code HealthWithoutDatabaseTest}); anything else, the development
 * database of the same Compose PostgreSQL above all, is refused by the guard at the start of every
 * {@code @QuarkusTest} ({@link TestDatabaseGuard}), by {@link Fixtures} and by the database routes of
 * {@link TestSupportResource}.
 */
public final class TestDatabases {

    /** The database that a test profile points at on purpose and that nothing listens on (port 1 is refused at once). */
    public static final String UNREACHABLE_URL = "jdbc:postgresql://127.0.0.1:1/shipcheck_unreachable";

    private TestDatabases() {}

    /**
     * The database name of a PostgreSQL JDBC URL: what follows the last slash of the part before the parameters
     * (a parameter may hold a slash itself: {@code .../shipcheck?x=/shipcheck_it_a} is the database
     * {@code shipcheck}); null if none.
     */
    static String nameOf(String jdbcUrl) {
        if (jdbcUrl == null) {
            return null;
        }
        int parameters = jdbcUrl.indexOf('?');
        String withoutParameters = parameters < 0 ? jdbcUrl : jdbcUrl.substring(0, parameters);
        int slash = withoutParameters.lastIndexOf('/');
        if (slash < 0) {
            return null;
        }
        return withoutParameters.substring(slash + 1);
    }

    /** True for the name of a database that a test created. */
    static boolean isTestDatabase(String name) {
        return name != null && name.startsWith(ThrowawayDatabase.PREFIX);
    }

    /** Throws unless {@code name} is the name of a database that a test created. */
    static void requireTestDatabase(String name) {
        if (!isTestDatabase(name)) {
            throw new IllegalStateException("refusing to use database '" + name + "': only databases named "
                    + ThrowawayDatabase.PREFIX + "* are test databases");
        }
    }

    /**
     * Throws unless the URL is that of a test database, or is exactly {@link #UNREACHABLE_URL}. Nothing about the
     * credentials is looked at or printed.
     */
    static void requireTestUrl(String jdbcUrl) {
        if (UNREACHABLE_URL.equals(jdbcUrl) || isTestDatabase(nameOf(jdbcUrl))) {
            return;
        }
        throw new IllegalStateException("refusing to run the tests on database '" + nameOf(jdbcUrl)
                + "': only databases named " + ThrowawayDatabase.PREFIX + "* (and the unreachable one of the no-database profile)"
                + " are test databases; the test environment sets quarkus.datasource.jdbc.url itself");
    }

    /** Throws unless the connection is on a database that a test created. */
    static void requireTestDatabase(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT current_database()");
                ResultSet rows = statement.executeQuery()) {
            rows.next();
            requireTestDatabase(rows.getString(1));
        }
    }
}
