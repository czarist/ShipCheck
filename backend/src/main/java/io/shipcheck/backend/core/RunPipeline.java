package io.shipcheck.backend.core;

import io.shipcheck.backend.http.Failures;
import io.shipcheck.backend.ingest.IngestFailure;
import io.shipcheck.backend.ingest.IngestLimits;
import io.shipcheck.backend.ingest.IngestResult;
import io.shipcheck.backend.ingest.IngestService;
import io.shipcheck.backend.ingest.Ingestion;
import io.shipcheck.backend.model.ArtifactRepository;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import io.shipcheck.backend.model.RunLifecycle;
import io.shipcheck.backend.model.RunLifecycle.Claimed;
import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.EngineProfile;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.FindingSink;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InvalidFindingException;
import io.shipcheck.backend.module.InvalidResultException;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ResultSink;
import io.shipcheck.backend.module.RunInfo;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.jboss.logging.Logger;

/**
 * What the worker does with one run it has claimed (docs/module-interface.md, "Per run"): the ingestion of
 * {@code core}, the detection of the engine, then each registered module in the order of its id, each isolated from
 * the others; then the extracted folder is deleted and the run is {@code completed}. Whatever stops it short is one
 * {@code core.run_failed} with its cause.
 *
 * <p>Modules run on a thread of their own with a wall-clock budget ({@link Bounded}); an error or an invalid finding
 * of one fails that module, with one {@code core.module_failed}, and the next one runs. Only a stop of the backend, the
 * ingestion, or the pipeline itself fails the run. Nothing here logs a path, a file name or an exception message: what
 * is logged is the run id, counts and the class of a failure.
 */
@ApplicationScoped
public class RunPipeline {

    private static final Logger LOG = Logger.getLogger(RunPipeline.class);

