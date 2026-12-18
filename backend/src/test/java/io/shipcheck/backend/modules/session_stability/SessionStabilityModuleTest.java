package io.shipcheck.backend.modules.session_stability;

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Session Stability as the core runs it (docs/session-stability.md, B29): the sample sessions of 8.2, the files that are not
 * valid, the discovery, the three-file limit, a read that fails, the start-up check and the result document.
 */
@Tag("unit")
class SessionStabilityModuleTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final SessionStabilityModule MODULE = new SessionStabilityModule();
    private static final String H = "\"format\":\"shipcheck.session-stability\",\"formatVersion\":1";
    private static final String VALID =
            "{" + H + ",\"resources\":[{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[[0,1],[1000,2]]}]}";
    private static final String EMPTY = "{" + H + ",\"resources\":[{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[]}]}";

    private static Map<String, byte[]> sample(byte[] bytes) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(SampleSessions.NAME, bytes);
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
        try (InputStream in = SessionStabilityModuleTest.class.getResourceAsStream("/golden/" + golden)) {
            assertTrue(in != null, "golden file " + golden);
            assertEquals(JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8)), document(outcome), outcome.documentJson());
        }
    }

    // ---- the samples -------------------------------------------------------------------------------------

    @Test
    void givenTheCompleteSample_whenAnalyzed_thenThereIsNoFindingAndTheDocumentIsTheGoldenOne() throws Exception {
        Outcome outcome = run(sample(SampleSessions.complete()));

        assertTrue(outcome.applied());
        ModuleTestKit.assertGolden("session-stability-complete.json", outcome);
        assertDocument("session-stability-complete.summary.json", outcome);
        assertEquals("session_stability.summary/1", outcome.document().orElseThrow().schema());
    }

    @Test
    void givenTheBrokenSample_whenAnalyzed_thenTheStructureHasNoFindingAndTheDocumentIsTheGoldenOne() throws Exception {
        Outcome outcome = run(sample(SampleSessions.broken()));

        ModuleTestKit.assertGolden("session-stability-broken.json", outcome);
        assertDocument("session-stability-broken.summary.json", outcome);
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenAnalyzed_thenTheWrapperIsInThePath() throws Exception {
        Map<String, byte[]> wrapped = new LinkedHashMap<>();
        wrapped.put("Soak-0.3/" + SampleSessions.NAME, SampleSessions.broken());
        wrapped.put("__MACOSX/Soak-0.3/._soak.session-stability.json", new byte[] {1, 2, 3});

        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(wrapped),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.ZIP);

        assertTrue(outcome.applied());
        JsonNode logs = document(outcome).get("logs");
        assertEquals(1, logs.size());
        assertEquals("Soak-0.3/soak.session-stability.json", logs.get(0).get("path").asString());
    }

    @Test
    void givenTheSamples_whenAnalyzedAgain_thenTheResultIsIdenticalInAnyEnvironment() throws Exception {
        ModuleTestKit.assertDeterministic(MODULE, sample(SampleSessions.broken()));
        ModuleTestKit.assertDeterministic(MODULE, sample(SampleSessions.complete()));
    }

    @Test
    void givenFilesOfEveryKind_whenAnalyzed_thenEveryDeclaredCodeIsProduced() throws Exception {
        ModuleTestKit.assertEveryDeclaredCodeIsProduced(
                MODULE.descriptor(),
                List.of(
                        run(ModuleTestKit.text("a-bad.session-stability.json", "{\n  \"format\": x\n}")),
                        run(ModuleTestKit.text("e.session-stability.json", EMPTY)),
                        run(fourFiles()),
                        run(sample(SampleSessions.broken()))));
    }

    @Test
    void givenTheDescriptor_whenRead_thenItDeclaresTheThreeCodesOfTheFirstStep() {
        assertEquals(
                List.of("session_stability.log_invalid", "session_stability.log_empty", "session_stability.logs_not_analyzed"),
                MODULE.descriptor().findingCodes().stream().map(code -> code.code()).toList());
        assertEquals("session_stability", MODULE.descriptor().id());
        assertEquals("0.1.0", MODULE.descriptor().version());
        assertEquals("0.1", MODULE.descriptor().moduleApi());
        assertEquals(
                SessionProblem.wireValues(), MODULE.descriptor().findingCodes().get(0).params().get(0).values().stream().toList());
        assertEquals(16, SessionProblem.wireValues().size());
        assertFalse(SessionProblem.wireValues().contains("invalid_reference"));
        assertEquals("time_order", SessionProblem.wireValues().get(12));
    }

    // ---- applicability and discovery ----------------------------------------------------------------------

    @Test
    void givenAnInputWithNoFile_whenTheCoreAsks_thenTheModuleDoesNotApplyAndLeavesNothing() throws Exception {
        for (Map<String, byte[]> input : List.of(
                Map.<String, byte[]>of(),
                ModuleTestKit.text("readme.txt", "x", "shipcheck.manifest.json", "{}"),
                ModuleTestKit.text(
                        "Soak.Session-Stability.JSON", "x",
                        ".session-stability.json", "x",
                        "a.session-stability.json.txt", "x",
                        "__MACOSX/a.session-stability.json", "x",
                        "Saved/._a.session-stability.json", "x"))) {
            Outcome outcome = run(input);

            assertFalse(outcome.applied(), input.keySet().toString());
            assertEquals(List.of(), outcome.findings());
            assertTrue(outcome.document().isEmpty());
        }
    }

    @Test
    void givenAnInputOfAnotherKind_whenTheCoreAsks_thenTheModuleDoesNotApply() throws Exception {
        for (InputKind kind : InputKind.values()) {
            if (kind == InputKind.FOLDER || kind == InputKind.ZIP) {
                continue;
            }
            Outcome outcome = ModuleTestKit.run(
                    MODULE,
                    ModuleTestKit.files(ModuleTestKit.text("a.session-stability.json", VALID)),
                    ModuleTestKit.genericEngine(),
                    ModuleTestKit.neverCancelled(),
                    ModuleTestKit.CLOCK,
                    kind);
            assertFalse(outcome.applied(), kind.toString());
        }
    }

    @Test
    void givenFilesAtAnyDepth_whenAnalyzed_thenTheyAreJudgedInOrdinalOrderOfThePath() throws Exception {
        Map<String, byte[]> input = ModuleTestKit.text(
                "z.session-stability.json", VALID,
                "a/b/c/deep.session-stability.json", VALID,
                "B.session-stability.json", VALID);

        List<String> paths = new ArrayList<>();
        document(run(input)).get("logs").forEach(c -> paths.add(c.get("path").asString()));

        assertEquals(List.of("B.session-stability.json", "a/b/c/deep.session-stability.json", "z.session-stability.json"), paths);
    }

    @Test
    void givenASkippedEntryWithBackslashes_whenAnalyzed_thenItIsTheSameCandidateAsItsInventorySpellingAndAnUnreadableOneIsInvalid()
            throws Exception {
        InputFiles files = ModuleTestKit.files(
                ModuleTestKit.text("a/x.session-stability.json", VALID),
                List.of(
                        new SkippedEntry("a\\x.session-stability.json", "unreadable"),
                        new SkippedEntry("a/other.session-stability.json", "symlink"),
                        new SkippedEntry("../out.session-stability.json", "path_traversal"),
                        new SkippedEntry("a//y.session-stability.json", "unreadable")),
                true);

        Outcome outcome = run(files);

        JsonNode logs = document(outcome).get("logs");
        assertEquals(2, document(outcome).get("logsTotal").asInt());
        assertEquals("a/other.session-stability.json", logs.get(0).get("path").asString());
        assertEquals("invalid", logs.get(0).get("state").asString());
        assertEquals("ok", logs.get(1).get("state").asString());
        assertEquals(List.of("session_stability.log_invalid"), codes(outcome));
        assertEquals("unreadable", outcome.findings().get(0).params().get("sessionProblem"));
        assertEquals("", outcome.findings().get(0).params().get("sessionPointer"));
    }

    // ---- invalid and empty files --------------------------------------------------------------------------------

    @Test
    void givenAFileThatIsNotValid_whenAnalyzed_thenEveryProblemIsAHighFindingAtTheFileAndTheEntryIsInvalid() throws Exception {
        Outcome outcome = run(ModuleTestKit.text(
                "bad.session-stability.json",
                "{" + H + ",\"resources\":[{\"id\":\"Mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[[5,1],[5,2]]}]}"));

        assertEquals(2, outcome.findings().size(), outcome.json());
        for (RunFindingSink.Stored finding : outcome.findings()) {
            assertEquals("session_stability.log_invalid", finding.code());
            assertEquals(Severity.HIGH, finding.severity());
            assertEquals("bad.session-stability.json", finding.path());
            assertNull(finding.excerpt());
        }
        assertEquals(
                List.of("invalid_value", "time_order"),
                outcome.findings().stream().map(f -> String.valueOf(f.params().get("sessionProblem"))).sorted().toList());
        assertEquals(
                List.of("/resources/0/id", "/resources/0/samples/1/0"),
                outcome.findings().stream().map(f -> String.valueOf(f.params().get("sessionPointer"))).sorted().toList());
        JsonNode entry = document(outcome).get("logs").get(0);
        assertEquals("invalid", entry.get("state").asString());
        assertTrue(entry.get("session").isNull());
        assertEquals(0, entry.get("declaredResources").asInt());
        assertEquals(0, entry.get("samples").asInt());
        assertEquals(0, entry.get("durationMs").asInt());
        assertEquals(0, entry.get("warmupMs").asInt());
        assertEquals(0, entry.get("resources").size());
        assertEquals(0, entry.get("resourcesOmitted").asInt());
        assertTrue(document(outcome).get("thresholds").isNull());
    }

    @Test
    void givenASyntaxError_whenAnalyzed_thenTheFindingCarriesTheLine() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("bad.session-stability.json", "{\n  \"format\": x\n}"));

        assertEquals(2, outcome.findings().get(0).line());
        assertEquals("syntax", outcome.findings().get(0).params().get("sessionProblem"));
    }

    @Test
    void givenAValidFileWithNoSampleAtAll_whenAnalyzed_thenTheOneFindingIsLogEmptyAndTheStateIsEmpty() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("e.session-stability.json", EMPTY));

        assertEquals(1, outcome.findings().size());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("session_stability.log_empty", finding.code());
        assertEquals(Severity.MEDIUM, finding.severity());
        assertEquals(Map.of(), finding.params());
        assertNull(finding.line());
        JsonNode entry = document(outcome).get("logs").get(0);
        assertEquals("empty", entry.get("state").asString());
        assertEquals(1, entry.get("declaredResources").asInt());
        assertEquals(0, entry.get("samples").asInt());
        assertEquals(0, entry.get("durationMs").asInt());
        assertEquals(300000, entry.get("warmupMs").asInt());
        assertEquals(0, entry.get("resources").size());
        assertEquals(0, entry.get("resourcesOmitted").asInt());
        assertTrue(entry.get("session").get("name").isNull());
    }

    @Test
    void givenAFileInWhichOneResourceIsEmptyAndAnotherHasSamples_whenAnalyzed_thenItIsOkAndTheEmptyResourceIsDescribedWithZeros()
            throws Exception {
        Outcome outcome = run(ModuleTestKit.text(
                "a.session-stability.json",
                "{" + H + ",\"resources\":[{\"id\":\"a\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[]},"
                        + "{\"id\":\"b\",\"kind\":\"other\",\"unit\":\"count\",\"samples\":[[10,1]]}]}"));

        assertEquals(List.of(), codes(outcome));
        JsonNode entry = document(outcome).get("logs").get(0);
        assertEquals("ok", entry.get("state").asString());
        JsonNode empty = entry.get("resources").get(0);
        assertEquals(0, empty.get("samples").asInt());
        assertEquals(0, empty.get("windowSamples").asInt());
        assertEquals(0, empty.get("analyzedMs").asInt());
        assertEquals(0, empty.get("binsFilled").asInt());
        assertEquals(0, entry.get("durationMs").asInt());
        assertEquals("other", entry.get("resources").get(1).get("kind").asString());
    }

    @Test
    void givenAnOkFile_whenAnalyzed_thenTheMembersOfTheRulesAreNullAndThresholdsAreNull() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("a.session-stability.json", VALID));
        JsonNode resource = document(outcome).get("logs").get(0).get("resources").get(0);

        for (String member : List.of(
                "maxGrowthPerMinute", "trend", "startLevel", "endLevel", "peakLevel", "ratePerMinute", "tailRatePerMinute", "stepSize",
                "stepMs", "series")) {
            assertTrue(resource.get(member).isNull(), member);
        }
        assertTrue(document(outcome).get("thresholds").isNull());
        assertEquals("mem", resource.get("id").asString());
        assertEquals("bytes", resource.get("unit").asString());
        assertEquals(2, resource.get("samples").asInt());
        assertEquals(1000, document(outcome).get("logs").get(0).get("durationMs").asInt());
    }

    @Test
    void givenMoreResourcesThanAreDescribed_whenAnalyzed_thenTwelveAreListedInTheOrderOfTheFileAndTheRestIsCounted() throws Exception {
        String resources = IntStream.range(0, 16)
                .mapToObj(n -> "{\"id\":\"r" + n + "\",\"kind\":\"handles\",\"unit\":\"count\",\"samples\":[[" + n + ",1]]}")
                .collect(Collectors.joining(","));

        JsonNode entry = document(run(ModuleTestKit.text("a.session-stability.json", "{" + H + ",\"resources\":[" + resources + "]}")))
                .get("logs").get(0);

        assertEquals(16, entry.get("declaredResources").asInt());
        assertEquals(12, entry.get("resources").size());
        assertEquals("r0", entry.get("resources").get(0).get("id").asString());
        assertEquals("r11", entry.get("resources").get(11).get("id").asString());
        assertEquals(4, entry.get("resourcesOmitted").asInt());
    }

    // ---- three files are judged ----------------------------------------------------------------------------------

    private static Map<String, byte[]> fourFiles() {
        Map<String, byte[]> input = new LinkedHashMap<>();
        for (int i = 1; i <= 4; i++) {
            input.put("s" + i + ".session-stability.json", VALID.getBytes(StandardCharsets.UTF_8));
        }
        return input;
    }

    @Test
    void givenFourFiles_whenAnalyzed_thenTheFirstThreeAreJudgedAndTheFourthIsCounted() throws Exception {
        Outcome outcome = run(fourFiles());

        assertEquals(1, outcome.findings().size());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("session_stability.logs_not_analyzed", finding.code());
        assertEquals(Severity.MEDIUM, finding.severity());
        assertNull(finding.path());
        assertEquals(Map.of("maxSessionLogs", 3L, "sessionLogsTotal", 4L), finding.params());
        assertEquals(4, document(outcome).get("logsTotal").asInt());
        assertEquals(3, document(outcome).get("logsAnalyzed").asInt());
        assertEquals(3, document(outcome).get("logs").size());
    }

    @Test
    void givenExactlyThreeFiles_whenAnalyzed_thenThereIsNoFinding() throws Exception {
        Map<String, byte[]> input = fourFiles();
        input.remove("s4.session-stability.json");

        assertEquals(List.of(), run(input).findings());
    }

    // ---- a read that fails ---------------------------------------------------------------------------------------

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
        return ModuleTestKit.text("a.session-stability.json", VALID, "b.session-stability.json", VALID);
    }

    private static void assertFirstUnreadableAndSecondJudged(Outcome outcome) {
        assertEquals(1, outcome.findings().size(), outcome.json());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("a.session-stability.json", finding.path());
        assertEquals("unreadable", finding.params().get("sessionProblem"));
        JsonNode logs = document(outcome).get("logs");
        assertEquals("invalid", logs.get(0).get("state").asString());
        assertEquals("ok", logs.get(1).get("state").asString());
    }

    @Test
    void givenReadsThatFailInEveryWay_whenAnalyzed_thenThatFileIsUnreadableAndTheNextIsJudged() throws Exception {
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.session-stability.json", entry -> {
            throw new java.io.UncheckedIOException(new IOException("vanished"));
        })));
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.session-stability.json", entry -> {
            throw new IllegalStateException("anything");
        })));
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.session-stability.json", entry -> new byte[] {'{', '}'})));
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
                .sized("a.session-stability.json", SessionReader.MAX_BYTES + 1L)
                .failing("a.session-stability.json", entry -> {
                    throw new AssertionError("a file over the limit must not be read");
                });

        assertEquals("too_large", run(files).findings().get(0).params().get("sessionProblem"));
    }

    @Test
    void givenAReadThatReturnsMoreThanTheLimit_whenAnalyzed_thenItIsTooLarge() throws Exception {
        Flaky files = new Flaky(two())
                .sized("a.session-stability.json", SessionReader.MAX_BYTES)
                .failing("a.session-stability.json", entry -> new byte[SessionReader.MAX_BYTES + 1]);

        assertEquals("too_large", run(files).findings().get(0).params().get("sessionProblem"));
    }

    @Test
    void givenARunThatWasAskedToStop_whenAnalyzed_thenTheModuleStopsWithTheInterruption() {
        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE,
                        ModuleTestKit.files(sample(SampleSessions.complete())),
                        ModuleTestKit.genericEngine(),
                        () -> true,
                        ModuleTestKit.CLOCK));
    }

    @Test
    void givenAStopThatComesWhileAFileIsRead_whenTheReadFails_thenTheStopWinsOverUnreadable() {
        Flaky files = new Flaky(two()).failing("a.session-stability.json", entry -> {
            throw new IllegalStateException("interrupted read");
        });
        AtomicInteger asked = new AtomicInteger();

        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE, files, ModuleTestKit.genericEngine(), () -> asked.incrementAndGet() > 1, ModuleTestKit.CLOCK));
    }

    // ---- the start-up check -----------------------------------------------------------------------------------------

    private static final String SELF = new String(selfDocument(), StandardCharsets.UTF_8);

    /** The constant of the start-up check, taken from the module by running it with a reader that keeps the bytes. */
    private static byte[] selfDocument() {
        byte[][] kept = new byte[1][];
        SessionStabilityModule.check(bytes -> {
            kept[0] = bytes;
            return null;
        });
        return kept[0];
    }

    private static boolean readyWith(String document) {
        return SessionStabilityModule.check(bytes -> SessionReader.read(document.getBytes(StandardCharsets.UTF_8))).ready();
    }

    @Test
    void givenTheModule_whenItChecksItself_thenItIsReady() {
        assertEquals(ModuleHealth.READY, MODULE.selfCheck());
        assertTrue(readyWith(SELF));
    }

    @Test
    void givenAReaderThatDoesNotReadTheConstantFile_whenTheModuleChecksItself_thenItIsUnavailable() {
        assertFalse(SessionStabilityModule.check(bytes -> null).ready());
        assertFalse(SessionStabilityModule.check(bytes -> SessionReader.read("[]".getBytes(StandardCharsets.UTF_8))).ready());
        String[] others = {
            SELF.replace("\"warmupMs\":1000", "\"warmupMs\":2000"), // another warm-up
            SELF.replace("[8000,11]", "[9000,11]"), // another duration for the first resource, so another time
            SELF.replace("[5500,9]", "[5500,10]"), // another value
            SELF.replace("\"maxGrowthPerMinute\":3", "\"maxGrowthPerMinute\":4"), // another declared limit
            SELF.replace("\"kind\":\"memory\"", "\"kind\":\"other\""), // another kind
            SELF.replace("\"unit\":\"bytes\"", "\"unit\":\"count\",\"x-n\":1").replace("\"kind\":\"memory\"", "\"kind\":\"other\""), // another unit
            SELF.replace("[5500,9]", "[6000,9]"), // a second sample inside the window of the first resource
            SELF.replace("[5200,4]", "[4000,4]"), // another origin
            SELF.replace("[5200,4],", ""), // another number of samples
        };
        for (String other : others) {
            assertFalse(readyWith(other), other);
        }
    }
}
