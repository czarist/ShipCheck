package io.shipcheck.backend.modules.session_stability;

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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The question of the AI summary of Session Stability (docs/session-stability.md, section 6): the instruction, the facts, their
 * order and their size, from the stored result and findings of the sample sessions of section 8 and from made-up ones, and
 * the golden prompt of the broken sample. The expected facts are worked by hand from 8.4.
 */
@Tag("unit")
class ReportFactsTest {

    private static final SessionStabilityModule MODULE = new SessionStabilityModule();
    private static final String FILE = "soak.session-stability.json";

    private static EnrichmentInput inputOf(byte[] session) throws InterruptedException {
        Outcome outcome = ModuleTestKit.run(MODULE, Map.of(SampleSessions.NAME, session));
        return ModuleTestKit.enrichment(SessionStabilityModule.ID, SessionStabilityModule.VERSION, outcome);
    }

    private static Map<String, String> byLabel(ReportPrompt prompt) {
        Map<String, String> facts = new LinkedHashMap<>();
        prompt.facts().forEach(fact -> assertNull(facts.put(fact.label(), fact.value()), "a label is used once: " + fact.label()));
        return facts;
    }

    private static EnrichmentInput input(Map<String, Object> result, List<StoredFinding> findings) {
        return new EnrichmentInput("018f0000-0000-7000-8000-000000000001", "session_stability", "0.1.0", result, findings);
    }

    @Test
    void theModuleHasAnAiSummaryBecauseItImplementsTheSpi() {
        assertTrue(MODULE instanceof ReportEnricher);
    }

