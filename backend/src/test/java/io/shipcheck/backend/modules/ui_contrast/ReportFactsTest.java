package io.shipcheck.backend.modules.ui_contrast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportEnricher;
import io.shipcheck.backend.module.ReportFact;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.StoredFinding;
import io.shipcheck.backend.support.ModuleTestKit;
import io.shipcheck.backend.support.ModuleTestKit.Outcome;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The question of the AI summary of UI Contrast (docs/ui-contrast.md, section 6): the instruction, the facts, their order
 * and their size, from the stored result and findings of the sample exports of section 8 and from made-up ones, and the
 * golden prompt of the broken sample.
 */
@Tag("unit")
class ReportFactsTest {

    private static final UiContrastModule MODULE = new UiContrastModule();
    private static final String FILE = "screens.ui-contrast.json";

    private static EnrichmentInput inputOf(byte[] export) throws InterruptedException {
        Outcome outcome = ModuleTestKit.run(MODULE, Map.of(SampleUiExports.NAME, export));
        return ModuleTestKit.enrichment(UiContrastModule.ID, UiContrastModule.VERSION, outcome);
    }

    private static Map<String, String> byLabel(ReportPrompt prompt) {
        Map<String, String> facts = new LinkedHashMap<>();
        prompt.facts().forEach(fact -> assertNull(facts.put(fact.label(), fact.value()), "a label is used once: " + fact.label()));
        return facts;
    }

    private static StoredFinding finding(String code, Severity severity, String path, Map<String, Object> params) {
        return new StoredFinding(code, severity, path, null, params, null);
    }

    private static EnrichmentInput input(Map<String, Object> result, List<StoredFinding> findings) {
        return new EnrichmentInput("018f0000-0000-7000-8000-000000000001", "ui_contrast", "0.1.0", result, findings);
    }

    @Test
    void theModuleHasAnAiSummaryBecauseItImplementsTheSpi() {
        assertTrue(MODULE instanceof ReportEnricher);
    }

