package io.shipcheck.backend.report;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.shipcheck.backend.ai.AiAnalysisService;
import io.shipcheck.backend.ai.AiResult;
import io.shipcheck.backend.db.DatabaseException;
import io.shipcheck.backend.http.Failures;
import io.shipcheck.backend.model.AiReportQueue;
import io.shipcheck.backend.model.AiReportQueue.Outcome;
import io.shipcheck.backend.model.AiReportQueue.Pending;
import io.shipcheck.backend.model.AiReportRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/**
 * The queue of the AI reports (docs/manifest.md, section 6; docs/api.md, "POST .../ai-report"). {@code
 * AiAnalysisService.complete} does not queue: it refuses a second call of a run at once, and a call when no slot is free,
 * with {@code UNAVAILABLE/BUSY}. This worker queues the reports itself: one thread takes the pending reports of the table
 * {@code ai_report} in the order requested and makes the calls one at a time, so a report waits as {@code pending} for its
 * turn and is never {@code failed busy} because of another report. The queue is the table, so nothing waits in memory and
 * a restart loses nothing it had not already lost.
 *
 * <p>Start: every report that the last process left {@code pending} is failed with {@code interrupted}, before the first
 * turn; a request waits for that ({@link #awaitRecovery()}), so a new report is never taken for a left-over. Stop: the call
 * in progress is told to stop through the cancellation supplier of the service and its report ends {@code interrupted}, all
 * within {@code shipcheck.ai-report.stop-grace}; the reports that did not get their turn stay {@code pending} for the
 * recovery of the next start. A delete of the run or the project removes the row: the supplier notices it (at most twice a
 * second), the call stops, and the answer is dropped when the worker finds no row.
 *
 * <p>The log has run ids, counts and the class of a failure: never the answer, a prompt, a path or a key.
 */
@ApplicationScoped
public class AiReportWorker {

    private static final Logger LOG = Logger.getLogger(AiReportWorker.class);

    /** How long a request that stores a report waits for the recovery at start. */
    private static final Duration RECOVERY_WAIT = Duration.ofSeconds(5);

    /** The longest pause between two attempts to recover when the database cannot be reached. */
    private static final Duration LONGEST_BACKOFF = Duration.ofSeconds(30);

    /** How often the call asks whether its report is still there: a delete is noticed within this. */
    private static final long ROW_CHECK_NANOS = TimeUnit.MILLISECONDS.toNanos(500);

    /** The longest text of a report in the contract (docs/api.md), in characters (code points). */
    static final int MAX_TEXT_CHARS = 4000;

    private final AiReportQueue queue;
    private final PromptSource prompts;
    private final AiAnalysisService ai;
    private final boolean enabled;
    private final Duration stopGrace;
    private final Duration pollInterval;
    private final Duration recoveryWait;
    private final Clock clock;

    private final BlockingQueue<Boolean> signal = new ArrayBlockingQueue<>(1);
    private final CountDownLatch recovered = new CountDownLatch(1);
    private final AtomicBoolean stopping = new AtomicBoolean();
    private volatile Thread thread;
    /** The instant this process started its worker: a report requested before it is a left-over of the last process. */
    private volatile Instant startedAt = Instant.MAX;

    /** A finished report that the database refused to take, written again before the next turn (the call is not repeated). */
    private Unwritten unwritten;

    /** True while the worker has reported that the database cannot be used, so that it reports it once. */
    private boolean databaseDown;

    /** How many times a refused outcome is written before it is replaced by the internal failure. */
    static final int MAX_WRITE_ATTEMPTS = 5;

    /** What a report ends with when its real outcome cannot be stored: it satisfies every constraint of the table. */
    private static final Outcome INTERNAL_FAILURE = Outcome.failed("unavailable", "internal");

    private record Unwritten(Pending pending, Outcome outcome, int attempts) {}

    @Inject
    public AiReportWorker(AiReportRepository queue, ReportPrompts prompts, AiAnalysisService ai, AiReportConfig config) {
        this(queue, prompts, ai, config.enabled(), config.stopGrace(), config.pollInterval(), RECOVERY_WAIT, Clock.systemUTC());
    }

    AiReportWorker(
            AiReportQueue queue,
            PromptSource prompts,
            AiAnalysisService ai,
            boolean enabled,
            Duration stopGrace,
            Duration pollInterval,
            Duration recoveryWait,
            Clock clock) {
        this.queue = queue;
        this.prompts = prompts;
        this.ai = ai;
        this.enabled = enabled;
        this.stopGrace = stopGrace;
        this.pollInterval = pollInterval;
        this.recoveryWait = recoveryWait;
        this.clock = clock;
    }

