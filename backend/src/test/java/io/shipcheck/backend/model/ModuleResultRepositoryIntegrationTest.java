package io.shipcheck.backend.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunResultSink;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import io.shipcheck.backend.model.ModuleResultRepository.Lookup;
import io.shipcheck.backend.model.ModuleResultRepository.Status;
import io.shipcheck.backend.model.Views.ModuleRunView;
import io.shipcheck.backend.model.Views.RunView;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.SkippedEntry;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The result document of a module in PostgreSQL (docs/api.md, "GET /runs/{runId}/modules/{moduleId}/result"): the
 * lookup in the order of the checks of the contract, the constraints of {@code V4__module_result.sql}, the storage in
 * the transaction of the module's end, {@code hasResult} of a module of a run, and the skipped entries that a module
 * receives from the ingestion's findings.
 */
@Tag("integration")
class ModuleResultRepositoryIntegrationTest {

    private static final String CREATED = "2026-12-15T10:00:00Z";
    private static final String DOCUMENT = "{\"expected\": 7, \"manifestState\": \"ok\"}";

    private static ThrowawayDatabase db;
    private static ModuleResultRepository results;
    private static RunRepository runs;
    private static RunLifecycle lifecycle;
    private static ArtifactRepository artifacts;
    private static Fixtures fixtures;

    UUID project;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
        results = new ModuleResultRepository(db.transactions());
        runs = new RunRepository(db.transactions());
        lifecycle = new RunLifecycle(db.transactions());
        artifacts = new ArtifactRepository(db.transactions());
        fixtures = db.fixtures();
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    @BeforeEach
    void emptyModel() {
        fixtures.reset();
        project = fixtures.project("Starfall", CREATED);
    }

    private UUID runWithModule(String runStatus, String moduleStatus, String schema, String document) throws SQLException {
        UUID run = fixtures.run(project, runStatus, CREATED);
        fixtures.runModule(run, 0, "build_integrity", moduleStatus);
        if (schema != null) {
            db.execute(
                    "INSERT INTO module_result (run_id, module_id, schema, document) VALUES (?, 'build_integrity', ?, ?::jsonb)",
                    run,
                    schema,
                    document);
        }
        return run;
    }

    // ---- the lookup ------------------------------------------------------------------------------------

    @Test
    void givenACompletedModuleWithADocument_whenLookedUp_thenItIsFoundWithTheVersionOfTheRun() throws SQLException {
        UUID run = runWithModule("completed", "completed", "build_integrity.summary/1", DOCUMENT);

        Lookup lookup = results.find(run, "build_integrity");

        assertEquals(Status.FOUND, lookup.status());
        assertEquals(run.toString(), lookup.view().runId());
        assertEquals("build_integrity", lookup.view().moduleId());
        assertEquals("0.1.0", lookup.view().moduleVersion());
        assertEquals("build_integrity.summary/1", lookup.view().schema());
        assertEquals(Map.of("expected", 7, "manifestState", "ok"), lookup.view().document());
    }

    @Test
    void givenARunThatDoesNotExist_whenLookedUp_thenTheRunIsNotFoundEvenForAMalformedModuleId() {
        assertEquals(Status.RUN_NOT_FOUND, results.find(UUID.randomUUID(), "build_integrity").status());
        assertEquals(Status.RUN_NOT_FOUND, results.find(UUID.randomUUID(), null).status());
    }

    @Test
    void givenAMalformedModuleId_whenTheRunExists_thenTheModuleIsNotFound() {
        UUID run = fixtures.run(project, "completed", CREATED);

        assertEquals(Status.NOT_FOUND, results.find(run, null).status());
    }

    @Test
    void givenACompletedModuleWithoutADocument_whenLookedUp_thenItIsNotFound() throws SQLException {
        UUID run = runWithModule("completed", "completed", null, null);

        assertEquals(Status.NOT_FOUND, results.find(run, "build_integrity").status());
    }

    @Test
    void givenAFailedOrSkippedModule_whenLookedUp_thenItIsNotFoundWhateverIsStored() throws SQLException {
        UUID failed = runWithModule("completed", "failed", "build_integrity.summary/1", DOCUMENT);
        UUID skipped = runWithModule("completed", "skipped", "build_integrity.summary/1", DOCUMENT);

        assertEquals(Status.NOT_FOUND, results.find(failed, "build_integrity").status());
        assertEquals(Status.NOT_FOUND, results.find(skipped, "build_integrity").status());
    }

