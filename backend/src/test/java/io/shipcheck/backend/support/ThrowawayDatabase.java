package io.shipcheck.backend.support;

import io.shipcheck.backend.db.Transactions;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.ConfigProvider;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * A database of its own on the Compose PostgreSQL server (the server of {@code quarkus.datasource.*}), dropped on
 * {@link #close()}, so a test can break its rows and its schema without touching the development database or the
 * other tests. {@link #create()} applies every migration; {@link #createEmpty()} leaves that to the application
 * under test. The database is created and dropped through the server's maintenance database {@code postgres}, never
 * through the development database.
 *
 * <p>A database is also dropped when the JVM ends without having closed it (one shutdown hook for all of them), and
 * {@link #dropStale()} removes the ones that an earlier run left when it was killed.
 *
 * <p>The server, user and password come from the environment variables the Compose service sets
 * ({@code QUARKUS_DATASOURCE_*}) before the configuration, because a {@code @QuarkusTest} sets
 * {@code quarkus.datasource.jdbc.url} as a system property that points at the database of its own application.
 */
public final class ThrowawayDatabase implements AutoCloseable {

    /** The name of every database a test creates; {@link Fixtures#reset()} refuses to empty any other. */
    public static final String PREFIX = "shipcheck_it_";

    /** The comment of a database that a run created: the marker and the time of creation in epoch milliseconds. */
    private static final String COMMENT_MARKER = "shipcheck-test ";

    /**
     * The names {@link #dropStale()} may drop: the prefix and the twelve hex digits that {@link #createEmpty()} adds,
     * and nothing else (the databases of other prefixes are the business of the test that made them).
     */
    private static final Pattern DROPPABLE = Pattern.compile(Pattern.quote(PREFIX) + "[0-9a-f]{12}");

    /**
     * How old a database must be before {@link #dropStale()} takes it: a run in progress that holds no session at
     * this very moment (a test between two statements, a long test of another process on the same server) must not
     * lose its database. The longest full run of the backend tests is a few minutes.
     */
    static final Duration STALE_AFTER = Duration.ofHours(2);

    /** The SQLSTATE of {@code DROP DATABASE} on a database that other sessions are connected to (object_in_use). */
    private static final String OBJECT_IN_USE = "55006";

    private static final Set<ThrowawayDatabase> OPEN = ConcurrentHashMap.newKeySet();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(ThrowawayDatabase::dropAllOpen, "throwaway-databases"));
    }

    private final String adminUrl;
    private final String user;
    private final String password;
    private final String name;
    private final PGSimpleDataSource dataSource = new PGSimpleDataSource();

    private ThrowawayDatabase(String serverUrl, String user, String password, String name) {
        this.adminUrl = serverUrl + "postgres";
        this.user = user;
        this.password = password;
        this.name = name;
        dataSource.setUrl(serverUrl + name);
        dataSource.setUser(user);
        dataSource.setPassword(password);
    }

    /** Creates the database and applies {@code classpath:db/migration}. */
    public static ThrowawayDatabase create() {
        ThrowawayDatabase database = createEmpty();
        try {
            database.flyway().migrate();
        } catch (RuntimeException e) {
            database.close();
            throw e;
        }
        return database;
    }

    /** Creates an empty database (UTF-8, like the one the application expects). */
    public static ThrowawayDatabase createEmpty() {
        return createEmpty(PREFIX);
    }

    /** As {@link #createEmpty()} with another name prefix, to prove what a guard on the name refuses. */
    static ThrowawayDatabase createEmpty(String prefix) {
        return createEmpty(prefix, "ENCODING 'UTF8'");
    }

    /**
     * An empty database of another encoding (for example {@code LATIN1} or {@code SQL_ASCII}), to prove that the
     * schema refuses it. The collation is {@code C}, which every encoding accepts.
     */
    public static ThrowawayDatabase createEmptyWithEncoding(String encoding) {
        if (!encoding.matches("[A-Z0-9_]+")) {
            throw new IllegalArgumentException("not an encoding name: " + encoding);
        }
        return createEmpty(PREFIX, "ENCODING '" + encoding + "' LOCALE 'C'");
    }

    private static ThrowawayDatabase createEmpty(String prefix, String options) {
        Server server = Server.configured();
        byte[] random = new byte[6];
        new SecureRandom().nextBytes(random);
        String name = prefix + HexFormat.of().formatHex(random);
        try (Connection admin = DriverManager.getConnection(server.url + "postgres", server.user, server.password);
                Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name + " " + options + " TEMPLATE template0");
            statement.execute("COMMENT ON DATABASE " + name + " IS '" + COMMENT_MARKER + Instant.now().toEpochMilli() + "'");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot create the throwaway database", e);
        }
        ThrowawayDatabase database = new ThrowawayDatabase(server.url, server.user, server.password, name);
        OPEN.add(database);
        return database;
    }

    /** A connection to the maintenance database, for the tests of this support code that stage databases by hand. */
    static Connection admin() throws SQLException {
        Server server = Server.configured();
        return DriverManager.getConnection(server.url + "postgres", server.user, server.password);
    }

    /** A connection to the named database of the same server (a session that {@link #dropStale()} must respect). */
    static Connection connectTo(String database) throws SQLException {
        Server server = Server.configured();
        return DriverManager.getConnection(server.url + database, server.user, server.password);
    }

    /** The server of the Compose service: the URL up to and including the last slash, the user and the password. */
    private record Server(String url, String user, String password) {

        static Server configured() {
            String configured = setting("QUARKUS_DATASOURCE_JDBC_URL", "quarkus.datasource.jdbc.url");
            return new Server(
                    configured.substring(0, configured.lastIndexOf('/') + 1),
                    setting("QUARKUS_DATASOURCE_USERNAME", "quarkus.datasource.username"),
                    setting("QUARKUS_DATASOURCE_PASSWORD", "quarkus.datasource.password"));
        }
    }

    private static String setting(String variable, String property) {
        String value = System.getenv(variable);
        return value != null ? value : ConfigProvider.getConfig().getValue(property, String.class);
    }

    /**
     * Drops the databases that an earlier run left (it was killed before its hook ran): the name must be the prefix
     * and twelve hex digits, and the database must be older than {@link #STALE_AFTER} (by the creation time in its
     * comment; one without a comment is from before the comment existed and counts as old). The databases of other
     * names are never touched.
     *
     * <p>Whether a session is connected is decided by PostgreSQL inside {@code DROP DATABASE} itself, which takes the
     * lock of the database and refuses (SQLSTATE 55006) while another session is connected, without {@code FORCE}: a
     * check made first on another statement, and then a forced drop, would drop the database of a session that
     * connected in between. What is not atomic is the age: the comment is read when the candidates are listed, and a
     * database that is created, named like a test database and older than the limit by its comment cannot be told from
     * a stale one.
     *
     * @return the names that were dropped, sorted
     */
    public static List<String> dropStale() {
        return dropStale(STALE_AFTER);
    }

    private static List<String> dropStale(Duration minimumAge) {
        Server server = Server.configured();
        Set<String> dropped = new TreeSet<>();
        long limit = Instant.now().minus(minimumAge).toEpochMilli();
        try (Connection admin = DriverManager.getConnection(server.url + "postgres", server.user, server.password)) {
            List<String> candidates = new ArrayList<>();
            try (PreparedStatement statement = admin.prepareStatement(
                            "SELECT d.datname, coalesce(shobj_description(d.oid, 'pg_database'), '') "
                                    + "FROM pg_database d WHERE d.datname LIKE 'shipcheck\\_it\\_%' ORDER BY d.datname");
                    ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    if (DROPPABLE.matcher(rows.getString(1)).matches() && createdBefore(rows.getString(2), limit)) {
                        candidates.add(rows.getString(1));
                    }
                }
            }
            for (String candidate : candidates) {
                try (Statement statement = admin.createStatement()) {
                    statement.execute("DROP DATABASE IF EXISTS " + candidate);
                    dropped.add(candidate);
                } catch (SQLException e) {
                    if (!OBJECT_IN_USE.equals(e.getSQLState())) {
                        throw e;
                    }
                    // a session is connected: the database is in use, so it is not stale
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot drop the stale throwaway databases", e);
        }
        return List.copyOf(dropped);
    }

    private static boolean createdBefore(String comment, long limit) {
        if (!comment.startsWith(COMMENT_MARKER)) {
            return true;
        }
        try {
            return Long.parseLong(comment.substring(COMMENT_MARKER.length())) < limit;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /** The body of the shutdown hook: every database that was created and not closed is dropped. */
    static void dropAllOpen() {
        for (ThrowawayDatabase database : List.copyOf(OPEN)) {
            try {
                database.close();
            } catch (RuntimeException e) {
                // the JVM is ending: a database that cannot be dropped now is the business of dropStale() later
            }
        }
    }

    /** The names of the databases that this JVM created and has not closed. */
    static Set<String> openNames() {
        Set<String> names = new TreeSet<>();
        for (ThrowawayDatabase database : OPEN) {
            names.add(database.name);
        }
        return names;
    }

    public String name() {
        return name;
    }

    public String user() {
        return user;
    }

    public String password() {
        return password;
    }

    /** The JDBC URL of the database, for an application that connects to it. */
    public String jdbcUrl() {
        return dataSource.getUrl();
    }

    public Flyway flyway() {
        return Flyway.configure()
                .dataSource(dataSource.getUrl(), user, password)
                .locations("classpath:db/migration")
                .load();
    }

    public DataSource dataSource() {
        return dataSource;
    }

    public Transactions transactions() {
        return new Transactions(dataSource);
    }

    public Fixtures fixtures() {
        return new Fixtures(dataSource);
    }

    /** One statement in its own transaction; the {@code SQLException} is the database's answer. */
    public void execute(String sql, Object... parameters) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            statement.execute();
        }
    }

    /** The first column of the first row. */
    public String scalar(String sql, Object... parameters) throws SQLException {
        List<String> column = column(sql, parameters);
        return column.isEmpty() ? null : column.get(0);
    }

    public long count(String sql, Object... parameters) throws SQLException {
        return Long.parseLong(scalar(sql, parameters));
    }

    /** The first column of every row, as text. */
    public List<String> column(String sql, Object... parameters) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            List<String> values = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    values.add(rows.getString(1));
                }
            }
            return values;
        }
    }

    @Override
    public void close() {
        try (Connection admin = DriverManager.getConnection(adminUrl, user, password);
                Statement statement = admin.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
            OPEN.remove(this);
        } catch (SQLException e) {
            throw new IllegalStateException("cannot drop the throwaway database " + name, e);
        }
    }
}
