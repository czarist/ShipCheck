package io.shipcheck.backend.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import io.shipcheck.backend.model.RunLifecycle.Claimed;
import io.shipcheck.backend.model.Views.RunView;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The life of a run in PostgreSQL (docs/api.md, "Run lifecycle"): the transitions with the times and phases the schema
 * allows, the one {@code core.run_failed} of a failure, the recovery at start, and the two races of the contract: the
 * worker's claim against a {@code DELETE} of the same queued run, and two claims of the same run. Whichever commits
 * first wins, and the other one sees the result.
 */
@Tag("integration")
class RunLifecycleIntegrationTest {

    private static final Instant T1 = Instant.parse("2026-12-15T10:00:01Z");
    private static final Instant T2 = Instant.parse("2026-12-15T10:00:02Z");
    private static final Instant T3 = Instant.parse("2026-12-15T10:00:03Z");
    private static final Instant LATER = Instant.parse("2026-12-15T10:05:00Z");

    private static ThrowawayDatabase db;
    private static RunLifecycle lifecycle;
    private static RunRepository runs;
    private static Fixtures fixtures;

    UUID project;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
        lifecycle = new RunLifecycle(db.transactions());
        runs = new RunRepository(db.transactions());
        fixtures = db.fixtures();
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    @BeforeEach
    void emptyModel() {
        fixtures.reset();
        fixtures.module(CoreModule.ID, CoreModule.VERSION);
        fixtures.module("alpha", "1.0.0");
        project = fixtures.project("Moonlit Courier", "2026-12-15T09:00:00.000Z");
    }

    private UUID queued(Instant at) {
        return UUID.fromString(lifecycle.create(project, InputKind.FOLDER, "/builds/game", at).orElseThrow().id());
    }

    private String status(UUID run) throws SQLException {
        return db.scalar("SELECT status FROM analysis_run WHERE id = ?", run);
    }

    private List<String> findings(UUID run) throws SQLException {
        return db.column(
                "SELECT module_id || '|' || code || '|' || severity || '|' || params::text FROM finding WHERE run_id = ? ORDER BY code, params::text",
                run);
    }

    private List<String> modules(UUID run) throws SQLException {
        return db.column("SELECT ordinal || '|' || module_id || '|' || version || '|' || status FROM run_module WHERE run_id = ? ORDER BY ordinal", run);
    }

    private static Duration within() {
        return Duration.ofSeconds(60);
    }

    // ---- create --------------------------------------------------------------------------------

    @Test
    void givenAProject_whenARunIsCreated_thenItIsQueuedWithNoTimesNoModulesAndTheInputAsGiven() throws SQLException {
        RunView run = lifecycle.create(project, InputKind.ZIP, "/builds/starfall.zip", T1).orElseThrow();

        assertEquals("queued", run.status());
        assertNull(run.phase());
        assertNull(run.startedAt());
        assertNull(run.finishedAt());
        assertNull(run.engine());
        assertEquals("zip", run.input().kind());
        assertEquals("/builds/starfall.zip", run.input().path());
        assertEquals(project.toString(), run.projectId());
        assertEquals(List.of(), run.modules());
        assertEquals(0, run.summary().artifacts());
        assertEquals(0, run.summary().findings());
        assertEquals("2026-12-15T10:00:01.000Z", run.createdAt());
        assertEquals(Optional.of(run), runs.find(UUID.fromString(run.id())));
    }

    @Test
    void givenAProjectThatIsGone_whenARunIsCreated_thenNothingIsInsertedAndTheAnswerIsEmpty() throws SQLException {
        UUID gone = UUID.randomUUID();

        assertEquals(Optional.empty(), lifecycle.create(gone, InputKind.FOLDER, "/builds/game", T1));
        assertEquals(0, db.count("SELECT count(*) FROM analysis_run"));
    }

    // ---- claim -----------------------------------------------------------------------------------

