package io.shipcheck.backend.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.engine.generic.GenericEngineAdapter;
import io.shipcheck.backend.ingest.IngestFailure;
import io.shipcheck.backend.ingest.IngestLimits;
import io.shipcheck.backend.ingest.IngestResult;
import io.shipcheck.backend.ingest.IngestService;
import io.shipcheck.backend.ingest.Ingestion;
import io.shipcheck.backend.ingest.WorkFolders;
import io.shipcheck.backend.model.ArtifactRepository;
import io.shipcheck.backend.model.FindingRepository;
import io.shipcheck.backend.model.RunLifecycle;
import io.shipcheck.backend.model.RunLifecycle.Claimed;
import io.shipcheck.backend.model.RunRepository;
import io.shipcheck.backend.model.Views.RunView;
import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.Detection;
import io.shipcheck.backend.module.EngineAdapter;
import io.shipcheck.backend.module.EngineCapability;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.InvalidFindingException;
import io.shipcheck.backend.module.InvalidResultException;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.SkippedEntry;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.LogCapture;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the worker does with one claimed run (docs/module-interface.md, "Per run"), against PostgreSQL, with the real
 * ingestion where the input matters and a fake one where a failure or a stop has to be produced: the order of the
 * modules, the isolation of one module from the next, the budget of a module, the findings the core adds about a module,
 * the causes of {@code core.run_failed}, a stop of the backend at every point of the pipeline, and what the log never holds.
 */
@Tag("integration")
class RunPipelineIntegrationTest {

    private static ThrowawayDatabase db;
    private static RunLifecycle lifecycle;
    private static ArtifactRepository artifacts;
    private static FindingRepository findingRepository;
    private static RunRepository runs;
    private static Fixtures fixtures;

    @TempDir
    Path tmp;

    UUID project;
    Path input;
    Path work;
    final AtomicBoolean stopping = new AtomicBoolean();
    final List<AutoCloseable> toClose = new ArrayList<>();
    ScheduledExecutorService clockwork;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
        lifecycle = new RunLifecycle(db.transactions());
        artifacts = new ArtifactRepository(db.transactions());
        findingRepository = new FindingRepository(db.transactions());
        runs = new RunRepository(db.transactions());
        fixtures = db.fixtures();
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    @BeforeEach
    void inputOfTwoFiles() throws IOException {
        fixtures.reset();
        fixtures.module(CoreModule.ID, CoreModule.VERSION);
        fixtures.module("alpha", "1.0.0");
        fixtures.module("beta", "1.0.0");
        project = fixtures.project("Moonlit Courier", "2026-12-15T09:00:00.000Z");
        input = Files.createDirectories(tmp.resolve("game"));
        Files.createDirectories(input.resolve("sub"));
        Files.writeString(input.resolve("a.txt"), "alpha text");
        Files.writeString(input.resolve("sub/b.txt"), "beta");
        work = tmp.resolve("work");
        clockwork = Executors.newSingleThreadScheduledExecutor();
    }

    @AfterEach
    void shutDown() {
        clockwork.shutdownNow();
    }

    // ---- the fixtures of a test ---------------------------------------------------------------

    @FunctionalInterface
    interface Body {
        void run(AnalysisContext context) throws InterruptedException;
    }

    /** A module with the code {@code <id>.found} whose behaviour the test sets. */
    private static final class Probe implements AnalyzerModule {
        final ModuleDescriptor descriptor;
        final ModuleHealth health;
        Predicate<AnalysisContext> applies = context -> true;
        Body body = context -> {};
        final AtomicInteger applied = new AtomicInteger();
        final AtomicInteger analyzed = new AtomicInteger();
        final AtomicReference<AnalysisContext> seen = new AtomicReference<>();

        Probe(String id) {
            this(id, Set.of(InputKind.FOLDER, InputKind.ZIP), ModuleHealth.READY);
        }

        Probe(String id, Set<InputKind> kinds, ModuleHealth health) {
            this.descriptor = new ModuleDescriptor(
                    id,
                    "1.0.0",
                    CoreModule.MODULE_API,
                    kinds,
                    List.of(new FindingCodeSpec(
                            id + ".found",
                            Set.of(Severity.HIGH, Severity.LOW),
                            List.of(new ParamSpec("n", ParamType.INTEGER, false, List.of())))));
            this.health = health;
        }

        String code() {
            return descriptor.id() + ".found";
        }

        @Override
        public ModuleDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public ModuleHealth selfCheck() {
            return health;
        }

        @Override
        public boolean appliesTo(AnalysisContext context) {
            applied.incrementAndGet();
            seen.set(context);
            return applies.test(context);
        }

        @Override
        public void analyze(AnalysisContext context) throws InterruptedException {
            analyzed.incrementAndGet();
            body.run(context);
        }
    }

    private static final class Adapter implements EngineAdapter {
        final String id;
        final java.util.function.Supplier<Detection> detection;

        Adapter(String id, java.util.function.Supplier<Detection> detection) {
            this.id = id;
            this.detection = detection;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public Detection detect(InputFiles files) {
            return detection.get();
        }

        @Override
        public <T extends EngineCapability> Optional<T> capability(Class<T> type) {
            return Optional.empty();
        }
    }

    private Ingestion realIngestion() {
        return new IngestService(artifacts, findingRepository, new WorkFolders(work.toString()), new CoreModule());
    }

    private RunPipeline pipeline(Ingestion ingestion, Adapter engine, Duration budget, Duration grace, RunLifecycle with, AnalyzerModule... modules) {
        List<AnalyzerModule> all = new ArrayList<>();
        all.add(new CoreModule());
        all.addAll(List.of(modules));
        List<EngineAdapter> adapters = new ArrayList<>();
        adapters.add(new GenericEngineAdapter());
        if (engine != null) {
            adapters.add(engine);
        }
        return new RunPipeline(
                with,
                artifacts,
                ingestion,
                new ModuleRegistry(all),
                new EngineRegistry(adapters),
                IngestLimits.DEFAULTS.withMinFreeBytes(0),
                budget,
                grace,
                Clock.systemUTC());
    }

