package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.StoredFinding;
import io.shipcheck.backend.modules.audio_cues.AudioCuesModule;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The worst case of the AI summary of Audio Cues through the real renderer (docs/audio-cues.md, section 6): at most 30
 * facts of at most 360 characters. For ordinary text they all fit the 12000 characters of the data block; for paths that
 * JSON escapes they may not, and then the renderer drops the last facts and says so: what remains is whole and is the
 * start of the list, so the instruction, {@code input}, {@code thresholds} and the cues with the most uncovered
 * occurrences are the last to go.
 */
@Tag("unit")
class AudioCuesPromptRenderingTest {

    private static final String NONCE = "0123456789abcdef0123456789abcdef";
    private static final AudioCuesModule MODULE = new AudioCuesModule();

    private static EnrichmentInput worst(String pathUnit) {
        String path = pathUnit.repeat(400) + ".audio-cues.json";
        List<Long> sixteen = Collections.nCopies(16, 999_999L);
        List<Long> times = Collections.nCopies(8, 9_007_199_254_740L);
        List<Object> cues = new ArrayList<>();
        List<StoredFinding> findings = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String id = "c" + "x".repeat(37) + String.format("%02d", i);
            Map<String, Object> cue = new LinkedHashMap<>();
            cue.put("id", id);
            cue.put("directional", true);
            cue.put("windowMs", 10_000L);
            cue.put("alternatives", 16L);
            cue.put("occurrences", 999_999L);
            cue.put("covered", 999_999L);
            cue.put("directionLost", 999_999L - i);
            cue.put("missed", 999_999L);
            cue.put("uncoveredMs", times);
            cues.add(cue);
        }
        for (int i = 0; i < 20; i++) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("cueId", "c" + "x".repeat(37) + String.format("%02d", i % 12));
            params.put("windowMs", 10_000L);
            params.put("occurrences", 999_999L);
            params.put("directionLost", 999_999L);
            params.put("maxUncoveredPermille", 999L);
            params.put("firstOccurrenceIndex", 99_999L);
            params.put("firstOccurrenceMs", 9_007_199_254_740L);
            findings.add(new StoredFinding("audio_cues.cue_direction_lost", Severity.MEDIUM, path, null, params, null));
        }
        Map<String, Object> log = new LinkedHashMap<>();
        log.put("path", path);
        log.put("state", "ok");
        log.put("log", Map.of("engine", pathUnit.repeat(300), "build", pathUnit.repeat(300)));
        log.put("audioEvents", 100_000L);
        log.put("visualEvents", 150_000L);
        log.put("flavorOccurrences", 99_999L);
        log.put("durationMs", 99_999_999L);
        log.put("timeline", Map.of("audio", sixteen, "uncovered", sixteen));
        log.put("cues", cues);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logsTotal", 1L);
        result.put("logsAnalyzed", 1L);
        result.put("thresholds", Map.of("windowMs", 10_000L, "maxUncoveredPermille", 999L));
        result.put("logs", List.of(log));
        return new EnrichmentInput("018f0000-0000-7000-8000-000000000001", "audio_cues", "0.1.0", result, findings);
    }

    private static PromptRenderer.Rendered render(ReportPrompt prompt) {
        List<AiPrompt.Fact> facts = prompt.facts().stream().map(fact -> new AiPrompt.Fact(fact.label(), fact.value())).toList();
        return new PromptRenderer(TestAiSettings.defaults(), () -> NONCE).renderAll(new AiPrompt(prompt.instruction(), facts), "en");
    }

    @Test
    void givenTheMostFactsOfOrdinaryText_whenRendered_thenAllThirtyFitTheDataBlock() {
        ReportPrompt prompt = MODULE.prompt(worst("a"));

        assertEquals(30, prompt.facts().size());
        PromptRenderer.Rendered rendered = render(prompt);

        assertFalse(rendered.truncated());
        assertEquals(30, rendered.facts().size());
        for (int i = 0; i < 30; i++) {
            assertEquals(prompt.facts().get(i).label(), rendered.facts().get(i).label());
            assertEquals(prompt.facts().get(i).value(), rendered.facts().get(i).value());
        }
    }

    @Test
    void givenThePathsThatJsonEscapesMost_whenRendered_thenTheRequestFitsOrIsTruncatedAndWhatRemainsIsWhole() {
        for (String unit : List.of("\"", "\\", "\n", "\"\\")) {
            ReportPrompt prompt = MODULE.prompt(worst(unit));
            PromptRenderer.Rendered rendered = render(prompt);

            String user = rendered.messages().get(1).content();
            String begin = "BEGIN-" + NONCE + "\n";
            String data = user.substring(user.indexOf(begin) + begin.length(), user.lastIndexOf("\nEND-" + NONCE));
            assertTrue(data.length() <= 12000, "the data block is " + data.length() + " characters for " + unit.length() + "-character units");
            assertTrue(user.startsWith("Task:\n" + prompt.instruction()), "the instruction is always kept");
            assertTrue(rendered.truncated() || rendered.facts().size() == prompt.facts().size(), "a fact is lost only with the word truncated");
            assertTrue(rendered.facts().size() >= 3, "at least input, thresholds and omitted remain: " + rendered.facts().size());
            assertEquals("input", rendered.facts().get(0).label());
            for (int i = 0; i < rendered.facts().size(); i++) {
                // a fact is kept whole, or not at all, and the facts that remain are the start of the list
                assertEquals(prompt.facts().get(i).label(), rendered.facts().get(i).label());
                assertEquals(prompt.facts().get(i).value().replace("\r\n", "\n"), rendered.facts().get(i).value());
            }
        }
    }

    @Test
    void givenEscapingPathsOfTheLongestSize_whenRendered_thenTheOrderPutsTheMeasurementsBeforeTheFindings() {
        ReportPrompt prompt = MODULE.prompt(worst("\""));
        PromptRenderer.Rendered rendered = render(prompt);

        List<String> labels = prompt.facts().stream().map(fact -> fact.label()).toList();
        assertTrue(labels.indexOf("input") < labels.indexOf("thresholds"));
        assertTrue(labels.indexOf("thresholds") < labels.indexOf("omitted"));
        assertTrue(labels.indexOf("omitted") < labels.indexOf("shape"));
        assertTrue(labels.indexOf("shape") < labels.indexOf("cue1"));
        assertTrue(labels.indexOf("cue10") < labels.indexOf("finding1"));
        assertTrue(rendered.truncated(), "thirty facts of 360 quotes do not fit 12000 characters");
        assertEquals("input", rendered.facts().get(0).label());
    }
}