    @Test
    void theInstructionIsTheConstantOfTheFormatDocumentAndItsIdIsVersioned() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleSessions.broken()));

        assertEquals("session_stability.report/1", prompt.instructionId());
        assertEquals(ReportFacts.INSTRUCTION, prompt.instruction());
        assertTrue(prompt.instruction().startsWith("You are helping a game developer read the result of a stability check of a long play session."));
        assertTrue(prompt.instruction().endsWith("Do not invent resource names."));
        assertTrue(prompt.instruction().contains("at most 250 words"));
        assertTrue(prompt.instruction().contains("Mark every cause as a hypothesis to check in the game, not as a fact"));
        assertTrue(prompt.instruction().contains("growth over a window is evidence and not proof of a leak"));
        assertTrue(prompt.instruction().contains(
                "You must not change what the facts say, make up a rate or a time, estimate when the game would run out of memory, or give a command or code."));
        assertFalse(prompt.instruction().contains("process_memory"), "the instruction carries no resource of a file");
    }

    /** The golden prompt: the facts of the broken sample, exactly (docs/session-stability.md 8.4 and section 6). */
    @Test
    void theBrokenSample_hasTheExactFactsOfTheFormat() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleSessions.broken()));

        List<String> expected = List.of(
                "input=logs=1/1 invalid=0 empty=0 resources=5 judged=4 growing=1 step=1 recovered=0 plateau=1 stable=1 not_judged=1 samples=1498 durationMs=3600000",
                "thresholds=maxGrowthBytesPerMinute=5242880 maxGrowthItemsPerMinute=10",
                "omitted=findings=0 resources=0",
                "resource1=res=process_memory kind=memory trend=growing rate=15733657 limit=5242880 step=- shape=838860800,934805504,1099431936,1256194048,1420820480,1613234176 file=" + FILE,
                "resource2=res=gpu_memory kind=gpu_memory trend=step rate=0 limit=5242880 step=536870912@1898437 shape=1073741824,1073741824,1073741824,1610612736,1610612736,1610612736 file=" + FILE,
                "resource3=res=open_handles kind=handles trend=plateau rate=32 limit=10 step=- shape=480,976,1472,1960,1960,1960 file=" + FILE,
                "resource4=res=scene_objects kind=objects trend=not_judged rate=- limit=10 step=- shape=- file=" + FILE,
                "resource5=res=worker_threads kind=threads trend=stable rate=0 limit=10 step=- shape=32,32,32,32,32,32 file=" + FILE,
                "finding1=severity=medium code=session_stability.bytes_leak_suspected analyzedMs=3300000 endBytes=1558183936"
                        + " maxTrendBytesPerMinute=5242880 resourceId=process_memory resourceKind=memory startBytes=838860800"
                        + " trendBytesPerMinute=15733657 path=" + FILE,
                "finding2=severity=low code=session_stability.bytes_step_up minStepBytes=52428800 resourceId=gpu_memory"
                        + " resourceKind=gpu_memory stepBytes=536870912 stepMs=1898437 path=" + FILE,
                "finding3=severity=low code=session_stability.resource_not_judged analyzedMs=420000 binsFilled=32"
                        + " minAnalyzedMs=900000 minBins=24 minSamples=64 notJudgedReason=too_short resourceId=scene_objects"
                        + " windowSamples=43 path=" + FILE,
                "finding4=severity=low code=session_stability.series_gap firstGapMs=2690000 longestSampleGapMs=200000"
                        + " maxGapMs=60000 resourceId=open_handles sampleGaps=1 path=" + FILE);
        List<String> actual = new ArrayList<>();
        for (ReportFact fact : prompt.facts()) {
            actual.add(fact.label() + "=" + fact.value());
        }
        assertEquals(expected, actual);
    }

    @Test
    void theCompleteSample_hasTheCountsTheConstantsAndThreeStableResources() throws Exception {
        Map<String, String> facts = byLabel(MODULE.prompt(inputOf(SampleSessions.complete())));

        assertEquals(
                List.of("input", "thresholds", "omitted", "resource1", "resource2", "resource3"), List.copyOf(facts.keySet()));
        assertEquals(
                "logs=1/1 invalid=0 empty=0 resources=3 judged=3 growing=0 step=0 recovered=0 plateau=0 stable=3 not_judged=0 samples=1083 durationMs=3600000",
                facts.get("input"));
        assertEquals("findings=0 resources=0", facts.get("omitted"));
        assertTrue(facts.get("resource1").startsWith("res=process_memory kind=memory trend=stable rate=0 limit=5242880 step=- shape=880803840,"));
    }

    // ---- made-up documents ----------------------------------------------------------------------------------

    private static Map<String, Object> resource(String id, String trend, Long rate, Long stepSize) {
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("id", id);
        resource.put("kind", "memory");
        resource.put("unit", "bytes");
        resource.put("trend", trend);
        resource.put("ratePerMinute", rate);
        resource.put("maxGrowthPerMinute", 5_242_880L);
        resource.put("stepSize", stepSize);
        resource.put("stepMs", stepSize == null ? null : 1234L);
        List<Long> series = new ArrayList<>();
        for (int k = 0; k < 32; k++) {
            series.add(k == 6 ? null : (long) k);
        }
        resource.put("series", trend.equals("not_judged") ? null : series);
        return resource;
    }

    @SafeVarargs
    private static Map<String, Object> log(String path, String state, Map<String, Object> labels, Map<String, Object>... resources) {
        Map<String, Object> log = new LinkedHashMap<>();
        log.put("path", path);
        log.put("state", state);
        log.put("session", labels);
        log.put("declaredResources", (long) resources.length);
        log.put("samples", 100L);
        log.put("durationMs", 5000L);
        log.put("resources", Arrays.asList(resources));
        return log;
    }

    @SafeVarargs
    private static Map<String, Object> result(Map<String, Object>... logs) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logsTotal", (long) logs.length);
        result.put("logsAnalyzed", (long) logs.length);
        result.put("thresholds", Map.of("maxGrowthBytesPerMinute", 5_242_880L, "maxGrowthItemsPerMinute", 10L));
        result.put("logs", Arrays.asList(logs));
        return result;
    }

    private static StoredFinding finding(String code, Severity severity, String path, Integer line, String resourceId) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (resourceId != null) {
            params.put("resourceId", resourceId);
        }
        return new StoredFinding(code, severity, path, line, params, null);
    }

    @Test
    void givenResourcesOfEveryTrend_whenPrompted_thenTheyAreInTheOrderOfTheTrendThenRateAndSizeLargestFirstThenTheDocument() {
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("name", "n");
        labels.put("engine", null);
        labels.put("build", "b".repeat(100));
        Map<String, Object> first = log(
                "a.session-stability.json", "ok", labels,
                resource("stable1", "stable", 0L, null),
                resource("lowleak", "growing", 100L, null),
                resource("smallstep", "step", 0L, 10L),
                resource("notjudged", "not_judged", null, null),
                resource("plateau1", "plateau", 5L, null));
        Map<String, Object> second = log(
                "b.session-stability.json", "ok", null,
                resource("bigleak", "growing", 900L, null),
                resource("bigstep", "step", 0L, 99L),
                resource("recovered1", "recovered", 3L, null),
                resource("leaktie", "growing", 100L, null),
                resource("stable2", "stable", 0L, null));

        Map<String, String> facts = byLabel(MODULE.prompt(input(result(first, second), List.of())));

        List<String> ids = new ArrayList<>();
        for (int n = 1; n <= 10; n++) {
            ids.add(facts.get("resource" + n).split(" ")[0].substring(4));
        }
        assertEquals(
                List.of("bigleak", "lowleak", "leaktie", "bigstep", "smallstep", "recovered1", "plateau1", "notjudged", "stable1", "stable2"),
                ids);
        assertEquals("findings=0 resources=0", facts.get("omitted"));
        assertTrue(facts.get("input").startsWith("logs=2/2 invalid=0 empty=0 resources=10 judged=9 growing=3 step=2 recovered=1 plateau=1 stable=2 not_judged=1 samples=200 durationMs=5000 build="));
        assertTrue(facts.get("input").endsWith("b".repeat(60)), "a label is cut at 60 code points");
        assertFalse(facts.get("input").contains("engine="), "a null label is left out");
        assertTrue(facts.get("resource4").contains("step=99@1234"));
        assertTrue(facts.get("resource1").contains("shape=0,-,12,18,24,31"), facts.get("resource1"));
    }

    @Test
    void givenMoreThanTenResourcesAndSixteenFindings_whenPrompted_thenTenAndSixteenAreShownAndTheRestIsCounted() {
        List<Map<String, Object>> resources = new ArrayList<>();
        for (int n = 0; n < 12; n++) {
            resources.add(resource("r" + n, "stable", 0L, null));
        }
        List<StoredFinding> findings = new ArrayList<>();
        for (int n = 0; n < 19; n++) {
            findings.add(finding("session_stability.series_gap", Severity.LOW, "a.session-stability.json", null, "r" + n));
        }

        @SuppressWarnings("unchecked")
        Map<String, Object>[] array = resources.toArray(new Map[0]);
        ReportPrompt prompt = MODULE.prompt(input(result(log("a.session-stability.json", "ok", null, array)), findings));

        Map<String, String> facts = byLabel(prompt);
        assertEquals("findings=3 resources=2", facts.get("omitted"));
        assertTrue(facts.containsKey("resource10"));
        assertFalse(facts.containsKey("resource11"));
        assertTrue(facts.containsKey("finding16"));
        assertFalse(facts.containsKey("finding17"));
        assertEquals(3 + 10 + 16, prompt.facts().size());
        assertTrue(facts.get("finding1").endsWith("resourceId=r0 path=a.session-stability.json"), facts.get("finding1"));
        assertTrue(facts.get("finding10").contains("resourceId=r9 "), "the resources are in natural order: r2 before r10");
        assertTrue(facts.get("finding3").contains("resourceId=r2 "));
    }

    @Test
    void givenFindingsOfEverySeverityCodeAndPlace_whenPrompted_thenTheOrderIsSeverityCodePathLineThenTheResourceInNaturalOrder() {
        List<StoredFinding> findings = List.of(
                finding("session_stability.series_gap", Severity.LOW, "b.json", null, "x"),
                finding("session_stability.log_empty", Severity.MEDIUM, "a.json", null, null),
                finding("session_stability.bytes_leak_suspected", Severity.HIGH, "b.json", null, "r10"),
                finding("session_stability.bytes_leak_suspected", Severity.HIGH, "b.json", null, "r9"),
                finding("session_stability.log_invalid", Severity.HIGH, "a.json", 7, null),
                finding("session_stability.log_invalid", Severity.HIGH, "a.json", 3, null),
                finding("session_stability.logs_not_analyzed", Severity.MEDIUM, null, null, null),
                finding("session_stability.series_gap", Severity.LOW, "a.json", null, "x"));

        Map<String, String> facts = byLabel(MODULE.prompt(input(result(), findings)));

        List<String> order = new ArrayList<>();
        for (int n = 1; n <= 8; n++) {
            String value = facts.get("finding" + n);
            order.add(value.substring("severity=".length(), value.indexOf(' ')) + ":" + value.split(" ")[1].substring("code=session_stability.".length())
                    + (value.contains("resourceId=") ? ":" + value.split("resourceId=")[1].split(" ")[0] : ""));
        }
        assertEquals(
                List.of(
                        "high:bytes_leak_suspected:r9",
                        "high:bytes_leak_suspected:r10",
                        "high:log_invalid",
                        "high:log_invalid",
                        "medium:log_empty",
                        "medium:logs_not_analyzed",
                        "low:series_gap:x",
                        "low:series_gap:x"),
                order);
        assertTrue(facts.get("finding3").contains("path=a.json"));
        assertFalse(facts.get("finding6").contains("path="), "a finding of the run has no path");
        assertTrue(facts.get("finding7").endsWith("path=a.json"));
    }

    @Test
    void givenAPathOfAThousandCharacters_whenPrompted_thenOnlyTheEndOfTheLastFieldIsCutAndEveryParamStays() {
        String path = "p".repeat(1024) + ".session-stability.json";
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("analyzedMs", 3_300_000L);
        params.put("endBytes", 9_007_199_254_740_991L);
        params.put("maxTrendBytesPerMinute", 1_099_511_627_776L);
        params.put("resourceId", "r".repeat(40));
        params.put("resourceKind", "gpu_memory");
        params.put("startBytes", 9_007_199_254_740_991L);
        params.put("trendBytesPerMinute", 9_007_199_254_740_991L);
        StoredFinding widest = new StoredFinding("session_stability.bytes_leak_suspected", Severity.HIGH, path, null, params, null);
        Map<String, Object> bigResource = resource("r".repeat(40), "growing", 9_007_199_254_740_991L, null);
        bigResource.put("maxGrowthPerMinute", 1_099_511_627_776L);
        bigResource.put("series", new ArrayList<>(Arrays.asList(
                9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L,
                9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L,
                9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L,
                9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L,
                9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L,
                9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L, 9_007_199_254_740_991L,
                9_007_199_254_740_991L, 9_007_199_254_740_991L)));

        Map<String, String> facts = byLabel(MODULE.prompt(input(result(log(path, "ok", null, bigResource)), List.of(widest))));

        for (String label : List.of("resource1", "finding1")) {
            String value = facts.get(label);
            assertEquals(ReportFacts.MAX_VALUE_CHARS, value.codePointCount(0, value.length()), label + " is cut at 360");
            assertTrue(value.contains(label.equals("finding1") ? "trendBytesPerMinute=9007199254740991 path=ppp" : "shape=9007199254740991,9007199254740991,9007199254740991,9007199254740991,9007199254740991,9007199254740991 file=ppp"), value);
        }
        assertTrue(facts.get("finding1").contains("resourceKind=gpu_memory startBytes=9007199254740991"));
        assertTrue(facts.get("finding1").indexOf(" path=") - 1 < 300, "everything before the path is below 300 characters");
    }

    @Test
    void givenAnInvalidFileAndAnEmptyOne_whenPrompted_thenTheyAreCountedAndHaveNoResource() {
        Map<String, Object> invalid = log("a.session-stability.json", "invalid", null);
        Map<String, Object> empty = log("b.session-stability.json", "empty", Map.of("name", "n"));

        Map<String, String> facts = byLabel(MODULE.prompt(input(result(invalid, empty), List.of())));

        assertTrue(facts.get("input").startsWith("logs=2/2 invalid=1 empty=1 resources=0 judged=0 "), facts.get("input"));
        assertFalse(facts.containsKey("resource1"));
    }

    @Test
    void givenAPreviousResultWithoutThresholds_whenPrompted_thenThereIsNoThresholdsFactAndNothingBreaks() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logsTotal", 0L);

        ReportPrompt prompt = MODULE.prompt(input(result, List.of()));
        ReportPrompt none = MODULE.prompt(input(Map.of(), List.of()));

        assertEquals(List.of("input", "omitted"), prompt.facts().stream().map(ReportFact::label).toList());
        assertEquals(List.of("input", "omitted"), none.facts().stream().map(ReportFact::label).toList());
        assertEquals("logs=0/0 invalid=0 empty=0 resources=0 judged=0 growing=0 step=0 recovered=0 plateau=0 stable=0 not_judged=0 samples=0 durationMs=0",
                prompt.facts().get(0).value());
    }

    @Test
    void givenTheNaturalOrderAndTheCut_whenAsked_thenDigitRunsAreByValueAndASurrogatePairIsNeverSplit() {
        assertTrue(ReportFacts.natural("r2", "r10") < 0);
        assertTrue(ReportFacts.natural("r10", "r2") > 0);
        assertEquals(0, ReportFacts.natural("r007", "r7"));
        assertTrue(ReportFacts.natural("a", "b") < 0);
        assertTrue(ReportFacts.natural("a", "ab") < 0);
        assertTrue(ReportFacts.natural("x01y", "x1z") < 0);
        String clef = new String(Character.toChars(0x1D11E));
        String cut = ReportFacts.cut(clef.repeat(400));
        assertEquals(360, cut.codePointCount(0, cut.length()));
        assertEquals("short", ReportFacts.cut("short"));
    }
}
