package io.shipcheck.backend.core;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.shipcheck.backend.http.Failures;
import io.shipcheck.backend.model.RunLifecycle;
import io.shipcheck.backend.model.RunLifecycle.Claimed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/**
 * The one worker of the backend (docs/api.md, "Run lifecycle": one run at a time, first come first served). The queue is
 * the table {@code analysis_run}: the worker claims the oldest {@code queued} row, so nothing waits in memory and there
 * is nothing to bound; the only memory of the queue is a one-slot wake-up signal that a new run sets, and a poll at
 * {@code shipcheck.run.poll-interval} covers a signal that was missed.
 *
 * <p>Start: the modules are recorded again (module-interface step 4) and every run that the last process left
 * {@code queued} or {@code running} is failed with {@code interrupted}, before the first claim; a request that creates a
 * run waits for that ({@link #awaitRecovery()}), so a new run is never taken for a left-over one. Stop: the run in
 * progress is asked to stop through its cancellation, ends {@code failed} with {@code interrupted} and its extracted
 * folder is deleted, all within {@code shipcheck.run.stop-grace}; the worker thread is interrupted only when that grace
 * passes, because the interrupt flag would break the database write that ends the run.
 *
 * <p>Nothing here logs a path: the log has run ids, counts and the class of a failure.
 */
@ApplicationScoped
public class RunWorker {

    private static final Logger LOG = Logger.getLogger(RunWorker.class);

    /** How long a request that creates a run waits for the recovery at start. */
    private static final Duration RECOVERY_WAIT = Duration.ofSeconds(5);

    /** The longest pause between two attempts to recover when the database cannot be reached. */
    private static final Duration LONGEST_BACKOFF = Duration.ofSeconds(30);

    private final RunLifecycle lifecycle;
    private final RunPipeline pipeline;
    private final BooleanSupplier recordModules;
    private final boolean enabled;
    private final Duration stopGrace;
    private final Duration pollInterval;
    private final Duration recoveryWait;
    private final Clock clock;

    private final BlockingQueue<Boolean> signal = new ArrayBlockingQueue<>(1);
    private final CountDownLatch recovered = new CountDownLatch(1);
    private final AtomicBoolean stopping = new AtomicBoolean();
    private volatile Thread thread;
    /** The instant this process started its worker: a run created after it is never a left-over of the last process. */
    private volatile Instant startedAt = Instant.MAX;
    /** {@link System#nanoTime()} of the stop request, valid once {@code stopping} is true. */
    private volatile long stoppedAtNanos;

    /** True while the worker has reported that the database cannot be used, so that it reports it once. */
    private boolean databaseDown;

    @Inject
    public RunWorker(RunLifecycle lifecycle, RunPipeline pipeline, ModuleRecorder recorder, RunConfig config) {
        this(
                lifecycle,
                pipeline,
                recorder::recordModules,
                config.enabled(),
                config.stopGrace(),
                config.pollInterval(),
                RECOVERY_WAIT,
                Clock.systemUTC());
    }

    RunWorker(
            RunLifecycle lifecycle,
            RunPipeline pipeline,
            BooleanSupplier recordModules,
            boolean enabled,
            Duration stopGrace,
            Duration pollInterval,
            Duration recoveryWait,
            Clock clock) {
        this.lifecycle = lifecycle;
        this.pipeline = pipeline;
        this.recordModules = recordModules;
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
        Thread worker = Thread.ofPlatform().name("shipcheck-run-worker").daemon().unstarted(this::work);
        thread = worker;
        worker.start();
    }

    /** Tells the worker that a run was queued. Never blocks: a signal that is already set is as good as a second one. */
    public void wake() {
        signal.offer(Boolean.TRUE);
    }

