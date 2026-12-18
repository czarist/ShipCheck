package io.shipcheck.backend.modules.ui_contrast;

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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * UI Contrast as the core runs it (docs/ui-contrast.md, B25): the sample exports of 8.2, the exports that are not valid, the
 * discovery, the four-export limit, a read that fails, the start-up check and the result document.
 */
@Tag("unit")
class UiContrastModuleTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UiContrastModule MODULE = new UiContrastModule();
    private static final String H = "\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":1";
    private static final String T = "{\"id\":\"t\",\"kind\":\"text\",\"fg\":\"#000000\",\"bg\":\"#ffffff\",\"sizePx\":16}";
    private static final String VALID = "{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":[" + T + "]}]}";
    private static final String EMPTY = "{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":[]}]}";

    private static Map<String, byte[]> sample(byte[] bytes) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(SampleUiExports.NAME, bytes);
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
        try (InputStream in = UiContrastModuleTest.class.getResourceAsStream("/golden/" + golden)) {
            assertTrue(in != null, "golden file " + golden);
            assertEquals(JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8)), document(outcome), outcome.documentJson());
        }
    }

    // ---- the samples -------------------------------------------------------------------------------------

    @Test
    void givenTheCompleteSample_whenAnalyzed_thenThereIsNoFindingAndTheDocumentIsTheGoldenOne() throws Exception {
        Outcome outcome = run(sample(SampleUiExports.complete()));

        assertTrue(outcome.applied());
        ModuleTestKit.assertGolden("ui-contrast-complete.json", outcome);
        assertDocument("ui-contrast-complete.summary.json", outcome);
        assertEquals("ui_contrast.summary/1", outcome.document().orElseThrow().schema());
    }

    @Test
    void givenTheBrokenSample_whenAnalyzed_thenTheSixFindingsAndTheDocumentAreTheGoldenOnes() throws Exception {
        Outcome outcome = run(sample(SampleUiExports.broken()));

        ModuleTestKit.assertGolden("ui-contrast-broken.json", outcome);
        assertDocument("ui-contrast-broken.summary.json", outcome);
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenAnalyzed_thenTheWrapperIsInThePath() throws Exception {
        Map<String, byte[]> wrapped = new LinkedHashMap<>();
        wrapped.put("Menu-0.4/" + SampleUiExports.NAME, SampleUiExports.broken());
        wrapped.put("__MACOSX/Menu-0.4/._screens.ui-contrast.json", new byte[] {1, 2, 3});

        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(wrapped),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.ZIP);

        assertTrue(outcome.applied());
        JsonNode exports = document(outcome).get("exports");
        assertEquals(1, exports.size());
        assertEquals("Menu-0.4/screens.ui-contrast.json", exports.get(0).get("path").asString());
    }

    @Test
    void givenTheSamples_whenAnalyzedAgain_thenTheResultIsIdenticalInAnyEnvironment() throws Exception {
        ModuleTestKit.assertDeterministic(MODULE, sample(SampleUiExports.broken()));
        ModuleTestKit.assertDeterministic(MODULE, sample(SampleUiExports.complete()));
    }

    @Test
    void givenExportsOfEveryKind_whenAnalyzed_thenEveryDeclaredCodeIsProduced() throws Exception {
        ModuleTestKit.assertEveryDeclaredCodeIsProduced(
                MODULE.descriptor(),
                List.of(
                        run(ModuleTestKit.text("a-bad.ui-contrast.json", "{\n  \"format\": x\n}")),
                        run(ModuleTestKit.text("e.ui-contrast.json", EMPTY)),
                        run(fiveExports()),
                        run(sample(SampleUiExports.broken())),
                        run(ModuleTestKit.text("many.ui-contrast.json", manyFailing(5000)))));
    }

    @Test
    void givenTheDescriptor_whenRead_thenItDeclaresTheSevenCodesOfTheModule() {
        assertEquals(
                List.of(
                        "ui_contrast.export_invalid",
                        "ui_contrast.export_empty",
                        "ui_contrast.exports_not_analyzed",
                        "ui_contrast.text_contrast_low",
                        "ui_contrast.component_contrast_low",
                        "ui_contrast.cvd_collapse",
                        "ui_contrast.findings_truncated"),
                MODULE.descriptor().findingCodes().stream().map(code -> code.code()).toList());
        assertEquals("ui_contrast", MODULE.descriptor().id());
        assertEquals("0.1.0", MODULE.descriptor().version());
        assertEquals("0.1", MODULE.descriptor().moduleApi());
        assertEquals(
                ExportProblem.wireValues(),
                MODULE.descriptor().findingCodes().get(0).params().get(0).values().stream().toList());
        assertEquals(15, ExportProblem.wireValues().size());
    }

    // ---- applicability and discovery ----------------------------------------------------------------------

    @Test
    void givenAnInputWithNoExport_whenTheCoreAsks_thenTheModuleDoesNotApplyAndLeavesNothing() throws Exception {
        for (Map<String, byte[]> input : List.of(
                Map.<String, byte[]>of(),
                ModuleTestKit.text("readme.txt", "x", "shipcheck.manifest.json", "{}"),
                ModuleTestKit.text(
                        "Menus.UI-Contrast.JSON", "x",
                        ".ui-contrast.json", "x",
                        "a.ui-contrast.json.txt", "x",
                        "__MACOSX/a.ui-contrast.json", "x",
                        "Saved/._a.ui-contrast.json", "x"))) {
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
                    ModuleTestKit.files(ModuleTestKit.text("a.ui-contrast.json", VALID)),
                    ModuleTestKit.genericEngine(),
                    ModuleTestKit.neverCancelled(),
                    ModuleTestKit.CLOCK,
                    kind);
            assertFalse(outcome.applied(), kind.toString());
        }
    }

    @Test
    void givenExportsAtAnyDepth_whenAnalyzed_thenTheyAreJudgedInOrdinalOrderOfThePath() throws Exception {
        Map<String, byte[]> input = ModuleTestKit.text(
                "z.ui-contrast.json", VALID,
                "a/b/c/deep.ui-contrast.json", VALID,
                "B.ui-contrast.json", VALID,
                "é.ui-contrast.json", VALID);

        List<String> paths = new ArrayList<>();
        document(run(input)).get("exports").forEach(c -> paths.add(c.get("path").asString()));

        assertEquals(List.of("B.ui-contrast.json", "a/b/c/deep.ui-contrast.json", "z.ui-contrast.json", "é.ui-contrast.json"), paths);
    }

    @Test
    void givenASkippedEntryWithBackslashes_whenAnalyzed_thenItIsTheSameCandidateAsItsInventorySpellingAndAnUnreadableOneIsInvalid()
            throws Exception {
        InputFiles files = ModuleTestKit.files(
                ModuleTestKit.text("a/x.ui-contrast.json", VALID),
                List.of(
                        new SkippedEntry("a\\x.ui-contrast.json", "unreadable"),
                        new SkippedEntry("a/other.ui-contrast.json", "symlink"),
                        new SkippedEntry("../out.ui-contrast.json", "path_traversal"),
                        new SkippedEntry("a//y.ui-contrast.json", "unreadable")),
                true);

        Outcome outcome = run(files);

        JsonNode exports = document(outcome).get("exports");
        assertEquals(2, document(outcome).get("exportsTotal").asInt());
        assertEquals("a/other.ui-contrast.json", exports.get(0).get("path").asString());
        assertEquals("invalid", exports.get(0).get("state").asString());
        assertEquals("ok", exports.get(1).get("state").asString());
        assertEquals(List.of("ui_contrast.export_invalid"), codes(outcome));
        assertEquals("unreadable", outcome.findings().get(0).params().get("exportProblem"));
        assertEquals("", outcome.findings().get(0).params().get("exportPointer"));
    }

    // ---- invalid and empty exports --------------------------------------------------------------------------

    @Test
    void givenAnExportThatIsNotValid_whenAnalyzed_thenEveryProblemIsAHighFindingAtTheFileAndTheEntryIsInvalid() throws Exception {
        Outcome outcome = run(ModuleTestKit.text(
                "bad.ui-contrast.json",
                "{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":[" + T.replace("#000000", "red") + "," + T.replace("16", "0") + "]}]}"));

        assertEquals(3, outcome.findings().size(), outcome.json());
        for (RunFindingSink.Stored finding : outcome.findings()) {
            assertEquals("ui_contrast.export_invalid", finding.code());
            assertEquals(Severity.HIGH, finding.severity());
            assertEquals("bad.ui-contrast.json", finding.path());
            assertNull(finding.excerpt());
        }
        JsonNode entry = document(outcome).get("exports").get(0);
        assertEquals("invalid", entry.get("state").asString());
        assertTrue(entry.get("export").isNull());
        assertEquals(0, entry.get("items").size());
        assertEquals(0, entry.get("failingText").asInt());
        assertEquals(0, entry.get("collapsing").get("protanopia").asInt());
        assertTrue(entry.get("worstRatioHundredths").isNull());
        assertEquals("AA", document(outcome).get("thresholds").get("level").asString());
    }

    @Test
    void givenASyntaxError_whenAnalyzed_thenTheFindingCarriesTheLine() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("bad.ui-contrast.json", "{\n  \"format\": x\n}"));

        assertEquals(2, outcome.findings().get(0).line());
        assertEquals("syntax", outcome.findings().get(0).params().get("exportProblem"));
    }

    @Test
    void givenAValidExportWithNothingToJudge_whenAnalyzed_thenTheOneFindingIsExportEmptyAndTheStateIsEmpty() throws Exception {
        for (String json : List.of(
                EMPTY,
                "{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":[{\"id\":\"x\",\"kind\":\"exempt\"}]}]}")) {
            Outcome outcome = run(ModuleTestKit.text("e.ui-contrast.json", json));

            assertEquals(1, outcome.findings().size());
            RunFindingSink.Stored finding = outcome.findings().get(0);
            assertEquals("ui_contrast.export_empty", finding.code());
            assertEquals(Severity.MEDIUM, finding.severity());
            assertEquals(Map.of(), finding.params());
            assertNull(finding.line());
            JsonNode entry = document(outcome).get("exports").get(0);
            assertEquals("empty", entry.get("state").asString());
            assertEquals(0, entry.get("failingComponent").asInt());
            assertEquals(0, entry.get("screenList").size());
            assertEquals(0, entry.get("itemsOmitted").asInt());
        }
    }

    @Test
    void givenAnOkExport_whenAnalyzed_thenTheMembersOfTheRulesAreComputed() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("a.ui-contrast.json", VALID));
        JsonNode entry = document(outcome).get("exports").get(0);

        assertEquals("ok", entry.get("state").asString());
        assertEquals(0, entry.get("failingText").asInt());
        assertEquals(0, entry.get("failingComponent").asInt());
        assertEquals(0, entry.get("collapsing").get("deuteranopia").asInt());
        assertEquals(2100, entry.get("worstRatioHundredths").asInt());
        assertEquals(1, entry.get("screenList").size());
        assertEquals(0, entry.get("screensOmitted").asInt());
        assertEquals(1, entry.get("items").size());
        assertEquals(0, entry.get("itemsOmitted").asInt());
        assertEquals(1, entry.get("textElements").asInt());
        assertEquals(1, entry.get("screens").asInt());
        assertEquals(List.of(), codes(outcome));
    }

    /** 5000 failing text elements in one screen: {@code #777777} on white, 16 px (docs/ui-contrast.md 8.6). */
    static String manyFailing(int count) {
        StringBuilder out = new StringBuilder("{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":[");
        for (int i = 0; i < count; i++) {
            out.append(i == 0 ? "" : ",")
                    .append("{\"id\":\"e")
                    .append(i)
                    .append("\",\"kind\":\"text\",\"fg\":\"#777777\",\"bg\":\"#ffffff\",\"sizePx\":16}");
        }
        return out.append("]}]}").toString();
    }

    @Test
    void given5000FailingTextElements_whenAnalyzed_thenTwoHundredFindingsAndTheMarkerWithTheRealTotal() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("many.ui-contrast.json", manyFailing(5000)));

        assertEquals(201, outcome.findings().size());
        long low = outcome.findings().stream().filter(f -> f.code().equals("ui_contrast.text_contrast_low")).count();
        assertEquals(200, low);
        RunFindingSink.Stored marker = outcome.findings().stream()
                .filter(f -> f.code().equals("ui_contrast.findings_truncated"))
                .findFirst()
                .orElseThrow();
        assertEquals(Severity.MEDIUM, marker.severity());
        assertEquals(200L, ((Number) marker.params().get("maxFindings")).longValue());
        assertEquals(5000L, ((Number) marker.params().get("findingsTotal")).longValue());
        assertEquals("many.ui-contrast.json", marker.path());
        // the first 200 of the file: equal in severity and code, so the order of the document decides
        List<String> kept = outcome.findings().stream()
                .filter(f -> f.code().equals("ui_contrast.text_contrast_low"))
                .map(f -> String.valueOf(f.params().get("elementId")))
                .sorted()
                .toList();
        List<String> first = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            first.add("e" + i);
        }
        first.sort(String::compareTo);
        assertEquals(first, kept);
        JsonNode entry = document(outcome).get("exports").get(0);
        assertEquals(5000, entry.get("failingText").asInt());
        assertEquals(12, entry.get("items").size());
        assertEquals(4988, entry.get("itemsOmitted").asInt());
        assertEquals(447, entry.get("worstRatioHundredths").asInt());
    }

    // ---- four exports are judged -------------------------------------------------------------------------------

    private static Map<String, byte[]> fiveExports() {
        Map<String, byte[]> input = new LinkedHashMap<>();
        for (int i = 1; i <= 5; i++) {
            input.put("s" + i + ".ui-contrast.json", VALID.getBytes(StandardCharsets.UTF_8));
        }
        return input;
    }

    @Test
    void givenFiveExports_whenAnalyzed_thenTheFirstFourAreJudgedAndTheFifthIsCounted() throws Exception {
        Outcome outcome = run(fiveExports());

        assertEquals(1, outcome.findings().size());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("ui_contrast.exports_not_analyzed", finding.code());
        assertEquals(Severity.MEDIUM, finding.severity());
        assertNull(finding.path());
        assertEquals(Map.of("maxExports", 4L, "exportsTotal", 5L), finding.params());
        assertEquals(5, document(outcome).get("exportsTotal").asInt());
        assertEquals(4, document(outcome).get("exportsAnalyzed").asInt());
        assertEquals(4, document(outcome).get("exports").size());
    }

    @Test
    void givenExactlyFourExports_whenAnalyzed_thenThereIsNoFinding() throws Exception {
        Map<String, byte[]> input = fiveExports();
        input.remove("s5.ui-contrast.json");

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
        return ModuleTestKit.text("a.ui-contrast.json", VALID, "b.ui-contrast.json", VALID);
    }

    private static void assertFirstUnreadableAndSecondJudged(Outcome outcome) {
        assertEquals(1, outcome.findings().size(), outcome.json());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("a.ui-contrast.json", finding.path());
        assertEquals("unreadable", finding.params().get("exportProblem"));
        JsonNode exports = document(outcome).get("exports");
        assertEquals("invalid", exports.get(0).get("state").asString());
        assertEquals("ok", exports.get(1).get("state").asString());
    }

    @Test
    void givenReadsThatFailInEveryWay_whenAnalyzed_thenThatExportIsUnreadableAndTheNextIsJudged() throws Exception {
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.ui-contrast.json", entry -> {
            throw new java.io.UncheckedIOException(new IOException("vanished"));
        })));
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.ui-contrast.json", entry -> {
            throw new IllegalStateException("anything");
        })));
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.ui-contrast.json", entry -> new byte[] {'{', '}'})));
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
                .sized("a.ui-contrast.json", ExportReader.MAX_BYTES + 1L)
                .failing("a.ui-contrast.json", entry -> {
                    throw new AssertionError("a file over the limit must not be read");
                });

        assertEquals("too_large", run(files).findings().get(0).params().get("exportProblem"));
    }

    @Test
    void givenAReadThatReturnsMoreThanTheLimit_whenAnalyzed_thenItIsTooLarge() throws Exception {
        Flaky files = new Flaky(two())
                .sized("a.ui-contrast.json", ExportReader.MAX_BYTES)
                .failing("a.ui-contrast.json", entry -> new byte[ExportReader.MAX_BYTES + 1]);

        assertEquals("too_large", run(files).findings().get(0).params().get("exportProblem"));
    }

    @Test
    void givenARunThatWasAskedToStop_whenAnalyzed_thenTheModuleStopsWithTheInterruption() {
        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE,
                        ModuleTestKit.files(sample(SampleUiExports.complete())),
                        ModuleTestKit.genericEngine(),
                        () -> true,
                        ModuleTestKit.CLOCK));
    }

    @Test
    void givenAStopThatComesWhileAFileIsRead_whenTheReadFails_thenTheStopWinsOverUnreadable() {
        Flaky files = new Flaky(two()).failing("a.ui-contrast.json", entry -> {
            throw new IllegalStateException("interrupted read");
        });
        AtomicInteger asked = new AtomicInteger();

        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE, files, ModuleTestKit.genericEngine(), () -> asked.incrementAndGet() > 1, ModuleTestKit.CLOCK));
    }

    // ---- the start-up check -----------------------------------------------------------------------------------------

    private static String constant(String element) {
        return "{" + H + ",\"screens\":[{\"id\":\"s\",\"elements\":[" + element + "]}]}";
    }

    private static final String SELF_TEXT =
            "{\"id\":\"t\",\"kind\":\"text\",\"fg\":\"#ffffff80\",\"bg\":\"#000000\",\"sizePx\":19,\"weight\":700}";
    private static final String SELF_COMPONENT = "{\"id\":\"c\",\"kind\":\"component\",\"fg\":\"#FF0000\",\"bg\":\"#00ff00\"}";

    @Test
    void givenTheModule_whenItChecksItself_thenItIsReady() {
        assertEquals(ModuleHealth.READY, MODULE.selfCheck());
    }

    @Test
    void givenAReaderThatDoesNotReadTheConstantExport_whenTheModuleChecksItself_thenItIsUnavailable() {
        assertFalse(UiContrastModule.check(bytes -> null).ready());
        assertFalse(UiContrastModule.check(bytes -> ExportReader.read("[]".getBytes(StandardCharsets.UTF_8))).ready());
        String[] others = {
            constant(SELF_TEXT), // no component
            constant(SELF_TEXT + "," + SELF_COMPONENT + ",{\"id\":\"x\",\"kind\":\"exempt\"}"),
            constant(SELF_TEXT.replace("\"sizePx\":19", "\"sizePx\":18") + "," + SELF_COMPONENT),
            constant(SELF_TEXT.replace("\"weight\":700", "\"weight\":699") + "," + SELF_COMPONENT),
            constant(SELF_TEXT.replace("ffffff80", "ffffff81") + "," + SELF_COMPONENT),
            constant(SELF_TEXT.replace("#000000", "#000001") + "," + SELF_COMPONENT),
            constant(SELF_TEXT.replace("#ffffff80", "#fffffe80") + "," + SELF_COMPONENT),
            constant(SELF_TEXT + "," + SELF_COMPONENT.replace("#FF0000", "#FF0001")),
            constant(SELF_TEXT + "," + SELF_COMPONENT.replace("#00ff00", "#00ff01")),
            constant(SELF_TEXT + "," + SELF_COMPONENT.replace("#FF0000", "#FF000000")),
            constant(SELF_TEXT + ",{\"id\":\"c\",\"kind\":\"text\",\"fg\":\"#FF0000\",\"bg\":\"#00ff00\",\"sizePx\":30}"),
        };
        for (String other : others) {
            assertFalse(
                    UiContrastModule.check(bytes -> ExportReader.read(other.getBytes(StandardCharsets.UTF_8))).ready(), other);
        }
    }
}
