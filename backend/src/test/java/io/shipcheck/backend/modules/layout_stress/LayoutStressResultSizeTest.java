package io.shipcheck.backend.modules.layout_stress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunResultSink;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Element;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Kind;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Layout;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Rect;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The worst case of the result document (docs/layout-stress.md 5.2), computed and not hard-coded, in two parts. First the
 * largest export that the reader accepts (120 layouts, 10000 elements, 64-character ids, labels of four-byte characters),
 * written by {@code Summary.of}, the production path, four times with the longest paths, serialised as the sink does. The
 * second test fills every member that the rules task will write with its widest value, exactly as 5.2 computes its worst
 * case (8 layouts of 4 items, ids of 64 characters, x and y at -1000000, w and h at 1000000, {@code issueBits} 255, level {@code AAA}),
 * so that a later change of a cap or a member fails here and not in a run. Both must stay below the three limits of the
 * channel, and the second must have the nesting of exactly seven levels that 5.2 states.
 */
@Tag("unit")
class LayoutStressResultSizeTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int LIMIT_BYTES = 64 * 1024;
    private static final int LIMIT_VALUES = 10_000;
    private static final int LIMIT_DEPTH = 8;

    private static String longest(int codePoints) {
        return new String(Character.toChars(0x1D11E)).repeat(codePoints);
    }

    /** The largest export the reader accepts: 120 layouts, 10000 elements (83 and 84 a layout), 64-character ids. */
    private static LayoutExport worstExport() {
        List<Layout> layouts = new ArrayList<>();
        int number = 0;
        for (int l = 0; l < ExportReader.MAX_LAYOUTS; l++) {
            List<Element> elements = new ArrayList<>();
            int count = l < 40 ? 84 : 83;
            for (int e = 0; e < count; e++) {
                elements.add(new Element(
                        "e".repeat(60) + String.format("%04d", number++),
                        Kind.CONTAINER,
                        true,
                        new Rect(-1_000_000, -1_000_000, 1_000_000, 1_000_000),
                        0,
                        -1,
                        0,
                        null,
                        false,
                        false,
                        null,
                        false));
            }
            layouts.add(new Layout("s".repeat(60) + String.format("%04d", l), 32768, 32768, new Rect(0, 0, 32768, 32768), elements));
        }
        return new LayoutExport(longest(120), longest(120), longest(120), layouts);
    }

    private static Map<String, Object> rect(long x, long y, long w, long h) {
        Map<String, Object> rect = new LinkedHashMap<>();
        rect.put("x", x);
        rect.put("y", y);
        rect.put("w", w);
        rect.put("h", h);
        return rect;
    }

    private static Map<String, Object> widestItem() {
        Map<String, Object> item = new LinkedHashMap<>(rect(-1_000_000, -1_000_000, 1_000_000, 1_000_000));
        item.put("id", "e".repeat(64));
        item.put("kind", "container");
        item.put("interactive", true);
        item.put("issueBits", 255L);
        return item;
    }

    private static Map<String, Object> widestLayout() {
        Map<String, Object> layout = new LinkedHashMap<>();
        layout.put("screenId", "s".repeat(64));
        layout.put("width", 32768L);
        layout.put("height", 32768L);
        layout.put("safeArea", rect(16384, 16384, 16384, 16384));
        layout.put("judged", 1000L);
        layout.put("failing", 1000L);
        List<Object> items = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            items.add(widestItem());
        }
        layout.put("items", items);
        layout.put("itemsOmitted", 996L);
        return layout;
    }

    private static Map<String, Object> worst(boolean widest) {
        return worst(worstExport(), widest);
    }

    private static Map<String, Object> worst(LayoutExport export, boolean widest) {
        Rules.Analysis analysis;
        try {
            analysis = Rules.analyze(export, Thresholds.of(() -> "AAA"), () -> false);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 0; i < LayoutStressModule.MAX_EXPORTS; i++) {
            Map<String, Object> entry = Summary.of(longest(1024), export, analysis);
            if (widest) {
                entry.put("layoutsTotal", 120L);
                entry.put("failingElements", 10000L);
                Map<String, Object> byRule = new LinkedHashMap<>();
                for (String rule : Summary.RULES) {
                    byRule.put(rule, rule.equals("overlap") || rule.equals("covered") ? 1_273_080L : 10000L);
                }
                entry.put("byRule", byRule);
                List<Object> layouts = new ArrayList<>();
                for (int n = 0; n < 8; n++) {
                    layouts.add(widestLayout());
                }
                entry.put("layouts", layouts);
                entry.put("layoutsOmitted", 112L);
            }
            entries.add(entry);
        }
        Map<String, Object> thresholds = new LinkedHashMap<>();
        thresholds.put("level", "AAA");
        thresholds.put("minTargetPx", 44L);
        thresholds.put("overlapMinPercent", 10L);
        return Summary.document(Integer.MAX_VALUE, entries, widest ? thresholds : Thresholds.of(() -> "AAA").toDocument());
    }

    private static int values(JsonNode node) {
        int count = 1;
        for (JsonNode child : node) {
            count += values(child);
        }
        return count;
    }

    private static int depth(JsonNode node) {
        int deepest = 0;
        for (JsonNode child : node) {
            deepest = Math.max(deepest, depth(child));
        }
        return deepest + (node.isArray() || node.isObject() ? 1 : 0);
    }

    private static JsonNode assertBelowTheLimits(Map<String, Object> document) {
        RunResultSink sink = new RunResultSink(LayoutStressModule.ID);

        sink.put(LayoutStressModule.SUMMARY_SCHEMA, document);

        String json = sink.result().orElseThrow().json();
        JsonNode tree = JSON.readTree(json);
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        System.out.println("LayoutStressResultSizeTest: " + bytes + " bytes, " + (values(tree) - 1) + " values, depth " + depth(tree));
        assertTrue(bytes < LIMIT_BYTES, bytes + " bytes");
        assertTrue(values(tree) - 1 < LIMIT_VALUES, (values(tree) - 1) + " values");
        assertTrue(depth(tree) <= LIMIT_DEPTH, "depth " + depth(tree));
        assertEquals(LayoutStressModule.MAX_EXPORTS, tree.get("exports").size());
        return tree;
    }

    @Test
    void givenTheLargestExportTheReaderAccepts_whenSummarisedByTheProductionPath_thenItIsBelowTheThreeLimitsOfTheChannel() {
        assertBelowTheLimits(worst(false));
    }

    @Test
    void givenTheWorstDocumentWithEveryStatisticAtItsWidest_whenStored_thenItIsBelowTheThreeLimitsAndSevenLevelsDeep() {
        JsonNode tree = assertBelowTheLimits(worst(true));

        int bytes = tree.toString().getBytes(StandardCharsets.UTF_8).length;
        assertTrue(bytes > 40_000, "the worst case must really be large, it is " + bytes + " bytes");
        // docs/layout-stress.md 5.2 computes 53715 bytes and 1671 values for the same shape (it takes -1000000 for w and h too, which the format
        // does not allow, so it is an upper bound of this one); the number of values and the nesting are exact
        assertTrue(bytes <= 53_715, bytes + " bytes against the 53715 of the format document");
        assertEquals(1671, values(tree) - 1);
        // the nesting is exactly seven levels: document, exports, entry, layouts, layout, items, item
        assertEquals(7, depth(tree));
    }

    /** The heaviest legal input of 4.9 through the rules and the production summary: every pair of 39 full layouts conflicts. */
    @Test
    void givenThe39FullLayoutsWhoseEveryPairConflicts_whenJudgedAndSummarised_thenTheDocumentIsBelowTheLimitsWithTheCompleteCounts() {
        List<Layout> layouts = new ArrayList<>();
        for (int l = 0; l < 40; l++) {
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < (l < 39 ? 256 : 16); e++) {
                elements.add(new Element(
                        "e".repeat(60) + String.format("%04d", e),
                        Kind.BUTTON,
                        true,
                        new Rect(50, 50, 50, 50),
                        0,
                        -1,
                        0,
                        null,
                        false,
                        false,
                        null,
                        false));
            }
            layouts.add(new Layout("s".repeat(60) + String.format("%04d", l), 1280, 720, null, elements));
        }

        JsonNode tree = assertBelowTheLimits(worst(new LayoutExport(longest(120), longest(120), longest(120), layouts), false));

        JsonNode entry = tree.get("exports").get(0);
        assertEquals(1_273_080, entry.get("byRule").get("covered").asLong());
        assertEquals(39 * 256 + 16, entry.get("failingElements").asLong());
        assertEquals(8, entry.get("layouts").size());
        assertEquals(32, entry.get("layouts").get(0).get("items").get(0).get("issueBits").asInt());
        assertEquals("AAA", tree.get("thresholds").get("level").asString());
    }
}