    @Test
    void givenNothingIsQueued_whenTheWorkerClaims_thenTheAnswerIsEmpty() {
        assertEquals(Optional.empty(), lifecycle.claimNext(LATER, CoreModule.VERSION));
        fixtures.run(project, "running", "2026-12-15T10:00:00.000Z");
        fixtures.run(project, "completed", "2026-12-15T10:00:00.000Z");
        assertEquals(Optional.empty(), lifecycle.claimNext(LATER, CoreModule.VERSION));
    }

    @Test
    void givenSeveralQueuedRuns_whenTheWorkerClaims_thenTheOldestComesFirstAndEachOnlyOnce() throws SQLException {
        UUID third = queued(T3);
        UUID first = queued(T1);
        UUID second = queued(T2);

        Claimed one = lifecycle.claimNext(LATER, CoreModule.VERSION).orElseThrow();
        Claimed two = lifecycle.claimNext(LATER, CoreModule.VERSION).orElseThrow();
        Claimed three = lifecycle.claimNext(LATER, CoreModule.VERSION).orElseThrow();

        assertEquals(List.of(first, second, third), List.of(one.id(), two.id(), three.id()));
        assertEquals(Optional.empty(), lifecycle.claimNext(LATER, CoreModule.VERSION));
        assertEquals(project, one.projectId());
        assertEquals(InputKind.FOLDER, one.kind());
        assertEquals("/builds/game", one.path());
    }

    @Test
    void givenTwoRunsCreatedInTheSameInstant_whenTheWorkerClaims_thenTheOlderIdComesFirst() {
        UUID a = queued(T1);
        UUID b = queued(T1);

        assertEquals(a, lifecycle.claimNext(LATER, CoreModule.VERSION).orElseThrow().id());
        assertEquals(b, lifecycle.claimNext(LATER, CoreModule.VERSION).orElseThrow().id());
    }

    @Test
    void givenAClaim_whenItCommits_thenTheRunIsRunningInIngestingWithItsStartTimeAndCoreIsRunning() throws SQLException {
        UUID id = queued(T1);

        lifecycle.claimNext(T2, CoreModule.VERSION).orElseThrow();

        RunView run = runs.find(id).orElseThrow();
        assertEquals("running", run.status());
        assertEquals("ingesting", run.phase());
        assertEquals("2026-12-15T10:00:02.000Z", run.startedAt());
        assertNull(run.finishedAt());
        assertEquals(List.of("0|core|" + CoreModule.VERSION + "|running"), modules(id));
    }

    // ---- the modules a run is for (V6, REST 0.4.0 moduleIds) ------------------------------------

    @Test
    void givenARunCreatedWithoutModuleIds_whenItIsClaimed_thenTheListIsNullAndTheColumnIsNull() throws SQLException {
        UUID id = queued(T1);

        assertNull(db.scalar("SELECT module_ids::text FROM analysis_run WHERE id = ?", id));
        assertNull(lifecycle.claimNext(LATER, CoreModule.VERSION).orElseThrow().moduleIds());
    }

    @Test
    void givenARunCreatedWithModuleIds_whenItIsClaimedAfterARestart_thenTheWorkerGetsTheListInTheOrderGiven() throws SQLException {
        UUID id = UUID.fromString(lifecycle
                .create(project, InputKind.FOLDER, "/builds/game", List.of("input_sequence", "build_integrity"), T1)
                .orElseThrow()
                .id());

        // another lifecycle object on the same database stands for the process that starts after a restart
        Claimed claimed = new RunLifecycle(db.transactions()).claimNext(LATER, CoreModule.VERSION).orElseThrow();

        assertEquals(id, claimed.id());
        assertEquals(List.of("input_sequence", "build_integrity"), claimed.moduleIds());
        assertEquals("{input_sequence,build_integrity}", db.scalar("SELECT module_ids::text FROM analysis_run WHERE id = ?", id));
    }