    @Test
    void givenARunBeingProcessed_whenTheModuleHasNotEnded_thenItIsInProgress() throws SQLException {
        UUID queued = fixtures.run(project, "queued", CREATED);
        UUID runningWithoutRow = fixtures.run(project, "running", CREATED);
        UUID runningModule = runWithModule("running", "running", null, null);

        assertEquals(Status.IN_PROGRESS, results.find(queued, "build_integrity").status());
        assertEquals(Status.IN_PROGRESS, results.find(runningWithoutRow, "build_integrity").status());
        assertEquals(Status.IN_PROGRESS, results.find(runningModule, "build_integrity").status());
    }

    @Test
    void givenARunBeingProcessed_whenTheModuleAlreadyCompleted_thenItsDocumentIsServed() throws SQLException {
        UUID run = runWithModule("running", "completed", "build_integrity.summary/1", DOCUMENT);

        assertEquals(Status.FOUND, results.find(run, "build_integrity").status());
    }

    @Test
    void givenAnEndedRun_whenThereIsNoRowForTheModule_thenItIsNotFound() {
        UUID completed = fixtures.run(project, "completed", CREATED);
        UUID failed = fixtures.run(project, "failed", CREATED);

        assertEquals(Status.NOT_FOUND, results.find(completed, "build_integrity").status());
        assertEquals(Status.NOT_FOUND, results.find(failed, "build_integrity").status());
        assertEquals(Status.NOT_FOUND, results.find(completed, "nope").status());
    }

    // ---- the constraints ---------------------------------------------------------------------------------

    @Test
    void givenTheTable_whenABadRowIsInserted_thenTheDatabaseRefusesIt() throws SQLException {
        UUID run = runWithModule("completed", "completed", null, null);
        String insert = "INSERT INTO module_result (run_id, module_id, schema, document) VALUES (?, ?, ?, ?::jsonb)";

        for (String schema : new String[] {"summary/1", "build_integrity.Summary/1", "build_integrity.summary/0", "build_integrity.summary", "other.summary/1", "build_integrity.summary/1 "}) {
            assertThrows(SQLException.class, () -> db.execute(insert, run, "build_integrity", schema, "{}"), schema);
        }
        for (String document : new String[] {"[]", "1", "\"x\"", "null"}) {
            assertThrows(SQLException.class, () -> db.execute(insert, run, "build_integrity", "build_integrity.summary/1", document), document);
        }
        assertThrows(SQLException.class, () -> db.execute(insert, run, "ghost", "ghost.summary/1", "{}"));
        assertThrows(SQLException.class, () -> db.execute(insert, UUID.randomUUID(), "build_integrity", "build_integrity.summary/1", "{}"));
        assertThrows(SQLException.class, () -> db.execute(insert, run, "build_integrity", "build_integrity." + "a".repeat(100) + "/1", "{}"));
        db.execute(insert, run, "build_integrity", "build_integrity.summary/1", "{}");
        assertThrows(SQLException.class, () -> db.execute(insert, run, "build_integrity", "build_integrity.other/1", "{}"), "one document per run and module");
    }

    @Test
    void givenARunWithoutTheRowOfTheModule_whenADocumentIsInserted_thenTheDatabaseRefusesIt() throws SQLException {
        UUID withOtherModule = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(withOtherModule, 0, "core", "completed");
        UUID withoutModules = fixtures.run(project, "completed", CREATED);
        String insert = "INSERT INTO module_result (run_id, module_id, schema, document) VALUES (?, ?, ?, ?::jsonb)";

        // the module exists and the run exists, but the run has no row for the pair
        assertThrows(SQLException.class, () -> db.execute(insert, withoutModules, "build_integrity", "build_integrity.summary/1", "{}"));
        // the row of another module of the same run is not the row of this one
        assertThrows(SQLException.class, () -> db.execute(insert, withOtherModule, "build_integrity", "build_integrity.summary/1", "{}"));
        db.execute(insert, withOtherModule, "core", "core.summary/1", "{}");
        assertEquals(0, db.count("SELECT count(*) FROM module_result WHERE run_id = ? AND module_id = 'build_integrity'", withOtherModule));
        assertEquals(0, db.count("SELECT count(*) FROM module_result WHERE run_id = ?", withoutModules));
    }