    private RunPipeline pipeline(Ingestion ingestion, AnalyzerModule... modules) {
        return pipeline(ingestion, null, Duration.ofSeconds(30), Duration.ofSeconds(5), lifecycle, modules);
    }

    private Claimed claim(InputKind kind, Path path) {
        lifecycle.create(project, kind, path.toString(), Instant.now());
        return lifecycle.claimNext(Instant.now(), CoreModule.VERSION).orElseThrow();
    }

    private UUID run(RunPipeline pipeline, InputKind kind, Path path) {
        Claimed claimed = claim(kind, path);
        pipeline.process(claimed, stopping::get);
        return claimed.id();
    }

    private UUID runFolder(RunPipeline pipeline) {
        return run(pipeline, InputKind.FOLDER, input);
    }

    private RunView view(UUID id) {
        return runs.find(id).orElseThrow();
    }

    private List<String> modules(UUID id) throws SQLException {
        return db.column("SELECT ordinal || '|' || module_id || '|' || status FROM run_module WHERE run_id = ? ORDER BY ordinal", id);
    }

    private List<String> findings(UUID id) throws SQLException {
        return db.column(
                "SELECT module_id || '|' || code || '|' || severity || '|' || params::text FROM finding WHERE run_id = ? ORDER BY module_id, code, params::text",
                id);
    }