    /**
     * Waits until the runs that the last process left are failed, for a bounded time. Returns at once when the worker
     * is off. A request that creates a run calls it first, so that the recovery never fails a run of this process.
     */
    public void awaitRecovery() {
        try {
            recovered.await(recoveryWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Stops the worker: the run in progress is asked to stop and ends {@code interrupted}. Returns when the worker has
     * returned or after the stop grace, whichever is first; a run that is still {@code running} then is failed by the
     * recovery of the next start.
     */
    public void stop() {
        markStopping();
        recovered.countDown();
        signal.offer(Boolean.TRUE);
        Thread worker = thread;
        if (worker == null) {
            return;
        }
        LOG.info("The run worker is stopping");
        join(worker, stopGrace);
        if (worker.isAlive()) {
            LOG.warn("The run worker did not stop within its grace period and is interrupted");
            worker.interrupt();
            join(worker, Duration.ofSeconds(1));
        }
    }

    /** True once {@link #stop()} was called. */
    public boolean isStopping() {
        return stopping.get();
    }

    private void markStopping() {
        if (stopping.compareAndSet(false, true)) {
            stoppedAtNanos = System.nanoTime();
        }
    }

    /**
     * How long the pipeline may still wait for a module that ignores the stop: what is left of the stop grace, less a
     * quarter of it (at most a second) that the writes which end the run need, so that the run is failed inside the
     * grace and the worker thread never has to be interrupted.
     */
    Duration stopWait() {
        if (!stopping.get()) {
            return stopGrace;
        }
        Duration reserve = stopGrace.dividedBy(4).compareTo(Duration.ofSeconds(1)) > 0 ? Duration.ofSeconds(1) : stopGrace.dividedBy(4);
        Duration left = stopGrace.minusNanos(System.nanoTime() - stoppedAtNanos).minus(reserve);
        return left.isNegative() ? Duration.ZERO : left;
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
                step();
            }
        } catch (Error fatal) {
            // only an error of the JVM itself reaches here (step() answers everything else): a worker that ends is never silent
            LOG.errorf("The run worker ended with an error of the JVM: %s", Failures.describe(fatal));
            throw fatal;
        } finally {
            recovered.countDown();
        }
    }

    /** One turn of the loop: settle a failure the database refused, claim a run and process it, or wait for one. */
    private void step() {
        Optional<Claimed> next;
        try {
            if (!pipeline.settlePending()) {
                pause(pollInterval);
                return;
            }
            next = lifecycle.claimNext(clock.instant(), CoreModule.VERSION);
            databaseUp();
        } catch (Throwable failure) {
            reportDatabase(failure);
            fatal(failure);
            pause(pollInterval);
            return;
        }
        if (next.isEmpty()) {
            pause(pollInterval);
            return;
        }
        try {
            pipeline.process(next.get(), stopping::get, this::stopWait);
        } catch (Throwable failure) {
            // A worker that ends is a backend that queues runs for ever: the loop goes on with the next run. The run
            // itself has been marked failed by the pipeline, as far as the database allowed.
            LOG.errorf("Run %s ended with an error that the pipeline did not handle: %s", next.get().id(), Failures.describe(failure));
        }
    }

    /** Records the modules again and fails what the last process left; retried, with a growing pause, until it works. */
    private void recover() {
        Duration backoff = pollInterval;
        while (!stopping.get()) {
            try {
                if (recordModules.getAsBoolean()) {
                    int failed = lifecycle.failInterrupted(startedAt, clock.instant());
                    if (failed > 0) {
                        LOG.warnf("%d runs that the last process left were marked failed (interrupted)", failed);
                    }
                    databaseUp();
                    recovered.countDown();
                    return;
                }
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
            LOG.errorf("The run worker could not use the database and will try again: %s", Failures.describe(failure));
        }
    }

    private void databaseUp() {
        if (databaseDown) {
            databaseDown = false;
            LOG.info("The run worker can use the database again");
        }
    }

    /** Waits for a wake-up or the time to pass, whichever is first; an interrupt means the owner gave up waiting. */
    private void pause(Duration time) {
        try {
            signal.poll(time.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            markStopping();
        }
    }
}