    @Test
    void givenTheSizeOfADocument_whenItIsInserted_thenTheDatabaseRefusesOnlyWhatNoValidDocumentReaches() throws SQLException {
        UUID run = runWithModule("completed", "completed", null, null);
        String insert = "INSERT INTO module_result (run_id, module_id, schema, document) VALUES (?, 'build_integrity', 'build_integrity.summary/1', ?::jsonb)";
        // one member of 64 KiB of canonical JSON (the limit of the sink): the text of the jsonb is a little longer and fits
        String atTheLimit = "{\"a\":\"" + "x".repeat(65_536 - 8) + "\"}";
        assertEquals(65_536, atTheLimit.length());
        db.execute(insert, run, atTheLimit);
        assertEquals(1, db.count("SELECT count(*) FROM module_result WHERE run_id = ?", run));
        db.execute("DELETE FROM module_result WHERE run_id = ?", run);

        // many short members: jsonb prints a space after each ':' and ',', and the document at the limit still fits
        StringBuilder many = new StringBuilder("{");
        for (int i = 0; many.length() < 65_000; i++) {
            many.append(i == 0 ? "" : ",").append("\"").append(Integer.toString(i, 36)).append("\":1");
        }
        db.execute(insert, run, many.append("}").toString());
        db.execute("DELETE FROM module_result WHERE run_id = ?", run);

        assertThrows(SQLException.class, () -> db.execute(insert, run, "{\"a\":\"" + "x".repeat(131_072) + "\"}"));
    }

    @Test
    void givenADocument_whenTheRunIsDeleted_thenTheDocumentGoesWithIt() throws SQLException {
        UUID run = runWithModule("completed", "completed", "build_integrity.summary/1", DOCUMENT);
        assertEquals(1, db.count("SELECT count(*) FROM module_result WHERE run_id = ?", run));

        assertEquals(DeleteOutcome.DELETED, runs.delete(run));

        assertEquals(0, db.count("SELECT count(*) FROM module_result WHERE run_id = ?", run));
    }

    // ---- storage in the transaction of the module's end -------------------------------------------------------

    @Test
    void givenAModuleThatEnds_whenItsDocumentIsGiven_thenStatusFindingsAndDocumentAreStoredTogether() throws SQLException {
        UUID run = UUID.fromString(lifecycle.create(project, InputKind.FOLDER, "/builds/game", java.time.Instant.parse(CREATED)).orElseThrow().id());
        fixtures.module("build_integrity", "0.1.0");
        lifecycle.addModule(run, 1, "build_integrity", "0.1.0", "running");

        lifecycle.finishModule(
                run,
                "build_integrity",
                "completed",
                List.of(new NewFinding("build_integrity.file_missing", "high", "{\"fileGroup\":\"audio\"}", "a.ogg", null, null)),
                List.of(),
                Optional.of(new RunResultSink.Stored("build_integrity.summary/1", "{\"expected\":7}")));

        Lookup lookup = results.find(run, "build_integrity");
        assertEquals(Status.FOUND, lookup.status());
        assertEquals(Map.of("expected", 7), lookup.view().document());
        assertEquals("completed", db.scalar("SELECT status FROM run_module WHERE run_id = ? AND module_id = 'build_integrity'", run));
        assertEquals(1, db.count("SELECT count(*) FROM finding WHERE run_id = ? AND module_id = 'build_integrity'", run));
    }

    @Test
    void givenADocumentThatTheDatabaseRefuses_whenAModuleEnds_thenNothingOfTheEndIsStored() throws SQLException {
        UUID run = UUID.fromString(lifecycle.create(project, InputKind.FOLDER, "/builds/game", java.time.Instant.parse(CREATED)).orElseThrow().id());
        fixtures.module("build_integrity", "0.1.0");
        lifecycle.addModule(run, 1, "build_integrity", "0.1.0", "running");

        assertThrows(
                RuntimeException.class,
                () -> lifecycle.finishModule(
                        run,
                        "build_integrity",
                        "completed",
                        List.of(new NewFinding("build_integrity.file_missing", "high", "{}", "a.ogg", null, null)),
                        List.of(),
                        Optional.of(new RunResultSink.Stored("other.summary/1", "{}"))));

        assertEquals("running", db.scalar("SELECT status FROM run_module WHERE run_id = ? AND module_id = 'build_integrity'", run));
        assertEquals(0, db.count("SELECT count(*) FROM finding WHERE run_id = ? AND module_id = 'build_integrity'", run));
    }

