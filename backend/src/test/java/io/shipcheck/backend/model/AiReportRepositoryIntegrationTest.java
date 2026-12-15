package io.shipcheck.backend.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ai.AiResult;
import io.shipcheck.backend.model.AiReportQueue.Outcome;
import io.shipcheck.backend.model.AiReportQueue.Pending;
import io.shipcheck.backend.model.AiReportRepository.Found;
import io.shipcheck.backend.model.AiReportRepository.Presence;
import io.shipcheck.backend.model.AiReportRepository.Requested;
import io.shipcheck.backend.model.AiReportRepository.Row;
import io.shipcheck.backend.model.AiReportRepository.Started;
import io.shipcheck.backend.model.Views.AiReportView;
import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.StoredFinding;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;

/**
 * The AI report in PostgreSQL ({@code V5__ai_report.sql}, docs/api.md "POST .../ai-report"): the shapes that the table
 * refuses, the request that stores one report at a time, the queue in the order requested, the delete that cascades, the
 * recovery of what the last process left, and what the report is made from.
 */
@Tag("integration")
class AiReportRepositoryIntegrationTest {

    private static final String CREATED = "2026-12-15T10:00:00Z";
    private static final String MODULE = "build_integrity";
    private static final String INSTRUCTION = "build_integrity.report/1";
    private static final Instant T0 = Instant.parse("2026-12-15T12:00:00Z");

    private static ThrowawayDatabase db;
    private static AiReportRepository reports;
    private static Fixtures fixtures;

