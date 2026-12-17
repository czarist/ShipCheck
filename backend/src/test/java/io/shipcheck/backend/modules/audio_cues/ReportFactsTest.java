package io.shipcheck.backend.modules.audio_cues;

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
 * The question of the AI summary of Audio Cues (docs/audio-cues.md, section 6): the instruction, the facts, their order and
 * their size, from the stored result and findings of the sample logs of section 8 and from made-up ones, and the golden
 * prompt of the broken sample.
 */
@Tag("unit")
class ReportFactsTest {

    private static final AudioCuesModule MODULE = new AudioCuesModule();
    private static final String FILE = "session.audio-cues.json";

    private static EnrichmentInput inputOf(byte[] log) throws InterruptedException {
        Outcome outcome = ModuleTestKit.run(MODULE, Map.of(SampleAudioLogs.NAME, log));
        return ModuleTestKit.enrichment(AudioCuesModule.ID, AudioCuesModule.VERSION, outcome);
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
        return new EnrichmentInput("018f0000-0000-7000-8000-000000000001", "audio_cues", "0.1.0", result, findings);
    }

    @Test
    void theModuleHasAnAiSummaryBecauseItImplementsTheSpi() {
        assertTrue(MODULE instanceof ReportEnricher);
    }

    @Test
    void theInstructionIsTheConstantOfTheFormatDocumentAndItsIdIsVersioned() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleAudioLogs.broken()));

        assertEquals("audio_cues.report/1", prompt.instructionId());
        assertEquals(ReportFacts.INSTRUCTION, prompt.instruction());
        assertTrue(prompt.instruction().startsWith("You are helping a game developer read the result of an accessibility check of audio cues."));
        assertTrue(prompt.instruction().endsWith("Do not invent cue names."));
        assertTrue(prompt.instruction().contains("at most 250 words"));
        assertTrue(prompt.instruction().contains("as a hypothesis to check in the game, not as a fact"));
        assertTrue(prompt.instruction().contains("You must not decide which cues are essential, suggest changing what the game declared, or give a command or code."));
        assertFalse(prompt.instruction().contains("enemy_footstep_near"));
    }

    /** The golden prompt: the facts of the broken sample, exactly (docs/audio-cues.md 8.4 and section 6). */
    @Test
    void theBrokenSample_hasTheExactFactsOfTheFormat() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleAudioLogs.broken()));

        assertEquals(
                List.of("input", "thresholds", "omitted", "shape", "cue1", "cue2", "cue3", "cue4", "cue5", "cue6",
                        "finding1", "finding2", "finding3", "finding4", "finding5", "finding6"),
                prompt.facts().stream().map(ReportFact::label).toList());
        Map<String, String> facts = byLabel(prompt);
        assertEquals("logs=1/1 invalid=0 empty=0 audioEvents=20 visualEvents=11 flavorOccurrences=4 maxDurationMs=58000", facts.get("input"));
        assertEquals("windowMs=200 maxUncoveredPermille=0", facts.get("thresholds"));
        assertEquals("findings=0 cues=0", facts.get("omitted"));
        assertEquals("audio=1,0,1,1,2,1,2,0,2,2,0,2,1,2,1,2 uncovered=0,0,0,1,0,1,1,0,1,1,0,2,1,0,0,2", facts.get("shape"));
        // the most uncovered occurrences first (4, 3, 2, 1), then the cue with a finding and none uncovered, then the clean one
        assertEquals(
                "cue=low_health_beep directional=false window=200 alts=0 occ=4 covered=0 lost=0 missed=4"
                        + " uncoveredMs=12000,22000,33000,43000 file=" + FILE,
                facts.get("cue1"));
        assertEquals(
                "cue=enemy_footstep_near directional=true window=200 alts=1 occ=6 covered=3 lost=2 missed=1"
                        + " uncoveredMs=20000,30000,40000 file=" + FILE,
                facts.get("cue2"));
        assertEquals(
                "cue=objective_complete directional=false window=200 alts=2 occ=3 covered=1 lost=0 missed=2"
                        + " uncoveredMs=45000,58000 file=" + FILE,
                facts.get("cue3"));
        assertEquals(
                "cue=timer_expired directional=false window=200 alts=1 occ=1 covered=0 lost=0 missed=1 uncoveredMs=55000 file=" + FILE,
                facts.get("cue4"));
        assertEquals(
                "cue=boss_roar directional=false window=200 alts=1 occ=0 covered=0 lost=0 missed=0 uncoveredMs=- file=" + FILE,
                facts.get("cue5"));
        assertEquals(
                "cue=door_open directional=false window=500 alts=1 occ=2 covered=2 lost=0 missed=0 uncoveredMs=- file=" + FILE,
                facts.get("cue6"));
        assertEquals(
                "severity=high code=audio_cues.cue_never_covered cueId=timer_expired firstOccurrenceIndex=18"
                        + " firstOccurrenceMs=55000 occurrences=1 windowMs=200 path=" + FILE,
                facts.get("finding1"));
        assertEquals(
                "severity=high code=audio_cues.cue_sometimes_missed cueId=objective_complete firstOccurrenceIndex=14"
                        + " firstOccurrenceMs=45000 maxUncoveredPermille=0 missed=2 occurrences=3 windowMs=200 path=" + FILE,
                facts.get("finding2"));
        assertEquals(
                "severity=high code=audio_cues.cue_without_alternative cueId=low_health_beep occurrences=4 path=" + FILE,
                facts.get("finding3"));
        assertEquals(
                "severity=medium code=audio_cues.cue_direction_lost cueId=enemy_footstep_near directionLost=2"
                        + " firstOccurrenceIndex=5 firstOccurrenceMs=20000 maxUncoveredPermille=0 occurrences=6 windowMs=200"
                        + " path=" + FILE,
                facts.get("finding4"));
        assertEquals(
                "severity=medium code=audio_cues.cue_sometimes_missed cueId=enemy_footstep_near firstOccurrenceIndex=12"
                        + " firstOccurrenceMs=40000 maxUncoveredPermille=0 missed=1 occurrences=6 windowMs=200 path=" + FILE,
                facts.get("finding5"));
        assertEquals("severity=low code=audio_cues.cue_not_exercised cueId=boss_roar path=" + FILE, facts.get("finding6"));
    }

    @Test
    void theCompleteSample_hasNoFindingFactAndTheFourCuesInTheOrderOfTheDocument() throws Exception {
        ReportPrompt prompt = MODULE.prompt(inputOf(SampleAudioLogs.complete()));

        assertEquals(4 + 4, prompt.facts().size());
        Map<String, String> facts = byLabel(prompt);
        assertEquals("findings=0 cues=0", facts.get("omitted"));
        assertEquals("audio=1,0,1,0,1,2,0,1,1,1,1,1,0,1,1,1 uncovered=0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0", facts.get("shape"));
        assertTrue(facts.get("cue1").startsWith("cue=enemy_footstep_near directional=true window=200 alts=1 occ=4 covered=4"));
        assertTrue(facts.get("cue3").startsWith("cue=door_open directional=false window=500"));
        assertTrue(facts.get("cue4").contains("uncoveredMs=- file="));
    }

    @Test
    void aRunWithoutAResultDocument_hasNoThresholdsNoShapeAndSaysNothingAboutTheInput() {
        ReportPrompt prompt = ReportFacts.prompt(input(Map.of(), List.of()));

        assertEquals(List.of("input", "omitted"), prompt.facts().stream().map(ReportFact::label).toList());
        assertEquals(
                "logs=0/0 invalid=0 empty=0 audioEvents=0 visualEvents=0 flavorOccurrences=0 maxDurationMs=0",
                byLabel(prompt).get("input"));
    }

    @Test
    void invalidAndEmptyLogsAreCountedAndTheLabelsOfTheFirstLogThatHasThemAreListedCut() {
        Map<String, Object> bad = new LinkedHashMap<>(Map.of("path", "a.audio-cues.json", "state", "invalid"));
        Map<String, Object> empty = new LinkedHashMap<>(Map.of("path", "b.audio-cues.json", "state", "empty", "durationMs", 0L));
        empty.put("log", Map.of("name", "n"));
        Map<String, Object> labelled = new LinkedHashMap<>(Map.of("path", "c.audio-cues.json", "state", "ok", "durationMs", 90L));
        labelled.put("log", Map.of("engine", "e".repeat(80), "build", "b1"));
        labelled.put("audioEvents", 5L);
        labelled.put("visualEvents", 7L);
        labelled.put("flavorOccurrences", 2L);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logsTotal", 3L);
        result.put("logsAnalyzed", 3L);
        result.put("logs", List.of(bad, empty, labelled));

        String input = byLabel(ReportFacts.prompt(input(result, List.of()))).get("input");

        assertEquals(
                "logs=3/3 invalid=1 empty=1 audioEvents=5 visualEvents=7 flavorOccurrences=2 maxDurationMs=90 engine="
                        + "e".repeat(60) + " build=b1",
                input);
    }

    @Test
    void withMoreFindingsAndCuesThanTheFactsHold_thenTheOmittedFactCountsWhatIsLeftOut() {
        List<Object> cues = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            Map<String, Object> cue = new LinkedHashMap<>();
            cue.put("id", "c" + i);
            cue.put("directional", false);
            cue.put("windowMs", 200L);
            cue.put("alternatives", 1L);
            cue.put("occurrences", 4L);
            cue.put("covered", 4L - i % 3);
            cue.put("directionLost", 0L);
            cue.put("missed", (long) (i % 3));
            cue.put("uncoveredMs", List.of());
            cues.add(cue);
        }
        Map<String, Object> log = new LinkedHashMap<>(Map.of("path", FILE, "state", "ok"));
        log.put("cues", cues);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logs", List.of(log));
        List<StoredFinding> findings = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            findings.add(finding("audio_cues.cue_not_exercised", Severity.LOW, FILE, Map.of("cueId", "c" + i)));
        }

        ReportPrompt prompt = ReportFacts.prompt(input(result, findings));

        assertEquals("findings=4 cues=2", byLabel(prompt).get("omitted"));
        assertEquals(1 + 1 + 1 + 10 + 16, prompt.facts().size() + 1 /* no thresholds, no shape */);
        Map<String, String> facts = byLabel(prompt);
        assertTrue(facts.get("cue1").startsWith("cue=c2 "), "the most uncovered first, then the document order: " + facts.get("cue1"));
        assertTrue(facts.get("cue4").startsWith("cue=c11 "));
        assertTrue(facts.get("cue5").startsWith("cue=c1 "));
    }

    @Test
    void aCueWithAFindingComesBeforeACueWithoutOneWhenTheyAreUncoveredTheSame() {
        Map<String, Object> first = cue("a", 1);
        Map<String, Object> second = cue("b", 1);
        Map<String, Object> log = new LinkedHashMap<>(Map.of("path", FILE, "state", "ok"));
        log.put("cues", List.of(first, second));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logs", List.of(log));

        ReportPrompt prompt = ReportFacts.prompt(input(
                result, List.of(finding("audio_cues.cue_never_covered", Severity.HIGH, FILE, Map.of("cueId", "b")))));

        assertTrue(byLabel(prompt).get("cue1").startsWith("cue=b "));
        assertTrue(byLabel(prompt).get("cue2").startsWith("cue=a "));
    }

    private static Map<String, Object> cue(String id, long missed) {
        Map<String, Object> cue = new LinkedHashMap<>();
        cue.put("id", id);
        cue.put("directional", false);
        cue.put("windowMs", 200L);
        cue.put("alternatives", 1L);
        cue.put("occurrences", 2L);
        cue.put("covered", 2L - missed);
        cue.put("directionLost", 0L);
        cue.put("missed", missed);
        cue.put("uncoveredMs", List.of(5L));
        return cue;
    }

    @Test
    void everyValueIsCutAtThreeHundredAndSixtyCharactersAndNeverInsideASurrogatePair() {
        String clef = new String(Character.toChars(0x1D11E));
        String path = clef.repeat(500) + ".audio-cues.json";

        List<ReportFact> facts = ReportFacts.prompt(input(
                Map.of(), List.of(finding("audio_cues.cue_not_exercised", Severity.LOW, path, Map.of("cueId", "a"))))).facts();

        String value = facts.get(facts.size() - 1).value();
        assertEquals(360, value.codePointCount(0, value.length()));
        assertTrue(value.startsWith("severity=low code=audio_cues.cue_not_exercised cueId=a path=" + clef));
        assertFalse(Character.isHighSurrogate(value.charAt(value.length() - 1)));
    }

    /** The widest values (docs/audio-cues.md 6): the path alone loses characters, never a param of a fact. */
    @Test
    void theWorstCaseNeverCutsAParamOfAFactOnlyThePathAtTheEnd() {
        String path = "p".repeat(2000) + ".audio-cues.json";
        String id = "c" + "x".repeat(39);
        List<Long> times = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            times.add(9_007_199_254_740L);
        }
        List<Long> sixteen = Collections.nCopies(16, 999_999L);
        Map<String, Object> cue = new LinkedHashMap<>();
        cue.put("id", id);
        cue.put("directional", true);
        cue.put("windowMs", 10_000L);
        cue.put("alternatives", 16L);
        cue.put("occurrences", 999_999L);
        cue.put("covered", 999_999L);
        cue.put("directionLost", 999_999L);
        cue.put("missed", 999_999L);
        cue.put("uncoveredMs", times);
        Map<String, Object> log = new LinkedHashMap<>(Map.of("path", path, "state", "ok"));
        log.put("cues", List.of(cue));
        log.put("timeline", Map.of("audio", sixteen, "uncovered", sixteen));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logs", List.of(log));
        Map<String, Object> params = new LinkedHashMap<>();
        for (String name : List.of("windowMs", "occurrences", "directionLost", "firstOccurrenceIndex")) {
            params.put(name, 999_999L);
        }
        params.put("maxUncoveredPermille", 999L);
        params.put("firstOccurrenceMs", 9_007_199_254_740L);
        params.put("cueId", id);

        ReportPrompt prompt = ReportFacts.prompt(input(result, List.of(
                finding("audio_cues.cue_direction_lost", Severity.HIGH, path, params))));

        Map<String, String> facts = byLabel(prompt);
        String cueFact = facts.get("cue1");
        String upToFile = cueFact.substring(0, cueFact.indexOf("file=") + 5);
        assertTrue(upToFile.length() <= 264, "up to file= is " + upToFile.length());
        assertTrue(cueFact.contains("uncoveredMs=" + String.join(",", Collections.nCopies(8, "9007199254740")) + " file=ppp"), cueFact);
        String findingFact = facts.get("finding1");
        String upToPath = findingFact.substring(0, findingFact.indexOf("path=") + 5);
        assertTrue(upToPath.length() <= 242, "up to path= is " + upToPath.length());
        for (String name : params.keySet()) {
            assertTrue(findingFact.contains(name + "="), name + " in " + findingFact);
        }
        assertTrue(findingFact.contains("firstOccurrenceMs=9007199254740 "), findingFact);
        assertTrue(facts.get("shape").length() <= 239, "shape is " + facts.get("shape").length());
        for (ReportFact fact : prompt.facts()) {
            assertTrue(fact.value().codePointCount(0, fact.value().length()) <= 360, fact.label());
        }
        assertTrue(findingFact.length() - upToPath.length() >= 96, "at least 96 characters of the path remain");
    }

    @Test
    void theParamsAreWrittenByNameAndANullIsLeftOut() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("windowMs", 200L);
        params.put("cueId", "a");
        params.put("missed", null);

        ReportPrompt prompt = ReportFacts.prompt(input(
                Map.of(), List.of(finding("audio_cues.cue_never_covered", Severity.HIGH, null, params))));

        assertEquals("severity=high code=audio_cues.cue_never_covered cueId=a windowMs=200", byLabel(prompt).get("finding1"));
    }

    @Test
    void findingsAreOrderedBySeverityThenCodeThenPathThenParams() {
        List<StoredFinding> findings = new ArrayList<>();
        findings.add(finding("audio_cues.cue_not_exercised", Severity.LOW, "a", Map.of("cueId", "z")));
        findings.add(finding("audio_cues.cue_never_covered", Severity.HIGH, "b", Map.of("cueId", "z")));
        findings.add(finding("audio_cues.cue_never_covered", Severity.HIGH, "a", Map.of("cueId", "z")));
        findings.add(finding("audio_cues.cue_never_covered", Severity.HIGH, "a", Map.of("cueId", "y")));
        findings.add(finding("audio_cues.logs_not_analyzed", Severity.MEDIUM, null, Map.of("maxLogs", 6L)));

        List<String> facts = ReportFacts.prompt(input(Map.of(), findings)).facts().stream()
                .filter(fact -> fact.label().startsWith("finding"))
                .map(ReportFact::value)
                .toList();

        assertEquals(
                List.of(
                        "severity=high code=audio_cues.cue_never_covered cueId=y path=a",
                        "severity=high code=audio_cues.cue_never_covered cueId=z path=a",
                        "severity=high code=audio_cues.cue_never_covered cueId=z path=b",
                        "severity=medium code=audio_cues.logs_not_analyzed maxLogs=6",
                        "severity=low code=audio_cues.cue_not_exercised cueId=z path=a"),
                facts);
    }

    @Test
    void theSamePromptComesFromTheSameInputInAnyLocaleAndAnyOrderOfFindings() throws Exception {
        EnrichmentInput base = inputOf(SampleAudioLogs.broken());
        ReportPrompt expected = ReportFacts.prompt(base);
        Locale locale = Locale.getDefault();
        try {
            for (String tag : List.of("tr-TR", "ar-EG", "de-DE")) {
                Locale.setDefault(Locale.forLanguageTag(tag));
                List<StoredFinding> shuffled = new ArrayList<>(base.findings());
                Collections.reverse(shuffled);

                assertEquals(expected, ReportFacts.prompt(input(base.result(), shuffled)), tag);
            }
        } finally {
            Locale.setDefault(locale);
        }
    }

    @Test
    void aLogWithNoTimelineHasNoShapeFactAndTheLogWithTheMostUncoveredIsChosen() {
        Map<String, Object> empty = new LinkedHashMap<>(Map.of("path", "a", "state", "empty"));
        empty.put("timeline", null);
        Map<String, Object> light = new LinkedHashMap<>(Map.of("path", "b", "state", "ok"));
        light.put("timeline", Map.of("audio", List.of(1L, 2L), "uncovered", List.of(0L, 1L)));
        Map<String, Object> heavy = new LinkedHashMap<>(Map.of("path", "c", "state", "ok"));
        heavy.put("timeline", Map.of("audio", List.of(3L, 4L), "uncovered", List.of(2L, 2L)));
        Map<String, Object> tie = new LinkedHashMap<>(Map.of("path", "d", "state", "ok"));
        tie.put("timeline", Map.of("audio", List.of(9L, 9L), "uncovered", List.of(2L, 2L)));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logs", List.of(empty, light, heavy, tie));

        assertEquals("audio=3,4 uncovered=2,2", byLabel(ReportFacts.prompt(input(result, List.of()))).get("shape"));
        Map<String, Object> none = new LinkedHashMap<>();
        none.put("logs", List.of(empty));
        assertFalse(byLabel(ReportFacts.prompt(input(none, List.of()))).containsKey("shape"));
    }
}
