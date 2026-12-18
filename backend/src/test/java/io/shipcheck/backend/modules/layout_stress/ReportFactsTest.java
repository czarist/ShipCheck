package io.shipcheck.backend.modules.layout_stress;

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
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The question of the AI summary of Layout Stress (docs/layout-stress.md, section 6): the instruction, the facts, their order
 * and their size, from the stored result and findings of the sample exports of section 8 and from made-up ones, and the
 * golden prompt of the broken sample. The expected facts are worked by hand from 8.4.
 */
@Tag("unit")
class ReportFactsTest {

    private static final LayoutStressModule MODULE = new LayoutStressModule();
    private static final String FILE = "layouts.layout-stress.json";

    private static EnrichmentInput inputOf(byte[] export) throws InterruptedException {
        Outcome outcome = ModuleTestKit.run(MODULE, Map.of(SampleLayoutExports.NAME, export));
        return ModuleTestKit.enrichment(LayoutStressModule.ID, LayoutStressModule.VERSION, outcome);
    }

    private static Map<String, String> byLabel(ReportPrompt prompt) {
        Map<String, String> facts = new LinkedHashMap<>();
        prompt.facts().forEach(fact -> assertNull(facts.put(fact.label(), fact.value()), "a label is used once: " + fact.label()));
        return facts;
    }

    private static EnrichmentInput input(Map<String, Object> result, List<StoredFinding> findings) {
        return new EnrichmentInput("018f0000-0000-7000-8000-000000000001", "layout_stress", "0.1.0", result, findings);
    }

    @Test
    void theModuleHasAnAiSummaryBecauseItImplementsTheSpi() {
        assertTrue(MODULE instanceof ReportEnricher);
    }

