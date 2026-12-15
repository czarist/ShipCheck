package io.shipcheck.backend.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ai.AiAnalysisService;
import io.shipcheck.backend.ai.AiPrompt;
import io.shipcheck.backend.ai.AiResult;
import io.shipcheck.backend.ai.AiResult.Cause;
import io.shipcheck.backend.ai.AiResult.Status;
import io.shipcheck.backend.ai.AiTestKit;
import io.shipcheck.backend.ai.FakeWire;
import io.shipcheck.backend.model.AiReportQueue;
import io.shipcheck.backend.model.AiReportQueue.Outcome;
import io.shipcheck.backend.model.AiReportQueue.Pending;
import io.shipcheck.backend.db.DatabaseException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The queue worker of the AI reports without a database and without a network: an in-memory queue, a prompt source that
 * answers at once and the real {@code AiAnalysisService} over a fake wire.
 */
@Tag("unit")
class AiReportWorkerTest {

    private static final Duration TICK = Duration.ofMillis(10);

    /** The queue of the table in memory: pending rows in ticket order, and what each one ended with. */
    private static final class MemoryQueue implements AiReportQueue {
        final List<Pending> pending = new CopyOnWriteArrayList<>();
        final List<Outcome> ended = new CopyOnWriteArrayList<>();
        final List<Pending> endedPending = new CopyOnWriteArrayList<>();
        final AtomicInteger recoveries = new AtomicInteger();
        volatile Instant cutoff;
        volatile int toFailOnRecovery;
        volatile RuntimeException failOldest;
        volatile Error failOldestWith;
        volatile int finishFailures;
        volatile boolean refuseAll;
        volatile boolean refuseAnswers;
        volatile boolean rowGone;
        volatile boolean failIsPending;
        private long tickets;

        Pending add(String moduleId) {
            Pending next = new Pending(UUID.randomUUID(), moduleId, ++tickets);
            pending.add(next);
            return next;
        }

        @Override
        public Optional<Pending> oldestPending() {
            if (failOldest != null) {
                throw failOldest;
            }
            if (failOldestWith != null) {
                throw failOldestWith;
            }
            return pending.stream().findFirst();
        }

        @Override
        public boolean isPending(Pending p) {
            if (failIsPending) {
                throw new IllegalStateException("database refused");
            }
            return !rowGone && pending.contains(p);
        }

        @Override
        public boolean finish(Pending p, Instant at, Outcome outcome) {
            if (refuseAll) {
                throw new IllegalStateException("database unreachable");
            }
            if (refuseAnswers && "ready".equals(outcome.status())) {
                throw new DatabaseException(new SQLException("check constraint", "23514"));
            }
            if (finishFailures > 0) {
                finishFailures--;
                throw new IllegalStateException("database refused");
            }
            boolean there = pending.remove(p);
            if (there && !rowGone) {
                ended.add(outcome);
                endedPending.add(p);
                return true;
            }
            return false;
        }

        @Override
        public int failInterrupted(Instant cut, Instant at) {
            recoveries.incrementAndGet();
            if (toFailOnRecovery > 0) {
                toFailOnRecovery--;
                throw new IllegalStateException("database not ready");
            }
            cutoff = cut;
            return 0;
        }
    }

    private final MemoryQueue queue = new MemoryQueue();
    private final FakeWire wire = new FakeWire();
    private final List<AiReportWorker> started = new ArrayList<>();

    private PromptSource prompts = (run, module) -> Optional.of(new PromptSource.Built("test.report/1", AiPrompt.of("Say it.", new AiPrompt.Fact("a", "b"))));

    @BeforeEach
    void reset() {
        wire.reset();
    }

    @AfterEach
    void stopWorkers() {
        started.forEach(AiReportWorker::stop);
    }

    private AiReportWorker worker(boolean enabled) {
        return worker(enabled, AiTestKit.service(wire, AiTestKit.working("en")), Duration.ofSeconds(2));
    }

    private AiReportWorker worker(boolean enabled, AiAnalysisService ai, Duration grace) {
        AiReportWorker worker = new AiReportWorker(queue, (run, module) -> prompts.build(run, module), ai, enabled, grace, TICK, Duration.ofSeconds(2), Clock.systemUTC());
        started.add(worker);
        return worker;
    }

