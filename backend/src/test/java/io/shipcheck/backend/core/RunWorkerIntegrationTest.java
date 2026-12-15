package io.shipcheck.backend.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.engine.generic.GenericEngineAdapter;
import io.shipcheck.backend.ingest.IngestFailure;
import io.shipcheck.backend.ingest.IngestLimits;
import io.shipcheck.backend.ingest.IngestResult;
import io.shipcheck.backend.ingest.Ingestion;
import io.shipcheck.backend.model.ArtifactRepository;
import io.shipcheck.backend.model.RunLifecycle;
import io.shipcheck.backend.model.RunLifecycle.Claimed;
import io.shipcheck.backend.model.RunRepository;
import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.LogCapture;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The worker (docs/api.md, "Run lifecycle"): one run at a time in the order of {@code createdAt}, the recovery of what
 * the last process left before the first claim, a database that comes and goes, and the stop of the backend in the
 * middle of a run. The ingestion is a script of the test; the lifecycle, the pipeline and PostgreSQL are the real ones.
 */
@Tag("integration")
class RunWorkerIntegrationTest {

    private static final Instant T1 = Instant.parse("2026-12-15T10:00:01Z");
    private static final Instant T2 = Instant.parse("2026-12-15T10:00:02Z");
    private static final Instant T3 = Instant.parse("2026-12-15T10:00:03Z");

    private static ThrowawayDatabase db;
    private static RunLifecycle lifecycle;
    private static RunRepository runs;
    private static Fixtures fixtures;

    @TempDir
    Path tmp;

