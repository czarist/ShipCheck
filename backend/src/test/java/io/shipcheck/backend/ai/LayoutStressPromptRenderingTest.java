package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.StoredFinding;
import io.shipcheck.backend.modules.layout_stress.LayoutStressModule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The worst case of the AI summary of Layout Stress through the real renderer (docs/layout-stress.md, section 6): at most
 * 30 facts of at most 360 characters. Every one fits the 12000 characters of the data block, also when the paths are made of
 * the characters that JSON escapes most: the one file-derived string of a fact, the path, is only in the {@code files} fact
 * and is cut at 80 characters there, and an id is bounded by the format. The renderer remains the guarantee (it drops the last
 * facts and says so), and a test of the renderer elsewhere proves that.
 */
@Tag("unit")
class LayoutStressPromptRenderingTest {

    private static final String NONCE = "0123456789abcdef0123456789abcdef";
    private static final LayoutStressModule MODULE = new LayoutStressModule();

    private static Map<String, Object> item(String id, int number) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id.substring(0, 62) + String.format("%02d", number));
        item.put("kind", "container");
        item.put("interactive", true);
        item.put("x", -1_000_000L);
        item.put("y", -1_000_000L);
        item.put("w", 1_000_000L);
        item.put("h", 1_000_000L);
        item.put("issueBits", 255L);
        return item;
    }

    private static EnrichmentInput worst(String pathUnit) {
        List<Object> exports = new ArrayList<>();
        List<StoredFinding> findings = new ArrayList<>();
        for (int e = 0; e < 4; e++) {
            String path = pathUnit.repeat(400) + e + ".layout-stress.json";
            List<Object> layouts = new ArrayList<>();
            for (int l = 0; l < 3; l++) {
                List<Object> items = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    items.add(item("e".repeat(64), i));
                }
                Map<String, Object> layout = new LinkedHashMap<>();
                layout.put("screenId", "s".repeat(62) + String.format("%02d", l));
                layout.put("width", 32768L);
                layout.put("height", 32768L);
                layout.put("items", items);
                layouts.add(layout);
            }
            Map<String, Object> export = new LinkedHashMap<>();
            export.put("path", path);
            export.put("state", "ok");
            export.put("export", Map.of("engine", pathUnit.repeat(300), "build", pathUnit.repeat(300)));
            export.put("layoutsTotal", 120L);
            export.put("elementsTotal", 10000L);
            export.put("judgedElements", 10000L);
            export.put("interactiveElements", 10000L);
            export.put("failingElements", 10000L);
            export.put("layouts", layouts);
            exports.add(export);
            for (int i = 0; i < 5; i++) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("screenId", "s".repeat(64));
                params.put("viewportWidthPx", 32768L);
                params.put("viewportHeightPx", 32768L);
                params.put("elementId", "e".repeat(64));
                params.put("otherElementId", "e".repeat(64));
                params.put("overlapPermille", 1000L);
                findings.add(new StoredFinding("layout_stress.interactive_overlap", Severity.MEDIUM, path, null, params, null));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exportsTotal", 4L);
        result.put("exportsAnalyzed", 4L);
        result.put("thresholds", Map.of("level", "AAA", "minTargetPx", 44L, "overlapMinPercent", 10L));
        result.put("exports", exports);
        return new EnrichmentInput("018f0000-0000-7000-8000-000000000001", "layout_stress", "0.1.0", result, findings);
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
            assertTrue(rendered.facts().size() >= 4, "at least input, files, thresholds and omitted remain: " + rendered.facts().size());
            assertEquals("input", rendered.facts().get(0).label());
            for (int i = 0; i < rendered.facts().size(); i++) {
                assertEquals(prompt.facts().get(i).label(), rendered.facts().get(i).label());
                assertEquals(prompt.facts().get(i).value().replace("\r\n", "\n"), rendered.facts().get(i).value());
            }
        }
    }

    @Test
    void givenEscapingPathsOfTheLongestSize_whenRendered_thenTheOrderPutsTheMeasurementsBeforeTheFindingsAndNothingIsDropped() {
        ReportPrompt prompt = MODULE.prompt(worst("\""));
        PromptRenderer.Rendered rendered = render(prompt);

        List<String> labels = prompt.facts().stream().map(fact -> fact.label()).toList();
        assertTrue(labels.indexOf("input") < labels.indexOf("files"));
        assertTrue(labels.indexOf("files") < labels.indexOf("thresholds"));
        assertTrue(labels.indexOf("thresholds") < labels.indexOf("omitted"));
        assertTrue(labels.indexOf("omitted") < labels.indexOf("item1"));
        assertTrue(labels.indexOf("item10") < labels.indexOf("finding1"));
        assertFalse(rendered.truncated(), "a path is only in the files fact, cut at 80 characters, so even a path of quotes fits");
        assertEquals("input", rendered.facts().get(0).label());
    }
}