    @Test
    void givenAClaimedRecord_whenBuiltWithAnotherListOrWithout_thenTheListIsCopiedAndTheShortFormMeansEveryModule() {
        List<String> given = new ArrayList<>(List.of("input_sequence"));
        Claimed with = new Claimed(UUID.randomUUID(), project, InputKind.FOLDER, "/a", given);
        given.add("changed later");

        assertEquals(List.of("input_sequence"), with.moduleIds());
        assertNull(new Claimed(UUID.randomUUID(), project, InputKind.FOLDER, "/a").moduleIds());
        assertNull(new Claimed(UUID.randomUUID(), project, InputKind.FOLDER, "/a", null).moduleIds());
    }

    @Test
    void givenAListThatNoRequestCouldSend_whenARunIsInserted_thenTheDatabaseRefusesIt() {
        for (List<String> wrong : List.of(List.<String>of(), List.of("Core Module"), List.of("a;b"), java.util.Collections.nCopies(33, "alpha"))) {
            org.junit.jupiter.api.Assertions.assertThrows(
                    RuntimeException.class,
                    () -> lifecycle.create(project, InputKind.FOLDER, "/builds/game", wrong, T1),
                    wrong.toString());
        }
        org.junit.jupiter.api.Assertions.assertThrows(
                RuntimeException.class,
                () -> lifecycle.create(project, InputKind.FOLDER, "/builds/game", java.util.Arrays.asList("alpha", null), T1));
    }

    // ---- the transitions -----------------------------------------------------------------------

    @Test
    void givenAnIngestionThatEnded_whenRecorded_thenCoreIsCompletedAndThePhaseIsAnalyzing() throws SQLException {
        UUID id = queued(T1);
        lifecycle.claimNext(T2, CoreModule.VERSION);

        lifecycle.ingested(id);
        lifecycle.engine(id, "generic");

        RunView run = runs.find(id).orElseThrow();
        assertEquals("running", run.status());
        assertEquals("analyzing", run.phase());
        assertEquals("generic", run.engine());
        assertEquals(List.of("0|core|" + CoreModule.VERSION + "|completed"), modules(id));
    }

    @Test
    void givenARunThatIsNotRunning_whenItsPhaseOrEngineIsRecorded_thenNothingChanges() throws SQLException {
        UUID id = queued(T1);

        lifecycle.ingested(id);
        lifecycle.engine(id, "generic");

        RunView run = runs.find(id).orElseThrow();
        assertEquals("queued", run.status());
        assertNull(run.phase());
        assertNull(run.engine());
    }

    @Test
    void givenAModule_whenItIsAddedAndFinished_thenItsRowAndItsFindingsAreStoredTogether() throws SQLException {
        UUID id = queued(T1);
        lifecycle.claimNext(T2, CoreModule.VERSION);
        lifecycle.ingested(id);

        lifecycle.addModule(id, 1, "alpha", "1.0.0", "running");
        assertEquals(List.of("0|core|" + CoreModule.VERSION + "|completed", "1|alpha|1.0.0|running"), modules(id));
        lifecycle.finishModule(
                id,
                "alpha",
                "failed",
                List.of(new NewFinding("alpha.thing", "high", "{\"n\":1}", "a/b.txt", 3, "excerpt")),
                List.of(new NewFinding("core.module_failed", "high", "{\"cause\":\"internal\",\"module\":\"alpha\"}", null, null, null)));

        assertEquals(List.of("0|core|" + CoreModule.VERSION + "|completed", "1|alpha|1.0.0|failed"), modules(id));
        assertEquals(
                List.of(
                        "alpha|alpha.thing|high|{\"n\": 1}",
                        "core|core.module_failed|high|{\"cause\": \"internal\", \"module\": \"alpha\"}"),
                findings(id));
    }