    UUID project;
    Script script;
    final List<RunWorker> started = new ArrayList<>();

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
        project = fixtures.project("Moonlit Courier", "2026-12-15T09:00:00.000Z");
        script = new Script(tmp);
    }

    @AfterEach
    void stopWorkers() {
        started.forEach(RunWorker::stop);
    }

    // ---- the fixtures of a test ---------------------------------------------------------------

    @FunctionalInterface
    interface Hook {
        void run(UUID runId, Cancellation cancellation) throws Exception;
    }

    /** The ingestion of a test: it records what starts, how many run at once, and does what the hook says. */
    private static final class Script implements Ingestion {
        final Path root;
        final List<UUID> startedRuns = new CopyOnWriteArrayList<>();
        final AtomicInteger concurrent = new AtomicInteger();
        final AtomicInteger maxConcurrent = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        volatile Hook hook = (runId, cancellation) -> {};

        Script(Path root) {
            this.root = root;
        }

        @Override
        public IngestResult ingest(
                UUID runId, InputKind kind, Path input, IngestLimits limits, Cancellation cancellation, Instant deadline) {
            startedRuns.add(runId);
            maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
            try {
                hook.run(runId, cancellation);
                return IngestResult.of(runId, root, false, 0, 0, closed::incrementAndGet);
            } catch (RuntimeException | Error passThrough) {
                throw passThrough;
            } catch (Exception checked) {
                throw new IllegalStateException(checked);
            } finally {
                concurrent.decrementAndGet();
            }
        }
    }

    private RunPipeline pipeline(RunLifecycle with, AnalyzerModule... modules) {
        List<AnalyzerModule> all = new ArrayList<>();
        all.add(new CoreModule());
        all.addAll(List.of(modules));
        return new RunPipeline(
                with,
                new ArtifactRepository(db.transactions()),
                script,
                new ModuleRegistry(all),
                new EngineRegistry(List.of(new GenericEngineAdapter())),
                IngestLimits.DEFAULTS.withMinFreeBytes(0),
                Duration.ofSeconds(30),
                Duration.ofSeconds(5),
                Clock.systemUTC());
    }

    private RunWorker worker(RunLifecycle with, BooleanSupplier recordModules, Duration stopGrace) {
        RunWorker worker = new RunWorker(
                with,
                pipeline(with),
                recordModules,
                true,
                stopGrace,
                Duration.ofMillis(40),
                Duration.ofSeconds(10),
                Clock.systemUTC());
        started.add(worker);
        return worker;
    }

    private RunWorker worker() {
        return worker(lifecycle, () -> true, Duration.ofSeconds(5));
    }

    private UUID queued(Instant at) {
        return UUID.fromString(lifecycle.create(project, InputKind.FOLDER, tmp.toString(), at).orElseThrow().id());
    }

    private String status(UUID id) {
        return runs.find(id).orElseThrow().status();
    }

    private void awaitStatus(UUID id, String expected) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        String last = null;
        while (System.nanoTime() < end) {
            last = status(id);
            if (last.equals(expected)) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("the run " + id + " is " + last + ", not " + expected);
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(30, TimeUnit.SECONDS), "the latch was not released in time");
    }

    private List<String> findings(UUID id) throws SQLException {
        return db.column("SELECT module_id || '|' || code || '|' || params::text FROM finding WHERE run_id = ? ORDER BY code", id);
    }

    // ---- one at a time, in order ----------------------------------------------------------------

    @Test
    void givenTwoQueuedRuns_whenTheWorkerRuns_thenTheOlderStartsFirstAndTheSecondWaitsForIt() throws Exception {
        RunWorker worker = worker();
        worker.start();
        worker.awaitRecovery();
        UUID first = queued(T1);
        CountDownLatch inFirst = new CountDownLatch(1);
        CountDownLatch gate = new CountDownLatch(1);
        script.hook = (runId, cancellation) -> {
            if (runId.equals(first)) {
                inFirst.countDown();
                gate.await();
            }
        };
        worker.wake();
        await(inFirst);
        // inserted in the reverse order of their creation times: the queue is ordered by createdAt, not by insertion
        UUID third = queued(T3);
        UUID second = queued(T2);
        worker.wake();
        Thread.sleep(300);

        assertEquals(List.of(first), script.startedRuns, "the others do not start while the first runs");
        assertEquals("running", status(first));
        assertEquals("queued", status(second));
        assertEquals("queued", status(third));
        gate.countDown();
        awaitStatus(first, "completed");
        awaitStatus(second, "completed");
        awaitStatus(third, "completed");
        assertEquals(List.of(first, second, third), script.startedRuns);
        assertEquals(1, script.maxConcurrent.get());
        assertEquals(3, script.closed.get());
    }

    @Test
    void givenARunQueuedAfterTheWorkerIsIdle_whenItIsWokenOrNot_thenItIsProcessedByTheSignalOrByThePoll() throws Exception {
        RunWorker worker = worker();
        worker.start();
        worker.awaitRecovery();

        UUID signalled = queued(T1);
        worker.wake();
        worker.wake();
        awaitStatus(signalled, "completed");
        UUID polled = queued(T2);
        awaitStatus(polled, "completed");

        assertEquals(List.of(signalled, polled), script.startedRuns);
    }

    @Test
    void givenAWorkerThatIsOff_whenItIsStarted_thenNothingRunsAndNobodyWaitsForTheRecovery() throws Exception {
        UUID waiting = queued(T1);
        RunWorker off = new RunWorker(
                lifecycle, pipeline(lifecycle), () -> true, false, Duration.ofSeconds(1), Duration.ofMillis(20), Duration.ofSeconds(60), Clock.systemUTC());
        started.add(off);

        long begin = System.nanoTime();
        off.start();
        off.awaitRecovery();
        off.wake();
        Thread.sleep(200);

        assertTrue(Duration.ofNanos(System.nanoTime() - begin).compareTo(Duration.ofSeconds(5)) < 0, "no wait for the recovery");
        assertEquals("queued", status(waiting));
        assertEquals(List.of(), script.startedRuns);
        off.stop();
    }

    @Test
    void givenAWorkerThatIsStartedTwiceOrStoppedBeforeItStarted_whenCalled_thenNothingBreaks() throws Exception {
        RunWorker never = worker();
        never.stop();
        assertTrue(never.isStopping());

        RunWorker twice = worker();
        twice.start();
        twice.start();
        twice.awaitRecovery();
        UUID id = queued(T1);
        twice.wake();
        awaitStatus(id, "completed");
        twice.stop();
        twice.stop();

        assertEquals(List.of(id), script.startedRuns);
    }

    // ---- recovery at start -----------------------------------------------------------------------

    @Test
    void givenRunsLeftByTheLastProcess_whenTheWorkerStarts_thenTheyAreFailedAsInterruptedBeforeAnythingIsClaimedAndANewRunIsStillProcessed() throws Exception {
        UUID left = queued(T1);
        UUID leftRunning = queued(T2);
        fixtures.execute("UPDATE analysis_run SET status = 'running', phase = 'ingesting', started_at = created_at WHERE id = ?", leftRunning);
        RunWorker worker = worker();

        worker.start();
        worker.awaitRecovery();
        UUID fresh = queued(T3);
        worker.wake();
        awaitStatus(fresh, "completed");

        assertEquals("failed", status(left));
        assertEquals("failed", status(leftRunning));
        assertEquals(List.of("core|core.run_failed|{\"cause\": \"interrupted\"}"), findings(left));
        assertEquals(List.of("core|core.run_failed|{\"cause\": \"interrupted\"}"), findings(leftRunning));
        assertEquals(List.of(fresh), script.startedRuns, "what the last process left is failed, not resumed");
        assertEquals(List.of(), findings(fresh));
    }

    @Test
    void givenTheModulesCannotBeRecordedYet_whenTheWorkerStarts_thenItWaitsAndRetriesAndNeverClaimsBeforeTheRecovery() throws Exception {
        UUID left = queued(T1);
        AtomicInteger calls = new AtomicInteger();
        RunWorker worker = worker(
                lifecycle,
                () -> {
                    int call = calls.incrementAndGet();
                    if (call == 2) {
                        throw new IllegalStateException("the module table refused the write");
                    }
                    return call > 3;
                },
                Duration.ofSeconds(5));
        RunWorker impatient = new RunWorker(
                lifecycle, pipeline(lifecycle), () -> false, true, Duration.ofSeconds(1), Duration.ofMillis(40), Duration.ofMillis(200), Clock.systemUTC());
        started.add(impatient);
        impatient.start();
        long begin = System.nanoTime();
        impatient.awaitRecovery();
        long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
        impatient.stop();

        try (LogCapture log = new LogCapture()) {
            worker.start();
            awaitStatus(left, "failed");

            assertTrue(calls.get() >= 4, "retried until it worked: " + calls.get());
            assertEquals(1, log.linesWith("could not use the database").size(), "reported once, not at every retry");
            assertTrue(log.contains("can use the database again"));
        }
        assertTrue(waitedMillis >= 150 && waitedMillis < 10_000, "a request waits for the recovery, but not for ever: " + waitedMillis);
        assertEquals(List.of(), script.startedRuns, "the left-over run was failed, not processed");
        assertEquals(List.of("core|core.run_failed|{\"cause\": \"interrupted\"}"), findings(left));
    }

    // ---- a database that comes and goes ------------------------------------------------------------

    @Test
    void givenTheDatabaseIsGoneWhileTheWorkerWaits_whenItReturns_thenTheWorkerNeverCrashedAndReportedOnce() throws Exception {
        AtomicInteger refusals = new AtomicInteger(8);
        RunLifecycle flaky = new RunLifecycle(db.transactions()) {
            @Override
            public Optional<Claimed> claimNext(Instant now, String coreVersion) {
                if (refusals.getAndDecrement() > 0) {
                    throw new IllegalStateException("the database is gone");
                }
                return super.claimNext(now, coreVersion);
            }
        };
        RunWorker worker = worker(flaky, () -> true, Duration.ofSeconds(5));

        try (LogCapture log = new LogCapture()) {
            worker.start();
            worker.awaitRecovery();
            UUID id = queued(T1);
            awaitStatus(id, "completed");

            assertEquals(1, log.linesWith("could not use the database").size(), String.valueOf(log.lines()));
            assertTrue(log.contains("can use the database again"));
            assertEquals(List.of(id), script.startedRuns);
        }
    }

    @Test
    void givenAFailureTheDatabaseRefused_whenTheDatabaseIsBack_thenTheLoopWritesItBeforeItClaimsAgain() throws Exception {
        AtomicBoolean down = new AtomicBoolean(true);
        RunLifecycle flaky = new RunLifecycle(db.transactions()) {
            @Override
            public boolean fail(UUID runId, String cause, Instant now) {
                if (down.get()) {
                    throw new IllegalStateException("the database is gone");
                }
                return super.fail(runId, cause, now);
            }
        };
        script.hook = (runId, cancellation) -> {
            throw new IngestFailure(IngestFailure.Cause.NO_SPACE);
        };
        RunWorker worker = worker(flaky, () -> true, Duration.ofSeconds(5));

        worker.start();
        worker.awaitRecovery();
        UUID id = queued(T1);
        worker.wake();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (script.startedRuns.isEmpty() && System.nanoTime() < end) {
            Thread.sleep(20);
        }
        Thread.sleep(300);
        assertEquals("running", status(id), "the failure is not written while the database refuses it");
        UUID later = queued(T2);
        Thread.sleep(300);
        assertEquals("queued", status(later), "nothing new is claimed while a failure is waiting to be written");

        down.set(false);
        awaitStatus(id, "failed");
        awaitStatus(later, "failed");

        assertEquals(List.of("core|core.run_failed|{\"cause\": \"no_space\"}"), findings(id));
        assertEquals(List.of(id, later), script.startedRuns);
    }

    @Test
    void givenARunThatEndsWithAnError_whenTheWorkerGoesOn_thenTheNextRunIsStillProcessed() throws Exception {
        script.hook = (runId, cancellation) -> {
            if (runId.equals(script.startedRuns.get(0))) {
                throw new AssertionError("an error from the ingestion");
            }
        };
        RunWorker worker = worker();

        try (LogCapture log = new LogCapture()) {
            worker.start();
            worker.awaitRecovery();
            UUID bad = queued(T1);
            UUID good = queued(T2);
            worker.wake();
            awaitStatus(good, "completed");
            assertEquals("failed", status(bad));
            assertEquals(List.of("core|core.run_failed|{\"cause\": \"internal\"}"), findings(bad));

            assertEquals(1, log.linesWith("ended with an error that the pipeline did not handle").size());
            assertFalse(log.contains("could not use the database"), "an error of a run is not a database failure");
        }
    }

    // ---- the backend stops --------------------------------------------------------------------------

    @Test
    void givenARunInProgress_whenTheWorkerIsStopped_thenItEndsInterruptedWithinTheGraceAndTheQueuedRunIsLeftAlone() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        script.hook = (runId, cancellation) -> {
            inside.countDown();
            while (!cancellation.isCancelled()) {
                Thread.sleep(10);
            }
            throw new IngestFailure(IngestFailure.Cause.INTERRUPTED);
        };
        RunWorker worker = worker();
        worker.start();
        worker.awaitRecovery();
        UUID id = queued(T1);
        worker.wake();
        await(inside);
        UUID waiting = queued(T2);

        long begin = System.nanoTime();
        worker.stop();

        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin) < 5000, "the worker stopped inside its grace");
        assertEquals("failed", status(id));
        assertEquals(List.of("core|core.run_failed|{\"cause\": \"interrupted\"}"), findings(id));
        assertEquals("queued", status(waiting), "a queued run is left for the recovery of the next start");
        assertEquals(List.of(id), script.startedRuns);
        assertTrue(worker.isStopping());
    }

    @Test
    void givenARunThatIgnoresTheStop_whenTheGracePasses_thenTheWorkerIsInterruptedAsALastResortAndTheRunStillEnds() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        script.hook = (runId, cancellation) -> {
            inside.countDown();
            Thread.sleep(60_000);
        };
        RunWorker worker = worker(lifecycle, () -> true, Duration.ofMillis(300));
        worker.start();
        worker.awaitRecovery();
        UUID id = queued(T1);
        worker.wake();
        await(inside);

        long begin = System.nanoTime();
        try (LogCapture log = new LogCapture()) {
            worker.stop();

            assertTrue(log.contains("did not stop within its grace period"));
        }

        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin) < 15_000);
        awaitStatus(id, "failed");
        assertEquals(
                List.of("core|core.run_failed|{\"cause\": \"interrupted\"}"),
                findings(id),
                "what breaks while the backend stops is the stop (docs/api.md: SIGTERM ends the run interrupted)");
    }

    /** A module that does not look at its cancellation and does not leave when interrupted, until the test lets it. */
    private static final class Stubborn implements AnalyzerModule {
        final CountDownLatch inside = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final ModuleDescriptor descriptor = new ModuleDescriptor(
                "stubborn",
                "1.0.0",
                CoreModule.MODULE_API,
                Set.of(InputKind.FOLDER, InputKind.ZIP),
                List.of(new FindingCodeSpec("stubborn.found", Set.of(Severity.LOW), List.of())));

        @Override
        public ModuleDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public ModuleHealth selfCheck() {
            return ModuleHealth.READY;
        }

        @Override
        public boolean appliesTo(AnalysisContext context) {
            return true;
        }

        @Override
        public void analyze(AnalysisContext context) {
            inside.countDown();
            while (true) {
                try {
                    release.await();
                    return;
                } catch (InterruptedException ignored) {
                    // the defect of the module: it does what it was doing
                }
            }
        }
    }

    @Test
    void givenAModuleThatIgnoresTheStopDuringSigterm_whenTheWorkerIsStopped_thenTheRunEndsInterruptedInsideTheGraceWithoutTheLastResortInterrupt() throws Exception {
        fixtures.module("stubborn", "1.0.0");
        Stubborn stubborn = new Stubborn();
        RunWorker worker = new RunWorker(
                lifecycle,
                pipeline(lifecycle, stubborn),
                () -> true,
                true,
                Duration.ofSeconds(4),
                Duration.ofMillis(40),
                Duration.ofSeconds(10),
                Clock.systemUTC());
        started.add(worker);
        worker.start();
        worker.awaitRecovery();
        UUID id = queued(T1);
        worker.wake();
        await(stubborn.inside);

        long begin = System.nanoTime();
        try (LogCapture log = new LogCapture()) {
            worker.stop();
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);

            assertTrue(millis < 4000, "the stop returned inside its grace, not after the 5 s of the module grace: " + millis);
            assertFalse(log.contains("did not stop within its grace period"), "the worker thread was never interrupted");
        } finally {
            stubborn.release.countDown();
        }

        assertEquals("failed", status(id));
        assertEquals(List.of("core|core.run_failed|{\"cause\": \"interrupted\"}"), findings(id));
        assertEquals(
                List.of("1|stubborn|failed"),
                db.column("SELECT ordinal || '|' || module_id || '|' || status FROM run_module WHERE run_id = ? AND module_id <> 'core'", id));
        assertEquals(1, script.closed.get(), "the extraction folder was released");
    }

    @Test
    void givenTheStopWait_whenTheWorkerIsNotStoppingAndWhenItIs_thenItIsTheGraceAndThenWhatIsLeftOfItLessTheReserve() throws Exception {
        RunWorker worker = worker(lifecycle, () -> true, Duration.ofSeconds(8));

        assertEquals(Duration.ofSeconds(8), worker.stopWait());
        worker.stop();
        Duration left = worker.stopWait();

        assertTrue(left.compareTo(Duration.ofMillis(7000)) <= 0 && left.compareTo(Duration.ofMillis(6000)) > 0, String.valueOf(left));
    }

    @Test
    void givenAnIdleWorker_whenItIsStopped_thenItReturnsAtOnce() throws Exception {
        RunWorker worker = worker();
        worker.start();
        worker.awaitRecovery();

        long begin = System.nanoTime();
        worker.stop();

        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin) < 2000);
    }

    @Test
    void givenARunDeletedWhileItWaited_whenTheWorkerRuns_thenItIsNeverProcessed() throws Exception {
        CountDownLatch inBlocker = new CountDownLatch(1);
        CountDownLatch gate = new CountDownLatch(1);
        script.hook = (runId, cancellation) -> {
            if (script.startedRuns.size() == 1) {
                inBlocker.countDown();
                gate.await();
            }
        };
        RunWorker worker = worker();
        worker.start();
        worker.awaitRecovery();
        UUID blocker = queued(T1);
        worker.wake();
        await(inBlocker);
        UUID cancelled = queued(T2);
        UUID kept = queued(T3);

        assertEquals(io.shipcheck.backend.model.DeleteOutcome.DELETED, runs.delete(cancelled));
        gate.countDown();
        awaitStatus(kept, "completed");

        assertEquals(List.of(blocker, kept), script.startedRuns);
        assertEquals(Optional.empty(), runs.find(cancelled));
        assertNotNull(runs.find(kept).orElseThrow().finishedAt());
    }
}
