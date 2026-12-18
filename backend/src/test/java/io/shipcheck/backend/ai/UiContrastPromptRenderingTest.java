package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.StoredFinding;
import io.shipcheck.backend.modules.ui_contrast.UiContrastModule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The worst case of the AI summary of UI Contrast through the real renderer (docs/ui-contrast.md, section 6): at most 29
 * facts of at most 360 characters. For ordinary text they all fit the 12000 characters of the data block; for paths that
 * JSON escapes they may not, and then the renderer drops the last facts and says so: what remains is whole and is the
 * start of the list, so the instruction, {@code input}, {@code thresholds} and the elements with the lowest ratios are the
 * last to go.
 */
@Tag("unit")
class UiContrastPromptRenderingTest {

    private static final String NONCE = "0123456789abcdef0123456789abcdef";
    private static final UiContrastModule MODULE = new UiContrastModule();

    private static Map<String, Object> pair() {
        return Map.of("fg", "#6d5f00", "bg", "#000000", "ratioHundredths", 2100L, "collapses", true);
    }

    private static EnrichmentInput worst(String pathUnit) {
        String path = pathUnit.repeat(400) + ".ui-contrast.json";
        List<Object> items = new ArrayList<>();
        List<StoredFinding> findings = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("screenId", "s".repeat(62) + String.format("%02d", i));
            item.put("id", "e".repeat(62) + String.format("%02d", i));
            item.put("kind", "component");
            item.put("sizeClass", null);
            item.put("fg", "#ffffff");
            item.put("bg", "#ffffff");
            item.put("ratioHundredths", 100L + i);
            item.put("requiredHundredths", 700L);
            item.put("passes", false);
            item.put("simulated", Map.of("protanopia", pair(), "deuteranopia", pair(), "tritanopia", pair()));
            items.add(item);
        }
        for (int i = 0; i < 20; i++) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("screenId", "s".repeat(64));
            params.put("elementId", "e".repeat(64));
            params.put("visionMode", "deuteranopia");
            params.put("ratioHundredths", 2100L);
            params.put("simulatedRatioHundredths", 2100L);
            params.put("requiredHundredths", 700L);
            findings.add(new StoredFinding("ui_contrast.cvd_collapse", Severity.MEDIUM, path, null, params, null));
        }
        Map<String, Object> export = new LinkedHashMap<>();
        export.put("path", path);
        export.put("state", "ok");
        export.put("export", Map.of("engine", pathUnit.repeat(300), "build", pathUnit.repeat(300)));
        export.put("screens", 100L);
        export.put("textElements", 5000L);
        export.put("componentElements", 5000L);
        export.put("exemptElements", 5000L);
        export.put("failingText", 5000L);
        export.put("failingComponent", 5000L);
        export.put("worstRatioHundredths", 100L);
        export.put("screenList", List.of(Map.of("id", "s", "judged", 5000L, "failing", 5000L, "collapsing", 5000L)));
        export.put("items", items);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exportsTotal", 4L);
        result.put("exportsAnalyzed", 4L);
        result.put("thresholds", Map.of("level", "AAA", "textHundredths", 700L, "largeTextHundredths", 450L, "componentHundredths", 300L));
        result.put("exports", List.of(export));
        return new EnrichmentInput("018f0000-0000-7000-8000-000000000001", "ui_contrast", "0.1.0", result, findings);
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
            String begin = "BEGIN-" + NONCE + "\n";
            String data = user.substring(user.indexOf(begin) + begin.length(), user.lastIndexOf("\nEND-" + NONCE));
            assertTrue(data.length() <= 12000, "the data block is " + data.length() + " characters for " + unit.length() + "-character units");
            assertTrue(user.startsWith("Task:\n" + prompt.instruction()), "the instruction is always kept");
            assertTrue(rendered.truncated() || rendered.facts().size() == prompt.facts().size(), "a fact is lost only with the word truncated");
            assertTrue(rendered.facts().size() >= 3, "at least input, thresholds and omitted remain: " + rendered.facts().size());
            assertEquals("input", rendered.facts().get(0).label());
            for (int i = 0; i < rendered.facts().size(); i++) {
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
        assertTrue(labels.indexOf("omitted") < labels.indexOf("item1"));
        assertTrue(labels.indexOf("item10") < labels.indexOf("finding1"));
        assertTrue(rendered.truncated(), "twenty-nine facts of 360 quotes do not fit 12000 characters");
        assertEquals("input", rendered.facts().get(0).label());
    }
}
