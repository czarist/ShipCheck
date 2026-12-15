package io.shipcheck.backend.core;

import io.quarkus.runtime.StartupEvent;
import io.shipcheck.backend.db.DatabaseException;
import io.shipcheck.backend.db.Transactions;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Step 4 of "Start-up" in docs/module-interface.md: a row of table {@code module} per module, with its
 * version and state, inserted or updated, so that runs and findings can refer to it.
 *
 * <p>Injecting both registries validates every descriptor (R1 to R9), so a defect in a module stops
 * the application here. A database that cannot be reached at start does not stop it here, but with the
 * shipped configuration ({@code quarkus.flyway.migrate-at-start=true}) it never gets this far: Flyway needs the
 * database first and the start fails before anything is served ({@code it/UnreachableDatabaseIT}). The branch
 * that logs a warning and continues is reached only when the migrations are off (then the application serves
 * 503 on {@code /health} as B2 documents, {@code HealthWithoutDatabaseTest}) or when the database is lost
 * between the migration and this step; the rows are then written by {@link #recordModules()} before the first
 * run needs them. A database that is reachable but refuses the write does stop the start.
 */
@ApplicationScoped
public class ModuleRecorder {

    private static final Logger LOG = Logger.getLogger(ModuleRecorder.class);

    private static final String UPSERT = """
            INSERT INTO module (id, version, state, updated_at) VALUES (?, ?, ?, ?)
            ON CONFLICT (id) DO UPDATE SET version = EXCLUDED.version, state = EXCLUDED.state,
                updated_at = EXCLUDED.updated_at""";

    @Inject
    ModuleRegistry modules;

    @Inject
    EngineRegistry engines;

    @Inject
    DataSource dataSource;

    void onStart(@Observes StartupEvent event) {
        LOG.infof("%d modules, %d engine adapters", modules.modules().size(), engines.adapters().size());
        recordModules();
    }

    /**
     * Writes the rows. Idempotent: the pipeline calls it again before a run in case the database was
     * not there at start.
     *
     * @return false when the database cannot be reached, true when the rows are written
     */
    public boolean recordModules() {
        Connection connection;
        try {
            connection = dataSource.getConnection();
        } catch (SQLException | RuntimeException e) {
            LOG.warnf("Modules not recorded yet: the database cannot be reached (%s)", e.getClass().getSimpleName());
            return false;
        }
        try {
            // the transaction of every other write: rolled back when it fails, and the connection handed back as found
            Transactions.inTransaction(connection, false, transaction -> {
                Timestamp now = Timestamp.from(Instant.now().truncatedTo(ChronoUnit.MILLIS));
                try (PreparedStatement statement = transaction.prepareStatement(UPSERT)) {
                    for (RegisteredModule module : modules.modules()) {
                        statement.setString(1, module.id());
                        statement.setString(2, module.descriptor().version());
                        statement.setString(3, module.state().wire());
                        statement.setTimestamp(4, now);
                        statement.executeUpdate();
                    }
                }
                return null;
            });
            return true;
        } catch (DatabaseException e) {
            throw new IllegalStateException("The modules could not be recorded in table module", e);
        } finally {
            Transactions.close(connection);
        }
    }
}
