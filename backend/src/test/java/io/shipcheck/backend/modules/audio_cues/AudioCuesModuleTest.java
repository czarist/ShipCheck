package io.shipcheck.backend.modules.audio_cues;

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
 * Audio Cues as the core runs it (docs/audio-cues.md, B20): the sample logs of 8.2, the logs that are not valid, the
 * discovery, the six-log limit, a read that fails, the start-up check and the result document.
 */
@Tag("unit")
class AudioCuesModuleTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AudioCuesModule MODULE = new AudioCuesModule();
    private static final String H = "\"format\":\"shipcheck.audio-cues\",\"formatVersion\":1";
    private static final String C = "\"cues\":[{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"v\"]}]";
    private static final String V = "\"visuals\":[\"v\"]";
    private static final String VALID = "{" + H + "," + C + "," + V + ",\"audioEvents\":[[1000,0,0]],\"visualEvents\":[[1000,0,0]]}";
    private static final String EMPTY = "{" + H + "," + C + "," + V + ",\"audioEvents\":[],\"visualEvents\":[]}";

    private static Map<String, byte[]> sample(byte[] bytes) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(SampleAudioLogs.NAME, bytes);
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
        try (InputStream in = AudioCuesModuleTest.class.getResourceAsStream("/golden/" + golden)) {
            assertTrue(in != null, "golden file " + golden);
            assertEquals(JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8)), document(outcome), outcome.documentJson());
        }
    }

    // ---- the samples -------------------------------------------------------------------------------------

    @Test
    void givenTheCompleteSample_whenAnalyzed_thenThereIsNoFindingAndTheDocumentIsTheFileLevelOne() throws Exception {
        Outcome outcome = run(sample(SampleAudioLogs.complete()));

        assertTrue(outcome.applied());
        ModuleTestKit.assertGolden("audio-cues-complete.json", outcome);
        assertDocument("audio-cues-complete.summary.json", outcome);
        assertEquals("audio_cues.summary/1", outcome.document().orElseThrow().schema());
    }

    @Test
    void givenTheBrokenSample_whenAnalyzed_thenTheLogIsValidAndTheCatalogueIsCounted() throws Exception {
        Outcome outcome = run(sample(SampleAudioLogs.broken()));

        ModuleTestKit.assertGolden("audio-cues-broken.json", outcome);
        assertDocument("audio-cues-broken.summary.json", outcome);
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenAnalyzed_thenTheWrapperIsInThePath() throws Exception {
        Map<String, byte[]> wrapped = new LinkedHashMap<>();
        wrapped.put("Dungeon-0.2/" + SampleAudioLogs.NAME, SampleAudioLogs.broken());
        wrapped.put("__MACOSX/Dungeon-0.2/._session.audio-cues.json", new byte[] {1, 2, 3});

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
        assertEquals("Dungeon-0.2/session.audio-cues.json", logs.get(0).get("path").asString());
    }

    @Test
    void givenTheSamples_whenAnalyzedAgain_thenTheResultIsIdenticalInAnyEnvironment() throws Exception {
        ModuleTestKit.assertDeterministic(MODULE, sample(SampleAudioLogs.broken()));
        ModuleTestKit.assertDeterministic(MODULE, sample(SampleAudioLogs.complete()));
    }

    @Test
    void givenLogsOfEveryKind_whenAnalyzed_thenEveryDeclaredCodeIsProduced() throws Exception {
        ModuleTestKit.assertEveryDeclaredCodeIsProduced(
                MODULE.descriptor(),
                List.of(
                        run(ModuleTestKit.text("a-bad.audio-cues.json", "{\n  \"format\": x\n}")),
                        run(ModuleTestKit.text("e.audio-cues.json", EMPTY)),
                        run(sevenLogs()),
                        run(sample(SampleAudioLogs.broken()))));
    }

    @Test
    void givenTheDescriptor_whenRead_thenItDeclaresTheEightCodes() {
        assertEquals(
                List.of(
                        "audio_cues.log_invalid",
                        "audio_cues.log_empty",
                        "audio_cues.logs_not_analyzed",
                        "audio_cues.cue_without_alternative",
                        "audio_cues.cue_never_covered",
                        "audio_cues.cue_sometimes_missed",
                        "audio_cues.cue_direction_lost",
                        "audio_cues.cue_not_exercised"),
                MODULE.descriptor().findingCodes().stream().map(code -> code.code()).toList());
        assertEquals("audio_cues", MODULE.descriptor().id());
        assertEquals("0.1.0", MODULE.descriptor().version());
        assertEquals("0.1", MODULE.descriptor().moduleApi());
    }

    // ---- applicability and discovery ----------------------------------------------------------------------

    @Test
    void givenAnInputWithNoLog_whenTheCoreAsks_thenTheModuleDoesNotApplyAndLeavesNothing() throws Exception {
        for (Map<String, byte[]> input : List.of(
                Map.<String, byte[]>of(),
                ModuleTestKit.text("readme.txt", "x", "shipcheck.manifest.json", "{}"),
                ModuleTestKit.text(
                        "Playtest.Audio-Cues.JSON", "x",
                        ".audio-cues.json", "x",
                        "a.audio-cues.json.txt", "x",
                        "__MACOSX/a.audio-cues.json", "x",
                        "Saved/._a.audio-cues.json", "x"))) {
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
                    ModuleTestKit.files(ModuleTestKit.text("a.audio-cues.json", VALID)),
                    ModuleTestKit.genericEngine(),
                    ModuleTestKit.neverCancelled(),
                    ModuleTestKit.CLOCK,
                    kind);
            assertFalse(outcome.applied(), kind.toString());
        }
    }

    @Test
    void givenLogsAtAnyDepth_whenAnalyzed_thenTheyAreJudgedInOrdinalOrderOfThePath() throws Exception {
        Map<String, byte[]> input = ModuleTestKit.text(
                "z.audio-cues.json", VALID,
                "a/b/c/deep.audio-cues.json", VALID,
                "B.audio-cues.json", VALID,
                "é.audio-cues.json", VALID);

        List<String> paths = new java.util.ArrayList<>();
        document(run(input)).get("logs").forEach(c -> paths.add(c.get("path").asString()));

        assertEquals(List.of("B.audio-cues.json", "a/b/c/deep.audio-cues.json", "z.audio-cues.json", "é.audio-cues.json"), paths);
    }

    @Test
    void givenASkippedEntryWithBackslashes_whenAnalyzed_thenItIsTheSameCandidateAsItsInventorySpellingAndAnUnreadableOneIsInvalid()
            throws Exception {
        InputFiles files = ModuleTestKit.files(
                ModuleTestKit.text("a/x.audio-cues.json", VALID),
                List.of(
                        new SkippedEntry("a\\x.audio-cues.json", "unreadable"),
                        new SkippedEntry("a/other.audio-cues.json", "symlink"),
                        new SkippedEntry("../out.audio-cues.json", "path_traversal"),
                        new SkippedEntry("a//y.audio-cues.json", "unreadable")),
                true);

        Outcome outcome = run(files);

        JsonNode logs = document(outcome).get("logs");
        assertEquals(2, document(outcome).get("logsTotal").asInt());
        assertEquals("a/other.audio-cues.json", logs.get(0).get("path").asString());
        assertEquals("invalid", logs.get(0).get("state").asString());
        assertEquals("ok", logs.get(1).get("state").asString());
        assertEquals(List.of("audio_cues.log_invalid"), codes(outcome));
        assertEquals("unreadable", outcome.findings().get(0).params().get("logProblem"));
        assertEquals("", outcome.findings().get(0).params().get("logPointer"));
    }

    // ---- invalid and empty logs ----------------------------------------------------------------------------

    @Test
    void givenALogThatIsNotValid_whenAnalyzed_thenEveryProblemIsAHighFindingAtTheFileAndTheEntryIsInvalid() throws Exception {
        Outcome outcome = run(ModuleTestKit.text(
                "bad.audio-cues.json",
                "{" + H + "," + C + ",\"visuals\":[\"v\"],\"audioEvents\":[[5,3,0]],\"visualEvents\":[[1,0,9]]}"));

        assertEquals(2, outcome.findings().size(), outcome.json());
        for (RunFindingSink.Stored finding : outcome.findings()) {
            assertEquals("audio_cues.log_invalid", finding.code());
            assertEquals(Severity.HIGH, finding.severity());
            assertEquals("bad.audio-cues.json", finding.path());
            assertNull(finding.excerpt());
        }
        JsonNode entry = document(outcome).get("logs").get(0);
        assertEquals("invalid", entry.get("state").asString());
        assertTrue(entry.get("log").isNull());
        assertEquals(0, entry.get("cues").size());
        assertEquals(200, document(outcome).get("thresholds").get("windowMs").asInt());
    }

    @Test
    void givenASyntaxError_whenAnalyzed_thenTheFindingCarriesTheLine() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("bad.audio-cues.json", "{\n  \"format\": x\n}"));

        assertEquals(2, outcome.findings().get(0).line());
        assertEquals("syntax", outcome.findings().get(0).params().get("logProblem"));
    }

    @Test
    void givenAValidLogWithNoAudioEvent_whenAnalyzed_thenTheOneFindingIsLogEmptyAndTheStateIsEmpty() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("e.audio-cues.json", EMPTY));

        assertEquals(1, outcome.findings().size());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("audio_cues.log_empty", finding.code());
        assertEquals(Severity.MEDIUM, finding.severity());
        assertEquals(Map.of(), finding.params());
        assertNull(finding.line());
        assertEquals("empty", document(outcome).get("logs").get(0).get("state").asString());
    }

    // ---- six logs are judged ---------------------------------------------------------------------------------

    private static Map<String, byte[]> sevenLogs() {
        Map<String, byte[]> input = new LinkedHashMap<>();
        for (int i = 1; i <= 7; i++) {
            input.put("s" + i + ".audio-cues.json", VALID.getBytes(StandardCharsets.UTF_8));
        }
        return input;
    }

    @Test
    void givenSevenLogs_whenAnalyzed_thenTheFirstSixAreJudgedAndTheSeventhIsCounted() throws Exception {
        Outcome outcome = run(sevenLogs());

        assertEquals(1, outcome.findings().size());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("audio_cues.logs_not_analyzed", finding.code());
        assertEquals(Severity.MEDIUM, finding.severity());
        assertNull(finding.path());
        assertEquals(Map.of("maxLogs", 6L, "logsTotal", 7L), finding.params());
        assertEquals(7, document(outcome).get("logsTotal").asInt());
        assertEquals(6, document(outcome).get("logsAnalyzed").asInt());
    }

    @Test
    void givenExactlySixLogs_whenAnalyzed_thenThereIsNoFinding() throws Exception {
        Map<String, byte[]> input = sevenLogs();
        input.remove("s7.audio-cues.json");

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
        return ModuleTestKit.text("a.audio-cues.json", VALID, "b.audio-cues.json", VALID);
    }

    private static void assertFirstUnreadableAndSecondJudged(Outcome outcome) {
        assertEquals(1, outcome.findings().size(), outcome.json());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("a.audio-cues.json", finding.path());
        assertEquals("unreadable", finding.params().get("logProblem"));
        JsonNode logs = document(outcome).get("logs");
        assertEquals("invalid", logs.get(0).get("state").asString());
        assertEquals("ok", logs.get(1).get("state").asString());
    }

    @Test
    void givenReadsThatFailInEveryWay_whenAnalyzed_thenThatLogIsUnreadableAndTheNextIsJudged() throws Exception {
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.audio-cues.json", entry -> {
            throw new java.io.UncheckedIOException(new IOException("vanished"));
        })));
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.audio-cues.json", entry -> {
            throw new IllegalStateException("anything");
        })));
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.audio-cues.json", entry -> new byte[] {'{', '}'})));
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
                .sized("a.audio-cues.json", LogReader.MAX_BYTES + 1L)
                .failing("a.audio-cues.json", entry -> {
                    throw new AssertionError("a file over the limit must not be read");
                });

        assertEquals("too_large", run(files).findings().get(0).params().get("logProblem"));
    }

    @Test
    void givenAReadThatReturnsMoreThanTheLimit_whenAnalyzed_thenItIsTooLarge() throws Exception {
        Flaky files = new Flaky(two())
                .sized("a.audio-cues.json", LogReader.MAX_BYTES)
                .failing("a.audio-cues.json", entry -> new byte[LogReader.MAX_BYTES + 1]);

        assertEquals("too_large", run(files).findings().get(0).params().get("logProblem"));
    }

    @Test
    void givenARunThatWasAskedToStop_whenAnalyzed_thenTheModuleStopsWithTheInterruption() {
        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE,
                        ModuleTestKit.files(sample(SampleAudioLogs.complete())),
                        ModuleTestKit.genericEngine(),
                        () -> true,
                        ModuleTestKit.CLOCK));
    }

    @Test
    void givenAStopThatComesWhileAFileIsRead_whenTheReadFails_thenTheStopWinsOverUnreadable() {
        Flaky files = new Flaky(two()).failing("a.audio-cues.json", entry -> {
            throw new IllegalStateException("interrupted read");
        });
        AtomicInteger asked = new AtomicInteger();

        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE, files, ModuleTestKit.genericEngine(), () -> asked.incrementAndGet() > 1, ModuleTestKit.CLOCK));
    }

    // ---- the start-up check ---------------------------------------------------------------------------------------

    private static String doc(String audio, String visual) {
        return "{" + H + ",\"cues\":[{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"v\"],\"directional\":true}],"
                + V + ",\"audioEvents\":" + audio + ",\"visualEvents\":" + visual + "}";
    }

    @Test
    void givenTheModule_whenItChecksItself_thenItIsReady() {
        assertEquals(ModuleHealth.READY, MODULE.selfCheck());
    }

    @Test
    void givenAReaderThatDoesNotReadTheConstantLog_whenTheModuleChecksItself_thenItIsUnavailable() {
        assertFalse(AudioCuesModule.check(bytes -> null).ready());
        assertFalse(AudioCuesModule.check(bytes -> LogReader.read("[]".getBytes(StandardCharsets.UTF_8))).ready());
        String[] others = {
            doc("[[5000000,0,1],[5000001,0,1]]", "[[5200000,0,2]]"),
            doc("[[5000000,0,1]]", "[]"),
            doc("[[5000000,0,1]]", "[[5200000,0,2],[5300000,0,2]]"),
            doc("[[4000000,0,1]]", "[[5200000,0,2]]"),
            doc("[[5000000,0,1]]", "[[5100000,0,2]]"),
            doc("[[5000000,0,1]]", "[[5199999,0,2]]"),
            doc("[[5000000,0,1]]", "[[5200000,0,5]]"),
        };
        for (String other : others) {
            assertFalse(AudioCuesModule.check(bytes -> LogReader.read(other.getBytes(StandardCharsets.UTF_8))).ready(), other);
        }
        assertFalse(AudioCuesModule.check(LogReader::read, new Thresholds(199, 0)).ready(), "a window under the constant offset");
        assertEquals(ModuleHealth.READY, AudioCuesModule.check(LogReader::read, new Thresholds(200, 0)));
    }

    @Test
    void givenModuleThresholds_whenAnalyzed_thenTheRulesAndTheDocumentUseThem() throws Exception {
        AudioCuesModule strict = new AudioCuesModule(new Thresholds(100, 0));
        AudioCuesModule lax = new AudioCuesModule(new Thresholds(5000, 500));
        Map<String, byte[]> input = sample(SampleAudioLogs.broken());

        Outcome strictOutcome = ModuleTestKit.run(strict, input);
        Outcome laxOutcome = ModuleTestKit.run(lax, input);

        assertEquals(100, JSON.readTree(strictOutcome.documentJson()).get("thresholds").get("windowMs").asInt());
        assertEquals(5000, JSON.readTree(laxOutcome.documentJson()).get("thresholds").get("windowMs").asInt());
        assertEquals(List.of("audio_cues.cue_never_covered", "audio_cues.cue_not_exercised", "audio_cues.cue_without_alternative"),
                laxOutcome.findings().stream().map(RunFindingSink.Stored::code).sorted().toList());
    }
}