    @Test
    void givenARunning_whenItCompletes_thenItIsCompletedWithItsFinishTimeAndNoPhase() throws SQLException {
        UUID id = queued(T1);
        lifecycle.claimNext(T2, CoreModule.VERSION);

        assertTrue(lifecycle.complete(id, T3));

        RunView run = runs.find(id).orElseThrow();
        assertEquals("completed", run.status());
        assertNull(run.phase());
        assertEquals("2026-12-15T10:00:03.000Z", run.finishedAt());
        assertFalse(lifecycle.complete(id, LATER), "a run that is over cannot complete again");
        assertEquals("2026-12-15T10:00:03.000Z", runs.find(id).orElseThrow().finishedAt());
    }

    @Test
    void givenAQueuedRun_whenItIsCompleted_thenNothingHappensBecauseItNeverStarted() throws SQLException {
        UUID id = queued(T1);

        assertFalse(lifecycle.complete(id, T3));
        assertEquals("queued", status(id));
    }

    // ---- failure -------------------------------------------------------------------------------

    @Test
    void givenARunning_whenItFails_thenItHasOneRunFailedWithTheCauseAndItsRunningModulesAreFailed() throws SQLException {
        UUID id = queued(T1);
        lifecycle.claimNext(T2, CoreModule.VERSION);

        assertTrue(lifecycle.fail(id, "timeout", T3));

        RunView run = runs.find(id).orElseThrow();
        assertEquals("failed", run.status());
        assertNull(run.phase());
        assertEquals("2026-12-15T10:00:02.000Z", run.startedAt());
        assertEquals("2026-12-15T10:00:03.000Z", run.finishedAt());
        assertEquals(List.of("0|core|" + CoreModule.VERSION + "|failed"), modules(id));
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"timeout\"}"), findings(id));
    }

    @Test
    void givenAFailedRun_whenItFailsAgain_thenTheFindingIsNotWrittenTwice() throws SQLException {
        UUID id = queued(T1);
        lifecycle.claimNext(T2, CoreModule.VERSION);
        lifecycle.fail(id, "internal", T3);

        assertFalse(lifecycle.fail(id, "interrupted", LATER));

        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"internal\"}"), findings(id));
        assertEquals("2026-12-15T10:00:03.000Z", runs.find(id).orElseThrow().finishedAt());
    }

    @Test
    void givenACompletedRun_whenItIsFailed_thenItStaysCompleted() throws SQLException {
        UUID id = queued(T1);
        lifecycle.claimNext(T2, CoreModule.VERSION);
        lifecycle.complete(id, T3);

        assertFalse(lifecycle.fail(id, "interrupted", LATER));

        assertEquals("completed", status(id));
        assertEquals(List.of(), findings(id));
    }

    @Test
    void givenAQueuedRun_whenItIsFailed_thenItNeverStartedAndHasNoStartTime() throws SQLException {
        UUID id = queued(T1);

        assertTrue(lifecycle.fail(id, "interrupted", T3));

        RunView run = runs.find(id).orElseThrow();
        assertEquals("failed", run.status());
        assertNull(run.startedAt());
        assertEquals("2026-12-15T10:00:03.000Z", run.finishedAt());
        assertEquals(List.of(), modules(id));
    }

    @Test
    void givenTheRunFailedFinding_whenBuilt_thenItIsCriticalWithTheCauseAndNoLocation() {
        NewFinding finding = RunLifecycle.runFailed("no_space");

        assertEquals("core.run_failed", finding.code());
        assertEquals("critical", finding.severity());
        assertEquals("{\"cause\":\"no_space\"}", finding.paramsJson());
        assertNull(finding.path());
        assertNull(finding.line());
        assertNull(finding.excerpt());
    }

    // ---- recovery at start ---------------------------------------------------------------------

    @Test
    void givenRunsLeftByTheLastProcess_whenTheBackendStarts_thenQueuedAndRunningAreFailedAsInterruptedAndTheRestIsUntouched() throws SQLException {
        UUID busy = queued(T1);
        UUID waiting = queued(T2);
        lifecycle.claimNext(T3, CoreModule.VERSION);
        UUID done = fixtures.run(project, "completed", "2026-12-15T09:30:00.000Z");
        UUID broken = fixtures.run(project, "failed", "2026-12-15T09:31:00.000Z");
        assertEquals("running", status(busy));
        assertEquals("queued", status(waiting));

        int failed = lifecycle.failInterrupted(LATER, LATER);

        assertEquals(2, failed);
        assertEquals("failed", status(waiting));
        assertEquals("failed", status(busy));
        assertEquals("completed", status(done));
        assertEquals("failed", status(broken));
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"interrupted\"}"), findings(waiting));
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"interrupted\"}"), findings(busy));
        assertEquals(List.of(), findings(done));
        assertEquals(List.of(), findings(broken));
        assertEquals(List.of("0|core|" + CoreModule.VERSION + "|failed"), modules(busy));
        assertEquals(List.of(), modules(waiting));
        assertNotNull(runs.find(busy).orElseThrow().startedAt(), "a run that had started keeps its start time");
        assertNull(runs.find(waiting).orElseThrow().startedAt(), "a run that never started has none");
        assertNotNull(runs.find(waiting).orElseThrow().finishedAt());
    }

    @Test
    void givenNothingWasLeft_whenTheBackendStarts_thenNothingIsFailed() {
        fixtures.run(project, "completed", "2026-12-15T09:30:00.000Z");

        assertEquals(0, lifecycle.failInterrupted(LATER, LATER));
        assertEquals(0, lifecycle.failInterrupted(LATER, LATER));
    }

    @Test
    void givenARunCreatedAfterTheProcessStarted_whenALateRecoveryRuns_thenItSurvivesAndTheOlderOnesAreFailed() throws SQLException {
        UUID running = queued(T1);
        UUID waiting = queued(T2);
        lifecycle.claimNext(T3, CoreModule.VERSION);
        assertEquals("running", status(running));
        UUID accepted = queued(T3.plusSeconds(60));
        Instant startedAt = T3;

        int failed = lifecycle.failInterrupted(startedAt, LATER);

        assertEquals(2, failed);
        assertEquals("failed", status(running));
        assertEquals("failed", status(waiting));
        assertEquals("queued", status(accepted), "a run that this process accepted is not a left-over");
        assertEquals(List.of(), findings(accepted));
    }

    // ---- the races of the contract ---------------------------------------------------------------

    @Test
    void givenADeleteHoldsTheQueuedRun_whenTheWorkerClaims_thenTheClaimSkipsItAtOnceAndTakesItAfterTheDeleteRollsBack() throws Exception {
        UUID id = queued(T1);
        try (Connection holder = db.dataSource().getConnection()) {
            holder.setAutoCommit(false);
            try (var delete = holder.prepareStatement("DELETE FROM analysis_run WHERE id = ?")) {
                delete.setObject(1, id);
                assertEquals(1, delete.executeUpdate());

                Optional<Claimed> whileHeld = assertTimeoutPreemptively(
                        within(), () -> lifecycle.claimNext(T2, CoreModule.VERSION), "the worker never waits for a request");
                assertEquals(Optional.empty(), whileHeld);
            }
            holder.rollback();
        }

        assertEquals(id, lifecycle.claimNext(T2, CoreModule.VERSION).orElseThrow().id());
        assertEquals(DeleteOutcome.IN_PROGRESS, runs.delete(id));
    }

    @Test
    void givenADeleteThatCommittedFirst_whenTheWorkerClaims_thenTheRunIsGoneAndNothingStarts() throws SQLException {
        UUID id = queued(T1);

        assertEquals(DeleteOutcome.DELETED, runs.delete(id));

        assertEquals(Optional.empty(), lifecycle.claimNext(T2, CoreModule.VERSION));
        assertEquals(0, db.count("SELECT count(*) FROM run_module"));
    }

    @Test
    void givenAClaimThatCommittedFirst_whenTheRunIsDeleted_thenTheAnswerIsInProgressAndTheRunIsKept() throws SQLException {
        UUID id = queued(T1);
        lifecycle.claimNext(T2, CoreModule.VERSION);

        assertEquals(DeleteOutcome.IN_PROGRESS, runs.delete(id));

        assertEquals("running", status(id));
    }

    @Test
    void givenAClaimThatIsNotCommittedYet_whenTheRunIsDeleted_thenTheDeleteWaitsAndThenSeesARunningRun() throws Exception {
        UUID id = queued(T1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection claim = db.dataSource().getConnection()) {
            claim.setAutoCommit(false);
            try (var update = claim.prepareStatement(
                    "UPDATE analysis_run SET status = 'running', phase = 'ingesting', started_at = now() WHERE id = ?")) {
                update.setObject(1, id);
                assertEquals(1, update.executeUpdate());
            }
            Future<DeleteOutcome> delete = pool.submit(() -> runs.delete(id));
            Thread.sleep(300);
            assertFalse(delete.isDone(), "the delete waits for the claim, which holds the row");

            claim.commit();

            assertEquals(DeleteOutcome.IN_PROGRESS, delete.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals("running", status(id));
    }

    @Test
    void givenAClaimAndADeleteAtTheSameTime_whenManyRunsAreRaced_thenEachRunIsEitherDeletedOrProcessedNeverBoth() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        int claimed = 0;
        int deleted = 0;
        try {
            for (int i = 0; i < 150; i++) {
                UUID id = queued(T1.plusSeconds(i));
                CyclicBarrier together = new CyclicBarrier(2);
                Future<Optional<Claimed>> claim = pool.submit(() -> {
                    together.await();
                    return lifecycle.claimNext(LATER, CoreModule.VERSION);
                });
                Future<DeleteOutcome> delete = pool.submit(() -> {
                    together.await();
                    return runs.delete(id);
                });

                Optional<Claimed> took = claim.get(60, TimeUnit.SECONDS);
                DeleteOutcome outcome = delete.get(60, TimeUnit.SECONDS);

                if (took.isPresent()) {
                    claimed++;
                    assertEquals(id, took.get().id());
                    assertEquals(DeleteOutcome.IN_PROGRESS, outcome, "a run that started is not deleted");
                    assertEquals("running", status(id));
                    assertEquals(List.of("0|core|" + CoreModule.VERSION + "|running"), modules(id));
                    lifecycle.fail(id, "interrupted", LATER);
                } else {
                    deleted++;
                    assertEquals(DeleteOutcome.DELETED, outcome, "a run that did not start was deleted");
                    assertEquals(0, db.count("SELECT count(*) FROM analysis_run WHERE id = ?", id));
                    assertEquals(0, db.count("SELECT count(*) FROM run_module WHERE run_id = ?", id));
                }
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(150, claimed + deleted);
    }

    @Test
    void givenSeveralClaimsAtTheSameTime_whenRunsAreQueued_thenEveryRunIsTakenExactlyOnce() throws Exception {
        int total = 40;
        Set<UUID> expected = new HashSet<>();
        for (int i = 0; i < total; i++) {
            expected.add(queued(T1.plusSeconds(i)));
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<List<UUID>>> workers = new ArrayList<>();
            CyclicBarrier together = new CyclicBarrier(4);
            for (int w = 0; w < 4; w++) {
                Callable<List<UUID>> drain = () -> {
                    together.await();
                    List<UUID> mine = new ArrayList<>();
                    Optional<Claimed> next;
                    while ((next = lifecycle.claimNext(LATER, CoreModule.VERSION)).isPresent()) {
                        mine.add(next.get().id());
                    }
                    return mine;
                };
                workers.add(pool.submit(drain));
            }
            List<UUID> all = new ArrayList<>();
            for (Future<List<UUID>> worker : workers) {
                all.addAll(worker.get(120, TimeUnit.SECONDS));
            }

            assertEquals(total, all.size(), "no run is taken twice and none is lost");
            assertEquals(expected, new HashSet<>(all));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(total, db.count("SELECT count(*) FROM run_module WHERE module_id = 'core' AND status = 'running'"));
    }
}
