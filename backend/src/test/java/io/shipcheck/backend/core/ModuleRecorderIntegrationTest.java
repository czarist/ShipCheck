package io.shipcheck.backend.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.EngineAdapter;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.engine.generic.GenericEngineAdapter;
import io.shipcheck.backend.support.Modules;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.lang.reflect.Proxy;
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
            assertTrue(failure.getCause() instanceof SQLException);
        }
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
