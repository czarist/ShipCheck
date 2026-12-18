package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.StoredFinding;
import io.shipcheck.backend.modules.session_stability.SessionStabilityModule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The worst case of the AI summary of Session Stability through the real renderer (docs/session-stability.md, section 6): at
 * most 29 facts of at most 360 characters, 10440 characters of values as the hard bound. With ordinary text every one fits the
 * 12000 characters of the data block; with the characters that JSON escapes most, the renderer (the guarantee) drops the last
 * facts and says so, and what remains is whole and in order. A file-derived path ends a resource fact and a finding fact and
 * is the only part that is ever cut.
 */
@Tag("unit")
class SessionStabilityPromptRenderingTest {

    private static final String NONCE = "0123456789abcdef0123456789abcdef";
    private static final SessionStabilityModule MODULE = new SessionStabilityModule();
    private static final long WIDEST = 9_007_199_254_740_991L;

    private static Map<String, Object> resource(int log, int number) {
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("id", "r".repeat(37) + String.format("%03d", log * 10 + number));
        resource.put("kind", "gpu_memory");
        resource.put("unit", "bytes");
        resource.put("trend", "growing");
        resource.put("ratePerMinute", WIDEST);
        resource.put("maxGrowthPerMinute", 1_099_511_627_776L);
        resource.put("stepSize", WIDEST);
        resource.put("stepMs", 1_099_511_627_775L);
        List<Long> series = new ArrayList<>();
        for (int k = 0; k < 32; k++) {
            series.add(WIDEST);
        }
        resource.put("series", series);
        return resource;
    }

    private static EnrichmentInput worst(String pathUnit) {
        List<Object> logs = new ArrayList<>();
        List<StoredFinding> findings = new ArrayList<>();
        for (int l = 0; l < 3; l++) {
            String path = pathUnit.repeat(400) + l + ".session-stability.json";
            List<Object> resources = new ArrayList<>();
            for (int r = 0; r < 4; r++) {
                resources.add(resource(l, r));
            }
            Map<String, Object> log = new LinkedHashMap<>();
            log.put("path", path);
            log.put("state", "ok");
            log.put("session", Map.of("name", "n", "engine", pathUnit.repeat(300), "build", pathUnit.repeat(300)));
            log.put("declaredResources", 16L);
            log.put("samples", 200_000L);
            log.put("durationMs", 1_099_511_627_775L);
            log.put("resources", resources);
            logs.add(log);
            for (int i = 0; i < 7; i++) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("resourceId", "r".repeat(40));
                params.put("resourceKind", "gpu_memory");
                params.put("trendBytesPerMinute", WIDEST);
                params.put("maxTrendBytesPerMinute", 1_099_511_627_776L);
                params.put("startBytes", WIDEST);
                params.put("endBytes", WIDEST);
                params.put("analyzedMs", 1_099_511_627_775L);
                findings.add(new StoredFinding("session_stability.bytes_leak_suspected", Severity.HIGH, path, null, params, null));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logsTotal", 99_999L);
        result.put("logsAnalyzed", 3L);
        result.put("thresholds", Map.of("maxGrowthBytesPerMinute", 1_099_511_627_776L, "maxGrowthItemsPerMinute", 1_000_000L));
        result.put("logs", logs);
        return new EnrichmentInput("018f0000-0000-7000-8000-000000000001", "session_stability", "0.1.0", result, findings);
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
            assertTrue(rendered.facts().size() >= 4, "at least input, thresholds, omitted and resource1 remain: " + rendered.facts().size());
            assertEquals("input", rendered.facts().get(0).label());
            for (int i = 0; i < rendered.facts().size(); i++) {
                assertEquals(prompt.facts().get(i).label(), rendered.facts().get(i).label());
                assertEquals(prompt.facts().get(i).value().replace("\r\n", "\n"), rendered.facts().get(i).value());
            }
        }
    }

    @Test
    void givenTheWorstFacts_whenListed_thenTheMeasurementsComeBeforeTheFindingsSoTheRendererDropsTheFindingsFirst() {
        List<String> labels = MODULE.prompt(worst("a")).facts().stream().map(fact -> fact.label()).toList();

        assertTrue(labels.indexOf("input") < labels.indexOf("thresholds"));
        assertTrue(labels.indexOf("thresholds") < labels.indexOf("omitted"));
        assertTrue(labels.indexOf("omitted") < labels.indexOf("resource1"));
        assertTrue(labels.indexOf("resource10") < labels.indexOf("finding1"));
        assertEquals("finding16", labels.get(labels.size() - 1));
    }
}