    /** The backend is stopping: the run ends {@code interrupted}. */
    private static final class Stopped extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Stopped() {
            super("stopping", null, false, false);
        }
    }

    private record PendingFailure(UUID runId, String cause) {}

    private final RunLifecycle lifecycle;
    private final ArtifactRepository artifacts;
    private final Ingestion ingestion;
    private final ModuleRegistry modules;
    private final EngineRegistry engines;
    private final IngestLimits limits;
    private final Duration moduleTimeout;
    private final Duration moduleGrace;
    private final Clock clock;

    /** A run that could not be marked {@code failed} because the database was gone: settled before the next claim. */
    private PendingFailure pending;

    @Inject
    public RunPipeline(
            RunLifecycle lifecycle,
            ArtifactRepository artifacts,
            IngestService ingestion,
            ModuleRegistry modules,
            EngineRegistry engines,
            IngestLimits limits,
            RunConfig config) {
        this(
                lifecycle,
                artifacts,
                ingestion,
                modules,
                engines,
                limits,
                config.moduleTimeout(),
                config.moduleGrace(),
                Clock.systemUTC());
    }

    public RunPipeline(
            RunLifecycle lifecycle,
            ArtifactRepository artifacts,
            Ingestion ingestion,
            ModuleRegistry modules,
            EngineRegistry engines,
            IngestLimits limits,
            Duration moduleTimeout,
            Duration moduleGrace,
            Clock clock) {
        this.lifecycle = lifecycle;
        this.artifacts = artifacts;
        this.ingestion = ingestion;
        this.modules = modules;
        this.engines = engines;
        this.limits = limits;
        this.moduleTimeout = moduleTimeout;
        this.moduleGrace = moduleGrace;
        this.clock = clock;
    }

    /**
     * Processes a run that the worker claimed, to its end: {@code completed} or {@code failed}. Returns normally in
     * both cases; an {@link Error} is rethrown after the run was marked {@code failed} as far as it allows.
     *
     * @param stopping true once the backend is stopping: the ingestion and the modules are asked to stop
     */
    public void process(Claimed run, BooleanSupplier stopping) {
        process(run, stopping, () -> moduleGrace);
    }

    /**
     * Same, with how long a module that ignores the stop may still be waited for once the backend is stopping: the
     * time left of the stop grace, so that the run can still be written {@code failed} inside it.
     */
    public void process(Claimed run, BooleanSupplier stopping, Supplier<Duration> stopWait) {
        UUID id = run.id();
        Stop stop = new Stop(stopping, stopWait);
        LOG.infof("Run %s started", id);
        IngestResult ingested = null;
        try {
            ingested = ingest(run, stop);
            lifecycle.ingested(id);
            analyze(run, ingested, stop);
            ingested.close();
            ingested = null;
            checkStop(stop);
            if (lifecycle.complete(id, clock.instant())) {
                LOG.infof("Run %s completed", id);
            } else {
                LOG.warnf("Run %s was not running when it ended", id);
            }
        } catch (IngestFailure failure) {
            settle(id, failure.reason().wire());
        } catch (Stopped stopped) {
            settle(id, IngestFailure.Cause.INTERRUPTED.wire());
        } catch (RuntimeException unexpected) {
            LOG.errorf("Run %s failed unexpectedly: %s", id, Failures.describe(unexpected));
            // what breaks while the backend stops (the code that ignored the stop and was interrupted as the last
            // resort, a write that the interrupt flag refused) is the stop, and the contract says interrupted
            settle(id, stopping.getAsBoolean() ? IngestFailure.Cause.INTERRUPTED.wire() : IngestFailure.Cause.INTERNAL.wire());
        } catch (Error fatal) {
            try {
                LOG.errorf("Run %s ended with an error: %s", id, Failures.describe(fatal));
                settle(id, IngestFailure.Cause.INTERNAL.wire());
            } catch (Throwable secondary) {
                if (secondary != fatal) {
                    fatal.addSuppressed(secondary);
                }
            }
            throw fatal;
        } finally {
            if (ingested != null) {
                ingested.close();
            }
        }
    }

    /**
     * Marks {@code failed} the run whose failure the database refused to take earlier, if there is one.
     *
     * @return false when it is still not written (the database is still gone)
     */
    public boolean settlePending() {
        PendingFailure waiting = pending;
        if (waiting == null) {
            return true;
        }
        try {
            lifecycle.fail(waiting.runId(), waiting.cause(), clock.instant());
            pending = null;
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---- the steps ---------------------------------------------------------------------------

    /** The stop signal and how long the code that ignores it may still be waited for. */
    private record Stop(BooleanSupplier flag, Supplier<Duration> stopWait) implements BooleanSupplier {
        @Override
        public boolean getAsBoolean() {
            return flag.getAsBoolean();
        }
    }

    private IngestResult ingest(Claimed run, BooleanSupplier stopping) {
        Path input;
        try {
            input = Path.of(run.path());
        } catch (InvalidPathException e) {
            // a name this file system cannot spell: it cannot be read
            throw new IngestFailure(IngestFailure.Cause.INPUT_UNAVAILABLE);
        }
        Instant deadline = IngestService.deadline(clock.instant(), limits);
        Cancellation cancellation = stopping::getAsBoolean;
        return ingestion.ingest(run.id(), run.kind(), input, limits, cancellation, deadline);
    }

    private void analyze(Claimed run, IngestResult ingested, Stop stopping) {
        UUID id = run.id();
        RunInputFiles files;
        try {
            ArtifactRepository.Skipped skipped = artifacts.skipped(id);
            files = new RunInputFiles(ingested.root(), artifacts.inventory(id), skipped.entries(), skipped.complete());
        } catch (IOException e) {
            // the folder that was read a moment ago cannot be resolved: it vanished
            throw new IngestFailure(IngestFailure.Cause.INPUT_UNAVAILABLE);
        }
        checkStop(stopping);
        Bounded.Result<EngineRegistry.Choice> detection = Bounded.call(
                "shipcheck-engine-detection", moduleTimeout, moduleGrace, stopping, stopping.stopWait(), () -> {}, () -> engines.detect(files));
        EngineRegistry.Choice choice =
                switch (detection.status()) {
                    case DONE -> detection.value();
                    case STOPPED -> throw new Stopped();
                    case FAILED, TIMED_OUT -> {
                        LOG.warnf("The engine detection of run %s ended with %s: the engine is generic", id, detection.status());
                        yield engines.fallback();
                    }
                };
        lifecycle.engine(id, choice.adapter().id());
        EngineProfile engine = choice.profile();
        int ordinal = 1;
        for (RegisteredModule module : modules.modules()) {
            if (CoreModule.ID.equals(module.id())) {
                continue;
            }
            checkStop(stopping);
            runModule(run, ordinal++, module, ingested.incomplete(), files, engine, stopping);
        }
    }

    private void runModule(
            Claimed run,
            int ordinal,
            RegisteredModule module,
            boolean incomplete,
            InputFiles files,
            EngineProfile engine,
            Stop stopping) {
        UUID id = run.id();
        ModuleDescriptor descriptor = module.descriptor();
        // a run that names its modules (docs/api.md 0.4.0, `moduleIds`) skips the others; null is every module
        boolean notNamed = run.moduleIds() != null && !run.moduleIds().contains(descriptor.id());
        if (module.state() == ModuleState.UNAVAILABLE
                || incomplete
                || notNamed
                || !descriptor.inputKinds().contains(run.kind())) {
            lifecycle.addModule(id, ordinal, descriptor.id(), descriptor.version(), "skipped");
            return;
        }
        AtomicBoolean timedOut = new AtomicBoolean();
        Cancellation cancellation = () -> stopping.getAsBoolean() || timedOut.get();
        GuardedSink sink = new GuardedSink(new RunFindingSink(descriptor));
        GuardedResults results = new GuardedResults(new RunResultSink(descriptor.id()));
        AnalysisContext context = new ModuleContext(
                new RunInfo(id, run.projectId(), run.kind()), files, engine, sink, results, clock, cancellation);
        String thread = "shipcheck-module-" + descriptor.id();

        // the budget is the module's for the run, appliesTo and analyze together (docs/module-interface.md)
        long begin = System.nanoTime();
        Bounded.Result<Boolean> applies = Bounded.call(
                thread,
                moduleTimeout,
                moduleGrace,
                stopping,
                stopping.stopWait(),
                () -> timedOut.set(true),
                () -> module.module().appliesTo(context));
        if (applies.status() == Bounded.Status.STOPPED) {
            throw new Stopped();
        }
        if (applies.status() == Bounded.Status.DONE && !applies.value()) {
            lifecycle.addModule(id, ordinal, descriptor.id(), descriptor.version(), "skipped");
            return;
        }
        lifecycle.addModule(id, ordinal, descriptor.id(), descriptor.version(), "running");
        Bounded.Result<?> outcome = applies;
        if (applies.status() == Bounded.Status.DONE) {
            Duration left = moduleTimeout.minusNanos(System.nanoTime() - begin);
            outcome = Bounded.call(
                    thread,
                    left.isNegative() ? Duration.ZERO : left,
                    moduleGrace,
                    stopping,
                    stopping.stopWait(),
                    () -> timedOut.set(true),
                    () -> {
                        module.module().analyze(context);
                        return null;
                    });
        }
        finishModule(id, descriptor, sink, results, outcome);
    }

    /** Stores what the module left and its final status; a stop of the backend ends the run after that. */
    private void finishModule(
            UUID runId, ModuleDescriptor descriptor, GuardedSink sink, GuardedResults results, Bounded.Result<?> outcome) {
        String moduleId = descriptor.id();
        // the last-resort interrupt of a worker that was not given the time leaves the flag set, and a write refuses it
        Thread.interrupted();
        sink.close();
        results.close();
        RunFindingSink.Result kept = sink.result();
        List<NewFinding> coreRows = new ArrayList<>(FindingRows.truncations(kept));
        String status = "completed";
        String cause = null;
        switch (outcome.status()) {
            case DONE -> {
                if (sink.violated()) {
                    LOG.errorf("Module %s of run %s emitted a finding that its descriptor does not allow", moduleId, runId);
                    cause = IngestFailure.Cause.INTERNAL.wire();
                } else if (results.violated()) {
                    LOG.errorf("Module %s of run %s put a result document that breaks the rules", moduleId, runId);
                    cause = IngestFailure.Cause.INTERNAL.wire();
                }
            }
            case FAILED -> {
                LOG.errorf("Module %s of run %s failed: %s", moduleId, runId, Failures.describe(outcome.failure()));
                cause = IngestFailure.Cause.INTERNAL.wire();
            }
            case TIMED_OUT -> {
                LOG.errorf("Module %s of run %s did not return within its budget", moduleId, runId);
                cause = IngestFailure.Cause.TIMEOUT.wire();
            }
            case STOPPED -> status = "failed";
        }
        if (cause != null) {
            status = "failed";
            coreRows.add(FindingRows.moduleFailed(moduleId, cause));
        }
        // a document that a module put before it failed describes a part of the work as if it were all of it
        Optional<RunResultSink.Stored> document = "completed".equals(status) ? results.result() : Optional.empty();
        lifecycle.finishModule(runId, moduleId, status, FindingRows.of(kept), coreRows, document);
        if (outcome.status() == Bounded.Status.STOPPED) {
            throw new Stopped();
        }
    }

    private static void checkStop(BooleanSupplier stopping) {
        if (stopping.getAsBoolean()) {
            throw new Stopped();
        }
    }

    /** Marks the run {@code failed}; when the database cannot take it, the worker tries again before the next claim. */
    private void settle(UUID id, String cause) {
        // a stop leaves the flag of the thread set, and a pooled connection is not given to a thread with it set
        Thread.interrupted();
        try {
            if (lifecycle.fail(id, cause, clock.instant())) {
                LOG.warnf("Run %s failed: %s", id, cause);
            }
        } catch (RuntimeException e) {
            pending = new PendingFailure(id, cause);
            LOG.errorf("Run %s could not be marked failed and will be tried again: %s", id, Failures.describe(e));
        }
    }

    // ---- what a module is given ----------------------------------------------------------------

    private record ModuleContext(
            RunInfo run,
            InputFiles files,
            EngineProfile engine,
            FindingSink findings,
            ResultSink results,
            Clock clock,
            Cancellation cancellation)
            implements AnalysisContext {}

    /** The result sink of a module, remembering that it was refused a document: the module fails even if it caught that. */
    private static final class GuardedResults implements ResultSink {

        private final RunResultSink delegate;
        private volatile boolean violated;

        GuardedResults(RunResultSink delegate) {
            this.delegate = delegate;
        }

        @Override
        public void put(String schema, Map<String, Object> document) {
            try {
                delegate.put(schema, document);
            } catch (InvalidResultException e) {
                violated = true;
                throw e;
            }
        }

        boolean violated() {
            return violated;
        }

        void close() {
            delegate.close();
        }

        Optional<RunResultSink.Stored> result() {
            return delegate.result();
        }
    }

    /**
     * The sink of a module, remembering that it was refused a finding: the module fails with an invalid finding even
     * if it caught the exception (docs/module-interface.md, "What a module emits": a violation is a defect of the
     * module), and a module that did not catch it fails by the exception itself.
     */
    private static final class GuardedSink implements FindingSink {

        private final RunFindingSink delegate;
        private volatile boolean violated;

        GuardedSink(RunFindingSink delegate) {
            this.delegate = delegate;
        }

        @Override
        public void emit(FindingDraft draft) {
            try {
                delegate.emit(draft);
            } catch (InvalidFindingException e) {
                violated = true;
                throw e;
            }
        }

        boolean violated() {
            return violated;
        }

        void close() {
            delegate.close();
        }

        RunFindingSink.Result result() {
            return delegate.result();
        }
    }
}
