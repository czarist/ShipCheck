package io.shipcheck.backend.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.db.DatabaseException;
import io.shipcheck.backend.engine.generic.GenericEngineAdapter;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.EngineAdapter;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.support.LogCapture;
import io.shipcheck.backend.support.Modules;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Start-up step 4 of docs/module-interface.md against a real PostgreSQL: a row of table {@code module} per
 * registered module with its version and state, written again on every call.
 */
@Tag("integration")
class ModuleRecorderIntegrationTest {

    private static ThrowawayDatabase db;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    @BeforeEach
    void emptyModules() throws SQLException {
        db.execute("DELETE FROM module");
    }

    private static ModuleRecorder recorder(DataSource dataSource, AnalyzerModule... extra) {
        List<AnalyzerModule> all = new java.util.ArrayList<>(List.of(new CoreModule()));
        all.addAll(List.of(extra));
        ModuleRecorder recorder = new ModuleRecorder();
        recorder.modules = new ModuleRegistry(all);
        recorder.engines = new EngineRegistry(List.of(new GenericEngineAdapter()));
        recorder.dataSource = dataSource;
        return recorder;
    }

    @Test
    void givenTheRegisteredModules_whenRecorded_thenEachHasARowWithItsVersionAndState() throws SQLException {
        ModuleDescriptor descriptor = Modules.descriptor("sample");
        AnalyzerModule unavailable = Modules.withHealth(descriptor, ModuleHealth.unavailable("rule table missing"));

        boolean written = recorder(db.dataSource(), unavailable).recordModules();

        assertTrue(written);
        assertEquals(List.of("core:0.1.0:ready", "sample:1.0.0:unavailable"), db.column("SELECT id || ':' || version || ':' || state FROM module ORDER BY id"));
    }

    @Test
    void givenRowsFromAnOlderStart_whenRecordedAgain_thenTheyAreUpdatedInPlace() throws SQLException {
        db.execute("INSERT INTO module VALUES ('core', '0.0.9', 'unavailable', '2026-01-01T00:00:00Z')");
        ModuleRecorder recorder = recorder(db.dataSource());

        assertTrue(recorder.recordModules());
        assertTrue(recorder.recordModules(), "idempotent");

        assertEquals(1, db.count("SELECT count(*) FROM module"));
        assertEquals("0.1.0:ready", db.scalar("SELECT version || ':' || state FROM module WHERE id = 'core'"));
        assertTrue(db.count("SELECT count(*) FROM module WHERE updated_at > '2026-06-01'") == 1);
    }

    @Test
    void givenADatabaseThatCannotBeReached_whenRecorded_thenItIsReportedAndNothingIsThrown() {
        DataSource unreachable = (DataSource) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    throw new SQLException("connection refused", "08001");
                });

        assertFalse(recorder(unreachable).recordModules());
    }

    @Test
    void givenADatabaseThatIsReachableButRefusesTheWrite_whenRecorded_thenTheStartFails() throws SQLException {
        try (ThrowawayDatabase broken = ThrowawayDatabase.create()) {
            broken.execute("DROP TABLE module CASCADE");

            IllegalStateException failure = assertThrows(IllegalStateException.class, () -> recorder(broken.dataSource()).recordModules());

            assertEquals("The modules could not be recorded in table module", failure.getMessage());
            DatabaseException cause = assertInstanceOf(DatabaseException.class, failure.getCause());
            assertEquals("42P01", cause.sqlState());
        }
    }

    /**
     * The write is one transaction like every other (F7): a failure on the second row rolls the first back, and the
     * connection that the pool hands out again, which this pool does not reset, is left as it was found.
     */
    @Test
    void givenAWriteThatFailsOnTheSecondRow_whenRecorded_thenTheFirstIsRolledBackAndTheConnectionIsAsFound() throws SQLException {
        try (ThrowawayDatabase refusing = ThrowawayDatabase.create(); Connection physical = refusing.dataSource().getConnection()) {
            refusing.execute("""
                    CREATE FUNCTION refuse_sample() RETURNS trigger LANGUAGE plpgsql AS
                    $$ BEGIN IF NEW.id = 'sample' THEN RAISE EXCEPTION 'refused'; END IF; RETURN NEW; END $$""");
            refusing.execute("CREATE TRIGGER refuse_sample BEFORE INSERT ON module FOR EACH ROW EXECUTE FUNCTION refuse_sample()");
            AnalyzerModule second = Modules.withHealth(Modules.descriptor("sample"), ModuleHealth.READY);

            IllegalStateException failure = assertThrows(
                    IllegalStateException.class, () -> recorder(handingOut(physical, false), second).recordModules());

            assertEquals("The modules could not be recorded in table module", failure.getMessage());
            assertEquals(0, refusing.count("SELECT count(*) FROM module"), "the row of core was rolled back with it");
            assertTrue(physical.getAutoCommit(), "auto-commit is on again");
            assertFalse(physical.isReadOnly());
            assertEquals(Connection.TRANSACTION_READ_COMMITTED, physical.getTransactionIsolation());
        }
    }

    @Test
    void givenAConnectionThatCannotBeClosedAfterTheCommit_whenRecorded_thenTheRowsAreThereAndTheResultIsTrue() throws SQLException {
        try (ThrowawayDatabase own = ThrowawayDatabase.create(); Connection physical = own.dataSource().getConnection();
                LogCapture log = new LogCapture()) {
            boolean written = recorder(handingOut(physical, true)).recordModules();

            assertTrue(written, "the rows are committed: a failing close is not a failing start");
            assertEquals(1, own.count("SELECT count(*) FROM module WHERE id = 'core'"));
            assertTrue(log.contains("A database connection could not be closed: SQLException"), log.lines().toString());
        }
    }

    /** A data source that always hands out the same connection and, when {@code failingClose}, fails to take it back. */
    private static DataSource handingOut(Connection physical, boolean failingClose) {
        ClassLoader loader = ModuleRecorderIntegrationTest.class.getClassLoader();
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
    void givenTheStartupEvent_whenItIsObserved_thenTheModulesAreRecorded() throws SQLException {
        recorder(db.dataSource()).onStart(null);

        assertEquals(1, db.count("SELECT count(*) FROM module WHERE id = 'core'"));
    }

    @Test
    void givenTheEngineAdapter_whenListed_thenGenericIsThere() {
        EngineAdapter generic = new GenericEngineAdapter();

        assertEquals("generic", generic.id());
        assertEquals(List.of("generic"), new EngineRegistry(List.of(generic)).adapters().stream().map(EngineAdapter::id).toList());
    }
}