    void onStart(@Observes StartupEvent event) {
        start();
    }

    void onStop(@Observes ShutdownEvent event) {
        stop();
    }

    /** Starts the worker thread; nothing happens when the worker is turned off. */
    public synchronized void start() {
        if (thread != null) {
            return;
        }
        if (!enabled) {
            recovered.countDown();
            return;
        }
        startedAt = clock.instant();
        Thread worker = Thread.ofPlatform().name("shipcheck-ai-report-worker").daemon().unstarted(this::work);
        thread = worker;
        worker.start();
    }

    /** Tells the worker that a report was requested. Never blocks: a signal that is already set is as good as a second one. */
    public void wake() {
        signal.offer(Boolean.TRUE);
    }

    /**
     * Waits until the reports that the last process left are failed, for a bounded time. Returns at once when the worker is
     * off. A request that stores a report calls it first, so that the recovery never fails a report of this process.
     */
    public void awaitRecovery() {
        try {
            recovered.await(recoveryWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Stops the worker: the call in progress is told to stop and its report ends {@code interrupted}. Returns when the
     * worker has returned or after the stop grace, whichever is first; a report that is still {@code pending} then is failed
     * by the recovery of the next start.
     */
    public void stop() {
        stopping.set(true);
        recovered.countDown();
        signal.offer(Boolean.TRUE);
        Thread worker = thread;
        if (worker == null) {
            return;
        }
        LOG.info("The AI report worker is stopping");
        join(worker, stopGrace);
        if (worker.isAlive()) {
            LOG.warn("The AI report worker did not stop within its grace period and is interrupted");
            worker.interrupt();
            join(worker, Duration.ofSeconds(1));
        }
    }

    /** True once {@link #stop()} was called. */
    public boolean isStopping() {
        return stopping.get();
    }

    private static void join(Thread worker, Duration grace) {
        try {
            worker.join(grace.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- the worker thread -------------------------------------------------------------------

    private void work() {
        try {
            recover();
            while (!stopping.get()) {
                if (!processNext()) {
                    pause(pollInterval);
                }
            }
        } catch (Error fatal) {
            // only an error of the JVM itself reaches here (processNext() answers everything else): a worker that ends is never silent
            LOG.errorf("The AI report worker ended with an error of the JVM: %s", Failures.describe(fatal));
            throw fatal;
        } finally {
            recovered.countDown();
        }
    }

    /**
     * One turn of the loop: writes what the database refused earlier, takes the oldest pending report and makes its call.
     * False when there was nothing to do (or the database could not be used), so the caller waits.
     */
    boolean processNext() {
        Optional<Pending> next;
        try {
            if (!settle()) {
                return false;
            }
            next = queue.oldestPending();
            databaseUp();
        } catch (Throwable failure) {
            reportDatabase(failure);
            fatal(failure);
            return false;
        }
        if (next.isEmpty()) {
            return false;
        }
        Pending pending = next.get();
        Outcome outcome;
        try {
            outcome = answer(pending);
        } catch (Throwable failure) {
            // A worker that ends is a backend whose reports wait for ever, and a report that is taken again at every turn
            // is a call repeated for ever: the report fails, and the loop goes on.
            LOG.errorf("The AI report of run %s ended with an error that was not handled: %s", pending.runId(), Failures.describe(failure));
            fatal(failure);
            outcome = INTERNAL_FAILURE;
        }
        write(pending, outcome);
        return true;
    }

    /** The outcome of one report: the question of the module, the call and the text or the failure that comes back. */
    private Outcome answer(Pending pending) {
        Optional<PromptSource.Built> built = prompts.build(pending.runId(), pending.moduleId());
        if (built.isEmpty()) {
            // the run is gone (the write finds no row and drops this) or the module cannot ask any more
            return Outcome.failed("unavailable", "internal");
        }
        AiResult result = ai.complete(pending.runId(), built.get().prompt(), new RowStillThere(pending));
        if (result.isOk()) {
            return Outcome.ready(limited(result.text()));
        }
        if (stopping.get() && result.cause() == AiResult.Cause.CANCELLED) {
            return Outcome.interrupted();
        }
        String cause = result.cause() == AiResult.Cause.NONE ? "internal" : lower(result.cause().name());
        return Outcome.failed(lower(result.status().name()), cause);
    }

    /** The answer of the service is cut at its own cap; this holds the contract's bound if that cap is raised. */
    private static String limited(String text) {
        if (text.codePointCount(0, text.length()) <= MAX_TEXT_CHARS) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, MAX_TEXT_CHARS)).stripTrailing();
    }

    private static String lower(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    /** Stores the outcome; a report whose row is gone is dropped, and a database that refuses keeps it for the next turn. */
    private void write(Pending pending, Outcome outcome) {
        try {
            if (queue.finish(pending, clock.instant(), outcome)) {
                LOG.infof("The AI report of run %s is %s", pending.runId(), outcome.status());
            } else {
                LOG.infof("The AI report of run %s was deleted meanwhile and its answer is dropped", pending.runId());
            }
        } catch (RuntimeException failure) {
            reportDatabase(failure);
            refused(new Unwritten(pending, outcome, 1), failure);
        }
    }

    /**
     * The database refused to store an outcome. A refusal that is a constraint violation will never pass, and one that
     * has been repeated {@link #MAX_WRITE_ATTEMPTS} times is given up on: the report then ends with the internal failure
     * (which satisfies every constraint), so a report that cannot be stored never keeps the queue waiting for ever. The
     * call is never repeated. The internal failure itself is retried for as long as the database does not answer.
     */
    private void refused(Unwritten refused, RuntimeException failure) {
        // class 22 (data exception) and 23 (integrity constraint violation) are about the row, not about the connection
        boolean permanent = failure instanceof DatabaseException database
                && database.sqlState() != null
                && (database.sqlState().startsWith("22") || database.sqlState().startsWith("23"));
        boolean last = INTERNAL_FAILURE.equals(refused.outcome());
        if (!last && (permanent || refused.attempts() >= MAX_WRITE_ATTEMPTS)) {
            LOG.errorf("The AI report of run %s could not be stored and ends with an internal failure: %s",
                    refused.pending().runId(), Failures.describe(failure));
            unwritten = new Unwritten(refused.pending(), INTERNAL_FAILURE, 0);
        } else {
            unwritten = refused;
        }
    }

    /** Writes the outcome that the database refused earlier; false while it still does. */
    private boolean settle() {
        Unwritten waiting = unwritten;
        if (waiting == null) {
            return true;
        }
        try {
            queue.finish(waiting.pending(), clock.instant(), waiting.outcome());
        } catch (RuntimeException failure) {
            reportDatabase(failure);
            refused(new Unwritten(waiting.pending(), waiting.outcome(), waiting.attempts() + 1), failure);
            return false;
        }
        unwritten = null;
        return true;
    }

    /** Fails what the last process left; retried, with a growing pause, until it works. */
    private void recover() {
        Duration backoff = pollInterval;
        while (!stopping.get()) {
            try {
                int failed = queue.failInterrupted(startedAt, clock.instant());
                if (failed > 0) {
                    LOG.warnf("%d AI reports that the last process left were marked failed (interrupted)", failed);
                }
                databaseUp();
                recovered.countDown();
                return;
            } catch (Throwable failure) {
                reportDatabase(failure);
                fatal(failure);
            }
            pause(backoff);
            backoff = backoff.multipliedBy(2).compareTo(LONGEST_BACKOFF) > 0 ? LONGEST_BACKOFF : backoff.multipliedBy(2);
        }
    }

    /** An error of the JVM itself (out of memory, a stack overflow) is logged by {@code work()} and ends the worker. */
    private static void fatal(Throwable failure) {
        if (failure instanceof VirtualMachineError error) {
            throw error;
        }
    }

    private void reportDatabase(Throwable failure) {
        if (!databaseDown) {
            databaseDown = true;
            LOG.errorf("The AI report worker could not use the database and will try again: %s", Failures.describe(failure));
        }
    }

    private void databaseUp() {
        if (databaseDown) {
            databaseDown = false;
            LOG.info("The AI report worker can use the database again");
        }
    }

    /** Waits for a wake-up or the time to pass, whichever is first; an interrupt means the owner gave up waiting. */
    private void pause(Duration time) {
        try {
            signal.poll(time.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            stopping.set(true);
        }
    }

    /**
     * The cancellation of the call: the backend is stopping, or the row of the report is gone (the run or the project was
     * deleted). The service asks it every 50 ms, and the table is asked at most every 500 ms; a database that does not
     * answer is not a reason to stop, the write at the end settles it.
     */
    private final class RowStillThere implements BooleanSupplier {

        private final Pending pending;
        private long nextCheck = System.nanoTime();
        private boolean gone;

        RowStillThere(Pending pending) {
            this.pending = pending;
        }

        @Override
        public synchronized boolean getAsBoolean() {
            if (stopping.get() || gone) {
                return true;
            }
            long now = System.nanoTime();
            if (now - nextCheck >= 0) {
                nextCheck = now + ROW_CHECK_NANOS;
                try {
                    gone = !queue.isPending(pending);
                } catch (RuntimeException failure) {
                    // asked again in half a second
                }
            }
            return gone;
        }
    }
}