    UUID project;
    UUID run;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
        reports = new AiReportRepository(db.transactions());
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
        run = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(run, 0, MODULE, "completed");
    }

    private Requested request(UUID forRun, Instant now) {
        return reports.request(forRun, MODULE, INSTRUCTION, "en", 12, false, now);
    }

    private Pending oldest() {
        return reports.oldestPending().orElseThrow();
    }

    private void rejects(String sql, String sqlState, String constraint) {
        SQLException e = assertThrows(SQLException.class, () -> db.execute(sql), sql);
        assertEquals(sqlState, e.getSQLState(), sql + " -> " + e.getMessage());
        if (constraint != null) {
            assertEquals(constraint, ((PSQLException) e).getServerErrorMessage().getConstraint(), sql);
        }
    }

    private String insert(String columns, String values) {
        return "INSERT INTO ai_report (run_id, module_id, instruction_id, language, created_at, facts_sent, facts_truncated, "
                + columns + ") VALUES ('" + run + "', '" + MODULE + "', '" + INSTRUCTION + "', 'en', now(), 3, false, " + values + ")";
    }

    // ---- the table ----------------------------------------------------------------------------------

    @Test
    void givenRowsOfEveryShape_whenInserted_thenOnlyTheShapesOfTheContractAreAccepted() throws SQLException {
        UUID second = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(second, 0, MODULE, "completed");

        // accepted: pending, ready, failed with a cause, interrupted without one
        db.execute(insert("status", "'pending'"));
        db.execute(insert("status, finished_at, answer", "'ready', now(), 'An answer.'").replace(run.toString(), second.toString()));
        assertEquals(2, db.count("SELECT count(*) FROM ai_report"));

        rejects(insert("status", "'done'"), "23514", "ai_report_status_known");
        rejects(insert("status", "'pending'").replace("'en'", "'fr'"), "23514", "ai_report_language_known");
        rejects(insert("status", "'pending'").replace("3, false", "51, false"), "23514", "ai_report_facts_sent");
        rejects(insert("status", "'pending'").replace(INSTRUCTION, "Build Integrity"), "23514", "ai_report_instruction_id_format");
    }

    @Test
    void givenHalfWrittenRows_whenInserted_thenTheShapeOfTheStatusRefusesThem() {
        rejects(insert("status, answer", "'pending', 'early'"), "23514", "ai_report_pending_shape");
        rejects(insert("status, finished_at", "'pending', now()"), "23514", "ai_report_pending_shape");
        rejects(insert("status", "'ready'"), "23514", "ai_report_ready_shape");
        rejects(insert("status, finished_at, answer", "'ready', now(), ''"), "23514", "ai_report_ready_shape");
        rejects(insert("status, finished_at, answer", "'ready', now(), repeat('x', 4001)"), "23514", "ai_report_ready_shape");
        rejects(insert("status, finished_at, answer, failure_status, failure_cause", "'ready', now(), 'a', 'timeout', 'total_timeout'"),
                "23514", "ai_report_ready_shape");
        rejects(insert("status", "'failed'"), "23514", "ai_report_failed_shape");
        rejects(insert("status, finished_at, failure_status, failure_cause", "'failed', now(), NULL, NULL"), "23514", "ai_report_failed_shape");
        rejects(insert("status, finished_at, answer, failure_status, failure_cause", "'failed', now(), 'a', 'timeout', 'total_timeout'"),
                "23514", "ai_report_failed_shape");
    }

    @Test
    void givenFailures_whenInserted_thenAnInterruptedReportHasNoCauseAndEveryOtherFailureHasOne() {
        rejects(insert("status, finished_at, failure_status, failure_cause", "'failed', now(), 'interrupted', 'network'"),
                "23514", "ai_report_cause_of_failure");
        rejects(insert("status, finished_at, failure_status, failure_cause", "'failed', now(), 'timeout', NULL"),
                "23514", "ai_report_cause_of_failure");
        rejects(insert("status, finished_at, failure_status, failure_cause", "'failed', now(), 'exploded', 'network'"),
                "23514", "ai_report_failure_status_known");
        rejects(insert("status, finished_at, failure_status, failure_cause", "'failed', now(), 'timeout', 'the_moon'"),
                "23514", "ai_report_failure_cause_known");
    }

    @Test
    void givenTheCausesOfTheAiService_whenInserted_thenTheTableTheContractAndTheEnumAgree() throws SQLException {
        List<String> fromEnum = new ArrayList<>();
        for (AiResult.Cause cause : AiResult.Cause.values()) {
            if (cause != AiResult.Cause.NONE) {
                fromEnum.add(cause.name().toLowerCase(Locale.ROOT));
            }
        }
        Set<String> fromContract = new LinkedHashSet<>();
        Contract.openapi().at("/components/schemas/AiReportFailureCause/enum").forEach(node -> fromContract.add(node.asString()));
        assertEquals(new LinkedHashSet<>(fromEnum), fromContract, "the OpenAPI enum is the lower case AiResult.Cause without NONE");

        for (String cause : fromEnum) {
            fixtures.reset();
            project = fixtures.project("Starfall", CREATED);
            run = fixtures.run(project, "completed", CREATED);
            fixtures.runModule(run, 0, MODULE, "completed");
            db.execute(insert("status, finished_at, failure_status, failure_cause", "'failed', now(), 'unavailable', '" + cause + "'"));
        }
        assertEquals(1, db.count("SELECT count(*) FROM ai_report"));

        Set<String> statuses = new LinkedHashSet<>();
        Contract.openapi().at("/components/schemas/AiReportFailureStatus/enum").forEach(node -> statuses.add(node.asString()));
        for (AiResult.Status status : AiResult.Status.values()) {
            if (status != AiResult.Status.OK) {
                assertTrue(statuses.contains(status.name().toLowerCase(Locale.ROOT)), status.name());
            }
        }
        assertTrue(statuses.contains("interrupted"));
    }

    @Test
    void givenAReportOfAModuleThatTookNoPart_whenInserted_thenTheForeignKeyRefusesIt() {
        rejects(insert("status", "'pending'").replace(MODULE, "other_module"), "23503", "ai_report_run_module");
    }

    // ---- the request ------------------------------------------------------------------------------------

    @Test
    void givenACompletedModule_whenReportsAreRequested_thenOneIsStoredAndASecondFindsItPending() {
        Requested first = request(run, T0);
        Requested second = request(run, T0.plusSeconds(1));

        assertEquals(Started.STARTED, first.started());
        AiReportView view = first.view();
        assertEquals("pending", view.status());
        assertEquals(run.toString(), view.runId());
        assertEquals(MODULE, view.moduleId());
        assertEquals(INSTRUCTION, view.instructionId());
        assertEquals("en", view.language());
        assertEquals("2026-12-15T12:00:00.000Z", view.createdAt());
        assertNull(view.finishedAt());
        assertNull(view.text());
        assertNull(view.failure());
        assertEquals(12, view.facts().sent());
        assertFalse(view.facts().truncated());
        assertEquals(Started.IN_PROGRESS, second.started());
        assertNull(second.view());
    }

    @Test
    void givenAModuleThatDidNotComplete_whenAReportIsRequested_thenNothingIsStored() throws SQLException {
        UUID failed = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(failed, 0, MODULE, "failed");
        UUID running = fixtures.run(project, "running", CREATED);
        fixtures.runModule(running, 0, MODULE, "running");

        assertEquals(Started.GONE, request(failed, T0).started());
        assertEquals(Started.GONE, request(running, T0).started());
        assertEquals(Started.GONE, request(UUID.randomUUID(), T0).started());
        assertEquals(0, db.count("SELECT count(*) FROM ai_report"));
    }

    @Test
    void givenAReadyOrFailedReport_whenANewOneIsRequested_thenItReplacesTheOldOneAtTheEndOfTheQueue() {
        UUID other = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(other, 0, MODULE, "completed");
        request(run, T0);
        Pending first = oldest();
        assertTrue(reports.finish(first, T0.plusSeconds(5), Outcome.ready("The first answer.")));
        request(other, T0.plusSeconds(6));

        Requested again = reports.request(run, MODULE, INSTRUCTION, "pt-BR", 33, true, T0.plusSeconds(7));

        assertEquals(Started.STARTED, again.started());
        assertEquals("pending", again.view().status());
        assertNull(again.view().text(), "the old answer is gone");
        assertNull(again.view().finishedAt());
        assertEquals("pt-BR", again.view().language());
        assertEquals(33, again.view().facts().sent());
        assertTrue(again.view().facts().truncated());
        assertEquals(other, oldest().runId(), "the report requested earlier is written first");
        assertTrue(oldest().ticket() > 0);
        assertFalse(reports.isPending(first), "the first turn of this report is over: it has a new ticket");
    }

    @Test
    void givenSeveralPendingReports_whenTheQueueIsRead_thenTheyComeInTheOrderRequested() {
        List<UUID> runs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            UUID next = fixtures.run(project, "completed", CREATED);
            fixtures.runModule(next, 0, MODULE, "completed");
            runs.add(next);
        }
        for (UUID next : List.of(runs.get(2), runs.get(0), runs.get(3), runs.get(1))) {
            assertEquals(Started.STARTED, request(next, T0).started());
        }

        List<UUID> order = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Pending next = oldest();
            order.add(next.runId());
            assertTrue(reports.finish(next, T0, Outcome.ready("done")));
        }

        assertEquals(List.of(runs.get(2), runs.get(0), runs.get(3), runs.get(1)), order);
        assertEquals(Optional.empty(), reports.oldestPending());
    }

    @Test
    void givenTwoRequestsAtTheSameMoment_whenTheyRace_thenExactlyOneIsStored() throws Exception {
        int contenders = 8;
        ExecutorService pool = Executors.newFixedThreadPool(contenders);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Started>> results = new ArrayList<>();
            for (int i = 0; i < contenders; i++) {
                Callable<Started> call = () -> {
                    go.await();
                    return request(run, T0).started();
                };
                results.add(pool.submit(call));
            }
            go.countDown();
            int started = 0;
            int inProgress = 0;
            for (Future<Started> result : results) {
                switch (result.get(30, TimeUnit.SECONDS)) {
                    case STARTED -> started++;
                    case IN_PROGRESS -> inProgress++;
                    case GONE -> throw new AssertionError("the module is completed");
                }
            }
            assertEquals(1, started);
            assertEquals(contenders - 1, inProgress);
            assertEquals(1, db.count("SELECT count(*) FROM ai_report"));
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- the queue and its end --------------------------------------------------------------------------

    @Test
    void givenAnOutcome_whenAPendingReportEnds_thenItIsStoredAsTheContractShapesIt() {
        request(run, T0);
        Pending pending = oldest();

        assertTrue(reports.isPending(pending));
        assertTrue(reports.finish(pending, T0.plusSeconds(3), Outcome.ready("Plain text.")));

        AiReportView view = reports.find(run, MODULE).view();
        assertEquals("ready", view.status());
        assertEquals("Plain text.", view.text());
        assertEquals("2026-12-15T12:00:03.000Z", view.finishedAt());
        assertNull(view.failure());
        assertFalse(reports.isPending(pending));
        assertFalse(reports.finish(pending, T0, Outcome.ready("Twice.")), "an ended report is not ended again");
        assertEquals("Plain text.", reports.find(run, MODULE).view().text());
    }

    @Test
    void givenFailures_whenAReportEnds_thenTheStatusAndTheCauseAreStoredAndAnInterruptedOneHasNoCause() {
        request(run, T0);
        assertTrue(reports.finish(oldest(), T0, Outcome.failed("timeout", "total_timeout")));
        AiReportView failed = reports.find(run, MODULE).view();
        assertEquals("failed", failed.status());
        assertEquals("timeout", failed.failure().status());
        assertEquals("total_timeout", failed.failure().cause());
        assertNull(failed.text());

        request(run, T0.plusSeconds(1));
        assertTrue(reports.finish(oldest(), T0, Outcome.interrupted()));
        AiReportView interrupted = reports.find(run, MODULE).view();
        assertEquals("interrupted", interrupted.failure().status());
        assertNull(interrupted.failure().cause());
    }

    @Test
    void givenANewRequestOfTheSameReport_whenTheOldTurnEnds_thenTheOldAnswerIsDropped() {
        request(run, T0);
        Pending old = oldest();
        assertTrue(reports.finish(old, T0, Outcome.failed("unavailable", "network")));
        request(run, T0.plusSeconds(1));

        assertFalse(reports.finish(old, T0.plusSeconds(2), Outcome.ready("Stale.")), "the ticket tells the turns apart");

        assertEquals("pending", reports.find(run, MODULE).view().status());
    }

    @Test
    void givenADeletedRunOrProject_whenTheReportIsLooked_thenTheCascadeRemovedItAndItsAnswerIsDropped() throws SQLException {
        UUID other = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(other, 0, MODULE, "completed");
        request(run, T0);
        request(other, T0);
        Pending first = oldest();

        db.execute("DELETE FROM analysis_run WHERE id = ?", run);

        assertFalse(reports.isPending(first));
        assertFalse(reports.finish(first, T0, Outcome.ready("Late.")));
        assertEquals(Presence.RUN_NOT_FOUND, reports.find(run, MODULE).presence());
        assertEquals(other, oldest().runId());

        db.execute("DELETE FROM project WHERE id = ?", project);

        assertEquals(Optional.empty(), reports.oldestPending());
        assertEquals(0, db.count("SELECT count(*) FROM ai_report"));
    }

    @Test
    void givenReportsLeftPendingByTheLastProcess_whenRecoveryRuns_thenOnlyThoseBeforeTheCutoffAreFailedInterrupted() {
        UUID later = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(later, 0, MODULE, "completed");
        request(run, T0);
        request(later, T0.plusSeconds(60));

        int failed = reports.failInterrupted(T0.plusSeconds(30), T0.plusSeconds(31));

        assertEquals(1, failed);
        AiReportView left = reports.find(run, MODULE).view();
        assertEquals("failed", left.status());
        assertEquals("interrupted", left.failure().status());
        assertNull(left.failure().cause());
        assertEquals("2026-12-15T12:00:31.000Z", left.finishedAt());
        assertEquals("pending", reports.find(later, MODULE).view().status(), "a report of this process is never failed");
        assertEquals(later, oldest().runId());
        assertEquals(0, reports.failInterrupted(T0.plusSeconds(30), T0.plusSeconds(32)), "nothing is left to fail");
    }

    // ---- what the report is made from -----------------------------------------------------------------

    @Test
    void givenTheRowsOfARun_whenTheirStateIsAsked_thenTheOrderOfTheChecksOfTheContractHolds() throws SQLException {
        UUID queued = fixtures.run(project, "queued", CREATED);
        UUID runningWithoutRow = fixtures.run(project, "running", CREATED);
        UUID runningModule = fixtures.run(project, "running", CREATED);
        fixtures.runModule(runningModule, 0, MODULE, "running");
        UUID skipped = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(skipped, 0, MODULE, "skipped");
        UUID endedWithoutRow = fixtures.run(project, "completed", CREATED);

        assertEquals(Row.RUN_NOT_FOUND, reports.row(UUID.randomUUID(), MODULE));
        assertEquals(Row.RUN_NOT_FOUND, reports.row(UUID.randomUUID(), null));
        assertEquals(Row.NOT_FOUND, reports.row(run, null));
        assertEquals(Row.COMPLETED, reports.row(run, MODULE));
        assertEquals(Row.IN_PROGRESS, reports.row(queued, MODULE));
        assertEquals(Row.IN_PROGRESS, reports.row(runningWithoutRow, MODULE));
        assertEquals(Row.IN_PROGRESS, reports.row(runningModule, MODULE));
        assertEquals(Row.NOT_FOUND, reports.row(skipped, MODULE));
        assertEquals(Row.NOT_FOUND, reports.row(endedWithoutRow, MODULE));
    }

    @Test
    void givenAMissingReport_whenItIsFound_thenThePresenceSaysWhy() throws SQLException {
        UUID skipped = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(skipped, 0, MODULE, "skipped");

        assertEquals(Presence.RUN_NOT_FOUND, reports.find(UUID.randomUUID(), MODULE).presence());
        assertEquals(Presence.NO_MODULE, reports.find(skipped, MODULE).presence());
        assertEquals(Presence.NO_MODULE, reports.find(run, null).presence());
        assertEquals(Presence.NOT_REQUESTED, reports.find(run, MODULE).presence());
        assertNull(reports.find(run, MODULE).view());
        request(run, T0);
        Found found = reports.find(run, MODULE);
        assertEquals(Presence.FOUND, found.presence());
        assertEquals("pending", found.view().status());
    }

    @Test
    void givenAStoredResultAndFindings_whenLoaded_thenTheModuleGetsThemInAStableOrderWithTheirTypes() throws SQLException {
        db.execute(
                "INSERT INTO module_result (run_id, module_id, schema, document) VALUES (?, ?, 'build_integrity.summary/1',"
                        + " '{\"expected\": 7, \"manifestState\": \"ok\"}'::jsonb)",
                run, MODULE);
        fixtures.finding(run, MODULE, "build_integrity.file_missing", "high", "{\"fileGroup\":\"audio\"}", "b.ogg", null, null);
        fixtures.finding(run, MODULE, "build_integrity.file_missing", "high", "{\"fileGroup\":\"audio\"}", "a.ogg", 4, "excerpt");
        fixtures.finding(run, MODULE, "build_integrity.manifest_missing", "high", "{}", null, null, null);

        EnrichmentInput input = reports.load(run, MODULE).orElseThrow();

        assertEquals(run.toString(), input.runId());
        assertEquals(MODULE, input.moduleId());
        assertEquals("0.1.0", input.moduleVersion());
        assertEquals(7, ((Number) input.result().get("expected")).intValue());
        List<StoredFinding> findings = input.findings();
        assertEquals(3, findings.size());
        assertNull(findings.get(0).path(), "a finding without a path comes first");
        assertEquals("a.ogg", findings.get(1).path());
        assertEquals(4, findings.get(1).line());
        assertEquals("excerpt", findings.get(1).excerpt());
        assertEquals(Severity.HIGH, findings.get(1).severity());
        assertEquals(Map.of("fileGroup", "audio"), findings.get(1).params());
        assertEquals("b.ogg", findings.get(2).path());
        assertNull(findings.get(2).line());
    }

    @Test
    void givenACompletedModuleWithoutAResultDocument_whenLoaded_thenTheResultIsEmpty() {
        EnrichmentInput input = reports.load(run, MODULE).orElseThrow();

        assertEquals(Map.of(), input.result());
        assertEquals(List.of(), input.findings());
    }

    @Test
    void givenAModuleThatIsNotCompleted_whenLoaded_thenThereIsNothing() throws SQLException {
        UUID failed = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(failed, 0, MODULE, "failed");

        assertEquals(Optional.empty(), reports.load(failed, MODULE));
        assertEquals(Optional.empty(), reports.load(UUID.randomUUID(), MODULE));
    }
}