    @Test
    void theInstructionIsTheConstantOfTheFormatDocumentAndItsIdIsVersioned() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleUiExports.broken()));

        assertEquals("ui_contrast.report/1", prompt.instructionId());
        assertEquals(ReportFacts.INSTRUCTION, prompt.instruction());
        assertTrue(prompt.instruction().startsWith("You are helping a game developer read the result of an accessibility check of user interface colours."));
        assertTrue(prompt.instruction().endsWith("Do not invent element or screen names."));
        assertTrue(prompt.instruction().contains("at most 250 words"));
        assertTrue(prompt.instruction().contains("as a hypothesis to check in the game, not as a fact"));
        assertTrue(prompt.instruction().contains(
                "You must not propose specific colours or hex codes, decide which elements are exempt, suggest changing what the game declared, or give a command or code."));
        assertFalse(prompt.instruction().contains("#"), "the instruction carries no colour");
        assertFalse(prompt.instruction().contains("danger_label"));
    }

    /** The golden prompt: the facts of the broken sample, exactly (docs/ui-contrast.md 8.4 and section 6). */
    @Test
    void theBrokenSample_hasTheExactFactsOfTheFormat() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleUiExports.broken()));

        assertEquals(
                List.of(
                        "input", "thresholds", "omitted", "item1", "item2", "item3", "item4", "item5", "item6", "finding1",
                        "finding2", "finding3", "finding4", "finding5", "finding6"),
                prompt.facts().stream().map(ReportFact::label).toList());
        Map<String, String> facts = byLabel(prompt);
        assertEquals(
                "exports=1/1 invalid=0 empty=0 screens=3 textElements=6 componentElements=3 exemptElements=1 failing=4"
                        + " collapsing=2 level=AA worstRatioHundredths=157",
                facts.get("input"));
        assertEquals("text=450 largeText=300 component=300", facts.get("thresholds"));
        assertEquals("findings=0 items=0", facts.get("omitted"));
        assertEquals(
                "screen=main_menu id=divider kind=component size=- fg=#404040 bg=#202020 ratio=157 req=300 prot=157 deut=157"
                        + " trit=157 file=" + FILE,
                facts.get("item1"));
        assertEquals(
                "screen=hud id=health_icon kind=component size=- fg=#ff0000 bg=#004000 ratio=302 req=300 prot=181 deut=390"
                        + " trit=303 file=" + FILE,
                facts.get("item2"));
        assertEquals(
                "screen=settings id=caption_large kind=text size=large fg=#959595 bg=#ffffff ratio=299 req=300 prot=299"
                        + " deut=299 trit=299 file=" + FILE,
                facts.get("item3"));
        assertEquals(
                "screen=hud id=danger_label kind=text size=normal fg=#ff0000 bg=#000000 ratio=525 req=450 prot=328 deut=656"
                        + " trit=525 file=" + FILE,
                facts.get("item4"));
        assertEquals(
                "screen=main_menu id=error_text kind=text size=normal fg=#ff0000 bg=#202020 ratio=407 req=450 prot=254 deut=509"
                        + " trit=408 file=" + FILE,
                facts.get("item5"));
        assertEquals(
                "screen=settings id=label_hint kind=text size=normal fg=#777777 bg=#ffffff ratio=447 req=450 prot=447 deut=447"
                        + " trit=447 file=" + FILE,
                facts.get("item6"));
        assertEquals(
                "severity=high code=ui_contrast.component_contrast_low elementId=divider ratioHundredths=157"
                        + " requiredHundredths=300 screenId=main_menu path=" + FILE,
                facts.get("finding1"));
        assertEquals(
                "severity=high code=ui_contrast.cvd_collapse elementId=health_icon ratioHundredths=302 requiredHundredths=300"
                        + " screenId=hud simulatedRatioHundredths=181 visionMode=protanopia path=" + FILE,
                facts.get("finding2"));
        assertEquals(
                "severity=high code=ui_contrast.text_contrast_low elementId=caption_large ratioHundredths=299"
                        + " requiredHundredths=300 screenId=settings sizeClass=large path=" + FILE,
                facts.get("finding3"));
        assertEquals(
                "severity=medium code=ui_contrast.cvd_collapse elementId=danger_label ratioHundredths=525"
                        + " requiredHundredths=450 screenId=hud simulatedRatioHundredths=328 visionMode=protanopia path=" + FILE,
                facts.get("finding4"));
        assertEquals(
                "severity=medium code=ui_contrast.text_contrast_low elementId=error_text ratioHundredths=407"
                        + " requiredHundredths=450 screenId=main_menu sizeClass=normal path=" + FILE,
                facts.get("finding5"));
        assertEquals(
                "severity=medium code=ui_contrast.text_contrast_low elementId=label_hint ratioHundredths=447"
                        + " requiredHundredths=450 screenId=settings sizeClass=normal path=" + FILE,
                facts.get("finding6"));
    }

    @Test
    void theCompleteSample_hasNoItemAndNoFindingFact() throws Exception {
        Map<String, String> facts = byLabel(MODULE.prompt(inputOf(SampleUiExports.complete())));

        assertEquals(List.of("input", "thresholds", "omitted"), List.copyOf(facts.keySet()));
        assertEquals(
                "exports=1/1 invalid=0 empty=0 screens=2 textElements=6 componentElements=2 exemptElements=1 failing=0"
                        + " collapsing=0 level=AA worstRatioHundredths=303",
                facts.get("input"));
        assertEquals("findings=0 items=0", facts.get("omitted"));
    }

    /** The documented limit of docs/ui-contrast.md 6: the sum is over the described screens (at most 8). */
    @Test
    void withMoreThanEightScreens_theCollapsingOfTheInputFactCountsOnlyTheDescribedScreens() {
        List<Object> screens = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            screens.add(Map.of("id", "s" + i, "judged", 1L, "failing", 0L, "collapsing", 1L));
        }
        Map<String, Object> export = new LinkedHashMap<>(Map.of("path", "x", "state", "ok", "screens", 10L, "screensOmitted", 2L));
        export.put("collapsing", Map.of("protanopia", 10L, "deuteranopia", 0L, "tritanopia", 0L));
        export.put("screenList", screens);

        String input = byLabel(ReportFacts.prompt(input(Map.of("exports", List.of(export)), List.of()))).get("input");

        assertTrue(input.contains(" collapsing=8 "), "10 elements collapse, the 8 described screens say 8: " + input);
    }

    @Test
    void aRunWithoutAResultDocument_hasNoThresholdsAndSaysNothingAboutTheInput() {
        Map<String, String> facts = byLabel(ReportFacts.prompt(input(Map.of(), List.of())));

        assertEquals(List.of("input", "omitted"), List.copyOf(facts.keySet()));
        assertEquals(
                "exports=0/0 invalid=0 empty=0 screens=0 textElements=0 componentElements=0 exemptElements=0 failing=0"
                        + " collapsing=0 level= worstRatioHundredths=-",
                facts.get("input"));
    }

    @Test
    void invalidAndEmptyExportsAreCountedAndTheLabelsOfTheFirstExportThatHasThemAreListedCut() {
        String engine = "e".repeat(80);
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("name", "N");
        labels.put("engine", engine);
        labels.put("build", "0.2.1");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exportsTotal", 4L);
        result.put("exportsAnalyzed", 3L);
        result.put("thresholds", Map.of("level", "AAA", "textHundredths", 700L, "largeTextHundredths", 450L, "componentHundredths", 300L));
        Map<String, Object> noLabels = new LinkedHashMap<>(Map.of("path", "a", "state", "invalid", "screens", 0L));
        noLabels.put("export", null);
        Map<String, Object> labelled = new LinkedHashMap<>(Map.of("path", "b", "state", "ok", "screens", 2L, "textElements", 5L));
        labelled.put("export", labels);
        labelled.put("failingText", 2L);
        labelled.put("worstRatioHundredths", 250L);
        Map<String, Object> empty = new LinkedHashMap<>(Map.of("path", "c", "state", "empty", "screens", 1L));
        empty.put("export", Map.of("name", "x"));
        result.put("exports", List.of(noLabels, labelled, empty));

        Map<String, String> facts = byLabel(ReportFacts.prompt(input(result, List.of())));

        assertEquals(
                "exports=3/4 invalid=1 empty=1 screens=3 textElements=5 componentElements=0 exemptElements=0 failing=2"
                        + " collapsing=0 level=AAA worstRatioHundredths=250 engine=" + "e".repeat(60) + " build=0.2.1",
                facts.get("input"));
        assertEquals("text=700 largeText=450 component=300", facts.get("thresholds"));
    }

    @Test
    void withMoreFindingsAndItemsThanTheFactsHold_thenTheOmittedFactCountsWhatIsLeftOut() {
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            items.add(item("e" + i, false, 100L + i, 0, 0, 0));
        }
        Map<String, Object> export = new LinkedHashMap<>(Map.of("path", "x.ui-contrast.json", "state", "ok"));
        export.put("items", items);
        List<StoredFinding> findings = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            findings.add(finding("ui_contrast.component_contrast_low", Severity.HIGH, "x.ui-contrast.json", Map.of("elementId", "e" + i)));
        }

        ReportPrompt prompt = ReportFacts.prompt(input(Map.of("exports", List.of(export)), findings));

        Map<String, String> facts = byLabel(prompt);
        assertEquals("findings=4 items=2", facts.get("omitted"));
        assertTrue(facts.containsKey("item10"));
        assertFalse(facts.containsKey("item11"));
        assertTrue(facts.containsKey("finding16"));
        assertFalse(facts.containsKey("finding17"));
        assertEquals(2 + 10 + 16, prompt.facts().size(), "no thresholds fact: the result has none");
    }

    /** A described element of a result document with three simulated ratios, the first {@code collapses} ones collapsing. */
    private static Map<String, Object> item(String id, boolean passes, long ratio, long prot, long deut, long trit) {
        Map<String, Object> simulated = new LinkedHashMap<>();
        long[] ratios = {prot, deut, trit};
        String[] modes = {"protanopia", "deuteranopia", "tritanopia"};
        for (int m = 0; m < 3; m++) {
            simulated.put(modes[m], Map.of("fg", "#000000", "bg", "#ffffff", "ratioHundredths", ratios[m], "collapses", ratios[m] > 0 && passes));
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("screenId", "s");
        item.put("id", id);
        item.put("kind", "component");
        item.put("sizeClass", null);
        item.put("fg", "#000000");
        item.put("bg", "#ffffff");
        item.put("ratioHundredths", ratio);
        item.put("requiredHundredths", 300L);
        item.put("passes", passes);
        item.put("simulated", simulated);
        return item;
    }

    @Test
    void anElementThatPassesAndDoesNotCollapseIsNotAFact_andTheLowestRelevantRatioComesFirst() {
        Map<String, Object> export = new LinkedHashMap<>(Map.of("path", "x", "state", "ok"));
        export.put("items", List.of(
                item("fine", true, 900, 0, 0, 0),
                item("fails_late", false, 250, 250, 250, 250),
                item("collapses", true, 500, 120, 180, 0),
                item("fails_early", false, 250, 250, 250, 250)));

        Map<String, String> facts = byLabel(ReportFacts.prompt(input(Map.of("exports", List.of(export)), List.of())));

        assertTrue(facts.get("item1").startsWith("screen=s id=collapses "), facts.get("item1"));
        assertTrue(facts.get("item2").startsWith("screen=s id=fails_late "), "equal ratios keep the order of the document: " + facts.get("item2"));
        assertTrue(facts.get("item3").startsWith("screen=s id=fails_early "));
        assertFalse(facts.containsKey("item4"));
        assertEquals("findings=0 items=0", facts.get("omitted"));
    }

    @Test
    void everyValueIsCutAtThreeHundredAndSixtyCharactersAndNeverInsideASurrogatePair() {
        String clef = new String(Character.toChars(0x1D11E));
        String path = clef.repeat(500) + ".ui-contrast.json";

        List<ReportFact> facts = ReportFacts.prompt(input(
                        Map.of(),
                        List.of(finding("ui_contrast.export_empty", Severity.MEDIUM, path, Map.of()))))
                .facts();

        String value = facts.get(facts.size() - 1).value();
        assertEquals(360, value.codePointCount(0, value.length()));
        assertTrue(value.startsWith("severity=medium code=ui_contrast.export_empty path=" + clef));
        assertFalse(Character.isHighSurrogate(value.charAt(value.length() - 1)));
    }

    /** The widest values (docs/ui-contrast.md 6): the path alone loses characters, never a param of a fact. */
    @Test
    void theWorstCaseNeverCutsAParamOfAFactOnlyThePathAtTheEnd() {
        String path = "p".repeat(2000) + ".ui-contrast.json";
        String screen = "s".repeat(64);
        String element = "e".repeat(64);
        Map<String, Object> wide = item(element, false, 2100L, 2100L, 2100L, 2100L);
        wide.put("screenId", screen);
        wide.put("requiredHundredths", 700L);
        Map<String, Object> export = new LinkedHashMap<>(Map.of("path", path, "state", "ok"));
        export.put("items", List.of(wide));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("screenId", screen);
        params.put("elementId", element);
        params.put("visionMode", "deuteranopia");
        params.put("ratioHundredths", 2100L);
        params.put("simulatedRatioHundredths", 2100L);
        params.put("requiredHundredths", 700L);

        ReportPrompt prompt = ReportFacts.prompt(input(
                Map.of("exports", List.of(export)),
                List.of(finding("ui_contrast.cvd_collapse", Severity.HIGH, path, params))));

        Map<String, String> facts = byLabel(prompt);
        String itemFact = facts.get("item1");
        String upToFile = itemFact.substring(0, itemFact.indexOf("file=") + 5);
        assertTrue(upToFile.length() <= 243, "up to file= is " + upToFile.length());
        assertTrue(itemFact.contains("file=ppp"), itemFact);
        assertTrue(itemFact.length() - upToFile.length() >= 62, "at least 62 characters of the path remain");
        String findingFact = facts.get("finding1");
        String upToPath = findingFact.substring(0, findingFact.indexOf("path=") + 5);
        assertTrue(upToPath.length() <= 298, "up to path= is " + upToPath.length());
        assertTrue(findingFact.length() - upToPath.length() >= 62, "at least 62 characters of the path remain");
        for (String name : params.keySet()) {
            assertTrue(findingFact.contains(name + "="), name + " in " + findingFact);
        }
        for (ReportFact fact : prompt.facts()) {
            assertTrue(fact.value().codePointCount(0, fact.value().length()) <= 360, fact.label());
        }
    }

    @Test
    void theParamsAreWrittenByNameAndANullIsLeftOut() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("requiredHundredths", 450L);
        params.put("elementId", "a");
        params.put("sizeClass", null);

        ReportPrompt prompt = ReportFacts.prompt(input(
                Map.of(), List.of(finding("ui_contrast.text_contrast_low", Severity.HIGH, null, params))));

        assertEquals("severity=high code=ui_contrast.text_contrast_low elementId=a requiredHundredths=450", byLabel(prompt).get("finding1"));
    }

    @Test
    void findingsAreOrderedBySeverityThenCodeThenPathThenParams() {
        List<StoredFinding> findings = new ArrayList<>();
        findings.add(finding("ui_contrast.export_empty", Severity.MEDIUM, "a", Map.of()));
        findings.add(finding("ui_contrast.component_contrast_low", Severity.HIGH, "b", Map.of("elementId", "z")));
        findings.add(finding("ui_contrast.component_contrast_low", Severity.HIGH, "a", Map.of("elementId", "z")));
        findings.add(finding("ui_contrast.component_contrast_low", Severity.HIGH, "a", Map.of("elementId", "y")));
        findings.add(finding("ui_contrast.exports_not_analyzed", Severity.MEDIUM, null, Map.of("maxExports", 4L)));

        ReportPrompt prompt = ReportFacts.prompt(input(Map.of(), findings));

        List<String> values = prompt.facts().stream()
                .filter(fact -> fact.label().startsWith("finding"))
                .map(ReportFact::value)
                .toList();
        assertEquals(
                List.of(
                        "severity=high code=ui_contrast.component_contrast_low elementId=y path=a",
                        "severity=high code=ui_contrast.component_contrast_low elementId=z path=a",
                        "severity=high code=ui_contrast.component_contrast_low elementId=z path=b",
                        "severity=medium code=ui_contrast.export_empty path=a",
                        "severity=medium code=ui_contrast.exports_not_analyzed maxExports=4"),
                values);
    }

    @Test
    void theSamePromptComesFromTheSameInputInAnyLocale() throws Exception {
        EnrichmentInput input = inputOf(SampleUiExports.broken());
        ReportPrompt baseline = ReportFacts.prompt(input);
        Locale locale = Locale.getDefault();
        try {
            for (String tag : List.of("tr-TR", "ar-EG", "de-DE")) {
                Locale.setDefault(Locale.forLanguageTag(tag));
                assertEquals(baseline.facts(), ReportFacts.prompt(input).facts(), tag);
                assertEquals(baseline.instruction(), ReportFacts.prompt(input).instruction(), tag);
            }
        } finally {
            Locale.setDefault(locale);
        }
    }
}
