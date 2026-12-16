package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.StoredFinding;
import io.shipcheck.backend.modules.input_sequence.InputSequenceModule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The worst case of the AI summary of Input Sequence through the real renderer (docs/input-sequence.md, section 6): at
 * most 29 facts of at most 360 characters. For ordinary text they all fit the 12000 characters of the data block; for
 * paths that JSON escapes they may not, and then the renderer drops the last facts and says so: what remains is whole and
 * is the start of the list, so the instruction, {@code input}, {@code thresholds} and the controls with the most findings
 * are the last to go.
 */
@Tag("unit")
class InputSequencePromptRenderingTest {

    private static final String NONCE = "0123456789abcdef0123456789abcdef";
    private static final InputSequenceModule MODULE = new InputSequenceModule();

    private static EnrichmentInput worst(String pathUnit) {
        String path = pathUnit.repeat(400) + ".input-sequence.json";
        List<Object> controls = new ArrayList<>();
        List<StoredFinding> findings = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String name = String.format("c%02d", i);
            Map<String, Object> control = new LinkedHashMap<>();
            control.put("device", "pad");
            control.put("control", name);
            control.put("type", "axis");
            control.put("deadZonePermille", 100L + i);
            control.put("reachPositivePermille", 1000L);
            control.put("reachNegativePermille", 1000L);
            control.put("steadySamples", 123456L);
            control.put("response", Map.of("onsets", 100000L, "unanswered", 99999L, "p50Ms", 500L, "p95Ms", 500L));
            controls.add(control);
            findings.add(new StoredFinding(
                    "input_sequence.dead_zone_large",
                    Severity.MEDIUM,
                    path,
                    null,
                    Map.of("deviceId", "pad", "controlName", name, "deadZonePermille", 100L + i, "maxDeadZonePermille", 150L),
                    null));
        }
        Map<String, Object> sequence = new LinkedHashMap<>();
        sequence.put("path", path);
        sequence.put("state", "ok");
        sequence.put("recording", Map.of("profile", pathUnit.repeat(300)));
        sequence.put("devices", List.of(Map.of("id", "pad", "kind", "gamepad", "controls", 20)));
        sequence.put("events", 500000L);
        sequence.put("applied", 0L);
        sequence.put("durationMs", 99999999L);
        sequence.put("controls", controls);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sequencesTotal", 1L);
        result.put("sequencesAnalyzed", 1L);
        Map<String, Object> thresholds = new LinkedHashMap<>();
        thresholds.put("maxDeadZonePermille", 1000L);
        thresholds.put("severeDeadZonePermille", 1000L);
        thresholds.put("restNoisePermille", 1000L);
        thresholds.put("maxAsymmetryPermille", 1000L);
        thresholds.put("maxAxisGapPermille", 1000L);
        thresholds.put("maxDeadZoneGapPermille", 1000L);
        thresholds.put("maxResponseMs", 500L);
        thresholds.put("maxUnansweredPermille", 1000L);
        result.put("thresholds", thresholds);
        result.put("sequences", List.of(sequence));
        return new EnrichmentInput("018f0000-0000-7000-8000-000000000001", "input_sequence", "0.1.0", result, findings);
    }

    private static PromptRenderer.Rendered render(ReportPrompt prompt) {
        List<AiPrompt.Fact> facts = prompt.facts().stream().map(fact -> new AiPrompt.Fact(fact.label(), fact.value())).toList();
        return new PromptRenderer(TestAiSettings.defaults(), () -> NONCE).renderAll(new AiPrompt(prompt.instruction(), facts), "en");
    }

    @Test
    void givenTheMostFactsOfOrdinaryText_whenRendered_thenAllTwentyNineFitTheDataBlock() {
        ReportPrompt prompt = MODULE.prompt(worst("a"));

        assertEquals(29, prompt.facts().size());
        PromptRenderer.Rendered rendered = render(prompt);

        assertFalse(rendered.truncated());
        assertEquals(29, rendered.facts().size());
        for (int i = 0; i < 29; i++) {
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
            String data = user.substring(user.indexOf("BEGIN-" + NONCE + "\n") + ("BEGIN-" + NONCE + "\n").length(), user.lastIndexOf("\nEND-" + NONCE));
            assertTrue(data.length() <= 12000, "the data block is " + data.length() + " characters for " + unit.length() + "-character units");
            assertTrue(rendered.truncated() || rendered.facts().size() == prompt.facts().size(), "a fact is lost only with the word truncated");
            assertTrue(rendered.facts().size() >= 3, "at least input, thresholds and omitted remain: " + rendered.facts().size());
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
        assertTrue(labels.indexOf("omitted") < labels.indexOf("control1"));
        assertTrue(labels.indexOf("control10") < labels.indexOf("finding1"));
        assertTrue(rendered.truncated(), "twenty-nine facts of 360 quotes do not fit 12000 characters");
        assertEquals("input", rendered.facts().get(0).label());
    }
}
