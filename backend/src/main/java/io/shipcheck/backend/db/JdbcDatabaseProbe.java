package io.shipcheck.backend.db;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Takes a connection from the pool and asks the server whether it is valid. Any failure, including
 * a pool that cannot connect within its acquisition timeout, means the database is down. The reason
 * goes to the local log only, on one line.
 */
@ApplicationScoped
public class JdbcDatabaseProbe implements DatabaseProbe {

    /** Seconds the server gets to answer the validity check. */
    static final int VALIDITY_TIMEOUT_SECONDS = 2;

    private static final Logger LOG = Logger.getLogger(JdbcDatabaseProbe.class);

    private final DataSource dataSource;

    @Inject
    public JdbcDatabaseProbe(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public boolean isUp() {
        try (Connection connection = dataSource.getConnection()) {
            return connection.isValid(VALIDITY_TIMEOUT_SECONDS);
        } catch (SQLException | RuntimeException e) {
            LOG.warnf("Database check failed: %s", e.getClass().getSimpleName());
            return false;
        }
    }
}