    @Test
    void givenAModuleThatEndsWithoutADocument_whenItEnds_thenNoRowIsStored() throws SQLException {
        UUID run = UUID.fromString(lifecycle.create(project, InputKind.FOLDER, "/builds/game", java.time.Instant.parse(CREATED)).orElseThrow().id());
        fixtures.module("build_integrity", "0.1.0");
        lifecycle.addModule(run, 1, "build_integrity", "0.1.0", "running");

        lifecycle.finishModule(run, "build_integrity", "completed", List.of(), List.of());

        assertEquals(0, db.count("SELECT count(*) FROM module_result WHERE run_id = ?", run));
    }

    // ---- hasResult -----------------------------------------------------------------------------------------------

    @Test
    void givenModulesOfARun_whenTheRunIsRead_thenHasResultIsTrueOnlyForTheModuleWithADocument() throws SQLException {
        UUID run = runWithModule("completed", "completed", "build_integrity.summary/1", DOCUMENT);
        fixtures.runModule(run, 1, "core", "completed");

        RunView view = runs.find(run).orElseThrow();

        Map<String, Boolean> hasResult = new java.util.TreeMap<>();
        for (ModuleRunView module : view.modules()) {
            hasResult.put(module.moduleId(), module.hasResult());
        }
        assertEquals(Map.of("build_integrity", true, "core", false), hasResult);
    }

    // ---- the skipped entries a module receives ----------------------------------------------------------------------

    @Test
    void givenEntrySkippedFindings_whenTheSkippedListIsRead_thenItIsSortedByPathAndReasonWithoutTheNamelessOnes() throws SQLException {
        UUID run = fixtures.run(project, "running", CREATED);
        fixtures.runModule(run, 0, "core", "completed");
        fixtures.finding(run, "core", "core.entry_skipped", "low", "{\"skipReason\":\"symlink\"}", "b/link", null, null);
        fixtures.finding(run, "core", "core.entry_skipped", "low", "{\"skipReason\":\"unreadable\"}", "a.bin", null, null);
        fixtures.finding(run, "core", "core.entry_skipped", "low", "{\"skipReason\":\"encrypted\"}", "a.bin", null, null);
        fixtures.finding(run, "core", "core.entry_skipped", "low", "{\"skipReason\":\"too_large\"}", "Z.bin", null, null);
        fixtures.finding(run, "core", "core.entry_skipped", "low", "{\"skipReason\":\"unreadable\"}", null, null, null);
        fixtures.finding(run, "core", "core.input_empty", "high", "{}", null, null, null);

        ArtifactRepository.Skipped skipped = artifacts.skipped(run);

        assertEquals(
                List.of(
                        new SkippedEntry("Z.bin", "too_large"),
                        new SkippedEntry("a.bin", "encrypted"),
                        new SkippedEntry("a.bin", "unreadable"),
                        new SkippedEntry("b/link", "symlink")),
                skipped.entries());
        assertTrue(skipped.complete());
    }

    @Test
    void givenATruncationOfEntrySkipped_whenTheSkippedListIsRead_thenItIsIncompleteAndAnotherCodeTruncatedDoesNotCount() throws SQLException {
        UUID run = fixtures.run(project, "running", CREATED);
        UUID other = fixtures.run(project, "running", CREATED);
        fixtures.runModule(run, 0, "core", "completed");
        fixtures.runModule(other, 0, "core", "completed");
        fixtures.finding(run, "core", "core.findings_truncated", "low", "{\"findingCode\":\"core.entry_skipped\",\"keptPerCode\":1000,\"dropped\":5}", null, null, null);
        fixtures.finding(other, "core", "core.findings_truncated", "low", "{\"findingCode\":\"core.input_empty\",\"keptPerCode\":1000,\"dropped\":5}", null, null, null);

        assertFalse(artifacts.skipped(run).complete());
        assertTrue(artifacts.skipped(other).complete());
        assertEquals(List.of(), artifacts.skipped(UUID.randomUUID()).entries());
    }
}
