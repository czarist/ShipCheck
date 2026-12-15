package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.EngineRegistry;
import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.core.RunPipeline;
import io.shipcheck.backend.ingest.IngestLimits;
import io.shipcheck.backend.ingest.IngestResult;
import io.shipcheck.backend.ingest.IngestService;
import io.shipcheck.backend.ingest.WorkFolders;
import io.shipcheck.backend.model.ArtifactRepository;
import io.shipcheck.backend.model.FindingRepository;
import io.shipcheck.backend.model.RunLifecycle;
import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * B4b, as a user sees it: a project, a real folder and a real zip built here, {@code POST} a run, poll it until it ends,
 * and read its artifacts and findings back; the order and the cancellation of queued runs; a failure that arrives as a
 * finding and not as an error. The worker is on, and the pipeline is the real one with one module of the test registered
 * through the module interface (which is all that B7 will do).
 */
@QuarkusTest
@TestProfile(B4bAcceptanceTest.WorkerOn.class)
@Tag("acceptance")
class B4bAcceptanceTest {

    public static class WorkerOn implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("shipcheck.run.enabled", "true", "shipcheck.run.poll-interval", "50ms");
        }
    }

    /** The module of the test: one finding per run with the number of files it saw, unless the test says otherwise. */
    private static final class Probe implements AnalyzerModule {
        volatile boolean failing;

        @Override
        public ModuleDescriptor descriptor() {
            return new ModuleDescriptor(
                    "probe",
                    "1.0.0",
                    CoreModule.MODULE_API,
                    Set.of(InputKind.FOLDER, InputKind.ZIP),
                    List.of(new FindingCodeSpec(
                            "probe.found",
                            Set.of(Severity.HIGH),
                            List.of(ParamSpec.required("entries", ParamType.INTEGER)))));
        }

        @Override
        public boolean appliesTo(AnalysisContext context) {
            return true;
        }

        @Override
        public void analyze(AnalysisContext context) {
            if (failing) {
                throw new IllegalStateException("the module is broken");
            }
            context.findings()
                    .emit(new FindingDraft(
                            "probe.found",
                            Severity.HIGH,
                            Map.of("entries", (long) context.files().entries().size()),
                            context.files().entries().isEmpty() ? null : context.files().entries().get(0).path(),
                            null,
                            null));
        }
    }

    /** The real ingestion, held at the door until the test opens it. */
    private static final class Gated extends IngestService {
        final List<UUID> started = new CopyOnWriteArrayList<>();
        volatile CountDownLatch gate = new CountDownLatch(0);

        Gated(ArtifactRepository artifacts, FindingRepository findings, WorkFolders folders) {
            super(artifacts, findings, folders, new CoreModule());
        }

        @Override
        public IngestResult ingest(
                UUID runId, InputKind kind, Path input, IngestLimits limits, Cancellation cancellation, Instant deadline) {
            started.add(runId);
            try {
                gate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return super.ingest(runId, kind, input, limits, cancellation, deadline);
        }
    }

    @Inject
    DataSource dataSource;

    @Inject
    RunLifecycle lifecycle;

    @Inject
    ArtifactRepository artifacts;

    @Inject
    FindingRepository findings;

    @Inject
    WorkFolders folders;

    @Inject
    IngestLimits limits;

    @Inject
    EngineRegistry engines;

    @ConfigProperty(name = "shipcheck.work-dir")
    String workDir;

    @TempDir
    Path tmp;

    Probe probe;
    Gated ingestion;
    Path build;

    @BeforeEach
    void projectModuleAndPipeline() throws IOException {
        Fixtures fixtures = new Fixtures(dataSource);
        fixtures.reset();
        fixtures.module("probe", "1.0.0");
        probe = new Probe();
        ingestion = new Gated(artifacts, findings, folders);
        QuarkusMock.installMockForType(
                new RunPipeline(
                        lifecycle,
                        artifacts,
                        ingestion,
                        new ModuleRegistry(List.of(new CoreModule(), probe)),
                        engines,
                        limits,
                        Duration.ofSeconds(30),
                        Duration.ofSeconds(5),
                        Clock.systemUTC()),
                RunPipeline.class);
        build = Files.createDirectories(tmp.resolve("starfall-0.3.2"));
        Files.writeString(build.resolve("a.txt"), "alpha");
        Files.createDirectories(build.resolve("Data"));
        Files.write(build.resolve("Data/level1.bin"), new byte[10]);
        Files.createSymbolicLink(build.resolve("shortcut"), Path.of("a.txt"));
    }

    // ---- helpers -----------------------------------------------------------------------------

    private static String createProject() {
        Response created = authed().contentType("application/json").body("{\"name\":\"Starfall\"}").post("/api/v1/projects");
        assertEquals(201, created.statusCode(), created.asString());
        return created.jsonPath().getString("id");
    }

    private static Response startRun(String project, String kind, Path path) {
        String body = "{\"input\":{\"kind\":\"" + kind + "\",\"path\":" + tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(path.toString()) + "}}";
        return authed().contentType("application/json").body(body).post("/api/v1/projects/" + project + "/runs");
    }

    /** Polls the run the way the UI does until it is over, and returns it. */
    private static JsonNode awaitEnd(String location) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        JsonNode run = null;
        while (System.nanoTime() < end) {
            Response response = authed().get(location);
            assertEquals(200, response.statusCode(), response.asString());
            run = Contract.json(response.asString());
            String status = run.get("status").asString();
            if (status.equals("completed") || status.equals("failed")) {
                Contract.assertConforms(response, "Run");
                return run;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the run did not end in time: " + run);
    }

    private static List<String> values(String url, String member) {
        Response response = authed().get(url + "?limit=200");
        assertEquals(200, response.statusCode(), response.asString());
        return Contract.json(response.asString()).get("items").findValuesAsString(member);
    }

    private void awaitStarted(UUID run) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!ingestion.started.contains(run) && System.nanoTime() < end) {
            Thread.sleep(20);
        }
        assertTrue(ingestion.started.contains(run), "the worker took the run");
    }

    // ---- the flows ------------------------------------------------------------------------------

    @Test
    void givenAProjectAndARealFolder_whenARunIsStartedAndPolled_thenItCompletesAndItsArtifactsAndFindingsAreReadBack() throws Exception {
        String project = createProject();

        Response accepted = startRun(project, "folder", build);
        assertEquals(202, accepted.statusCode(), accepted.asString());
        String location = accepted.header("Location");
        assertEquals("queued", accepted.jsonPath().getString("status"));
        JsonNode run = awaitEnd(location);

        assertEquals("completed", run.get("status").asString());
        assertTrue(run.get("phase").isNull());
        assertNotNull(run.get("startedAt").asString());
        assertNotNull(run.get("finishedAt").asString());
        assertEquals("generic", run.get("engine").asString());
        assertEquals(2, run.get("summary").get("artifacts").asInt());
        assertEquals(2, run.get("summary").get("findings").asInt());
        assertEquals(1, run.get("summary").get("bySeverity").get("high").asInt());
        assertEquals(1, run.get("summary").get("bySeverity").get("low").asInt());
        assertEquals(
                List.of("core:completed", "probe:completed"),
                run.get("modules").findValuesAsString("moduleId").stream()
                        .map(id -> id + ":" + moduleStatus(run, id))
                        .toList());
        assertEquals(List.of("Data/level1.bin", "a.txt"), values(location + "/artifacts", "path").stream().sorted().toList());
        List<String> codes = values(location + "/findings", "code");
        assertTrue(codes.contains("probe.found") && codes.contains("core.entry_skipped"), codes.toString());
        JsonNode project1 = Contract.json(authed().get("/api/v1/projects/" + project).asString());
        assertEquals(run.get("id").asString(), project1.get("lastRun").get("id").asString());
        assertEquals("completed", project1.get("lastRun").get("status").asString());
        assertTrue(Files.exists(build.resolve("a.txt")), "the build is never modified");
    }

    private static String moduleStatus(JsonNode run, String moduleId) {
        for (JsonNode module : run.get("modules")) {
            if (module.get("moduleId").asString().equals(moduleId)) {
                return module.get("status").asString();
            }
        }
        throw new AssertionError(moduleId);
    }

    @Test
    void givenARealZip_whenARunIsStartedAndPolled_thenItIsExtractedAnalyzedAndTheExtractionIsDeleted() throws Exception {
        Path zip = tmp.resolve("starfall.zip");
        try (OutputStream file = Files.newOutputStream(zip);
                ZipOutputStream out = new ZipOutputStream(file)) {
            out.putNextEntry(new ZipEntry("Data/level1.txt"));
            out.write("level one".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("readme.txt"));
            out.write("hello".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        String project = createProject();

        Response accepted = startRun(project, "zip", zip);
        JsonNode run = awaitEnd(accepted.header("Location"));

        assertEquals(202, accepted.statusCode(), accepted.asString());
        assertEquals("completed", run.get("status").asString());
        assertEquals(2, run.get("summary").get("artifacts").asInt());
        assertEquals(List.of("Data/level1.txt", "readme.txt"), values(accepted.header("Location") + "/artifacts", "path").stream().sorted().toList());
        assertTrue(values(accepted.header("Location") + "/findings", "code").contains("probe.found"));
        assertFalse(Files.exists(Path.of(workDir, "runs", run.get("id").asString())), "the extraction is deleted when the run ends");
        assertTrue(Files.exists(zip), "the user's zip is never modified");
    }

    @Test
    void givenAModuleThatIsBroken_whenARunIsPolled_thenTheRunCompletesAndTheFailureIsAFindingWithCodeAndParams() throws Exception {
        probe.failing = true;
        String project = createProject();

        JsonNode run = awaitEnd(startRun(project, "folder", build).header("Location"));

        assertEquals("completed", run.get("status").asString());
        assertEquals("failed", moduleStatus(run, "probe"));
        Response list = authed().get("/api/v1/runs/" + run.get("id").asString() + "/findings?code=core.module_failed");
        JsonNode item = Contract.json(list.asString()).get("items").get(0);
        assertEquals("core.module_failed", item.get("code").asString());
        assertEquals("high", item.get("severity").asString());
        assertEquals(Map.of("cause", "internal", "module", "probe"), Map.of(
                "cause", item.get("params").get("cause").asString(), "module", item.get("params").get("module").asString()));
        assertFalse(list.asString().contains("broken"), "no message of the module is stored or sent");
    }

    @Test
    void givenAnInputThatVanishesAfterTheRequest_whenTheWorkerTakesTheRun_thenItFailsWithInputUnavailableAndNotWithAnError() throws Exception {
        ingestion.gate = new CountDownLatch(1);
        String project = createProject();
        Response accepted = startRun(project, "folder", build);
        UUID run = UUID.fromString(accepted.jsonPath().getString("id"));
        awaitStarted(run);

        Files.delete(build.resolve("a.txt"));
        Files.delete(build.resolve("shortcut"));
        Files.delete(build.resolve("Data/level1.bin"));
        Files.delete(build.resolve("Data"));
        Files.delete(build);
        ingestion.gate.countDown();
        JsonNode ended = awaitEnd(accepted.header("Location"));

        assertEquals("failed", ended.get("status").asString());
        assertEquals("failed", moduleStatus(ended, "core"));
        JsonNode finding = Contract.json(authed().get(accepted.header("Location") + "/findings").asString()).get("items").get(0);
        assertEquals("core.run_failed", finding.get("code").asString());
        assertEquals("critical", finding.get("severity").asString());
        assertEquals("input_unavailable", finding.get("params").get("cause").asString());
    }

    @Test
    void givenSeveralQueuedRuns_whenOneIsCancelledAndOneIsRunning_thenTheOrderIsKeptTheRunningOneIsRefusedAndTheCancelledNeverStarts() throws Exception {
        ingestion.gate = new CountDownLatch(1);
        String project = createProject();
        Response a = startRun(project, "folder", build);
        UUID idA = UUID.fromString(a.jsonPath().getString("id"));
        awaitStarted(idA);
        Response b = startRun(project, "folder", build);
        Response c = startRun(project, "folder", build);

        assertEquals("running", authed().get(a.header("Location")).jsonPath().getString("status"));
        assertEquals("queued", authed().get(b.header("Location")).jsonPath().getString("status"));
        assertEquals(204, authed().delete(b.header("Location")).statusCode());
        Errors.assertError(authed().delete(a.header("Location")), 409, "run.in_progress", Map.of());
        Errors.assertError(authed().delete("/api/v1/projects/" + project), 409, "run.in_progress", Map.of());
        Errors.assertError(authed().get(b.header("Location")), 404, "run.not_found", Map.of());
        ingestion.gate.countDown();

        assertEquals("completed", awaitEnd(a.header("Location")).get("status").asString());
        assertEquals("completed", awaitEnd(c.header("Location")).get("status").asString());
        assertEquals(
                List.of(idA, UUID.fromString(c.jsonPath().getString("id"))),
                ingestion.started,
                "the cancelled run never started and the others ran in the order of creation");
        assertEquals(2, authed().get("/api/v1/projects/" + project + "/runs").jsonPath().getInt("total"));
        assertEquals(204, authed().delete("/api/v1/projects/" + project).statusCode());
    }
}
