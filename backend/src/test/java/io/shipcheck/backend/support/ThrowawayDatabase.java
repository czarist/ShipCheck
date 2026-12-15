package io.shipcheck.backend.support;

import io.shipcheck.backend.db.Transactions;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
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
 * <p>The server, user and password come from the environment variables the Compose service sets
 * ({@code QUARKUS_DATASOURCE_*}) before the configuration, because a {@code @QuarkusTest} sets
 * {@code quarkus.datasource.jdbc.url} as a system property that points at the database of its own application.
 */
public final class ThrowawayDatabase implements AutoCloseable {

    /** The name of every database a test creates; {@link Fixtures#reset()} refuses to empty any other. */
    public static final String PREFIX = "shipcheck_it_";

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
        String configured = setting("QUARKUS_DATASOURCE_JDBC_URL", "quarkus.datasource.jdbc.url");
        String serverUrl = configured.substring(0, configured.lastIndexOf('/') + 1);
        String user = setting("QUARKUS_DATASOURCE_USERNAME", "quarkus.datasource.username");
        String password = setting("QUARKUS_DATASOURCE_PASSWORD", "quarkus.datasource.password");
        byte[] random = new byte[6];
        new SecureRandom().nextBytes(random);
        String name = prefix + HexFormat.of().formatHex(random);
        try (Connection admin = DriverManager.getConnection(serverUrl + "postgres", user, password);
                Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name + " ENCODING 'UTF8' TEMPLATE template0");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot create the throwaway database", e);
        }
        return new ThrowawayDatabase(serverUrl, user, password, name);
    }

    private static String setting(String variable, String property) {
        String value = System.getenv(variable);
        return value != null ? value : ConfigProvider.getConfig().getValue(property, String.class);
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
        } catch (SQLException e) {
            throw new IllegalStateException("cannot drop the throwaway database " + name, e);
        }
    }
}
