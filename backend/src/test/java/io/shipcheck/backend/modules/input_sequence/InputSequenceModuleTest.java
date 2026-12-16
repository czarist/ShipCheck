package io.shipcheck.backend.modules.input_sequence;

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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Input Sequence as the core runs it (docs/input-sequence.md, B10): the sample recordings of section 8, the recordings
 * that are not valid, the discovery, the six-recording limit, a read that fails and the result document, with the findings
 * and the statistics of the rules of B11 on the samples. Each rule at the edge of its threshold is in {@code RulesTest}.
 */
@Tag("unit")
class InputSequenceModuleTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final InputSequenceModule MODULE = new InputSequenceModule();

    private static final String H = "\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1";
    private static final String D = "\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\",\"controls\":"
            + "[{\"name\":\"left_x\",\"type\":\"axis\"},{\"name\":\"a\",\"type\":\"button\"}]}]";

    private static Map<String, byte[]> complete() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(SampleRecordings.COMPLETE_NAME, SampleRecordings.session(SampleRecordings.COMPLETE));
        return files;
    }

    private static Map<String, byte[]> broken() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(SampleRecordings.A_NAME, SampleRecordings.session(SampleRecordings.A));
        files.put(SampleRecordings.B_NAME, SampleRecordings.session(SampleRecordings.B));
        return files;
    }

    private static Outcome run(Map<String, byte[]> contents) throws InterruptedException {
        return ModuleTestKit.run(MODULE, contents);
    }

    private static Map<String, byte[]> one(String path, String document) {
        return ModuleTestKit.text(path, document);
    }

    private static JsonNode document(Outcome outcome) {
        return JSON.readTree(outcome.documentJson());
    }

    private static List<String> codes(Outcome outcome) {
        return outcome.findings().stream().map(RunFindingSink.Stored::code).toList();
    }

    private static void assertDocument(String golden, Outcome outcome) throws IOException {
        try (InputStream in = InputSequenceModuleTest.class.getResourceAsStream("/golden/" + golden)) {
            assertTrue(in != null, "golden file " + golden);
            assertEquals(JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8)), document(outcome), outcome.documentJson());
        }
    }

    // ---- the sample recordings ----------------------------------------------------------------------

    @Test
    void givenTheCompleteSample_whenAnalyzed_thenThereIsNoFindingAndTheDocumentIsTheOneOfSection83() throws Exception {
        Outcome outcome = run(complete());

        assertTrue(outcome.applied());
        // the golden file is the JSON of docs/input-sequence.md 8.3, written from the contract text and not from the code
        ModuleTestKit.assertGolden("input-sequence-complete.json", outcome);
        assertDocument("input-sequence-complete.summary.json", outcome);
        assertEquals("input_sequence.summary/1", outcome.document().orElseThrow().schema());
    }

    @Test
    void givenTheBrokenSample_whenAnalyzed_thenTheFindingsAreTheEightOfSection84() throws Exception {
        Outcome outcome = run(broken());

        // the golden file is the list of docs/input-sequence.md 8.4, with the exact params and the canonical order
        ModuleTestKit.assertGolden("input-sequence-broken.json", outcome);
        assertDocument("input-sequence-broken.summary.json", outcome);
        assertEquals(8, outcome.findings().size());
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenAnalyzed_thenTheWrapperIsInEveryPath() throws Exception {
        Map<String, byte[]> wrapped = new LinkedHashMap<>();
        broken().forEach((path, bytes) -> wrapped.put("Racer-0.2/" + path, bytes));
        wrapped.put("__MACOSX/Racer-0.2/._session-a.input-sequence.json", new byte[] {1, 2, 3});

        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(wrapped),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.ZIP);

        assertTrue(outcome.applied());
        assertEquals(8, outcome.findings().size());
        for (RunFindingSink.Stored finding : outcome.findings()) {
            assertTrue(finding.path().startsWith("Racer-0.2/session-"), finding.path());
        }
        assertEquals("Racer-0.2/session-a.input-sequence.json", outcome.findings().get(0).path());
        assertEquals("Racer-0.2/session-b.input-sequence.json", outcome.findings().get(7).path());
        JsonNode sequences = document(outcome).get("sequences");
        assertEquals(2, sequences.size());
        assertEquals("Racer-0.2/session-a.input-sequence.json", sequences.get(0).get("path").asString());
        assertEquals("Racer-0.2/session-b.input-sequence.json", sequences.get(1).get("path").asString());
    }

    @Test
    void givenTheSampleRecordings_whenAnalyzedAgain_thenTheResultIsIdenticalInAnyEnvironment() throws Exception {
        ModuleTestKit.assertDeterministic(MODULE, broken());
        ModuleTestKit.assertDeterministic(MODULE, complete());
    }

    @Test
    void givenEveryCodeTheModuleDeclares_whenTheTestsRun_thenTheTenCodesOfTheContractAreDeclared() {
        assertEquals(
                List.of(
                        "input_sequence.sequence_invalid",
                        "input_sequence.sequence_empty",
                        "input_sequence.sequences_not_analyzed",
                        "input_sequence.dead_zone_large",
                        "input_sequence.dead_zone_small",
                        "input_sequence.axes_dead_zone_mismatch",
                        "input_sequence.axis_asymmetric",
                        "input_sequence.axes_range_mismatch",
                        "input_sequence.response_slow",
                        "input_sequence.input_ignored"),
                MODULE.descriptor().findingCodes().stream().map(code -> code.code()).toList());
        assertEquals("input_sequence", MODULE.descriptor().id());
        assertEquals("0.1.0", MODULE.descriptor().version());
        assertEquals("0.1", MODULE.descriptor().moduleApi());
    }

    // ---- applicability and the discovery ---------------------------------------------------------------

    @Test
    void givenAnInputWithNoRecording_whenTheCoreAsks_thenTheModuleDoesNotApplyAndLeavesNothing() throws Exception {
        for (Map<String, byte[]> input : List.of(
                Map.<String, byte[]>of(),
                ModuleTestKit.text("readme.txt", "x", "shipcheck.manifest.json", "{}"),
                ModuleTestKit.text(
                        "Session.Input-Sequence.JSON", "x",
                        ".input-sequence.json", "x",
                        "session.input-sequence.json.txt", "x",
                        "__MACOSX/a.input-sequence.json", "x",
                        "Saved/._a.input-sequence.json", "x"))) {
            Outcome outcome = run(input);

            assertFalse(outcome.applied(), input.keySet().toString());
            assertEquals(List.of(), outcome.findings());
            assertTrue(outcome.document().isEmpty());
        }
    }

    @Test
    void givenRecordingsAtAnyDepth_whenAnalyzed_thenTheyAreJudgedInOrdinalOrderOfThePath() throws Exception {
        String valid = "{" + H + "," + D + ",\"events\":[[1,0,0,0]]}";
        Map<String, byte[]> input = ModuleTestKit.text(
                "z.input-sequence.json", valid,
                "a/b/c/deep.input-sequence.json", valid,
                "B.input-sequence.json", valid,
                "é.input-sequence.json", valid);

        Outcome outcome = run(input);

        List<String> paths = new ArrayList<>();
        document(outcome).get("sequences").forEach(sequence -> paths.add(sequence.get("path").asString()));
        assertEquals(List.of("B.input-sequence.json", "a/b/c/deep.input-sequence.json", "z.input-sequence.json", "é.input-sequence.json"), paths);
    }

    @Test
    void givenAFolderWithAFolderNamedLikeARecording_whenAnalyzed_thenOnlyTheEntriesOfTheInventoryCount() throws Exception {
        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(Map.of()),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.FOLDER);

        assertFalse(outcome.applied());
    }

    @Test
    void givenASkippedEntryWithBackslashesAndDotSegments_whenAnalyzed_thenItIsTheSameCandidateAsItsInventorySpelling() throws Exception {
        String valid = "{" + H + "," + D + ",\"events\":[[1,0,0,0]]}";
        InputFiles files = ModuleTestKit.files(
                ModuleTestKit.text("a/x.input-sequence.json", valid),
                List.of(
                        new SkippedEntry("a\\x.input-sequence.json", "unreadable"),
                        new SkippedEntry(".\\a/./x.input-sequence.json", "unreadable"),
                        new SkippedEntry("a/other.input-sequence.json", "symlink"),
                        new SkippedEntry("../out.input-sequence.json", "path_traversal"),
                        new SkippedEntry("/abs.input-sequence.json", "absolute_path")),
                true);

        Outcome outcome = run(files);

        JsonNode sequences = document(outcome).get("sequences");
        assertEquals(2, document(outcome).get("sequencesTotal").asInt());
        assertEquals("a/other.input-sequence.json", sequences.get(0).get("path").asString());
        assertEquals("invalid", sequences.get(0).get("state").asString());
        assertEquals("a/x.input-sequence.json", sequences.get(1).get("path").asString());
        assertEquals("ok", sequences.get(1).get("state").asString());
        assertEquals(List.of("input_sequence.sequence_invalid"), codes(outcome));
        assertEquals("unreadable", outcome.findings().get(0).params().get("sequenceProblem"));
    }

    private static Outcome run(InputFiles files) throws InterruptedException {
        return ModuleTestKit.run(MODULE, files, ModuleTestKit.genericEngine(), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);
    }

    @Test
    void givenSkippedNamesWithEmptySegments_whenAnalyzedBesideAValidRecording_thenTheyAreNotCandidatesAndTheModuleCompletes()
            throws Exception {
        // regression: a//x.input-sequence.json stayed a candidate, its unreadable finding had a path that the run refuses,
        // and the refusal failed the module and the judgement of the valid recording with it
        InputFiles files = ModuleTestKit.files(
                ModuleTestKit.text("ok.input-sequence.json", VALID),
                List.of(
                        new SkippedEntry("a//x.input-sequence.json", "unreadable"),
                        new SkippedEntry("a\\\\y.input-sequence.json", "unreadable"),
                        new SkippedEntry("C:/z.input-sequence.json", "absolute_path"),
                        new SkippedEntry("b/w.input-sequence.json", "symlink")),
                true);

        Outcome outcome = run(files);

        JsonNode document = document(outcome);
        assertEquals(2, document.get("sequencesTotal").asInt());
        assertEquals("b/w.input-sequence.json", document.get("sequences").get(0).get("path").asString());
        assertEquals("invalid", document.get("sequences").get(0).get("state").asString());
        assertEquals("ok.input-sequence.json", document.get("sequences").get(1).get("path").asString());
        assertEquals("ok", document.get("sequences").get(1).get("state").asString());
        assertEquals(List.of("input_sequence.sequence_invalid"), codes(outcome));
        assertEquals("b/w.input-sequence.json", outcome.findings().get(0).path());
    }

    @Test
    void givenAFindingThatTheRunRefuses_whenOneRecordingIsJudged_thenTheOthersAreStillJudgedAndTheModuleCompletes()
            throws Exception {
        // an inventory path with an empty segment is not storable as a location; the module must not fail on it
        Map<String, byte[]> contents = ModuleTestKit.text(
                "a//bad.input-sequence.json", "[]",
                "ok.input-sequence.json", VALID);

        Outcome outcome = run(contents);

        assertEquals(List.of(), outcome.findings());
        JsonNode sequences = document(outcome).get("sequences");
        assertEquals(2, sequences.size());
        assertEquals("invalid", sequences.get(0).get("state").asString());
        assertEquals("ok", sequences.get(1).get("state").asString());
    }

    // ---- recordings that are not valid ------------------------------------------------------------------

    @Test
    void givenARecordingThatIsNotValid_whenAnalyzed_thenEveryProblemIsAHighFindingAtTheFileAndTheEntryIsInvalid() throws Exception {
        Outcome outcome = run(one("bad.input-sequence.json", "{" + H + "," + D + ",\"events\":[[1,5,0,0],[2,0,9,0]]}"));

        assertEquals(2, outcome.findings().size());
        for (RunFindingSink.Stored finding : outcome.findings()) {
            assertEquals("input_sequence.sequence_invalid", finding.code());
            assertEquals(Severity.HIGH, finding.severity());
            assertEquals("bad.input-sequence.json", finding.path());
            assertNull(finding.line());
            assertNull(finding.excerpt());
            assertEquals("invalid_reference", finding.params().get("sequenceProblem"));
        }
        assertEquals("/events/0/1", outcome.findings().get(0).params().get("sequencePointer"));
        JsonNode entry = document(outcome).get("sequences").get(0);
        assertEquals("invalid", entry.get("state").asString());
        assertTrue(entry.get("recording").isNull());
        assertEquals(0, entry.get("events").asInt());
        assertEquals(0, entry.get("activity").size());
        assertEquals(0, entry.get("controlsOmitted").asInt());
    }

    @Test
    void givenASyntaxError_whenAnalyzed_thenTheFindingCarriesTheLineAndNoExcerpt() throws Exception {
        Outcome outcome = run(one("bad.input-sequence.json", "{\n  \"format\": x\n}"));

        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("syntax", finding.params().get("sequenceProblem"));
        assertEquals("", finding.params().get("sequencePointer"));
        assertEquals(2, finding.line());
        assertNull(finding.excerpt());
    }

    @Test
    void givenAnInvalidRecordingBesideAValidOne_whenAnalyzed_thenTheValidOneIsStillJudged() throws Exception {
        Map<String, byte[]> input = ModuleTestKit.text(
                "a.input-sequence.json", "[]",
                "b.input-sequence.json", "{" + H + "," + D + ",\"events\":[[1,0,0,0]]}");

        Outcome outcome = run(input);

        JsonNode sequences = document(outcome).get("sequences");
        assertEquals("invalid", sequences.get(0).get("state").asString());
        assertEquals("ok", sequences.get(1).get("state").asString());
        assertEquals(2, document(outcome).get("sequencesAnalyzed").asInt());
    }

    @Test
    void givenAValidRecordingWithNoRow_whenAnalyzed_thenTheOneFindingIsSequenceEmptyAndTheStateIsEmpty() throws Exception {
        Outcome outcome = run(one("empty.input-sequence.json", "{" + H + "," + D + ",\"events\":[]}"));

        assertEquals(1, outcome.findings().size());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("input_sequence.sequence_empty", finding.code());
        assertEquals(Severity.MEDIUM, finding.severity());
        assertEquals("empty.input-sequence.json", finding.path());
        assertEquals(Map.of(), finding.params());
        JsonNode entry = document(outcome).get("sequences").get(0);
        assertEquals("empty", entry.get("state").asString());
        assertEquals(0, entry.get("durationMs").asInt());
        assertEquals(0, entry.get("controls").size());
        assertEquals("pad", entry.get("devices").get(0).get("id").asString());
    }

    @Test
    void givenRowsInEventsAndNoneInApplied_whenAnalyzed_thenTheRecordingIsOkWithNoAppliedSamples() throws Exception {
        Outcome outcome = run(one("a.input-sequence.json", "{" + H + "," + D + ",\"events\":[[1000,0,0,0.5],[3000,0,1,1]]}"));

        assertEquals(List.of(), outcome.findings());
        JsonNode entry = document(outcome).get("sequences").get(0);
        assertEquals("ok", entry.get("state").asString());
        assertEquals(2, entry.get("durationMs").asInt());
        assertEquals(1, entry.get("controls").get(0).get("samples").asInt());
        assertEquals(0, entry.get("controls").get(0).get("appliedSamples").asInt());
        assertTrue(entry.get("controls").get(0).get("curve").isNull());
        assertEquals(1, entry.get("activity").get(0).asInt());
        assertEquals(1, entry.get("activity").get(47).asInt());
        assertEquals(48, entry.get("activity").size());
    }

    @Test
    void givenMoreThanEightControlsWithRows_whenAnalyzed_thenEightAreDescribedAndTheRestCounted() throws Exception {
        StringBuilder controls = new StringBuilder();
        StringBuilder rows = new StringBuilder();
        for (int c = 0; c < 11; c++) {
            controls.append(c == 0 ? "" : ",").append("{\"name\":\"b").append(c).append("\",\"type\":\"button\"}");
            rows.append(c == 0 ? "" : ",").append("[").append(c).append(",0,").append(c).append(",1]");
        }
        controls.append(",{\"name\":\"silent\",\"type\":\"button\"}");
        String document = "{" + H + ",\"devices\":[{\"id\":\"kb\",\"kind\":\"keyboard\",\"controls\":[" + controls + "]}],\"events\":[" + rows + "]}";

        JsonNode entry = document(run(one("k.input-sequence.json", document))).get("sequences").get(0);

        assertEquals(8, entry.get("controls").size());
        assertEquals(3, entry.get("controlsOmitted").asInt());
        assertEquals(12, entry.get("devices").get(0).get("controls").asInt());
    }

    @Test
    void givenAStopRequestInTheMiddleOfAHugeRecording_whenAnalyzed_thenTheModuleStopsInsideTheReader() {
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < 100_000; i++) {
            rows.append(i == 0 ? "" : ",").append("[").append(i).append(",0,0,0]");
        }
        AtomicInteger looks = new AtomicInteger();
        // the module looks once before the recording and the reader every 8192 tokens: the 20th look is inside the reader
        assertThrows(InterruptedException.class, () -> ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(one("big.input-sequence.json", "{" + H + "," + D + ",\"events\":[" + rows + "]}")),
                ModuleTestKit.genericEngine(),
                () -> looks.incrementAndGet() >= 20,
                ModuleTestKit.CLOCK));

        assertEquals(20, looks.get());
    }

    // ---- six recordings are judged -------------------------------------------------------------------------

    @Test
    void givenSevenRecordings_whenAnalyzed_thenTheFirstSixAreJudgedAndTheSeventhIsCounted() throws Exception {
        String valid = "{" + H + "," + D + ",\"events\":[[1,0,0,0]]}";
        Map<String, byte[]> input = new LinkedHashMap<>();
        for (int i = 1; i <= 7; i++) {
            input.put("s" + i + ".input-sequence.json", valid.getBytes(StandardCharsets.UTF_8));
        }

        Outcome outcome = run(input);

        assertEquals(1, outcome.findings().size());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("input_sequence.sequences_not_analyzed", finding.code());
        assertEquals(Severity.MEDIUM, finding.severity());
        assertNull(finding.path());
        assertEquals(Map.of("maxSequences", 6L, "sequencesTotal", 7L), finding.params());
        JsonNode document = document(outcome);
        assertEquals(7, document.get("sequencesTotal").asInt());
        assertEquals(6, document.get("sequencesAnalyzed").asInt());
        assertEquals("s6.input-sequence.json", document.get("sequences").get(5).get("path").asString());
    }

    @Test
    void givenExactlySixRecordings_whenAnalyzed_thenThereIsNoMarker() throws Exception {
        String valid = "{" + H + "," + D + ",\"events\":[[1,0,0,0]]}";
        Map<String, byte[]> input = new LinkedHashMap<>();
        for (int i = 1; i <= 6; i++) {
            input.put("s" + i + ".input-sequence.json", valid.getBytes(StandardCharsets.UTF_8));
        }

        assertEquals(List.of(), run(input).findings());
    }

    // ---- a read that fails ---------------------------------------------------------------------------------

    /** The inventory of a map of files, with a different read for the ones named. */
    private static final class Flaky implements InputFiles {

        private final InputFiles inner;
        private final Map<String, java.util.function.Function<FileEntry, byte[]>> reads = new LinkedHashMap<>();
        private final Map<String, Long> sizes = new LinkedHashMap<>();

        Flaky(Map<String, byte[]> contents) {
            this.inner = ModuleTestKit.files(contents);
        }

        Flaky failing(String path, java.util.function.Function<FileEntry, byte[]> read) {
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

    private static final String VALID = "{" + H + "," + D + ",\"events\":[[1,0,0,0]]}";

    private static Map<String, byte[]> twoRecordings() {
        return ModuleTestKit.text("a.input-sequence.json", VALID, "b.input-sequence.json", VALID);
    }

    private static void assertFirstUnreadableAndSecondJudged(Outcome outcome) {
        assertEquals(1, outcome.findings().size(), outcome.json());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("a.input-sequence.json", finding.path());
        assertEquals("unreadable", finding.params().get("sequenceProblem"));
        assertEquals("", finding.params().get("sequencePointer"));
        assertNull(finding.line());
        JsonNode sequences = document(outcome).get("sequences");
        assertEquals("invalid", sequences.get(0).get("state").asString());
        assertEquals("ok", sequences.get(1).get("state").asString());
    }

    @Test
    void givenAReadThatThrowsAnIoException_whenAnalyzed_thenThatRecordingIsUnreadableAndTheNextIsJudged() throws Exception {
        Flaky files = new Flaky(twoRecordings()).failing("a.input-sequence.json", entry -> {
            throw new java.io.UncheckedIOException(new IOException("the file vanished"));
        });

        assertFirstUnreadableAndSecondJudged(run(files));
    }

    @Test
    void givenAReadThatThrowsACheckedIoException_whenAnalyzed_thenThatRecordingIsUnreadable() throws Exception {
        InputFiles files = new InputFiles() {
            private final InputFiles inner = ModuleTestKit.files(twoRecordings());

            @Override
            public List<FileEntry> entries() {
                return inner.entries();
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
                return inner.find(path);
            }

            @Override
            public InputStream open(FileEntry entry) throws IOException {
                return inner.open(entry);
            }

            @Override
            public byte[] readUpTo(FileEntry entry, int maxBytes) throws IOException {
                if (entry.path().startsWith("a.")) {
                    throw new IOException("the file grew or vanished");
                }
                return inner.readUpTo(entry, maxBytes);
            }
        };

        assertFirstUnreadableAndSecondJudged(run(files));
    }

    @Test
    void givenAReadThatThrowsAnUnexpectedException_whenAnalyzed_thenThatRecordingIsUnreadable() throws Exception {
        Flaky files = new Flaky(twoRecordings()).failing("a.input-sequence.json", entry -> {
            throw new IllegalStateException("anything");
        });

        assertFirstUnreadableAndSecondJudged(run(files));
    }

    @Test
    void givenAReadThatReturnsAnotherSizeThanTheInventory_whenAnalyzed_thenThatRecordingIsUnreadable() throws Exception {
        Flaky files = new Flaky(twoRecordings()).failing("a.input-sequence.json", entry -> new byte[] {'{', '}'});

        assertFirstUnreadableAndSecondJudged(run(files));
    }

    @Test
    void givenAnInventorySizeOverTheLimit_whenAnalyzed_thenItIsTooLargeWithoutReadingTheFile() throws Exception {
        Flaky files = new Flaky(twoRecordings())
                .sized("a.input-sequence.json", RecordingReader.MAX_BYTES + 1L)
                .failing("a.input-sequence.json", entry -> {
                    throw new AssertionError("a file over the limit must not be read");
                });

        Outcome outcome = run(files);

        assertEquals("too_large", outcome.findings().get(0).params().get("sequenceProblem"));
        assertEquals("", outcome.findings().get(0).params().get("sequencePointer"));
    }

    @Test
    void givenAReadThatReturnsMoreThanTheLimit_whenAnalyzed_thenItIsTooLarge() throws Exception {
        Flaky files = new Flaky(twoRecordings())
                .sized("a.input-sequence.json", RecordingReader.MAX_BYTES)
                .failing("a.input-sequence.json", entry -> new byte[RecordingReader.MAX_BYTES + 1]);

        assertEquals("too_large", run(files).findings().get(0).params().get("sequenceProblem"));
    }

    // ---- the stop of the run is never swallowed ------------------------------------------------------------

    @Test
    void givenARunThatWasAskedToStop_whenAnalyzed_thenTheModuleStopsWithTheInterruption() {
        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE,
                        ModuleTestKit.files(complete()),
                        ModuleTestKit.genericEngine(),
                        () -> true,
                        ModuleTestKit.CLOCK));
    }

    @Test
    void givenAStopThatComesWhileAFileIsRead_whenTheReadFails_thenTheStopWinsOverUnreadable() {
        Flaky files = new Flaky(twoRecordings()).failing("a.input-sequence.json", entry -> {
            throw new IllegalStateException("interrupted read");
        });
        AtomicInteger asked = new AtomicInteger();

        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE,
                        files,
                        ModuleTestKit.genericEngine(),
                        () -> asked.incrementAndGet() > 1,
                        ModuleTestKit.CLOCK));
    }

    // ---- the start-up check ------------------------------------------------------------------------------------

    @Test
    void givenTheModule_whenItChecksItself_thenItIsReady() {
        assertEquals(ModuleHealth.READY, MODULE.selfCheck());
    }

    @Test
    void givenAReaderThatDoesNotReadTheConstantRecording_whenTheModuleChecksItself_thenItIsUnavailable() {
        assertFalse(InputSequenceModule.check(bytes -> null).ready());
        assertFalse(InputSequenceModule.check(bytes -> RecordingReader.read("[]".getBytes(StandardCharsets.UTF_8))).ready());
        assertFalse(InputSequenceModule.check(bytes -> RecordingReader.read(
                        ("{" + H + "," + D + ",\"events\":[]}").getBytes(StandardCharsets.UTF_8)))
                .ready());
        assertFalse(InputSequenceModule.check(bytes -> RecordingReader.read(
                        ("{" + H + ",\"devices\":[{\"id\":\"xx\",\"kind\":\"keyboard\",\"controls\":[{\"name\":\"b\",\"type\":\"button\"}]}],\"events\":[[1000000,0,0,1]]}")
                                .getBytes(StandardCharsets.UTF_8)))
                .ready());
        assertFalse(InputSequenceModule.check(bytes -> RecordingReader.read(
                        ("{" + H + ",\"devices\":[{\"id\":\"kb\",\"kind\":\"keyboard\",\"controls\":[{\"name\":\"b\",\"type\":\"button\"}]}],\"events\":[[1000000,0,0,1]],\"applied\":[[1,0,0,1]]}")
                                .getBytes(StandardCharsets.UTF_8)))
                .ready());
        assertFalse(InputSequenceModule.check(bytes -> RecordingReader.read(
                        ("{" + H + ",\"devices\":[{\"id\":\"kb\",\"kind\":\"keyboard\",\"controls\":[{\"name\":\"b\",\"type\":\"button\"}]}],\"events\":[[1000000,0,0,0]]}")
                                .getBytes(StandardCharsets.UTF_8)))
                .ready());
    }

    // ---- the thresholds ----------------------------------------------------------------------------------------

    private record Config(int deadZone, int severe, int noise, int asymmetry, int axisGap, int deadZoneGap, int response, int unanswered)
            implements InputSequenceConfig {

        static Config defaults() {
            return new Config(150, 250, 50, 100, 150, 50, 100, 200);
        }

        @Override
        public int maxDeadZonePermille() {
            return deadZone;
        }

        @Override
        public int severeDeadZonePermille() {
            return severe;
        }

        @Override
        public int restNoisePermille() {
            return noise;
        }

        @Override
        public int maxAsymmetryPermille() {
            return asymmetry;
        }

        @Override
        public int maxAxisGapPermille() {
            return axisGap;
        }

        @Override
        public int maxDeadZoneGapPermille() {
            return deadZoneGap;
        }

        @Override
        public int maxResponseMs() {
            return response;
        }

        @Override
        public int maxUnansweredPermille() {
            return unanswered;
        }
    }

    @Test
    void givenTheDefaultsOfTheDocument_whenTheModuleIsBuiltFromTheConfiguration_thenTheyAreTheThresholdsInForce() {
        assertEquals(Thresholds.defaults(), new InputSequenceModule(Config.defaults()).thresholds());
        assertEquals(new Thresholds(150, 250, 50, 100, 150, 50, 100, 200), MODULE.thresholds());
    }

    @Test
    void givenValuesAtTheEdgeOfTheirRanges_whenTheModuleIsBuilt_thenTheyAreAccepted() {
        new InputSequenceModule(new Config(1, 1, 1, 1, 1, 1, 1, 1));
        new InputSequenceModule(new Config(1000, 1000, 1000, 1000, 1000, 1000, 500, 1000));
        new InputSequenceModule(new Config(300, 300, 50, 100, 150, 50, 100, 200));
    }

    @Test
    void givenAValueNoRunCouldUse_whenTheModuleIsBuilt_thenTheErrorNamesTheProperty() {
        Config ok = Config.defaults();
        Map<String, Config> wrong = new LinkedHashMap<>();
        wrong.put("max-dead-zone-permille", new Config(1001, 1001, ok.noise, ok.asymmetry, ok.axisGap, ok.deadZoneGap, ok.response, ok.unanswered));
        wrong.put("severe-dead-zone-permille", new Config(150, 149, ok.noise, ok.asymmetry, ok.axisGap, ok.deadZoneGap, ok.response, ok.unanswered));
        wrong.put("rest-noise-permille", new Config(150, 250, 0, ok.asymmetry, ok.axisGap, ok.deadZoneGap, ok.response, ok.unanswered));
        wrong.put("max-asymmetry-permille", new Config(150, 250, 50, 1001, ok.axisGap, ok.deadZoneGap, ok.response, ok.unanswered));
        wrong.put("max-axis-gap-permille", new Config(150, 250, 50, 100, -1, ok.deadZoneGap, ok.response, ok.unanswered));
        wrong.put("max-dead-zone-gap-permille", new Config(150, 250, 50, 100, 150, 0, ok.response, ok.unanswered));
        wrong.put("max-response-ms", new Config(150, 250, 50, 100, 150, 50, 501, ok.unanswered));
        wrong.put("max-unanswered-permille", new Config(150, 250, 50, 100, 150, 50, 100, 0));

        wrong.forEach((property, config) -> {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> new InputSequenceModule(config), property);
            assertTrue(error.getMessage().contains("shipcheck.input-sequence." + property), error.getMessage());
        });
        IllegalArgumentException zero = assertThrows(
                IllegalArgumentException.class,
                () -> new InputSequenceModule(new Config(0, 250, 50, 100, 150, 50, 100, 200)));
        assertTrue(zero.getMessage().contains("shipcheck.input-sequence.max-dead-zone-permille"), zero.getMessage());
    }
}
