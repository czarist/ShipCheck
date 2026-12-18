package io.shipcheck.backend.modules.layout_stress;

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
 * Layout Stress as the core runs it (docs/layout-stress.md, B27): the sample exports of 8.2, the exports that are not valid,
 * the discovery, the four-export limit, a read that fails, the start-up check and the result document.
 */
@Tag("unit")
class LayoutStressModuleTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LayoutStressModule MODULE = new LayoutStressModule();
    private static final String H = "\"format\":\"shipcheck.layout-stress\",\"formatVersion\":1";
    private static final String V = "\"viewport\":{\"width\":1280,\"height\":720}";
    private static final String B = "{\"id\":\"a\",\"kind\":\"button\",\"interactive\":true,\"x\":0,\"y\":0,\"w\":100,\"h\":50}";
    private static final String VALID = "{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[" + B + "]}]}";
    private static final String EMPTY = "{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[]}]}";

    private static Map<String, byte[]> sample(byte[] bytes) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(SampleLayoutExports.NAME, bytes);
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
        try (InputStream in = LayoutStressModuleTest.class.getResourceAsStream("/golden/" + golden)) {
            assertTrue(in != null, "golden file " + golden);
            assertEquals(JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8)), document(outcome), outcome.documentJson());
        }
    }

    // ---- the samples -------------------------------------------------------------------------------------

    @Test
    void givenTheCompleteSample_whenAnalyzed_thenThereIsNoFindingAndTheDocumentIsTheGoldenOne() throws Exception {
        Outcome outcome = run(sample(SampleLayoutExports.complete()));

        assertTrue(outcome.applied());
        ModuleTestKit.assertGolden("layout-stress-complete.json", outcome);
        assertDocument("layout-stress-complete.summary.json", outcome);
        assertEquals("layout_stress.summary/1", outcome.document().orElseThrow().schema());
    }

    @Test
    void givenTheBrokenSample_whenAnalyzed_thenItHasTheTenFindingsOfSection84AndTheResultIsTheGoldenOne() throws Exception {
        Outcome outcome = run(sample(SampleLayoutExports.broken()));

        ModuleTestKit.assertGolden("layout-stress-broken.json", outcome);
        assertDocument("layout-stress-broken.summary.json", outcome);
    }

    @Test
    void givenTheBrokenSampleInAZipWithAWrapperFolder_whenAnalyzed_thenTheWrapperIsInThePath() throws Exception {
        Map<String, byte[]> wrapped = new LinkedHashMap<>();
        wrapped.put("Menu-0.4/" + SampleLayoutExports.NAME, SampleLayoutExports.broken());
        wrapped.put("__MACOSX/Menu-0.4/._layouts.layout-stress.json", new byte[] {1, 2, 3});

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
        assertEquals("Menu-0.4/layouts.layout-stress.json", exports.get(0).get("path").asString());
    }

    @Test
    void givenTheSamples_whenAnalyzedAgain_thenTheResultIsIdenticalInAnyEnvironment() throws Exception {
        ModuleTestKit.assertDeterministic(MODULE, sample(SampleLayoutExports.broken()));
        ModuleTestKit.assertDeterministic(MODULE, sample(SampleLayoutExports.complete()));
    }

    @Test
    void givenExportsOfEveryKind_whenAnalyzed_thenEveryDeclaredCodeIsProduced() throws Exception {
        ModuleTestKit.assertEveryDeclaredCodeIsProduced(
                MODULE.descriptor(),
                List.of(
                        run(ModuleTestKit.text("a-bad.layout-stress.json", "{\n  \"format\": x\n}")),
                        run(ModuleTestKit.text("e.layout-stress.json", EMPTY)),
                        run(fiveExports()),
                        run(sample(SampleLayoutExports.broken())),
                        run(ModuleTestKit.text("many.layout-stress.json", manySmallButtons(300)))));
    }

    /** {@code count} buttons of 16 by 16 pixels on a grid with gaps, in layouts of 250: each too small, none overlapping. */
    static String manySmallButtons(int count) {
        StringBuilder text = new StringBuilder("{" + H + ",\"layouts\":[");
        int layouts = (count + 249) / 250;
        int made = 0;
        for (int l = 0; l < layouts; l++) {
            text.append(l == 0 ? "" : ",").append("{\"screen\":\"s").append(l).append("\"," + V + ",\"elements\":[");
            for (int e = 0; e < 250 && made < count; e++, made++) {
                text.append(e == 0 ? "" : ",")
                        .append("{\"id\":\"b")
                        .append(e)
                        .append("\",\"kind\":\"button\",\"interactive\":true,\"x\":")
                        .append(e % 25 * 40)
                        .append(",\"y\":")
                        .append(e / 25 * 40)
                        .append(",\"w\":16,\"h\":16}");
            }
            text.append("]}");
        }
        return text.append("]}").toString();
    }

    @Test
    void givenTheDescriptor_whenRead_thenItDeclaresTheTwelveCodesOfTheContract() {
        assertEquals(
                List.of(
                        "layout_stress.export_invalid",
                        "layout_stress.export_empty",
                        "layout_stress.exports_not_analyzed",
                        "layout_stress.element_offscreen",
                        "layout_stress.element_outside_viewport",
                        "layout_stress.element_outside_safe_area",
                        "layout_stress.element_clipped",
                        "layout_stress.interactive_overlap",
                        "layout_stress.interactive_covered",
                        "layout_stress.target_too_small",
                        "layout_stress.text_overflow",
                        "layout_stress.findings_truncated"),
                MODULE.descriptor().findingCodes().stream().map(code -> code.code()).toList());
        assertEquals("layout_stress", MODULE.descriptor().id());
        assertEquals("0.1.0", MODULE.descriptor().version());
        assertEquals("0.1", MODULE.descriptor().moduleApi());
        assertEquals(
                LayoutProblem.wireValues(),
                MODULE.descriptor().findingCodes().get(0).params().get(0).values().stream().toList());
        assertEquals(16, LayoutProblem.wireValues().size());
        assertEquals("invalid_reference", LayoutProblem.wireValues().get(12));
    }

    // ---- applicability and discovery ----------------------------------------------------------------------

    @Test
    void givenAnInputWithNoExport_whenTheCoreAsks_thenTheModuleDoesNotApplyAndLeavesNothing() throws Exception {
        for (Map<String, byte[]> input : List.of(
                Map.<String, byte[]>of(),
                ModuleTestKit.text("readme.txt", "x", "shipcheck.manifest.json", "{}"),
                ModuleTestKit.text(
                        "Menus.Layout-Stress.JSON", "x",
                        ".layout-stress.json", "x",
                        "a.layout-stress.json.txt", "x",
                        "__MACOSX/a.layout-stress.json", "x",
                        "Saved/._a.layout-stress.json", "x"))) {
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
                    ModuleTestKit.files(ModuleTestKit.text("a.layout-stress.json", VALID)),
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
                "z.layout-stress.json", VALID,
                "a/b/c/deep.layout-stress.json", VALID,
                "B.layout-stress.json", VALID,
                "é.layout-stress.json", VALID);

        List<String> paths = new ArrayList<>();
        document(run(input)).get("exports").forEach(c -> paths.add(c.get("path").asString()));

        assertEquals(List.of("B.layout-stress.json", "a/b/c/deep.layout-stress.json", "z.layout-stress.json", "é.layout-stress.json"), paths);
    }

    @Test
    void givenASkippedEntryWithBackslashes_whenAnalyzed_thenItIsTheSameCandidateAsItsInventorySpellingAndAnUnreadableOneIsInvalid()
            throws Exception {
        InputFiles files = ModuleTestKit.files(
                ModuleTestKit.text("a/x.layout-stress.json", VALID),
                List.of(
                        new SkippedEntry("a\\x.layout-stress.json", "unreadable"),
                        new SkippedEntry("a/other.layout-stress.json", "symlink"),
                        new SkippedEntry("../out.layout-stress.json", "path_traversal"),
                        new SkippedEntry("a//y.layout-stress.json", "unreadable")),
                true);

        Outcome outcome = run(files);

        JsonNode exports = document(outcome).get("exports");
        assertEquals(2, document(outcome).get("exportsTotal").asInt());
        assertEquals("a/other.layout-stress.json", exports.get(0).get("path").asString());
        assertEquals("invalid", exports.get(0).get("state").asString());
        assertEquals("ok", exports.get(1).get("state").asString());
        assertEquals(List.of("layout_stress.export_invalid"), codes(outcome));
        assertEquals("unreadable", outcome.findings().get(0).params().get("layoutProblem"));
        assertEquals("", outcome.findings().get(0).params().get("layoutPointer"));
    }

    // ---- invalid and empty exports --------------------------------------------------------------------------

    @Test
    void givenAnExportThatIsNotValid_whenAnalyzed_thenEveryProblemIsAHighFindingAtTheFileAndTheEntryIsInvalid() throws Exception {
        Outcome outcome = run(ModuleTestKit.text(
                "bad.layout-stress.json",
                "{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[" + B.replace("button", "label") + "," + B.replace("\"w\":100", "\"w\":0").replace("\"a\"", "\"b\"")
                        + "," + B.replace("\"a\"", "\"c\"").replace("\"h\":50", "\"h\":50,\"parent\":\"nobody\"") + "]}]}"));

        assertEquals(3, outcome.findings().size(), outcome.json());
        for (RunFindingSink.Stored finding : outcome.findings()) {
            assertEquals("layout_stress.export_invalid", finding.code());
            assertEquals(Severity.HIGH, finding.severity());
            assertEquals("bad.layout-stress.json", finding.path());
            assertNull(finding.excerpt());
        }
        assertEquals(
                List.of("invalid_reference", "invalid_value", "invalid_value"),
                outcome.findings().stream().map(f -> String.valueOf(f.params().get("layoutProblem"))).sorted().toList());
        JsonNode entry = document(outcome).get("exports").get(0);
        assertEquals("invalid", entry.get("state").asString());
        assertTrue(entry.get("export").isNull());
        assertEquals(0, entry.get("layouts").size());
        assertEquals(0, entry.get("layoutsTotal").asInt());
        assertEquals(0, entry.get("failingElements").asInt());
        assertEquals(0, entry.get("byRule").get("covered").asInt());
        assertEquals(8, entry.get("byRule").size());
        assertEquals(0, entry.get("layoutsOmitted").asInt());
        assertEquals("AA", document(outcome).get("thresholds").get("level").asString());
    }

    @Test
    void givenASyntaxError_whenAnalyzed_thenTheFindingCarriesTheLine() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("bad.layout-stress.json", "{\n  \"format\": x\n}"));

        assertEquals(2, outcome.findings().get(0).line());
        assertEquals("syntax", outcome.findings().get(0).params().get("layoutProblem"));
    }

    @Test
    void givenAValidExportWithNothingToJudge_whenAnalyzed_thenTheOneFindingIsExportEmptyAndTheStateIsEmpty() throws Exception {
        for (String json : List.of(
                EMPTY,
                "{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[{\"id\":\"x\",\"kind\":\"decor\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":1,\"h\":1},"
                        + "{\"id\":\"y\",\"kind\":\"container\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":1,\"h\":1}]}]}")) {
            Outcome outcome = run(ModuleTestKit.text("e.layout-stress.json", json));

            assertEquals(1, outcome.findings().size());
            RunFindingSink.Stored finding = outcome.findings().get(0);
            assertEquals("layout_stress.export_empty", finding.code());
            assertEquals(Severity.MEDIUM, finding.severity());
            assertEquals(Map.of(), finding.params());
            assertNull(finding.line());
            JsonNode entry = document(outcome).get("exports").get(0);
            assertEquals("empty", entry.get("state").asString());
            assertEquals(0, entry.get("failingElements").asInt());
            assertEquals(0, entry.get("layouts").size());
            assertEquals(0, entry.get("layoutsOmitted").asInt());
            assertEquals(0, entry.get("byRule").get("tooSmall").asInt());
            assertEquals(1, entry.get("layoutsTotal").asInt());
        }
    }

    @Test
    void givenADecorAndAContainerOnly_whenAnalyzed_thenTheSizesAreCountedAndTheJudgedCountIsZero() throws Exception {
        Outcome outcome = run(ModuleTestKit.text(
                "e.layout-stress.json",
                "{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[{\"id\":\"x\",\"kind\":\"decor\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":1,\"h\":1}]}]}"));
        JsonNode entry = document(outcome).get("exports").get(0);

        assertEquals(1, entry.get("elementsTotal").asInt());
        assertEquals(0, entry.get("judgedElements").asInt());
        assertEquals(0, entry.get("interactiveElements").asInt());
        assertEquals(1, entry.get("decorElements").asInt());
    }

    @Test
    void givenAnOkExportWithoutFinding_whenAnalyzed_thenTheMembersOfTheRulesAreFinalZerosAndTheLayoutIsListed() throws Exception {
        Outcome outcome = run(ModuleTestKit.text("a.layout-stress.json", VALID));
        JsonNode entry = document(outcome).get("exports").get(0);

        assertEquals("ok", entry.get("state").asString());
        assertEquals(0, entry.get("failingElements").asInt());
        assertEquals(8, entry.get("byRule").size());
        for (String rule : Summary.RULES) {
            assertEquals(0, entry.get("byRule").get(rule).asInt(), rule);
        }
        assertEquals(1, entry.get("layouts").size());
        assertEquals(0, entry.get("layouts").get(0).get("failing").asInt());
        assertEquals(1, entry.get("layouts").get(0).get("judged").asInt());
        assertTrue(entry.get("layouts").get(0).get("safeArea").isNull());
        assertEquals(0, entry.get("layoutsOmitted").asInt());
        assertEquals(1, entry.get("layoutsTotal").asInt());
        assertEquals(1, entry.get("elementsTotal").asInt());
        assertEquals(1, entry.get("judgedElements").asInt());
        assertEquals(1, entry.get("interactiveElements").asInt());
        assertEquals(0, entry.get("decorElements").asInt());
        assertTrue(entry.get("export").get("name").isNull());
        assertEquals(List.of(), codes(outcome));
    }

    // ---- four exports are judged -------------------------------------------------------------------------------

    private static Map<String, byte[]> fiveExports() {
        Map<String, byte[]> input = new LinkedHashMap<>();
        for (int i = 1; i <= 5; i++) {
            input.put("s" + i + ".layout-stress.json", VALID.getBytes(StandardCharsets.UTF_8));
        }
        return input;
    }

    @Test
    void givenFiveExports_whenAnalyzed_thenTheFirstFourAreJudgedAndTheFifthIsCounted() throws Exception {
        Outcome outcome = run(fiveExports());

        assertEquals(1, outcome.findings().size());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("layout_stress.exports_not_analyzed", finding.code());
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
        input.remove("s5.layout-stress.json");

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
        return ModuleTestKit.text("a.layout-stress.json", VALID, "b.layout-stress.json", VALID);
    }

    private static void assertFirstUnreadableAndSecondJudged(Outcome outcome) {
        assertEquals(1, outcome.findings().size(), outcome.json());
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("a.layout-stress.json", finding.path());
        assertEquals("unreadable", finding.params().get("layoutProblem"));
        JsonNode exports = document(outcome).get("exports");
        assertEquals("invalid", exports.get(0).get("state").asString());
        assertEquals("ok", exports.get(1).get("state").asString());
    }

    @Test
    void givenReadsThatFailInEveryWay_whenAnalyzed_thenThatExportIsUnreadableAndTheNextIsJudged() throws Exception {
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.layout-stress.json", entry -> {
            throw new java.io.UncheckedIOException(new IOException("vanished"));
        })));
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.layout-stress.json", entry -> {
            throw new IllegalStateException("anything");
        })));
        assertFirstUnreadableAndSecondJudged(run(new Flaky(two()).failing("a.layout-stress.json", entry -> new byte[] {'{', '}'})));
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
                .sized("a.layout-stress.json", ExportReader.MAX_BYTES + 1L)
                .failing("a.layout-stress.json", entry -> {
                    throw new AssertionError("a file over the limit must not be read");
                });

        assertEquals("too_large", run(files).findings().get(0).params().get("layoutProblem"));
    }

    @Test
    void givenAReadThatReturnsMoreThanTheLimit_whenAnalyzed_thenItIsTooLarge() throws Exception {
        Flaky files = new Flaky(two())
                .sized("a.layout-stress.json", ExportReader.MAX_BYTES)
                .failing("a.layout-stress.json", entry -> new byte[ExportReader.MAX_BYTES + 1]);

        assertEquals("too_large", run(files).findings().get(0).params().get("layoutProblem"));
    }

    @Test
    void givenARunThatWasAskedToStop_whenAnalyzed_thenTheModuleStopsWithTheInterruption() {
        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE,
                        ModuleTestKit.files(sample(SampleLayoutExports.complete())),
                        ModuleTestKit.genericEngine(),
                        () -> true,
                        ModuleTestKit.CLOCK));
    }

    @Test
    void givenAStopThatComesWhileAFileIsRead_whenTheReadFails_thenTheStopWinsOverUnreadable() {
        Flaky files = new Flaky(two()).failing("a.layout-stress.json", entry -> {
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
        LayoutStressModule.check(bytes -> {
            kept[0] = bytes;
            return null;
        });
        return kept[0];
    }

    private static boolean readyWith(String document) {
        return LayoutStressModule.check(bytes -> ExportReader.read(document.getBytes(StandardCharsets.UTF_8))).ready();
    }

    @Test
    void givenTheModule_whenItChecksItself_thenItIsReady() {
        assertEquals(ModuleHealth.READY, MODULE.selfCheck());
        assertTrue(readyWith(SELF));
    }

    @Test
    void givenAReaderThatDoesNotReadTheConstantExport_whenTheModuleChecksItself_thenItIsUnavailable() {
        assertFalse(LayoutStressModule.check(bytes -> null).ready());
        assertFalse(LayoutStressModule.check(bytes -> ExportReader.read("[]".getBytes(StandardCharsets.UTF_8))).ready());
        String[] others = {
            SELF.replace("\"id\":\"d\",\"kind\":\"decor\"", "\"id\":\"d\",\"kind\":\"button\""), // another judged count
            SELF.replace("\"interactive\":true", "\"interactive\":false"), // no interactive element
            SELF.replace("\"width\":1280", "\"width\":1281"),
            SELF.replace("\"x\":-5", "\"x\":-6"),
            SELF.replace("\"z\":2", "\"z\":3"),
            SELF.replace(",\"parent\":\"p\"", ""), // no parent: no ancestors, no inherited clip
            SELF.replace("\"clip\":{\"x\":10,\"y\":20,\"w\":300,\"h\":200},\"scrolls\":true", "\"clip\":{\"x\":11,\"y\":20,\"w\":300,\"h\":200},\"scrolls\":true"),
            SELF.replace(",\"scrolls\":true", ""), // not under a scroll
            SELF.replace("\"safeArea\":{\"x\":8,", "\"safeArea\":{\"x\":9,"),
            SELF.replace("\"viewport\":{\"width\":1280,\"height\":720},\"elements\"", "\"viewport\":{\"width\":1280,\"height\":721},\"elements\""),
            SELF.replace("\"safeArea\":{\"x\":8,\"y\":4,\"w\":624,\"h\":352},", ""), // no safe area in the second layout
        };
        for (String other : others) {
            assertFalse(readyWith(other), other);
        }
    }
}