    private void after(Duration delay, Runnable action) {
        clockwork.schedule(action, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    private Path zip(String name, String... namesAndContents) throws IOException {
        Path zip = tmp.resolve(name);
        try (OutputStream file = Files.newOutputStream(zip);
                ZipOutputStream out = new ZipOutputStream(file)) {
            for (int i = 0; i < namesAndContents.length; i += 2) {
                out.putNextEntry(new ZipEntry(namesAndContents[i]));
                out.write(namesAndContents[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return zip;
    }

    /** An ingestion that does not touch the disk: it returns what the test says or throws what it says. */
    private static final class FakeIngestion implements Ingestion {
        final Path root;
        boolean incomplete;
        RuntimeException failure;
        Error error;
        final AtomicBoolean closed = new AtomicBoolean();
        final AtomicReference<Thread> thread = new AtomicReference<>();
        boolean waitForCancellation;
        boolean setInterruptFlag;

        FakeIngestion(Path root) {
            this.root = root;
        }

        @Override
        public IngestResult ingest(
                UUID runId, InputKind kind, Path path, IngestLimits limits, Cancellation cancellation, Instant deadline) {
            thread.set(Thread.currentThread());
            if (waitForCancellation) {
                while (!cancellation.isCancelled()) {
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException("interrupted");
                    }
                }
                throw new IngestFailure(IngestFailure.Cause.INTERRUPTED);
            }
            if (setInterruptFlag) {
                Thread.currentThread().interrupt();
                throw new IngestFailure(IngestFailure.Cause.INTERRUPTED);
            }
            if (error != null) {
                throw error;
            }
            if (failure != null) {
                throw failure;
            }
            return IngestResult.of(runId, root, incomplete, 0, 0, () -> closed.set(true));
        }
    }

    // ---- a run that goes well ------------------------------------------------------------------

    @Test
    void givenAFolderAndTwoModules_whenTheRunIsProcessed_thenItCompletesWithTheModulesInTheOrderOfTheirIdsAndTheirFindingsStored() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        alpha.body = context -> {
            context.findings().emit(new FindingDraft("alpha.found", Severity.HIGH, Map.of("n", 7L), "a.txt", 2, "an excerpt"));
            seenFiles.set(List.copyOf(context.files().entries()));
            try {
                bytesRead.set(context.files().readUpTo(context.files().find("a.txt").orElseThrow(), 100));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        };

        // registered in the reverse order of their ids: the registry orders them
        UUID id = runFolder(pipeline(realIngestion(), beta, alpha));

        RunView run = view(id);
        assertEquals("completed", run.status());
        assertNull(run.phase());
        assertNotNull(run.startedAt());
        assertNotNull(run.finishedAt());
        assertEquals("generic", run.engine());
        assertEquals(2, run.summary().artifacts());
        assertEquals(List.of("0|core|completed", "1|alpha|completed", "2|beta|completed"), modules(id));
        assertEquals(List.of("alpha|alpha.found|high|{\"n\": 7}"), findings(id));
        assertEquals(1, alpha.analyzed.get());
        assertEquals(1, beta.analyzed.get());
        assertEquals(List.of(new FileEntry("a.txt", 10), new FileEntry("sub/b.txt", 4)), seenFiles.get());
        assertEquals("alpha text", new String(bytesRead.get(), StandardCharsets.UTF_8));
        AnalysisContext context = alpha.seen.get();
        assertEquals(id, context.run().runId());
        assertEquals(project, context.run().projectId());
        assertEquals(InputKind.FOLDER, context.run().inputKind());
        assertEquals("generic", context.engine().id());
    }

    private final AtomicReference<List<FileEntry>> seenFiles = new AtomicReference<>();
    private final AtomicReference<byte[]> bytesRead = new AtomicReference<>();

    @Test
    void givenAZipWrittenByAnotherTool_whenTheRunIsProcessed_thenItIsExtractedReadAndTheFolderIsDeletedAtTheEnd() throws Exception {
        Path zip = zip("game.zip", "Data/level.txt", "level one", "readme.txt", "hello");
        Probe alpha = new Probe("alpha");
        AtomicReference<String> read = new AtomicReference<>();
        AtomicReference<Path> extracted = new AtomicReference<>();
        alpha.body = context -> {
            try {
                read.set(new String(
                        context.files().readUpTo(context.files().find("Data/level.txt").orElseThrow(), 100), StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            extracted.set(work.resolve("runs").resolve(context.run().runId().toString()));
            assertTrue(Files.isDirectory(extracted.get()), "the zip is extracted while the modules read it");
        };

        UUID id = run(pipeline(realIngestion(), alpha), InputKind.ZIP, zip);

        assertEquals("completed", view(id).status());
        assertEquals("level one", read.get());
        assertEquals(2, view(id).summary().artifacts());
        assertFalse(Files.exists(extracted.get()), "the extraction is deleted when the run ends");
        assertTrue(Files.exists(zip), "the user's file is never touched");
    }

    @Test
    void givenNoModuleBesidesCore_whenTheRunIsProcessed_thenItCompletesWithOnlyCoreAndTheEngineGeneric() throws Exception {
        UUID id = runFolder(pipeline(realIngestion()));

        assertEquals("completed", view(id).status());
        assertEquals(List.of("0|core|completed"), modules(id));
        assertEquals("generic", view(id).engine());
    }

    @Test
    void givenTheIngestionFindsLinks_whenTheRunIsProcessed_thenItsFindingsAreAboutCoreAndTheRunCompletes() throws Exception {
        Files.createSymbolicLink(input.resolve("link"), Path.of("a.txt"));

        UUID id = runFolder(pipeline(realIngestion()));

        assertEquals("completed", view(id).status());
        assertEquals(List.of("core|core.entry_skipped|low|{\"skipReason\": \"symlink\"}"), findings(id));
    }

    // ---- the result document of a module ------------------------------------------------------------

    private List<String> results(UUID id) throws SQLException {
        return db.column("SELECT module_id || '|' || schema || '|' || document::text FROM module_result WHERE run_id = ? ORDER BY module_id", id);
    }

    private Map<String, Boolean> hasResult(UUID id) {
        Map<String, Boolean> flags = new java.util.TreeMap<>();
        view(id).modules().forEach(module -> flags.put(module.moduleId(), module.hasResult()));
        return flags;
    }

    @Test
    void givenAModuleThatPutsADocument_whenTheRunIsProcessed_thenItIsStoredWithTheModuleAndHasResultIsTrueOnlyForIt() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        alpha.body = context -> {
            context.results().put("alpha.summary/1", Map.of("n", 3L, "list", List.of("b", "a"), "nothing", Collections.singletonMap("k", null)));
            context.results().put("alpha.summary/1", Map.of("z", 1, "a", "last put wins"));
        };

        UUID id = runFolder(pipeline(realIngestion(), alpha, beta));

        assertEquals(List.of("0|core|completed", "1|alpha|completed", "2|beta|completed"), modules(id));
        assertEquals(List.of("alpha|alpha.summary/1|{\"a\": \"last put wins\", \"z\": 1}"), results(id));
        assertEquals(Map.of("alpha", true, "beta", false, "core", false), hasResult(id));
    }

    @Test
    void givenAModuleThatPutsADocumentAndThenThrows_whenTheRunIsProcessed_thenTheModuleFailsAndNoDocumentIsStored() throws Exception {
        Probe alpha = new Probe("alpha");
        alpha.body = context -> {
            context.results().put("alpha.summary/1", Map.of("n", 1L));
            throw new IllegalStateException("broken after the document");
        };

        UUID id = runFolder(pipeline(realIngestion(), alpha));

        assertEquals(List.of("0|core|completed", "1|alpha|failed"), modules(id));
        assertEquals(List.of(), results(id));
        assertEquals(Map.of("alpha", false, "core", false), hasResult(id));
    }

    @Test
    void givenAModuleThatPutsAnInvalidDocument_whenTheRunIsProcessed_thenItFailsAsInternalWhetherOrNotItCaughtTheException() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        AtomicBoolean swallowed = new AtomicBoolean();
        alpha.body = context -> context.results().put("beta.summary/1", Map.of("n", 1L));
        beta.body = context -> {
            context.results().put("beta.summary/1", Map.of("n", 1L));
            try {
                context.results().put("beta.summary/1", Map.of("n", 1.5));
            } catch (InvalidResultException e) {
                swallowed.set(true);
            }
        };

        UUID id = runFolder(pipeline(realIngestion(), alpha, beta));

        assertTrue(swallowed.get());
        assertEquals("completed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|failed", "2|beta|failed"), modules(id));
        assertEquals(List.of(), results(id));
        assertEquals(
                List.of(
                        "core|core.module_failed|high|{\"cause\": \"internal\", \"module\": \"alpha\"}",
                        "core|core.module_failed|high|{\"cause\": \"internal\", \"module\": \"beta\"}"),
                findings(id));
    }

    @Test
    void givenAModuleThatDoesNotApplyOrPutsNothing_whenTheRunIsProcessed_thenNoDocumentIsStored() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        alpha.applies = context -> false;

        UUID id = runFolder(pipeline(realIngestion(), alpha, beta));

        assertEquals(List.of("0|core|completed", "1|alpha|skipped", "2|beta|completed"), modules(id));
        assertEquals(List.of(), results(id));
    }

    @Test
    void givenALinkInTheInput_whenAModuleAsksForTheSkippedEntries_thenItGetsTheNamesTheIngestionStoredAndTheListIsComplete() throws Exception {
        Files.createSymbolicLink(input.resolve("link"), Path.of("a.txt"));
        Probe alpha = new Probe("alpha");
        AtomicReference<List<SkippedEntry>> skipped = new AtomicReference<>();
        AtomicBoolean complete = new AtomicBoolean();
        alpha.body = context -> {
            skipped.set(context.files().skippedEntries());
            complete.set(context.files().skippedEntriesComplete());
        };

        runFolder(pipeline(realIngestion(), alpha));

        assertEquals(List.of(new SkippedEntry("link", "symlink")), skipped.get());
        assertTrue(complete.get());
    }

    @Test
    void givenAnInputWithoutLinks_whenAModuleAsksForTheSkippedEntries_thenTheListIsEmptyAndComplete() throws Exception {
        Probe alpha = new Probe("alpha");
        AtomicReference<List<SkippedEntry>> skipped = new AtomicReference<>();
        AtomicBoolean complete = new AtomicBoolean();
        alpha.body = context -> {
            skipped.set(context.files().skippedEntries());
            complete.set(context.files().skippedEntriesComplete());
        };

        runFolder(pipeline(realIngestion(), alpha));

        assertEquals(List.of(), skipped.get());
        assertTrue(complete.get());
    }

    // ---- the isolation of a module -----------------------------------------------------------------

    @Test
    void givenAModuleThatThrows_whenTheRunIsProcessed_thenItFailsAloneWithModuleFailedAndTheNextModuleRuns() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        alpha.body = context -> {
            context.findings().emit(FindingDraft.about("alpha.found", Severity.LOW, Map.of("n", 1L)));
            throw new IllegalStateException("cannot read /home/dev/secret-game/level.dat");
        };
        beta.body = context -> context.findings().emit(FindingDraft.about("beta.found", Severity.HIGH, Map.of("n", 2L)));

        UUID id = runFolder(pipeline(realIngestion(), alpha, beta));

        assertEquals("completed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|failed", "2|beta|completed"), modules(id));
        assertEquals(
                List.of(
                        "alpha|alpha.found|low|{\"n\": 1}",
                        "beta|beta.found|high|{\"n\": 2}",
                        "core|core.module_failed|high|{\"cause\": \"internal\", \"module\": \"alpha\"}"),
                findings(id));
    }

    @Test
    void givenAModuleThatEmitsAnInvalidFinding_whenTheRunIsProcessed_thenItFailsAsInternalWhetherOrNotItCaughtTheException() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        alpha.body = context -> context.findings().emit(FindingDraft.about("alpha.undeclared", Severity.HIGH, Map.of()));
        AtomicBoolean swallowed = new AtomicBoolean();
        beta.body = context -> {
            context.findings().emit(FindingDraft.about("beta.found", Severity.HIGH, Map.of("n", 1L)));
            try {
                context.findings().emit(FindingDraft.about("beta.found", Severity.CRITICAL, Map.of()));
            } catch (InvalidFindingException e) {
                swallowed.set(true);
            }
        };

        UUID id = runFolder(pipeline(realIngestion(), alpha, beta));

        assertTrue(swallowed.get());
        assertEquals("completed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|failed", "2|beta|failed"), modules(id));
        assertEquals(
                List.of(
                        "beta|beta.found|high|{\"n\": 1}",
                        "core|core.module_failed|high|{\"cause\": \"internal\", \"module\": \"alpha\"}",
                        "core|core.module_failed|high|{\"cause\": \"internal\", \"module\": \"beta\"}"),
                findings(id));
    }