    @Test
    void theInstructionIsTheConstantOfTheFormatDocumentAndItsIdIsVersioned() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleLayoutExports.broken()));

        assertEquals("layout_stress.report/1", prompt.instructionId());
        assertEquals(ReportFacts.INSTRUCTION, prompt.instruction());
        assertTrue(prompt.instruction().startsWith("You are helping a game developer read the result of a layout check of user interface boxes"));
        assertTrue(prompt.instruction().endsWith("Do not invent element or screen names."));
        assertTrue(prompt.instruction().contains("at most 250 words"));
        assertTrue(prompt.instruction().contains("as a hypothesis to check in the game, not as a fact"));
        assertTrue(prompt.instruction().contains(
                "You must not propose specific coordinates, sizes or pixel values, decide which elements are decoration or interactive, suggest changing what the game declared, or give a command or code."));
        assertTrue(prompt.instruction().contains("(a permille is a part of a thousand: 777 means 77.7 percent)"));
        assertFalse(prompt.instruction().contains("use_button"), "the instruction carries no element of a file");
    }

    /** The golden prompt: the facts of the broken sample, exactly (docs/layout-stress.md 8.4 and section 6). */
    @Test
    void theBrokenSample_hasTheExactFactsOfTheFormat() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleLayoutExports.broken()));

        List<String> expected = List.of(
                "input=exports=1/1 invalid=0 empty=0 layouts=4 elements=21 judged=16 interactive=11 failing=11 level=AA minTargetPx=24",
                "files=1=" + FILE,
                "thresholds=minTargetPx=24 overlapMinPercent=10",
                "omitted=findings=0 items=0",
                // the elements that a high finding names come first, in the order of the document
                "item1=export=1 layout=inventory@3440x1440 id=use_button kind=button interactive=yes box=3400,1040,180,56 issues=outsideViewport+clipped",
                "item2=export=1 layout=hud@1280x720 id=shop_button kind=button interactive=yes box=700,500,40,40 issues=covered",
                "item3=export=1 layout=inventory@1280x720 id=use_button kind=button interactive=yes box=1300,600,120,56 issues=offscreen",
                "item4=export=1 layout=inventory@3440x1440 id=title kind=text interactive=no box=1140,330,400,48 issues=textOverflow",
                "item5=export=1 layout=inventory@3440x1440 id=item_icon kind=image interactive=no box=-20,400,96,96 issues=outsideViewport",
                "item6=export=1 layout=hud@1280x720 id=health_text kind=text interactive=no box=40,36,200,32 issues=outsideSafeArea",
                "item7=export=1 layout=hud@1280x720 id=heal_button kind=button interactive=yes box=500,600,100,48 issues=overlap",
                "item8=export=1 layout=hud@1280x720 id=buff_button kind=button interactive=yes box=560,600,100,48 issues=overlap",
                "finding1=severity=high code=layout_stress.element_offscreen export=1 elementId=use_button screenId=inventory viewportHeightPx=720 viewportWidthPx=1280",
                "finding2=severity=high code=layout_stress.element_outside_viewport export=1 elementId=use_button outsideViewportPermille=777 screenId=inventory viewportHeightPx=1440 viewportWidthPx=3440",
                "finding3=severity=high code=layout_stress.element_clipped export=1 clippedPermille=1000 elementId=use_button screenId=inventory viewportHeightPx=1440 viewportWidthPx=3440",
                "finding4=severity=high code=layout_stress.interactive_covered export=1 coveringElementId=shop_popup_button elementId=shop_button screenId=hud viewportHeightPx=720 viewportWidthPx=1280",
                "finding5=severity=high code=layout_stress.target_too_small export=1 elementId=mute_button heightPx=10 requiredPx=24 screenId=hud viewportHeightPx=720 viewportWidthPx=1280 widthPx=10",
                "finding6=severity=medium code=layout_stress.element_outside_viewport export=1 elementId=item_icon outsideViewportPermille=208 screenId=inventory viewportHeightPx=1440 viewportWidthPx=3440",
                "finding7=severity=medium code=layout_stress.element_outside_safe_area export=1 elementId=health_text outsideSafeAreaPermille=120 screenId=hud viewportHeightPx=720 viewportWidthPx=1280",
                "finding8=severity=medium code=layout_stress.interactive_overlap export=1 elementId=heal_button otherElementId=buff_button overlapPermille=400 screenId=hud viewportHeightPx=720 viewportWidthPx=1280",
                "finding9=severity=medium code=layout_stress.target_too_small export=1 elementId=menu_button heightPx=20 requiredPx=24 screenId=hud viewportHeightPx=720 viewportWidthPx=1280 widthPx=80",
                "finding10=severity=medium code=layout_stress.text_overflow export=1 elementId=title screenId=inventory viewportHeightPx=1440 viewportWidthPx=3440");
        List<String> actual = new ArrayList<>();
        for (ReportFact fact : prompt.facts()) {
            actual.add(fact.label() + "=" + fact.value());
        }
        assertEquals(expected, actual);
    }

    @Test
    void theCompleteSample_hasOnlyTheCountsAndTheConstants() throws Exception {
        Map<String, String> facts = byLabel(MODULE.prompt(inputOf(SampleLayoutExports.complete())));

        assertEquals(
                List.of("input", "files", "thresholds", "omitted"),
                List.copyOf(facts.keySet()));
        assertEquals("exports=1/1 invalid=0 empty=0 layouts=3 elements=19 judged=14 interactive=5 failing=0 level=AA minTargetPx=24", facts.get("input"));
        assertEquals("findings=0 items=0", facts.get("omitted"));
    }

    @Test
    void givenAPreviousResultWithoutThresholds_whenPrompted_thenThereIsNoThresholdsFactAndNothingBreaks() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exportsTotal", 0L);
        result.put("exportsAnalyzed", 0L);
        result.put("thresholds", null);
        result.put("exports", List.of());

        Map<String, String> facts = byLabel(MODULE.prompt(input(result, List.of())));

        assertEquals(List.of("input", "omitted"), List.copyOf(facts.keySet()));
        assertEquals("exports=0/0 invalid=0 empty=0 layouts=0 elements=0 judged=0 interactive=0 failing=0 level= minTargetPx=", facts.get("input"));
        assertEquals(List.of("input", "omitted"), List.copyOf(byLabel(MODULE.prompt(input(Map.of(), List.of()))).keySet()));
    }

    // ---- the bounds ---------------------------------------------------------------------------------------------

    private static Map<String, Object> item(String id, boolean interactive, long bits) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("kind", "container");
        item.put("interactive", interactive);
        item.put("x", -1_000_000L);
        item.put("y", 1_000_000L);
        item.put("w", 1_000_000L);
        item.put("h", 1_000_000L);
        item.put("issueBits", bits);
        return item;
    }

    private static Map<String, Object> layoutOf(String screen, int width, int height, List<Object> items) {
        Map<String, Object> layout = new LinkedHashMap<>();
        layout.put("screenId", screen);
        layout.put("width", (long) width);
        layout.put("height", (long) height);
        layout.put("items", items);
        return layout;
    }

    private static Map<String, Object> exportOf(String path, List<Object> layouts) {
        Map<String, Object> export = new LinkedHashMap<>();
        export.put("path", path);
        export.put("state", "ok");
        export.put("export", Map.of("engine", "e".repeat(300), "build", "b".repeat(300)));
        export.put("layoutsTotal", 120L);
        export.put("elementsTotal", 10000L);
        export.put("judgedElements", 10000L);
        export.put("interactiveElements", 10000L);
        export.put("failingElements", 10000L);
        export.put("layouts", layouts);
        return export;
    }

    @Test
    void givenTheWidestValuesOfTheFormat_whenPrompted_thenNoFactIsCutBeforeItsLastFieldAndTheTotalIsBounded() {
        String id = "e".repeat(64);
        String screen = "s".repeat(64);
        List<Object> layouts = new ArrayList<>();
        for (int l = 0; l < 8; l++) {
            List<Object> items = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                items.add(item(id, true, 255));
            }
            layouts.add(layoutOf(screen, 32768, 32768, items));
        }
        List<Object> exports = new ArrayList<>();
        for (int e = 0; e < 4; e++) {
            exports.add(exportOf("p".repeat(400) + e, layouts));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exportsTotal", 4L);
        result.put("exportsAnalyzed", 4L);
        result.put("thresholds", Map.of("level", "AAA", "minTargetPx", 44L, "overlapMinPercent", 10L));
        result.put("exports", exports);
        List<StoredFinding> findings = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("screenId", screen);
            params.put("viewportWidthPx", 32768L);
            params.put("viewportHeightPx", 32768L);
            params.put("elementId", id);
            params.put("otherElementId", id);
            params.put("overlapPermille", 1000L);
            findings.add(new StoredFinding("layout_stress.interactive_overlap", Severity.MEDIUM, "p".repeat(400) + "0", null, params, null));
        }

        ReportPrompt prompt = MODULE.prompt(input(result, findings));

        // input, files, thresholds, omitted, 10 items, 16 findings
        assertEquals(4 + 10 + 16, prompt.facts().size());
        Map<String, String> facts = byLabel(prompt);
        for (Map.Entry<String, String> fact : facts.entrySet()) {
            assertTrue(fact.getValue().codePointCount(0, fact.getValue().length()) <= 360, fact.getKey());
        }
        assertEquals("findings=4 items=118", facts.get("omitted"));
        // the widest item and the widest finding are whole: their last field is there
        assertTrue(facts.get("item1").endsWith("issues=offscreen+outsideViewport+outsideSafeArea+clipped+overlap+covered+tooSmall+textOverflow"), facts.get("item1"));
        assertTrue(facts.get("finding1").endsWith("viewportWidthPx=32768"), facts.get("finding1"));
        assertTrue(facts.get("finding1").contains("overlapPermille=1000 screenId=" + screen), facts.get("finding1"));
        // the labels are last in the input line and are what a cut removes; the paths of files are cut at 80 code points
        assertTrue(facts.get("input").contains(" engine=" + "e".repeat(60) + " build=" + "b".repeat(60)), facts.get("input"));
        assertEquals(4 * (2 + 80) + 3, facts.get("files").length());
    }

    @Test
    void givenAnElementNamedByAHighFindingInAnotherLayout_whenItemsAreOrdered_thenOnlyTheSameLayoutPathAndIdMatch() {
        List<Object> first = List.of(item("a", true, 1), item("b", true, 1));
        List<Object> second = List.of(item("a", true, 1));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exportsTotal", 1L);
        result.put("exportsAnalyzed", 1L);
        result.put("thresholds", Map.of("level", "AA", "minTargetPx", 24L, "overlapMinPercent", 10L));
        result.put("exports", List.of(exportOf(FILE, List.of(layoutOf("s", 100, 100, first), layoutOf("s", 200, 200, second)))));
        // the high finding names "a" at 200x200 only
        Map<String, Object> params = Map.of("screenId", "s", "viewportWidthPx", 200L, "viewportHeightPx", 200L, "elementId", "a");
        StoredFinding high = new StoredFinding("layout_stress.element_offscreen", Severity.HIGH, FILE, null, params, null);
        StoredFinding elsewhere = new StoredFinding("layout_stress.element_offscreen", Severity.HIGH, "other.layout-stress.json", null,
                Map.of("screenId", "s", "viewportWidthPx", 100L, "viewportHeightPx", 100L, "elementId", "b"), null);

        Map<String, String> facts = byLabel(MODULE.prompt(input(result, List.of(high, elsewhere))));

        assertTrue(facts.get("item1").contains("layout=s@200x200 id=a"), facts.get("item1"));
        assertTrue(facts.get("item2").contains("layout=s@100x100 id=a"), facts.get("item2"));
        assertTrue(facts.get("item3").contains("layout=s@100x100 id=b"), facts.get("item3"));
    }

    @Test
    void givenAFindingWithNoPathAndOneOfAnotherFile_whenPrompted_thenTheExportNumberIsOnlyThereWhenItIsKnown() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exportsTotal", 5L);
        result.put("exportsAnalyzed", 4L);
        result.put("thresholds", Map.of("level", "AA", "minTargetPx", 24L, "overlapMinPercent", 10L));
        result.put("exports", List.of(exportOf("a.layout-stress.json", List.of()), exportOf("b.layout-stress.json", List.of())));
        StoredFinding noPath = new StoredFinding(
                "layout_stress.exports_not_analyzed", Severity.MEDIUM, null, null, Map.of("maxExports", 4L, "exportsTotal", 5L), null);
        StoredFinding second = new StoredFinding(
                "layout_stress.export_empty", Severity.MEDIUM, "b.layout-stress.json", null, Map.of(), null);
        StoredFinding unknown = new StoredFinding(
                "layout_stress.export_empty", Severity.MEDIUM, "zzz.layout-stress.json", null, Map.of(), null);

        Map<String, String> facts = byLabel(MODULE.prompt(input(result, List.of(unknown, second, noPath))));

        assertEquals("severity=medium code=layout_stress.export_empty export=2", facts.get("finding1"));
        assertEquals("severity=medium code=layout_stress.export_empty", facts.get("finding2"), "the file of this one is not among the exports");
        assertEquals("severity=medium code=layout_stress.exports_not_analyzed exportsTotal=5 maxExports=4", facts.get("finding3"));
    }

    private static StoredFinding stored(String code, Severity severity, String element) {
        return new StoredFinding("layout_stress." + code, severity, FILE, null,
                Map.of("screenId", "s", "viewportWidthPx", 100L, "viewportHeightPx", 100L, "elementId", element), null);
    }

    @Test
    void givenFindingsOfEveryCode_whenFactsAreBuilt_thenTheyFollowSeverityThenTheCodeOrderOf49ThenNaturalElementOrder() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exportsTotal", 1L);
        result.put("exportsAnalyzed", 1L);
        result.put("exports", List.of(exportOf(FILE, List.of(layoutOf("s", 100, 100, List.of(item("a", true, 0)))))));
        List<StoredFinding> findings = new ArrayList<>(List.of(
                new StoredFinding("layout_stress.findings_truncated", Severity.MEDIUM, FILE, null,
                        Map.of("maxFindings", 200L, "findingsTotal", 300L), null),
                stored("text_overflow", Severity.MEDIUM, "a"),
                stored("target_too_small", Severity.MEDIUM, "a"),
                stored("interactive_overlap", Severity.MEDIUM, "b10"),
                stored("interactive_overlap", Severity.MEDIUM, "b2"),
                stored("interactive_covered", Severity.MEDIUM, "a"),
                stored("element_outside_safe_area", Severity.MEDIUM, "a"),
                stored("element_clipped", Severity.MEDIUM, "a"),
                stored("element_outside_viewport", Severity.HIGH, "a"),
                stored("element_offscreen", Severity.HIGH, "a")));
        java.util.Collections.reverse(findings);

        Map<String, String> facts = byLabel(MODULE.prompt(input(result, findings)));

        List<String> codes = new ArrayList<>();
        List<String> elements = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            String line = facts.get("finding" + i);
            codes.add(line.replaceAll(".*code=layout_stress\\.(\\S+).*", "$1"));
            elements.add(line.contains("elementId=") ? line.replaceAll(".*elementId=(\\S+).*", "$1") : "-");
        }
        assertEquals(List.of("element_offscreen", "element_outside_viewport", "element_clipped", "element_outside_safe_area",
                "interactive_covered", "interactive_overlap", "interactive_overlap", "target_too_small", "text_overflow",
                "findings_truncated"), codes);
        assertEquals("b2", elements.get(5), "natural order: b2 before b10");
        assertEquals("b10", elements.get(6));
    }
}
