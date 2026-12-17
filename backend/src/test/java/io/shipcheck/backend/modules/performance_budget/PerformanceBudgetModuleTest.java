package io.shipcheck.backend.modules.performance_budget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunFindingSink;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.SkippedEntry;
import io.shipcheck.backend.support.ModuleTestKit;
import io.shipcheck.backend.support.ModuleTestKit.Outcome;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Performance Budget as the core runs it (docs/performance-budget.md, B14): the sample captures of 8.2, the captures that
 * are not valid, the discovery, the six-capture limit, a read that fails, the start-up check and the result document.
 */
@Tag("unit")
class PerformanceBudgetModuleTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final PerformanceBudgetModule MODULE = new PerformanceBudgetModule();
    private static final String H = "\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1";
    private static final String VALID = "{" + H + ",\"scenes\":[\"a\"],\"frames\":[[1,10000]]}";

    private static Map<String, byte[]> sample(byte[] bytes) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(SampleCaptures.NAME, bytes);
        return files;
    }

    private static Outcome run(Map<String, byte[]> contents) throws InterruptedException {
        return ModuleTestKit.run(MODULE, contents);
    }

    private static Outcome run(InputFiles files) throws InterruptedException {
        return ModuleTestKit.run(MODULE, files, ModuleTestKit.genericEngine(), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);
    }

    private static JsonNode document(Outcome outcome) {
        return JSON.readTree(outcome.documentJson());
    }

    private static List<String> codes(Outcome outcome) {
        return outcome.findings().stream().map(RunFindingSink.Stored::code).toList();
    }

    private static void assertDocument(String golden, Outcome outcome) throws IOException {
        try (InputStream in = PerformanceBudgetModuleTest.class.getResourceAsStream("/golden/" + golden)) {
            assertTrue(in != null, "golden file " + golden);
            assertEquals(JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8)), document(outcome), outcome.documentJson());
        }
    }

    // ---- the samples ---------------------------------------------------------------------------------

    @Test
    void givenTheCompleteSample_whenAnalyzed_thenThereIsNoFindingAndTheDocumentIsTheFileLevelOne() throws Exception {
        Outcome outcome = run(sample(SampleCaptures.complete()));

        assertTrue(outcome.applied());
        ModuleTestKit.assertGolden("performance-budget-complete.json", outcome);
        assertDocument("performance-budget-complete.summary.json", outcome);
        assertEquals("performance_budget.summary/1", outcome.document().orElseThrow().schema());
    }

    @Test
    void givenTheBrokenSample_whenAnalyzed_thenTheFiveFindingsAndTheDocumentOfSection84() throws Exception {
        Outcome outcome = run(sample(SampleCaptures.broken()));

        ModuleTestKit.assertGolden("performance-budget-broken.json", outcome);
        assertDocument("performance-budget-broken.summary.json", outcome);
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenAnalyzed_thenTheWrapperIsInThePath() throws Exception {
        Map<String, byte[]> wrapped = new LinkedHashMap<>();
        wrapped.put("Racer-0.2/" + SampleCaptures.NAME, SampleCaptures.broken());
        wrapped.put("__MACOSX/Racer-0.2/._playtest.perf-capture.json", new byte[] {1, 2, 3});

        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(wrapped),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.ZIP);

        assertTrue(outcome.applied());
        JsonNode captures = document(outcome).get("captures");
        assertEquals(1, captures.size());
        assertEquals("Racer-0.2/playtest.perf-capture.json", captures.get(0).get("path").asString());
    }

    @Test
    void givenTheSamples_whenAnalyzedAgain_thenTheResultIsIdenticalInAnyEnvironment() throws Exception {
        ModuleTestKit.assertDeterministic(MODULE, sample(SampleCaptures.broken()));
        ModuleTestKit.assertDeterministic(MODULE, sample(SampleCaptures.complete()));
    }

    @Test
    void givenCapturesWithFindings_whenAnalyzed_thenTheFindingsAndTheDocumentAreTheGoldenOnes() throws Exception {
        Map<String, byte[]> input = ModuleTestKit.text(
                "a-bad.perf-capture.json", "{\n  \"format\": x\n}",
                "b-empty.perf-capture.json", "{" + H + ",\"scenes\":[\"a\"],\"frames\":[]}",
                "c-unscoped.perf-capture.json",
                        "{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[250000,1]],\"frames\":[[0,10000],[100000,10000],[250000,10000]]}",
                "d-ref.perf-capture.json", "{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[0,2]],\"frames\":[]}");

        Outcome outcome = run(input);

        ModuleTestKit.assertGolden("performance-budget-structure.json", outcome);
        assertDocument("performance-budget-structure.summary.json", outcome);
        ModuleTestKit.assertEveryDeclaredCodeIsProduced(
                MODULE.descriptor(),
                List.of(
                        outcome,
                        run(sevenCaptures()),
                        run(sample(SampleCaptures.broken())),
                        run(ModuleTestKit.text(
                                "m.perf-capture.json",
                                "{" + H + ",\"scenes\":[\"a\"],\"metrics\":[\"memoryBytes\"],"
                                        + "\"budget\":{\"default\":{\"maxMemoryMiB\":1}},\"frames\":[[0,10000,2097152]]}"))));
    }

    @Test
    void givenTheDescriptor_whenRead_thenItDeclaresTheElevenCodes() {
        assertEquals(
                List.of(
                        "performance_budget.capture_invalid",
                        "performance_budget.capture_empty",
                        "performance_budget.captures_not_analyzed",
                        "performance_budget.frames_without_scene",
                        "performance_budget.low_fps_sustained",
                        "performance_budget.frame_spikes",
                        "performance_budget.draw_calls_over",
                        "performance_budget.memory_over",
                        "performance_budget.memory_growth",
                        "performance_budget.capture_gap",
                        "performance_budget.scene_not_captured"),
                MODULE.descriptor().findingCodes().stream().map(code -> code.code()).toList());
        assertEquals("performance_budget", MODULE.descriptor().id());
        assertEquals("0.1.0", MODULE.descriptor().version());
        assertEquals("0.1", MODULE.descriptor().moduleApi());
    }

    // ---- applicability and discovery ----------------------------------------------------------------------

    @Test
    void givenAnInputWithNoCapture_whenTheCoreAsks_thenTheModuleDoesNotApplyAndLeavesNothing() throws Exception {
        for (Map<String, byte[]> input : List.of(
                Map.<String, byte[]>of(),
                ModuleTestKit.text("readme.txt", "x", "shipcheck.manifest.json", "{}"),
                ModuleTestKit.text(
                        "Playtest.Perf-Capture.JSON", "x",
                        ".perf-capture.json", "x",
                        "a.perf-capture.json.txt", "x",
                        "__MACOSX/a.perf-capture.json", "x",
                        "Saved/._a.perf-capture.json", "x"))) {
            Outcome outcome = run(input);

            assertFalse(outcome.applied(), input.keySet().toString());
            assertEquals(List.of(), outcome.findings());
            assertTrue(outcome.document().isEmpty());
        }
    }

    @Test
    void givenAnInputOfAnotherKind_whenTheCoreAsks_thenTheModuleDoesNotApply() throws Exception {
        PerformanceBudgetModule module = new PerformanceBudgetModule();
        for (InputKind kind : InputKind.values()) {
            if (kind == InputKind.FOLDER || kind == InputKind.ZIP) {
                continue;
            }
            Outcome outcome = ModuleTestKit.run(
                    module,
                    ModuleTestKit.files(ModuleTestKit.text("a.perf-capture.json", VALID)),
                    ModuleTestKit.genericEngine(),
                    ModuleTestKit.neverCancelled(),
                    ModuleTestKit.CLOCK,
                    kind);
            assertFalse(outcome.applied(), kind.toString());
        }
    }

    @Test
    void givenCapturesAtAnyDepth_whenAnalyzed_thenTheyAreJudgedInOrdinalOrderOfThePath() throws Exception {
        Map<String, byte[]> input = ModuleTestKit.text(
                "z.perf-capture.json", VALID,
                "a/b/c/deep.perf-capture.json", VALID,
                "B.perf-capture.json", VALID,
                "é.perf-capture.json", VALID);

        List<String> paths = new java.util.ArrayList<>();
        document(run(input)).get("captures").forEach(c -> paths.add(c.get("path").asString()));

        assertEquals(List.of("B.perf-capture.json", "a/b/c/deep.perf-capture.json", "z.perf-capture.json", "é.perf-capture.json"), paths);
    }

    @Test
    void givenASkippedEntryWithBackslashes_whenAnalyzed_thenItIsTheSameCandidateAsItsInventorySpellingAndAnUnreadableOneIsInvalid() throws Exception {
        InputFiles files = ModuleTestKit.files(
                ModuleTestKit.text("a/x.perf-capture.json", VALID),
                List.of(
                        new SkippedEntry("a\\x.perf-capture.json", "unreadable"),
                        new SkippedEntry("a/other.perf-capture.json", "symlink"),
                        new SkippedEntry("../out.perf-capture.json", "path_traversal"),
                        new SkippedEntry("a//y.perf-capture.json", "unreadable")),
                true);

        Outcome outcome = run(files);

        JsonNode captures = document(outcome).get("captures");
        assertEquals(2, document(outcome).get("capturesTotal").asInt());
        assertEquals("a/other.perf-capture.json", captures.get(0).get("path").asString());
        assertEquals("invalid", captures.get(0).get("state").asString());
        assertEquals("ok", captures.get(1).get("state").asString());
        assertEquals(List.of("performance_budget.capture_invalid"), codes(outcome));
        assertEquals("unreadable", outcome.findings().get(0).params().get("captureProblem"));
        assertEquals("", outcome.findings().get(0).params().get("capturePointer"));
    }

    // ---- invalid and empty captures -----------------------------------------------------------------------

    @Test
    void givenACaptureThatIsNotValid_whenAnalyzed_thenEveryProblemIsAHighFindingAtTheFileAndTheEntryIsInvalid() throws Exception {
        Outcome outcome = run(ModuleTestKit.text(
                "bad.perf-capture.json", "{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[0,2]],\"frames\":[[1,0]]}"));

        assertEquals(2, outcome.findings().size());
        for (RunFindingSink.Stored finding : outcome.findings()) {
            assertEquals("performance_budget.capture_invalid", finding.code());
            assertEquals(Severity.HIGH, finding.severity());
            assertEquals("bad.perf-capture.json", finding.path());
            assertNull(finding.line());
            assertNull(finding.excerpt());
        }
        JsonNode entry = document(outcome).get("captures").get(0);
        assertEquals("invalid", entry.get("state").asString());
        assertTrue(entry.get("capture").isNull());
        assertEquals(0, entry.get("scenes").size());
        assertEquals(30, document(outcome).get("thresholds").get("minFps").asInt());
    }

    @Test
    void givenASyntaxError_whenAnalyzed_thenTheFindingCarriesTheLine() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("bad.perf-capture.json", "{\n  \"format\": x\n}"));

        assertEquals(2, outcome.findings().get(0).line());
        assertEquals("syntax", outcome.findings().get(0).params().get("captureProblem"));
    }

    @Test
    void givenAValidCaptureWithNoFrame_whenAnalyzed_thenTheOneFindingIsCaptureEmptyAndTheStateIsEmpty() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("e.perf-capture.json", "{" + H + ",\"scenes\":[\"a\"],\"frames\":[]}"));

        assertEquals(1, outcome.findings().size());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("performance_budget.capture_empty", finding.code());
        assertEquals(Severity.MEDIUM, finding.severity());
        assertEquals(Map.of(), finding.params());
        assertEquals("empty", document(outcome).get("captures").get(0).get("state").asString());
    }

    @Test
    void givenFramesBeforeTheFirstMarker_whenAnalyzed_thenFramesWithoutSceneIsLowWithTheCount() throws Exception {
        Outcome outcome = run(ModuleTestKit.text(
                "u.perf-capture.json",
                "{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[5000,0]],\"frames\":[[0,10],[10,10],[5000,10]]}"));

        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("performance_budget.frames_without_scene", finding.code());
        assertEquals(Severity.LOW, finding.severity());
        assertEquals(Map.of("unscopedFrames", 2L), finding.params());
        assertEquals(2, document(outcome).get("captures").get(0).get("unscopedFrames").asInt());
    }

    @Test
    void givenMoreThanThreeScenesWithFrames_whenAnalyzed_thenThreeAreDescribedAndTheRestCounted() throws Exception {
        Outcome outcome = run(ModuleTestKit.text(
                "m.perf-capture.json",
                "{" + H + ",\"scenes\":[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\"],\"markers\":[[0,0],[10,1],[20,2],[30,3],[40,4]],"
                        + "\"frames\":[[0,5],[10,5],[20,5],[30,5],[40,5]]}"));

        JsonNode entry = document(outcome).get("captures").get(0);
        assertEquals(3, entry.get("scenes").size());
        assertEquals(2, entry.get("scenesOmitted").asInt());
        assertEquals("c", entry.get("scenes").get(2).get("id").asString());
    }

    // ---- six captures are judged ---------------------------------------------------------------------------

    private static Map<String, byte[]> sevenCaptures() {
        Map<String, byte[]> input = new LinkedHashMap<>();
        for (int i = 1; i <= 7; i++) {
            input.put("s" + i + ".perf-capture.json", VALID.getBytes(StandardCharsets.UTF_8));
        }
        return input;
    }

    @Test
    void givenSevenCaptures_whenAnalyzed_thenTheFirstSixAreJudgedAndTheSeventhIsCounted() throws Exception {
        Outcome outcome = run(sevenCaptures());

        assertEquals(1, outcome.findings().size());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("performance_budget.captures_not_analyzed", finding.code());
        assertEquals(Severity.MEDIUM, finding.severity());
        assertNull(finding.path());
        assertEquals(Map.of("maxCaptures", 6L, "capturesTotal", 7L), finding.params());
        assertEquals(7, document(outcome).get("capturesTotal").asInt());
        assertEquals(6, document(outcome).get("capturesAnalyzed").asInt());
    }

    @Test
    void givenExactlySixCaptures_whenAnalyzed_thenThereIsNoFinding() throws Exception {
        Map<String, byte[]> input = sevenCaptures();
        input.remove("s7.perf-capture.json");

        assertEquals(List.of(), run(input).findings());
    }

    // ---- a read that fails ------------------------------------------------------------------------------------

    private static class Flaky implements InputFiles {
        private final InputFiles inner;
        private final Map<String, Function<FileEntry, byte[]>> reads = new LinkedHashMap<>();
        private final Map<String, Long> sizes = new LinkedHashMap<>();

        Flaky(Map<String, byte[]> contents) {
            this.inner = ModuleTestKit.files(contents);
        }

        Flaky failing(String path, Function<FileEntry, byte[]> read) {
            reads.put(path, read);
            return this;
        }

        Flaky sized(String path, long size) {
            sizes.put(path, size);
            return this;
        }

        @Override
        public List<FileEntry> entries() {
            return inner.entries().stream()
                    .map(entry -> sizes.containsKey(entry.path()) ? new FileEntry(entry.path(), sizes.get(entry.path())) : entry)
                    .toList();
        }

        @Override
        public List<SkippedEntry> skippedEntries() {
            return List.of();
        }

        @Override
        public boolean skippedEntriesComplete() {
            return true;
        }

        @Override
        public Optional<FileEntry> find(String path) {
            return entries().stream().filter(entry -> entry.path().equals(path)).findFirst();
        }

        @Override
        public InputStream open(FileEntry entry) throws IOException {
            return inner.open(entry);
        }

        @Override
        public byte[] readUpTo(FileEntry entry, int maxBytes) throws IOException {
            if (reads.containsKey(entry.path())) {
                return reads.get(entry.path()).apply(entry);
            }
            return inner.readUpTo(entry, maxBytes);
        }
    }

    private static Map<String, byte[]> two() {
        return ModuleTestKit.text("a.perf-capture.json", VALID, "b.perf-capture.json", VALID);
    }

    private static void assertFirstUnreadableAndSecondJudged(Outcome outcome) {
        assertEquals(1, outcome.findings().size(), outcome.json());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("a.perf-capture.json", finding.path());
        assertEquals("unreadable", finding.params().get("captureProblem"));
        JsonNode captures = document(outcome).get("captures");
        assertEquals("invalid", captures.get(0).get("state").asString());
        assertEquals("ok", captures.get(1).get("state").asString());
    }

    @Test
    void givenReadsThatFailInEveryWay_whenAnalyzed_thenThatCaptureIsUnreadableAndTheNextIsJudged() throws Exception {
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.perf-capture.json", entry -> {
            throw new java.io.UncheckedIOException(new IOException("vanished"));
        })));
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.perf-capture.json", entry -> {
            throw new IllegalStateException("anything");
        })));
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.perf-capture.json", entry -> new byte[] {'{', '}'})));
        InputFiles checked = new Flaky(two()) {
            @Override
            public byte[] readUpTo(FileEntry entry, int maxBytes) throws IOException {
                if (entry.path().startsWith("a.")) {
                    throw new IOException("grew");
                }
                return super.readUpTo(entry, maxBytes);
            }
        };
        assertFirstUnreadableAndSecondJudged(run(checked));
    }

    @Test
    void givenAnInventorySizeOverTheLimit_whenAnalyzed_thenItIsTooLargeWithoutReadingTheFile() throws Exception {
        Flaky files = new Flaky(two())
                .sized("a.perf-capture.json", CaptureReader.MAX_BYTES + 1L)
                .failing("a.perf-capture.json", entry -> {
                    throw new AssertionError("a file over the limit must not be read");
                });

        assertEquals("too_large", run(files).findings().get(0).params().get("captureProblem"));
    }

    @Test
    void givenAReadThatReturnsMoreThanTheLimit_whenAnalyzed_thenItIsTooLarge() throws Exception {
        Flaky files = new Flaky(two())
                .sized("a.perf-capture.json", CaptureReader.MAX_BYTES)
                .failing("a.perf-capture.json", entry -> new byte[CaptureReader.MAX_BYTES + 1]);

        assertEquals("too_large", run(files).findings().get(0).params().get("captureProblem"));
    }

    @Test
    void givenARunThatWasAskedToStop_whenAnalyzed_thenTheModuleStopsWithTheInterruption() {
        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE,
                        ModuleTestKit.files(sample(SampleCaptures.complete())),
                        ModuleTestKit.genericEngine(),
                        () -> true,
                        ModuleTestKit.CLOCK));
    }

    @Test
    void givenAStopThatComesWhileAFileIsRead_whenTheReadFails_thenTheStopWinsOverUnreadable() {
        Flaky files = new Flaky(two()).failing("a.perf-capture.json", entry -> {
            throw new IllegalStateException("interrupted read");
        });
        AtomicInteger asked = new AtomicInteger();

        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE, files, ModuleTestKit.genericEngine(), () -> asked.incrementAndGet() > 1, ModuleTestKit.CLOCK));
    }

    // ---- the start-up check ---------------------------------------------------------------------------------------

    @Test
    void givenTheModule_whenItChecksItself_thenItIsReady() {
        assertEquals(ModuleHealth.READY, MODULE.selfCheck());
    }

    @Test
    void givenAReaderThatDoesNotReadTheConstantCapture_whenTheModuleChecksItself_thenItIsUnavailable() {
        assertFalse(PerformanceBudgetModule.check(bytes -> null).ready());
        assertFalse(PerformanceBudgetModule.check(bytes -> CaptureReader.read("[]".getBytes(StandardCharsets.UTF_8))).ready());
        String[] others = {
            "{" + H + ",\"scenes\":[\"a\"],\"frames\":[[0,20000],[20000,20000]]}",
            "{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[0,0],[20000,1]],\"frames\":[[0,20000]]}",
            "{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[0,0],[20000,1]],\"frames\":[[0,20000],[30000,20000]]}",
            "{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[0,0]],\"frames\":[[0,20000],[20000,20000]]}",
            "{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[0,1],[20000,1]],\"frames\":[[0,20000],[20000,20000]]}",
            "{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[5,0],[20000,1]],\"frames\":[[0,20000],[20000,20000]]}",
        };
        for (String other : others) {
            assertFalse(
                    PerformanceBudgetModule.check(bytes -> CaptureReader.read(other.getBytes(StandardCharsets.UTF_8))).ready(), other);
        }
    }
}