    @Test
    void givenAModuleThatThrowsAnError_whenTheRunIsProcessed_thenItIsAModuleFailureNotARunFailure() throws Exception {
        Probe alpha = new Probe("alpha");
        alpha.body = context -> {
            throw new AssertionError("a defect of the module");
        };

        UUID id = runFolder(pipeline(realIngestion(), alpha));

        assertEquals("completed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|failed"), modules(id));
    }

    @Test
    void givenAModuleThatOutlastsItsBudgetAndStopsWhenAsked_whenTheRunIsProcessed_thenItFailsWithTimeoutAndTheRunCompletes() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        alpha.body = context -> {
            context.findings().emit(FindingDraft.about("alpha.found", Severity.LOW, Map.of("n", 1L)));
            while (true) {
                context.cancellation().throwIfCancelled();
                Thread.sleep(10);
            }
        };

        UUID id = runFolder(pipeline(realIngestion(), null, Duration.ofMillis(400), Duration.ofSeconds(5), lifecycle, alpha, beta));

        assertEquals("completed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|failed", "2|beta|completed"), modules(id));
        assertEquals(
                List.of(
                        "alpha|alpha.found|low|{\"n\": 1}",
                        "core|core.module_failed|high|{\"cause\": \"timeout\", \"module\": \"alpha\"}"),
                findings(id));
    }

    @Test
    void givenAModuleWhoseAppliesToUsesMostOfTheBudget_whenItAnalyzes_thenTheBudgetIsOneForTheRunNotOneForEachCall() throws Exception {
        Probe alpha = new Probe("alpha");
        java.util.concurrent.atomic.AtomicLong began = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicLong asked = new java.util.concurrent.atomic.AtomicLong();
        alpha.applies = context -> {
            began.set(System.nanoTime());
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return true;
        };
        alpha.body = context -> {
            try {
                while (!context.cancellation().isCancelled()) {
                    Thread.sleep(10);
                }
            } finally {
                // the core interrupts the thread and sets the cancellation at the same moment: either ends the loop
                asked.set(System.nanoTime());
            }
        };

        UUID id = runFolder(pipeline(realIngestion(), null, Duration.ofMillis(3000), Duration.ofSeconds(5), lifecycle, alpha));
        long millis = TimeUnit.NANOSECONDS.toMillis(asked.get() - began.get());

        assertEquals("completed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|failed"), modules(id));
        assertTrue(findings(id).contains("core|core.module_failed|high|{\"cause\": \"timeout\", \"module\": \"alpha\"}"), findings(id).toString());
        // one budget of 3000 ms for the run (2000 ms of it spent in appliesTo); a budget per call would be 5000 ms.
        // The upper bound leaves 1.5 s for a loaded machine and still tells the two apart.
        assertTrue(millis >= 2900 && millis < 4500, "the module was asked to stop 3000 ms after appliesTo began, not 5000: " + millis);
    }

    @Test
    void givenAModuleThatIgnoresTheStop_whenTheGracePasses_thenItIsAbandonedAndWhatItEmitsLaterIsIgnored() throws Exception {
        Probe alpha = new Probe("alpha");
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        alpha.body = context -> {
            while (true) {
                try {
                    release.await();
                    break;
                } catch (InterruptedException ignored) {
                    // a module that does not stop when asked
                }
            }
            context.findings().emit(FindingDraft.about("alpha.found", Severity.HIGH, Map.of("n", 99L)));
            finished.countDown();
        };

        UUID id;
        try {
            id = runFolder(pipeline(realIngestion(), null, Duration.ofMillis(300), Duration.ofMillis(300), lifecycle, alpha));
        } finally {
            release.countDown();
        }
        assertTrue(finished.await(10, TimeUnit.SECONDS));

        assertEquals("completed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|failed"), modules(id));
        assertEquals(
                List.of("core|core.module_failed|high|{\"cause\": \"timeout\", \"module\": \"alpha\"}"), findings(id));
    }

    // ---- appliesTo and the reasons a module does not run ----------------------------------------------

    @Test
    void givenAModuleThatDoesNotApply_whenTheRunIsProcessed_thenItIsSkippedAndNeverAnalyzes() throws Exception {
        Probe alpha = new Probe("alpha");
        alpha.applies = context -> false;

        UUID id = runFolder(pipeline(realIngestion(), alpha));

        assertEquals("completed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|skipped"), modules(id));
        assertEquals(1, alpha.applied.get());
        assertEquals(0, alpha.analyzed.get());
        assertEquals(List.of(), findings(id));
    }

    @Test
    void givenAModuleWhoseAppliesToThrows_whenTheRunIsProcessed_thenItFailsAsInternalAndNeverAnalyzes() throws Exception {
        Probe alpha = new Probe("alpha");
        alpha.applies = context -> {
            throw new IllegalStateException("broken");
        };

        UUID id = runFolder(pipeline(realIngestion(), alpha));

        assertEquals("completed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|failed"), modules(id));
        assertEquals(0, alpha.analyzed.get());
        assertEquals(
                List.of("core|core.module_failed|high|{\"cause\": \"internal\", \"module\": \"alpha\"}"), findings(id));
    }

    @Test
    void givenAModuleWhoseAppliesToDoesNotReturn_whenTheRunIsProcessed_thenItFailsWithTimeout() throws Exception {
        Probe alpha = new Probe("alpha");
        alpha.applies = context -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                return false;
            }
            return true;
        };

        UUID id = runFolder(pipeline(realIngestion(), null, Duration.ofMillis(300), Duration.ofSeconds(5), lifecycle, alpha));

        assertEquals(List.of("0|core|completed", "1|alpha|failed"), modules(id));
        assertEquals(
                List.of("core|core.module_failed|high|{\"cause\": \"timeout\", \"module\": \"alpha\"}"), findings(id));
        assertEquals(0, alpha.analyzed.get());
    }

    @Test
    void givenAModuleThatIsUnavailable_whenTheRunIsProcessed_thenItIsSkippedWithoutBeingAsked() throws Exception {
        Probe alpha = new Probe("alpha", Set.of(InputKind.FOLDER), ModuleHealth.unavailable("the rule table is missing"));

        UUID id = runFolder(pipeline(realIngestion(), alpha));

        assertEquals(List.of("0|core|completed", "1|alpha|skipped"), modules(id));
        assertEquals(0, alpha.applied.get());
    }

    @Test
    void givenAModuleThatDoesNotTakeTheKindOfTheInput_whenTheRunIsProcessed_thenItIsSkippedWithoutBeingAsked() throws Exception {
        Probe zipOnly = new Probe("alpha", Set.of(InputKind.ZIP), ModuleHealth.READY);
        Probe folderOnly = new Probe("beta", Set.of(InputKind.FOLDER), ModuleHealth.READY);

        UUID id = runFolder(pipeline(realIngestion(), zipOnly, folderOnly));

        assertEquals(List.of("0|core|completed", "1|alpha|skipped", "2|beta|completed"), modules(id));
        assertEquals(0, zipOnly.applied.get());
        assertEquals(1, folderOnly.analyzed.get());
    }

    // ---- the modules a run is for (REST 0.4.0, moduleIds) -----------------------------------------------

    private Claimed claimFor(List<String> moduleIds) {
        lifecycle.create(project, InputKind.FOLDER, input.toString(), moduleIds, Instant.now());
        return lifecycle.claimNext(Instant.now(), CoreModule.VERSION).orElseThrow();
    }

    @Test
    void givenARunForOneModule_whenTheRunIsProcessed_thenTheOthersAreSkippedWithoutBeingAskedAndCoreStillRuns() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        alpha.body = context -> context.findings().emit(FindingDraft.about(alpha.code(), Severity.HIGH, Map.of("n", 1L)));
        beta.body = context -> context.findings().emit(FindingDraft.about(beta.code(), Severity.HIGH, Map.of("n", 2L)));
        Claimed claimed = claimFor(List.of("beta"));

        pipeline(realIngestion(), alpha, beta).process(claimed, stopping::get);

        assertEquals("completed", view(claimed.id()).status());
        assertEquals(List.of("0|core|completed", "1|alpha|skipped", "2|beta|completed"), modules(claimed.id()));
        assertEquals(0, alpha.applied.get());
        assertEquals(0, alpha.analyzed.get());
        assertEquals(1, beta.analyzed.get());
        assertEquals(List.of("beta|beta.found|high|{\"n\": 2}"), findings(claimed.id()));
    }

    @Test
    void givenARunForAModuleThatDoesNotApply_whenTheRunIsProcessed_thenItKeepsItsSkippedRowWithNoFindingAndTheRunCompletes() throws Exception {
        Probe alpha = new Probe("alpha");
        alpha.applies = context -> false;
        Probe beta = new Probe("beta");
        Claimed claimed = claimFor(List.of("alpha"));

        pipeline(realIngestion(), alpha, beta).process(claimed, stopping::get);

        assertEquals("completed", view(claimed.id()).status());
        assertEquals(List.of("0|core|completed", "1|alpha|skipped", "2|beta|skipped"), modules(claimed.id()));
        assertEquals(1, alpha.applied.get());
        assertEquals(0, beta.applied.get());
        assertEquals(List.of(), findings(claimed.id()));
    }

    @Test
    void givenARunForEveryModule_whenTheListIsNullOrNamesAll_thenEveryModuleRuns() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        RunPipeline pipeline = pipeline(realIngestion(), alpha, beta);

        UUID all = run(pipeline, InputKind.FOLDER, input);
        Claimed named = claimFor(List.of("beta", "alpha"));
        pipeline.process(named, stopping::get);

        assertEquals(List.of("0|core|completed", "1|alpha|completed", "2|beta|completed"), modules(all));
        assertEquals(List.of("0|core|completed", "1|alpha|completed", "2|beta|completed"), modules(named.id()));
    }

    @Test
    void givenARunQueuedBeforeARestart_whenAnotherProcessClaimsIt_thenItIsProcessedWithTheListItWasAskedWith() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        lifecycle.create(project, InputKind.FOLDER, input.toString(), List.of("alpha"), Instant.now());
        Claimed afterRestart = new RunLifecycle(db.transactions()).claimNext(Instant.now(), CoreModule.VERSION).orElseThrow();

        pipeline(realIngestion(), alpha, beta).process(afterRestart, stopping::get);

        assertEquals(List.of("0|core|completed", "1|alpha|completed", "2|beta|skipped"), modules(afterRestart.id()));
    }

    @Test
    void givenAnIncompleteInventory_whenTheRunIsProcessed_thenNoModuleRunsButTheEngineIsStillDetected() throws Exception {
        Probe alpha = new Probe("alpha");
        FakeIngestion ingestion = new FakeIngestion(input);
        ingestion.incomplete = true;
        Adapter unity = new Adapter("unity", () -> new Detection(90, List.of("ProjectSettings/x")));

        UUID id = run(pipeline(ingestion, unity, Duration.ofSeconds(30), Duration.ofSeconds(5), lifecycle, alpha), InputKind.FOLDER, input);

        assertEquals("completed", view(id).status());
        assertEquals("unity", view(id).engine());
        assertEquals(List.of("0|core|completed", "1|alpha|skipped"), modules(id));
        assertEquals(0, alpha.applied.get());
        assertTrue(ingestion.closed.get());
    }

    // ---- the cap of the findings --------------------------------------------------------------------

    @Test
    void givenAModuleThatEmitsMoreThanTheCap_whenTheRunIsProcessed_thenTheSmallestKeysAreKeptAndCoreSaysHowManyWereDropped() throws Exception {
        Probe alpha = new Probe("alpha");
        alpha.body = context -> {
            for (int i = 0; i < RunFindingSink.KEPT_PER_CODE + 5; i++) {
                context.findings().emit(new FindingDraft("alpha.found", Severity.LOW, Map.of(), String.format("file-%05d.txt", i), null, null));
            }
        };

        UUID id = runFolder(pipeline(realIngestion(), alpha));

        assertEquals("completed", view(id).status());
        assertEquals(RunFindingSink.KEPT_PER_CODE, db.count("SELECT count(*) FROM finding WHERE run_id = ? AND code = 'alpha.found'", id));
        assertEquals("file-00999.txt", db.scalar("SELECT max(path) FROM finding WHERE run_id = ? AND code = 'alpha.found'", id));
        assertEquals(
                List.of("core|core.findings_truncated|low|{\"dropped\": 5, \"findingCode\": \"alpha.found\", \"keptPerCode\": 1000}"),
                db.column(
                        "SELECT module_id || '|' || code || '|' || severity || '|' || params::text FROM finding WHERE run_id = ? AND module_id = 'core'",
                        id));
        assertEquals(List.of("0|core|completed", "1|alpha|completed"), modules(id));
    }

    // ---- the engine --------------------------------------------------------------------------------

    @Test
    void givenAnAdapterThatRecognizesTheInput_whenTheRunIsProcessed_thenItsIdIsTheEngineOfTheRunAndTheModulesSeeIt() throws Exception {
        Adapter unity = new Adapter("unity", () -> new Detection(95, List.of("ProjectSettings/ProjectVersion.txt")));
        Probe alpha = new Probe("alpha");

        UUID id = runFolder(pipeline(realIngestion(), unity, Duration.ofSeconds(30), Duration.ofSeconds(5), lifecycle, alpha));

        assertEquals("unity", view(id).engine());
        assertEquals("unity", alpha.seen.get().engine().id());
    }

    @Test
    void givenAnAdapterThatFailsOrIsUnsure_whenTheRunIsProcessed_thenTheEngineIsGeneric() throws Exception {
        Adapter unsure = new Adapter("unity", () -> new Detection(10, List.of()));
        Adapter broken = new Adapter("godot", () -> {
            throw new IllegalStateException("broken adapter");
        });

        UUID unsureRun = runFolder(pipeline(realIngestion(), unsure, Duration.ofSeconds(30), Duration.ofSeconds(5), lifecycle));
        UUID brokenRun = runFolder(pipeline(realIngestion(), broken, Duration.ofSeconds(30), Duration.ofSeconds(5), lifecycle));

        assertEquals("generic", view(unsureRun).engine());
        assertEquals("generic", view(brokenRun).engine());
        assertEquals("completed", view(brokenRun).status());
    }

    @Test
    void givenAnAdapterThatThrowsAnError_whenTheRunIsProcessed_thenTheEngineIsGenericAndTheRunCompletes() throws Exception {
        Adapter fatal = new Adapter("godot", () -> {
            throw new AssertionError("a defect of the adapter");
        });

        UUID id = runFolder(pipeline(realIngestion(), fatal, Duration.ofSeconds(30), Duration.ofSeconds(5), lifecycle));

        assertEquals("generic", view(id).engine());
        assertEquals("completed", view(id).status());
    }

    @Test
    void givenAnAdapterThatDoesNotReturn_whenTheBudgetPasses_thenTheEngineIsGenericAndTheRunCompletes() throws Exception {
        Adapter slow = new Adapter("godot", () -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                return Detection.none();
            }
            return new Detection(99, List.of());
        });

        UUID id = runFolder(pipeline(realIngestion(), slow, Duration.ofMillis(300), Duration.ofSeconds(5), lifecycle));

        assertEquals("generic", view(id).engine());
        assertEquals("completed", view(id).status());
    }

    // ---- why a run fails ----------------------------------------------------------------------------

    @Test
    void givenAnIngestionThatFailsWithACause_whenTheRunIsProcessed_thenTheRunFailsWithThatCauseAndNothingElse() throws Exception {
        for (IngestFailure.Cause cause : IngestFailure.Cause.values()) {
            FakeIngestion ingestion = new FakeIngestion(input);
            ingestion.failure = new IngestFailure(cause);

            UUID id = runFolder(pipeline(ingestion, new Probe("alpha")));

            RunView run = view(id);
            assertEquals("failed", run.status(), cause.wire());
            assertNull(run.phase());
            assertNotNull(run.startedAt());
            assertNotNull(run.finishedAt());
            assertEquals(List.of("0|core|failed"), modules(id), cause.wire());
            assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"" + cause.wire() + "\"}"), findings(id), cause.wire());
            fixtures.reset();
            project = fixtures.project("Moonlit Courier", "2026-12-15T09:00:00.000Z");
        }
    }

    @Test
    void givenAnIngestionThatThrowsAnUnexpectedException_whenTheRunIsProcessed_thenTheRunFailsAsInternalWithoutLoggingTheMessage() throws Exception {
        FakeIngestion ingestion = new FakeIngestion(input);
        ingestion.failure = new IllegalStateException("cannot read /home/dev/secret-game/level.dat");

        try (LogCapture log = new LogCapture()) {
            UUID id = runFolder(pipeline(ingestion));

            assertEquals("failed", view(id).status());
            assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"internal\"}"), findings(id));
            assertFalse(log.contains("secret-game"), String.valueOf(log.linesWith("secret-game")));
            assertFalse(log.contains("level.dat"));
        }
    }

    @Test
    void givenAnIngestionThatThrowsAnError_whenTheRunIsProcessed_thenTheRunFailsAsInternalAndTheErrorGoesOn() throws Exception {
        FakeIngestion ingestion = new FakeIngestion(input);
        ingestion.error = new AssertionError("an error");
        Claimed claimed = claim(InputKind.FOLDER, input);

        AssertionError thrown = assertThrows(AssertionError.class, () -> pipeline(ingestion).process(claimed, stopping::get));

        assertEquals("an error", thrown.getMessage());
        assertEquals("failed", view(claimed.id()).status());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"internal\"}"), findings(claimed.id()));
    }

    @Test
    void givenAPathThatTheFileSystemCannotSpell_whenTheRunIsProcessed_thenTheInputIsUnavailable() throws Exception {
        Claimed real = claim(InputKind.FOLDER, input);
        Claimed odd = new Claimed(real.id(), real.projectId(), InputKind.FOLDER, "/a\u0000b");

        pipeline(new FakeIngestion(input)).process(odd, stopping::get);

        assertEquals("failed", view(real.id()).status());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"input_unavailable\"}"), findings(real.id()));
    }

    @Test
    void givenAnInputThatVanishedAfterTheIngestion_whenTheModulesAreToRun_thenTheRunFailsAsInputUnavailableAndTheFolderIsDeleted() throws Exception {
        FakeIngestion ingestion = new FakeIngestion(tmp.resolve("vanished"));

        UUID id = runFolder(pipeline(ingestion, new Probe("alpha")));

        assertEquals("failed", view(id).status());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"input_unavailable\"}"), findings(id));
        assertTrue(ingestion.closed.get());
    }

    @Test
    void givenARealIngestionOfAFolderThatVanished_whenTheRunIsProcessed_thenTheRunFailsAsInputUnavailable() throws Exception {
        Claimed claimed = claim(InputKind.FOLDER, input);
        Files.delete(input.resolve("a.txt"));
        Files.delete(input.resolve("sub/b.txt"));
        Files.delete(input.resolve("sub"));
        Files.delete(input);

        pipeline(realIngestion()).process(claimed, stopping::get);

        assertEquals("failed", view(claimed.id()).status());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"input_unavailable\"}"), findings(claimed.id()));
    }

    @Test
    void givenARealIngestionOfAFolderThatBecameUnreadable_whenTheRunIsProcessed_thenTheRunFailsAsInputUnavailable() throws Exception {
        Claimed claimed = claim(InputKind.FOLDER, input);
        Files.setPosixFilePermissions(input, PosixFilePermissions.fromString("---------"));
        try {
            pipeline(realIngestion()).process(claimed, stopping::get);
        } finally {
            Files.setPosixFilePermissions(input, PosixFilePermissions.fromString("rwx------"));
        }

        assertEquals("failed", view(claimed.id()).status());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"input_unavailable\"}"), findings(claimed.id()));
    }

    @Test
    void givenARealIngestionOfAZipThatWasReplacedByAFolder_whenTheRunIsProcessed_thenTheRunFailsAsInputUnavailable() throws Exception {
        Claimed claimed = claim(InputKind.ZIP, input);

        pipeline(realIngestion()).process(claimed, stopping::get);

        assertEquals("failed", view(claimed.id()).status());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"input_unavailable\"}"), findings(claimed.id()));
    }

    @Test
    void givenARunThatWasFailedBehindItsBack_whenItEnds_thenItStaysFailedWithOneFinding() throws Exception {
        Probe alpha = new Probe("alpha");
        alpha.body = context -> lifecycle.fail(context.run().runId(), "interrupted", Instant.now());

        UUID id = runFolder(pipeline(realIngestion(), alpha));

        assertEquals("failed", view(id).status());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"interrupted\"}"), findings(id));
    }

    // ---- the backend stops ------------------------------------------------------------------------------

    @Test
    void givenTheBackendStopsDuringTheIngestion_whenTheRunIsProcessed_thenItFailsAsInterrupted() throws Exception {
        FakeIngestion ingestion = new FakeIngestion(input);
        ingestion.waitForCancellation = true;
        after(Duration.ofMillis(300), () -> stopping.set(true));

        UUID id = runFolder(pipeline(ingestion, new Probe("alpha")));

        assertEquals("failed", view(id).status());
        assertEquals(List.of("0|core|failed"), modules(id));
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"interrupted\"}"), findings(id));
    }

    @Test
    void givenTheThreadOfTheWorkerWasInterrupted_whenTheRunFails_thenTheFailureIsStillWritten() throws Exception {
        FakeIngestion ingestion = new FakeIngestion(input);
        ingestion.setInterruptFlag = true;
        Claimed claimed = claim(InputKind.FOLDER, input);

        pipeline(ingestion).process(claimed, stopping::get);

        assertEquals("failed", view(claimed.id()).status());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"interrupted\"}"), findings(claimed.id()));
        assertFalse(Thread.currentThread().isInterrupted(), "the pipeline cleared the flag to write, and nobody set it again");
    }

    @Test
    void givenTheBackendStopsInsideAModule_whenTheRunIsProcessed_thenTheModuleAndTheRunFailAsInterruptedAndTheFolderIsDeleted() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        alpha.body = context -> {
            context.findings().emit(FindingDraft.about("alpha.found", Severity.LOW, Map.of("n", 3L)));
            stopping.set(true);
            while (true) {
                context.cancellation().throwIfCancelled();
                Thread.sleep(10);
            }
        };
        FakeIngestion ingestion = new FakeIngestion(input);

        UUID id = runFolder(pipeline(ingestion, alpha, beta));

        assertEquals("failed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|failed"), modules(id));
        assertEquals(
                List.of("alpha|alpha.found|low|{\"n\": 3}", "core|core.run_failed|critical|{\"cause\": \"interrupted\"}"),
                findings(id));
        assertEquals(0, beta.applied.get());
        assertTrue(ingestion.closed.get());
    }

    @Test
    void givenTheBackendStopsBetweenTwoModules_whenTheRunIsProcessed_thenTheNextModuleNeverStarts() throws Exception {
        Probe alpha = new Probe("alpha");
        Probe beta = new Probe("beta");
        alpha.body = context -> stopping.set(true);

        UUID id = runFolder(pipeline(realIngestion(), alpha, beta));

        assertEquals("failed", view(id).status());
        assertEquals(List.of("0|core|completed", "1|alpha|completed"), modules(id));
        assertEquals(0, beta.applied.get());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"interrupted\"}"), findings(id));
        assertFalse(Files.exists(work.resolve("runs").resolve(id.toString())));
    }

    @Test
    void givenTheBackendStopsBeforeTheModulesBegin_whenTheRunIsProcessed_thenItEndsInterruptedWithoutAskingAnyModule() throws Exception {
        Probe alpha = new Probe("alpha");
        stopping.set(true);
        FakeIngestion ingestion = new FakeIngestion(input);
        Claimed claimed = claim(InputKind.FOLDER, input);

        pipeline(ingestion, alpha).process(claimed, stopping::get);

        assertEquals("failed", view(claimed.id()).status());
        assertEquals(0, alpha.applied.get());
        assertTrue(ingestion.closed.get());
    }

    @Test
    void givenTheBackendStopsInsideTheEngineDetection_whenTheRunIsProcessed_thenItEndsInterrupted() throws Exception {
        Adapter slow = new Adapter("godot", () -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                return Detection.none();
            }
            return Detection.none();
        });
        after(Duration.ofMillis(300), () -> stopping.set(true));

        UUID id = runFolder(pipeline(realIngestion(), slow, Duration.ofSeconds(30), Duration.ofSeconds(5), lifecycle, new Probe("alpha")));

        assertEquals("failed", view(id).status());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"interrupted\"}"), findings(id));
    }

    @Test
    void givenTheBackendStopsInsideAppliesTo_whenTheRunIsProcessed_thenItEndsInterruptedWithoutARowForThatModule() throws Exception {
        Probe alpha = new Probe("alpha");
        java.util.concurrent.CountDownLatch inAppliesTo = new java.util.concurrent.CountDownLatch(1);
        alpha.applies = context -> {
            inAppliesTo.countDown();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                return false;
            }
            return true;
        };
        // the stop request comes when appliesTo is running (state, not a delay that a loaded machine can overtake)
        Thread stopper = new Thread(() -> {
            try {
                if (inAppliesTo.await(60, TimeUnit.SECONDS)) {
                    stopping.set(true);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        stopper.setDaemon(true);
        stopper.start();

        UUID id = runFolder(pipeline(realIngestion(), alpha));

        assertEquals("failed", view(id).status());
        assertEquals(List.of("0|core|completed"), modules(id));
    }

    // ---- a failure the database refuses --------------------------------------------------------------------

    @Test
    void givenTheDatabaseRefusesTheFailure_whenTheRunFails_thenItIsKeptAndWrittenWhenTheDatabaseIsBack() throws Exception {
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
        FakeIngestion ingestion = new FakeIngestion(input);
        ingestion.failure = new IngestFailure(IngestFailure.Cause.NO_SPACE);
        RunPipeline pipeline = pipeline(ingestion, null, Duration.ofSeconds(30), Duration.ofSeconds(5), flaky);
        assertTrue(pipeline.settlePending(), "nothing is pending at first");
        Claimed claimed = claim(InputKind.FOLDER, input);

        pipeline.process(claimed, stopping::get);

        assertEquals("running", view(claimed.id()).status());
        assertFalse(pipeline.settlePending(), "the database is still gone");
        down.set(false);
        assertTrue(pipeline.settlePending());
        assertTrue(pipeline.settlePending(), "settled once");
        assertEquals("failed", view(claimed.id()).status());
        assertEquals(List.of("core|core.run_failed|critical|{\"cause\": \"no_space\"}"), findings(claimed.id()));
    }

    // ---- the log ---------------------------------------------------------------------------------------------

    @Test
    void givenAModuleThatFailsWithAnInputPathInItsMessage_whenTheRunIsProcessed_thenNeitherThePathNorTheMessageIsLogged() throws Exception {
        Path secret = Files.createDirectories(tmp.resolve("secret-game-dir/inner"));
        Files.writeString(secret.resolve("level.dat"), "x");
        Probe alpha = new Probe("alpha");
        alpha.body = context -> {
            throw new IllegalStateException("cannot read " + secret.resolve("level.dat"));
        };
        Probe beta = new Probe("beta");
        beta.body = context -> context.findings().emit(FindingDraft.about("beta.undeclared", Severity.HIGH, Map.of()));

        try (LogCapture log = new LogCapture()) {
            UUID id = run(pipeline(realIngestion(), alpha, beta), InputKind.FOLDER, secret.getParent());

            assertEquals("completed", view(id).status());
            assertFalse(log.contains("secret-game-dir"), String.valueOf(log.linesWith("secret-game-dir")));
            assertFalse(log.contains("level.dat"));
            assertTrue(log.contains("alpha"), "the failure of a module is logged, by module id");
        }
    }
}
