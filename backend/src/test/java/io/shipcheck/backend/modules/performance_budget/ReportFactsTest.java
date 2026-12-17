package io.shipcheck.backend.modules.performance_budget;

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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The question of the AI summary of Performance Budget (docs/performance-budget.md, section 6): the instruction, the facts,
 * their order and their size, from the stored result and findings of the sample captures of section 8 and from made-up ones,
 * and the golden prompt of the broken sample.
 */
@Tag("unit")
class ReportFactsTest {

    private static final PerformanceBudgetModule MODULE = new PerformanceBudgetModule();

    private static EnrichmentInput inputOf(byte[] capture) throws InterruptedException {
        Outcome outcome = ModuleTestKit.run(MODULE, Map.of(SampleCaptures.NAME, capture));
        return ModuleTestKit.enrichment(PerformanceBudgetModule.ID, PerformanceBudgetModule.VERSION, outcome);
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
        return new EnrichmentInput("018f0000-0000-7000-8000-000000000001", "performance_budget", "0.1.0", result, findings);
    }

    @Test
    void theModuleHasAnAiSummaryBecauseItImplementsTheSpi() {
        assertTrue(MODULE instanceof ReportEnricher);
    }

    @Test
    void theInstructionIsTheConstantOfTheFormatDocumentAndItsIdIsVersioned() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleCaptures.broken()));

        assertEquals("performance_budget.report/1", prompt.instructionId());
        assertEquals(ReportFacts.INSTRUCTION, prompt.instruction());
        assertTrue(prompt.instruction().startsWith("You are helping a game developer read the result of a performance budget check."));
        assertTrue(prompt.instruction().endsWith("Do not invent scene names."));
        assertTrue(prompt.instruction().contains("at most 250 words"));
        assertTrue(prompt.instruction().contains("hypothesis to check with a profiler, not as a fact"));
        assertTrue(prompt.instruction().contains("you must not give a command or code"));
        assertFalse(prompt.instruction().contains("playtest"));
    }

    /** The golden prompt: the facts of the broken sample, exactly (docs/performance-budget.md 8.4 and section 6). */
    @Test
    void theBrokenSample_hasTheExactFactsOfTheFormat() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleCaptures.broken()));

        assertEquals(
                List.of("input", "thresholds", "omitted", "scene1", "scene2", "scene3",
                        "finding1", "finding2", "finding3", "finding4", "finding5"),
                prompt.facts().stream().map(ReportFact::label).toList());
        Map<String, String> facts = byLabel(prompt);
        assertEquals("captures=1/1 invalid=0 empty=0 frames=3250 maxDurationMs=69260", facts.get("input"));
        assertEquals("minFps=30 sustainMs=1000 spikeMs=100 maxSpikes=0", facts.get("thresholds"));
        assertEquals("findings=0 scenes=0", facts.get("omitted"));
        // the scene with the most findings first (three), then the one with two, then the clean one
        assertEquals(
                "scene=boss_arena frames=1000 ftP95Ms=40 ftMaxMs=40 lowFpsRuns=1 longestLowFpsMs=6320 lowestFps=25 spikes=0"
                        + " dcP95=3400 memPeakMiB=900 ft16=20,20,20,20,20,20,40,40,40,20,20,20,20,20,20,20"
                        + " file=playtest.perf-capture.json",
                facts.get("scene1"));
        assertEquals(
                "scene=forest frames=2000 ftP95Ms=20 ftMaxMs=150 spikes=2 dcP95=1200 memPeakMiB=699 growthMiBPerMin=150"
                        + " ft16=150,20,20,20,20,20,20,20,20,20,20,20,20,20,20,150 file=playtest.perf-capture.json",
                facts.get("scene2"));
        assertEquals(
                "scene=menu frames=250 ftP95Ms=20 ftMaxMs=20 spikes=0 dcP95=200 memPeakMiB=300"
                        + " ft16=20,20,20,20,20,20,20,20,20,20,20,20,20,20,20,20 file=playtest.perf-capture.json",
                facts.get("scene3"));
        assertEquals(
                "severity=medium code=performance_budget.capture_gap firstFrameIndex=3051 gaps=1 longestGapMs=1000"
                        + " sceneId=boss_arena startMs=65280 path=playtest.perf-capture.json",
                facts.get("finding1"));
        assertEquals(
                "severity=medium code=performance_budget.draw_calls_over drawCallsP95=3400 firstFrameIndex=2630"
                        + " maxDrawCalls=3000 peakDrawCalls=3400 sceneId=boss_arena startMs=52860 path=playtest.perf-capture.json",
                facts.get("finding2"));
        assertEquals(
                "severity=medium code=performance_budget.frame_spikes firstFrameIndex=300 maxSpikes=0 sceneId=forest"
                        + " spikeFrames=2 spikeMs=100 startMs=6000 worstFrameMs=150 path=playtest.perf-capture.json",
                facts.get("finding3"));
        assertEquals(
                "severity=medium code=performance_budget.low_fps_sustained firstFrameIndex=2652 longestLowFpsMs=6320"
                        + " lowFpsRuns=1 lowestFps=25 minFps=45 sceneId=boss_arena startMs=53340 sustainMs=2000"
                        + " path=playtest.perf-capture.json",
                facts.get("finding4"));
        assertEquals(
                "severity=medium code=performance_budget.memory_growth firstFrameIndex=250 growthBytesPerMinute=157286400"
                        + " maxGrowthBytesPerMinute=62914560 memoryEndBytes=727711744 memoryStartBytes=633339904"
                        + " sceneId=forest startMs=5000 path=playtest.perf-capture.json",
                facts.get("finding5"));
    }

    @Test
    void theCompleteSample_hasNoFindingFactAndThreeScenes() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleCaptures.complete()));

        assertEquals(3 + 3, prompt.facts().size());
        Map<String, String> facts = byLabel(prompt);
        assertEquals("findings=0 scenes=0", facts.get("omitted"));
        assertTrue(facts.get("scene1").startsWith("scene=menu "), "no finding: the order of the document");
        assertFalse(facts.get("scene2").contains("growthMiBPerMin"), "a rate that is null is left out");
    }

    @Test
    void aRunWithoutAResultDocument_hasNoThresholdsAndSaysNothingAboutTheInput() {
        ReportPrompt prompt = ReportFacts.prompt(input(Map.of(), List.of()));

        assertEquals(List.of("input", "omitted"), prompt.facts().stream().map(ReportFact::label).toList());
        assertEquals("captures=0/0 invalid=0 empty=0 frames=0 maxDurationMs=0", byLabel(prompt).get("input"));
    }

    @Test
    void invalidAndEmptyCapturesAreCountedAndTheLabelsOfTheFirstCaptureThatHasThemAreListedCut() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("capturesTotal", 3L);
        result.put("capturesAnalyzed", 3L);
        Map<String, Object> invalid = new LinkedHashMap<>();
        invalid.put("path", "a.perf-capture.json");
        invalid.put("state", "invalid");
        invalid.put("capture", null);
        Map<String, Object> named = new LinkedHashMap<>();
        named.put("path", "a2.perf-capture.json");
        named.put("state", "ok");
        named.put("capture", Map.of("name", "only a name"));
        Map<String, Object> labelled = new LinkedHashMap<>();
        labelled.put("path", "b.perf-capture.json");
        labelled.put("state", "ok");
        labelled.put("frames", 7L);
        labelled.put("durationMs", 9L);
        labelled.put("capture", Map.of("engine", "e".repeat(100), "hardware", "Steam Deck"));
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("path", "c.perf-capture.json");
        empty.put("state", "empty");
        empty.put("capture", Map.of("engine", "other"));
        result.put("captures", List.of(invalid, named, labelled, empty));

        String line = byLabel(ReportFacts.prompt(input(result, List.of()))).get("input");

        assertEquals(
                "captures=3/3 invalid=1 empty=1 frames=7 maxDurationMs=9 engine=" + "e".repeat(60) + " hardware=Steam Deck", line);
    }

    @Test
    void withMoreFindingsAndScenesThanTheFactsHold_thenTheOmittedFactCountsWhatIsLeftOut() {
        List<StoredFinding> findings = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            findings.add(finding("performance_budget.scene_not_captured", Severity.MEDIUM, "p.perf-capture.json", Map.of("sceneId", "s" + i)));
        }
        List<Object> scenes = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            scenes.add(Map.of("id", "s" + i, "frames", 1L));
        }
        Map<String, Object> capture = new LinkedHashMap<>();
        capture.put("path", "p.perf-capture.json");
        capture.put("state", "ok");
        capture.put("scenes", scenes);

        ReportPrompt prompt = ReportFacts.prompt(input(Map.of("captures", List.of(capture)), findings));

        assertEquals("findings=4 scenes=2", byLabel(prompt).get("omitted"));
        assertEquals(2 + 10 + 16, prompt.facts().size());
        assertEquals("finding16", prompt.facts().get(prompt.facts().size() - 1).label());
        assertEquals("scene10", prompt.facts().get(11).label());
    }

    @Test
    void everyValueIsCutAtThreeHundredAndSixtyCharactersAndNeverInsideASurrogatePair() {
        String clef = new String(Character.toChars(0x1D11E));
        String cut = ReportFacts.cut(clef.repeat(400));

        assertEquals(360, cut.codePointCount(0, cut.length()));
        assertEquals("abc", ReportFacts.cut("abc"));
        Map<String, Object> capture = new LinkedHashMap<>();
        capture.put("path", clef.repeat(400));
        capture.put("state", "ok");
        capture.put("scenes", List.of(Map.of("id", "a", "frames", 1L)));
        ReportPrompt prompt = ReportFacts.prompt(input(Map.of("captures", List.of(capture)), List.of()));
        String scene = byLabel(prompt).get("scene1");
        assertEquals(360, scene.codePointCount(0, scene.length()));
        assertTrue(scene.startsWith("scene=a frames=1 file="), scene);
    }

    @Test
    void theWorstCaseNeverCutsAParamOfAFactOnlyThePathAtTheEnd() {
        String id = "s".repeat(32);
        Map<String, Object> low = new LinkedHashMap<>();
        low.put("runs", 999_999L);
        low.put("longestMs", 99_999_999L);
        low.put("lowestFps", 1000L);
        Map<String, Object> memory = new LinkedHashMap<>();
        memory.put("peakBytes", (1L << 40) - 1);
        memory.put("growthBytesPerMinute", (1L << 53) - 1);
        List<Object> slots = new ArrayList<>(Collections.nCopies(16, 60_000_000L));
        Map<String, Object> scene = new LinkedHashMap<>();
        scene.put("id", id);
        scene.put("frames", 250_000L);
        scene.put("frameTimeUs", Map.of("p95", 60_000_000L, "max", 60_000_000L));
        scene.put("lowFps", low);
        scene.put("spikes", Map.of("frames", 250_000L));
        scene.put("drawCalls", Map.of("p95", 100_000_000L));
        scene.put("memory", memory);
        scene.put("strip", Map.of("maxUs", slots));
        Map<String, Object> capture = new LinkedHashMap<>();
        capture.put("path", "p".repeat(1000));
        capture.put("state", "ok");
        capture.put("scenes", List.of(scene));
        Map<String, Object> growth = new LinkedHashMap<>();
        growth.put("sceneId", id);
        growth.put("maxGrowthBytesPerMinute", (1L << 53) - 1);
        growth.put("growthBytesPerMinute", (1L << 53) - 1);
        growth.put("memoryStartBytes", (1L << 40) - 1);
        growth.put("memoryEndBytes", (1L << 40) - 1);
        growth.put("firstFrameIndex", 249_999L);
        growth.put("startMs", (1L << 53) - 1);
        StoredFinding found = finding("performance_budget.memory_growth", Severity.HIGH, "p".repeat(1000), growth);

        ReportPrompt prompt = ReportFacts.prompt(input(Map.of("captures", List.of(capture)), List.of(found)));

        String sceneFact = byLabel(prompt).get("scene1");
        String findingFact = byLabel(prompt).get("finding1");
        assertTrue(sceneFact.indexOf(" file=") <= 320, "the scene fact without its path is " + sceneFact.indexOf(" file="));
        assertTrue(findingFact.indexOf(" path=") <= 300, "the finding fact without its path is " + findingFact.indexOf(" path="));
        assertTrue(sceneFact.contains(" ft16=" + "60000,".repeat(15) + "60000 file="), sceneFact);
        assertTrue(findingFact.contains("startMs=9007199254740991 path="), findingFact);
        assertEquals(360, sceneFact.codePointCount(0, sceneFact.length()));
        assertEquals(360, findingFact.codePointCount(0, findingFact.length()));
    }

    @Test
    void theParamsAreWrittenByNameAndANullIsLeftOut() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("startMs", 5L);
        params.put("gaps", 1L);
        params.put("sceneId", "a");
        params.put("none", null);

        ReportPrompt prompt = ReportFacts.prompt(
                input(Map.of(), List.of(finding("performance_budget.capture_gap", Severity.MEDIUM, null, params))));

        assertEquals("severity=medium code=performance_budget.capture_gap gaps=1 sceneId=a startMs=5", byLabel(prompt).get("finding1"));
    }

    @Test
    void findingsAreOrderedBySeverityThenCodeThenPathThenParams() {
        List<StoredFinding> findings = List.of(
                finding("performance_budget.capture_gap", Severity.MEDIUM, "b", Map.of("sceneId", "z")),
                finding("performance_budget.capture_gap", Severity.MEDIUM, "b", Map.of("sceneId", "a")),
                finding("performance_budget.capture_gap", Severity.MEDIUM, null, Map.of("sceneId", "m")),
                finding("performance_budget.capture_invalid", Severity.HIGH, "a", Map.of("captureProblem", "syntax")));

        Map<String, String> facts = byLabel(ReportFacts.prompt(input(Map.of(), findings)));

        assertTrue(facts.get("finding1").contains("capture_invalid"));
        assertTrue(facts.get("finding2").contains("sceneId=m"));
        assertTrue(facts.get("finding3").contains("sceneId=a"));
        assertTrue(facts.get("finding4").contains("sceneId=z"));
    }

    @Test
    void theSamePromptComesFromTheSameInputInAnyLocaleAndAnyOrderOfFindings() throws Exception {
        EnrichmentInput input = inputOf(SampleCaptures.broken());
        ReportPrompt baseline = ReportFacts.prompt(input);
        Locale locale = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals(baseline, ReportFacts.prompt(input));
            List<StoredFinding> reversed = new ArrayList<>(input.findings());
            Collections.reverse(reversed);
            assertEquals(
                    baseline,
                    ReportFacts.prompt(new EnrichmentInput(input.runId(), input.moduleId(), input.moduleVersion(), input.result(), reversed)));
        } finally {
            Locale.setDefault(locale);
        }
    }
}