    private static void eventually(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("the condition did not become true in 10 seconds");
            }
            Thread.sleep(5);
        }
    }

    // ---- the order and the outcomes ---------------------------------------------------------------

    @Test
    void givenThreeReports_whenTurnsAreTaken_thenTheyAreCalledOneAtATimeInTheOrderRequested() {
        Pending first = queue.add("build_integrity");
        Pending second = queue.add("build_integrity");
        Pending third = queue.add("build_integrity");
        wire.answer("A plain text answer.");
        AiReportWorker worker = worker(true);

        assertTrue(worker.processNext());
        assertTrue(worker.processNext());
        assertTrue(worker.processNext());
        assertFalse(worker.processNext(), "nothing is left, so the caller waits");

        assertEquals(List.of(first, second, third), queue.endedPending);
        assertEquals(3, wire.calls().size());
        assertEquals(1, wire.mostActive());
        assertEquals(Outcome.ready("A plain text answer."), queue.ended.get(0));
    }

    @Test
    void givenEveryFailureOfTheService_whenTurnsAreTaken_thenTheStatusAndCauseAreTheLowerCaseNamesOfTheService() {
        List<AiResult> results = new ArrayList<>();
        for (Status status : Status.values()) {
            if (status == Status.OK) {
                continue;
            }
            for (Cause cause : Cause.values()) {
                if (cause != Cause.NONE && cause != Cause.CANCELLED) {
                    results.add(AiResult.of(status, cause));
                }
            }
        }
        AiReportWorker worker = worker(true);
        List<Outcome> expected = new ArrayList<>();
        for (AiResult result : results) {
            queue.add("build_integrity");
            wire.answer(result);
            assertTrue(worker.processNext());
            expected.add(Outcome.failed(
                    result.status().name().toLowerCase(java.util.Locale.ROOT), result.cause().name().toLowerCase(java.util.Locale.ROOT)));
        }

        assertEquals(expected, queue.ended);
        assertTrue(queue.ended.stream().allMatch(outcome -> "failed".equals(outcome.status())));
    }

    @Test
    void givenAFailureWithoutACause_whenATurnIsTaken_thenItIsInternal() {
        queue.add("build_integrity");
        wire.answer(AiResult.of(Status.UNAVAILABLE, Cause.NONE));

        assertTrue(worker(true).processNext());

        assertEquals(Outcome.failed("unavailable", "internal"), queue.ended.get(0));
    }

    @Test
    void givenAnAnswerLongerThanTheContractAllows_whenATurnIsTaken_thenTheTextIsCutAtFourThousandCharacters() {
        queue.add("build_integrity");
        wire.answer("x".repeat(9000));
        AiAnalysisService generous = AiTestKit.serviceWithOutputCap(wire, AiTestKit.working("en"), 9000);

        assertTrue(worker(true, generous, Duration.ofSeconds(2)).processNext());

        assertEquals(4000, queue.ended.get(0).text().length());
        assertEquals("ready", queue.ended.get(0).status());
    }

    // ---- what goes wrong around the call ----------------------------------------------------------

    @Test
    void givenARunThatCannotAskAnyMore_whenATurnIsTaken_thenNoCallIsMadeAndTheReportFails() {
        queue.add("build_integrity");
        prompts = (run, module) -> Optional.empty();

        assertTrue(worker(true).processNext());

        assertEquals(0, wire.calls().size());
        assertEquals(Outcome.failed("unavailable", "internal"), queue.ended.get(0));
    }

    @Test
    void givenAPromptThatThrows_whenATurnIsTaken_thenTheReportFailsAndTheNextOneIsStillTaken() {
        queue.add("build_integrity");
        queue.add("build_integrity");
        AtomicInteger asked = new AtomicInteger();
        prompts = (run, module) -> {
            if (asked.getAndIncrement() == 0) {
                throw new IllegalStateException("/home/user/secret-path/build");
            }
            return Optional.of(new PromptSource.Built("test.report/1", AiPrompt.of("Say it.")));
        };
        wire.answer("Fine.");
        AiReportWorker worker = worker(true);

        assertTrue(worker.processNext());
        assertTrue(worker.processNext());

        assertEquals(Outcome.failed("unavailable", "internal"), queue.ended.get(0));
        assertEquals(Outcome.ready("Fine."), queue.ended.get(1));
    }

    @Test
    void givenAnErrorOfTheJvmInThePrompt_whenATurnIsTaken_thenTheErrorIsNotSwallowed() {
        queue.add("build_integrity");
        prompts = (run, module) -> {
            throw new OutOfMemoryError("test");
        };

        assertThrows(OutOfMemoryError.class, () -> worker(true).processNext());
    }

    @Test
    void givenADatabaseThatCannotBeRead_whenATurnIsTaken_thenNothingIsCalledAndTheCallerWaits() {
        queue.add("build_integrity");
        queue.failOldest = new IllegalStateException("down");
        AiReportWorker worker = worker(true);

        assertFalse(worker.processNext());
        assertFalse(worker.processNext(), "the second failure is not reported again, and still nothing is called");
        queue.failOldest = null;
        wire.answer("Back.");
        assertTrue(worker.processNext());

        assertEquals(1, wire.calls().size());
        assertEquals(Outcome.ready("Back."), queue.ended.get(0));
    }

    @Test
    void givenAnErrorOfTheJvmWhileReadingTheQueue_whenATurnIsTaken_thenTheErrorIsNotSwallowed() {
        queue.failOldestWith = new StackOverflowError();

        assertThrows(StackOverflowError.class, () -> worker(true).processNext());
    }

    @Test
    void givenADatabaseThatRefusesTheOutcome_whenTheNextTurnIsTaken_thenTheOutcomeIsWrittenAgainAndTheCallIsNotRepeated() {
        queue.add("build_integrity");
        queue.finishFailures = 1;
        wire.answer("Once.");
        AiReportWorker worker = worker(true);

        assertTrue(worker.processNext());
        assertEquals(List.of(), queue.ended);
        assertFalse(worker.processNext(), "the outcome is written first, then nothing is left");

        assertEquals(List.of(Outcome.ready("Once.")), queue.ended);
        assertEquals(1, wire.calls().size(), "a report is never asked twice");
    }

    @Test
    void givenAnAnswerThatTheTableRefusesForGood_whenItIsWritten_thenTheReportEndsInternalAndTheQueueGoesOn() {
        queue.add("build_integrity");
        queue.add("build_integrity");
        queue.refuseAnswers = true;
        wire.answer("An answer that violates a constraint.");
        AiReportWorker worker = worker(true);

        assertTrue(worker.processNext(), "the first report was asked");
        assertEquals(List.of(), queue.ended);
        assertTrue(worker.processNext(), "a constraint violation is not repeated: the internal failure is written, and the second report gets its turn");
        assertEquals(List.of(Outcome.failed("unavailable", "internal")), queue.ended);
        assertEquals(2, wire.calls().size(), "the first report was never asked twice");

        queue.refuseAnswers = false;
        assertFalse(worker.processNext(), "the internal failure of the second report is written, then nothing is left");
        assertEquals(List.of(Outcome.failed("unavailable", "internal"), Outcome.failed("unavailable", "internal")), queue.ended);
        assertEquals(2, wire.calls().size());
    }

    @Test
    void givenADatabaseThatKeepsRefusing_whenTheCapIsReached_thenTheReportIsGivenUpOnAndTheInternalFailureIsWrittenWhenItAnswers() {
        queue.add("build_integrity");
        wire.answer("Never stored.");
        queue.refuseAll = true;
        AiReportWorker worker = worker(true);

        assertTrue(worker.processNext());
        for (int i = 0; i < AiReportWorker.MAX_WRITE_ATTEMPTS + 3; i++) {
            assertFalse(worker.processNext(), "nothing is asked while the outcome cannot be stored");
        }
        assertEquals(List.of(), queue.ended);
        queue.refuseAll = false;

        assertFalse(worker.processNext(), "the internal failure is written, then nothing is left");

        assertEquals(List.of(Outcome.failed("unavailable", "internal")), queue.ended, "the answer that could not be stored is not kept");
        assertEquals(1, wire.calls().size());
    }

    @Test
    void givenARunDeletedDuringTheCall_whenTheCallEnds_thenTheCallWasToldToStopAndTheAnswerIsDropped() {
        Pending pending = queue.add("build_integrity");
        wire.script(sent -> {
            queue.rowGone = true;
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!sent.cancelled().getAsBoolean() && System.nanoTime() < end) {
                Thread.onSpinWait();
            }
            return sent.cancelled().getAsBoolean()
                    ? AiResult.of(Status.UNAVAILABLE, Cause.CANCELLED)
                    : AiResult.ok("The answer of a deleted run.");
        });

        assertTrue(worker(true).processNext());

        assertEquals(List.of(), queue.ended, "nothing is stored for a report whose row is gone");
        assertFalse(queue.pending.contains(pending));
    }

    @Test
    void givenAnAnswerThatCameAfterTheRowWasDeleted_whenItIsWritten_thenItIsDropped() {
        Pending pending = queue.add("build_integrity");
        wire.script(sent -> {
            queue.pending.remove(pending);
            return AiResult.ok("Too late.");
        });

        assertTrue(worker(true).processNext());

        assertEquals(List.of(), queue.ended);
    }

    // ---- the thread -----------------------------------------------------------------------------------

    @Test
    void givenAStartedWorker_whenAReportIsRequested_thenTheThreadMakesTheCallAndRecoveryRanFirst() throws Exception {
        wire.answer("From the thread.");
        AiReportWorker worker = worker(true);
        worker.start();
        worker.start();
        worker.awaitRecovery();
        queue.add("build_integrity");
        worker.wake();

        eventually(() -> queue.ended.size() == 1);
        worker.stop();

        assertEquals(Outcome.ready("From the thread."), queue.ended.get(0));
        assertEquals(1, queue.recoveries.get());
        assertTrue(queue.cutoff != null, "the recovery fails what was requested before this start");
        assertTrue(worker.isStopping());
    }

    @Test
    void givenADatabaseThatIsNotReadyAtStart_whenTheWorkerStarts_thenRecoveryIsRetriedBeforeAnyTurn() throws Exception {
        queue.toFailOnRecovery = 2;
        AiReportWorker worker = worker(true);
        worker.start();

        worker.awaitRecovery();
        eventually(() -> queue.recoveries.get() >= 3);

        assertTrue(queue.cutoff != null, "the third attempt worked");
    }

    @Test
    void givenAWorkerThatIsOff_whenItStarts_thenNoThreadRunsAndARequestDoesNotWait() {
        queue.add("build_integrity");
        AiReportWorker worker = worker(false);
        worker.start();
        long start = System.nanoTime();
        worker.awaitRecovery();
        worker.stop();

        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(1));
        assertEquals(0, wire.calls().size());
        assertEquals(0, queue.recoveries.get());
    }

    @Test
    void givenACallInProgress_whenTheWorkerStops_thenTheCallIsToldToStopAndTheReportEndsInterrupted() throws Exception {
        CountDownLatch inCall = new CountDownLatch(1);
        wire.script(sent -> {
            inCall.countDown();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!sent.cancelled().getAsBoolean() && System.nanoTime() < end) {
                Thread.onSpinWait();
            }
            return AiResult.of(Status.UNAVAILABLE, Cause.CANCELLED);
        });
        queue.add("build_integrity");
        AiReportWorker worker = worker(true);
        worker.start();
        worker.wake();
        assertTrue(inCall.await(10, TimeUnit.SECONDS));

        worker.stop();

        assertEquals(List.of(Outcome.interrupted()), queue.ended);
        assertEquals("interrupted", queue.ended.get(0).failureStatus());
        assertNull(queue.ended.get(0).failureCause());
    }

    @Test
    void givenACallThatIgnoresTheStop_whenTheGraceEnds_thenTheWorkerIsInterruptedAndStopReturns() throws Exception {
        CountDownLatch inCall = new CountDownLatch(1);
        wire.script(sent -> {
            inCall.countDown();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                // the stop gave up on the call
            }
            return AiResult.of(Status.UNAVAILABLE, Cause.NETWORK);
        });
        queue.add("build_integrity");
        AiReportWorker worker = worker(true, AiTestKit.service(wire, AiTestKit.working("en")), Duration.ofMillis(100));
        worker.start();
        worker.wake();
        assertTrue(inCall.await(10, TimeUnit.SECONDS));

        long start = System.nanoTime();
        worker.stop();

        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10));
    }

    @Test
    void givenAWorkerThatWasNeverStarted_whenItStops_thenItReturnsAtOnce() {
        AiReportWorker worker = worker(true);

        worker.stop();

        assertTrue(worker.isStopping());
    }

    @Test
    void theCancellationOfTheCallIsOnlyTrueOnceTheRowIsGoneAndStaysTrue() {
        List<Boolean> seen = new CopyOnWriteArrayList<>();
        wire.script(sent -> {
            BooleanSupplier cancelled = sent.cancelled();
            seen.add(cancelled.getAsBoolean());
            queue.rowGone = true;
            try {
                Thread.sleep(600);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            seen.add(cancelled.getAsBoolean());
            seen.add(cancelled.getAsBoolean());
            return AiResult.of(Status.UNAVAILABLE, Cause.CANCELLED);
        });
        queue.add("build_integrity");

        assertTrue(worker(true).processNext());

        assertEquals(List.of(false, true, true), seen);
    }

    @Test
    void givenADatabaseThatCannotAnswerWhetherTheRowIsThere_whenTheCallAsks_thenTheCallIsNotStopped() {
        List<Boolean> seen = new CopyOnWriteArrayList<>();
        wire.script(sent -> {
            queue.failIsPending = true;
            seen.add(sent.cancelled().getAsBoolean());
            return AiResult.ok("Still written.");
        });
        queue.add("build_integrity");

        assertTrue(worker(true).processNext());

        assertEquals(List.of(false), seen, "a database that does not answer is not a reason to stop");
        assertEquals(List.of(Outcome.ready("Still written.")), queue.ended);
    }

    // ---- the lifecycle hooks and the corners of the thread ---------------------------------------------------

    @Test
    void givenTheStartupAndShutdownEvents_whenTheyArrive_thenTheWorkerStartsAndStops() throws Exception {
        AiReportWorker worker = worker(true);

        worker.onStart(null);
        worker.awaitRecovery();
        eventually(() -> queue.recoveries.get() == 1);
        worker.onStop(null);

        assertTrue(worker.isStopping());
    }

    @Test
    void givenTheConfigurationOfTheApplication_whenTheWorkerIsBuilt_thenItReadsItsThreeProperties() {
        AiReportConfig config = new AiReportConfig() {
            @Override
            public boolean enabled() {
                return false;
            }

            @Override
            public Duration stopGrace() {
                return Duration.ofSeconds(1);
            }

            @Override
            public Duration pollInterval() {
                return Duration.ofMillis(10);
            }
        };
        io.shipcheck.backend.model.AiReportRepository repository = new io.shipcheck.backend.model.AiReportRepository(null);
        AiReportWorker worker = new AiReportWorker(
                repository,
                new ReportPrompts(new io.shipcheck.backend.core.ModuleRegistry(List.of(new io.shipcheck.backend.core.CoreModule())), repository),
                AiTestKit.service(wire, AiTestKit.working("en")),
                config);

        worker.start();
        worker.awaitRecovery();
        worker.stop();

        assertTrue(worker.isStopping());
    }

    @Test
    void givenAnInterruptedCaller_whenItWaitsForTheRecoveryOrStopsTheWorker_thenTheInterruptIsKept() throws Exception {
        CountDownLatch inCall = new CountDownLatch(1);
        wire.script(sent -> {
            inCall.countDown();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                // the stop gave up on the call
            }
            return AiResult.of(Status.UNAVAILABLE, Cause.NETWORK);
        });
        queue.add("build_integrity");
        AiReportWorker worker = worker(true, AiTestKit.service(wire, AiTestKit.working("en")), Duration.ofSeconds(5));
        worker.start();
        worker.wake();
        assertTrue(inCall.await(10, TimeUnit.SECONDS));

        Thread.currentThread().interrupt();
        worker.awaitRecovery();
        assertTrue(Thread.interrupted(), "a wait that is interrupted keeps the flag");
        Thread.currentThread().interrupt();
        worker.stop();

        assertTrue(Thread.interrupted(), "a stop that is interrupted keeps the flag");
    }

    @Test
    void givenAnIdleWorker_whenItsThreadIsInterrupted_thenItStopsInsteadOfWaiting() throws Exception {
        AiReportWorker worker = worker(true);
        worker.start();
        worker.awaitRecovery();
        Thread thread = Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().equals("shipcheck-ai-report-worker") && t.isAlive())
                .findFirst()
                .orElseThrow();

        thread.interrupt();

        eventually(() -> !thread.isAlive());
        assertTrue(worker.isStopping());
    }

    @Test
    void givenAnErrorOfTheJvmInTheLoop_whenTheThreadRuns_thenItIsLoggedAndTheThreadEnds() throws Exception {
        CountDownLatch died = new CountDownLatch(1);
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            if (thread.getName().equals("shipcheck-ai-report-worker")) {
                died.countDown();
            }
        });
        try {
            queue.failOldestWith = new StackOverflowError();
            AiReportWorker worker = worker(true);

            worker.start();

            assertTrue(died.await(10, TimeUnit.SECONDS), "the thread of the worker ended with the error");
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }
}
