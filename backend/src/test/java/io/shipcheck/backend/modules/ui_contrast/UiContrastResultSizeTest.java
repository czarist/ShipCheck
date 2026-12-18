package io.shipcheck.backend.modules.ui_contrast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunResultSink;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Element;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Screen;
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
 * The worst case of the result document (docs/ui-contrast.md 5.2), computed and not hard-coded: four entries with the
 * longest paths and labels of four-byte characters, the largest export that the reader accepts (100 screens, 5000
 * failing elements, judged by the rules at level AAA and written by {@code Summary.of}, the production path), serialised as the sink does. The second test fills every member
 * with its widest value (12 described elements with ids of 64 characters, 8 screens, the three
 * simulated pairs, a level of {@code AAA}), so that a later change of a cap or a member fails here and not in a run. Both
 * must stay below the three limits of the channel.
 */
@Tag("unit")
class UiContrastResultSizeTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int LIMIT_BYTES = 64 * 1024;
    private static final int LIMIT_VALUES = 10_000;
    private static final int LIMIT_DEPTH = 8;

    private static String longest(int codePoints) {
        return new String(Character.toChars(0x1D11E)).repeat(codePoints);
    }

    /** The largest export the reader accepts: 100 screens, 5000 elements, 64-character ids. */
    private static UiExport worstExport() {
        List<Screen> screens = new ArrayList<>();
        int perScreen = ExportReader.MAX_ELEMENTS / ExportReader.MAX_SCREENS;
        for (int s = 0; s < ExportReader.MAX_SCREENS; s++) {
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < perScreen; e++) {
                elements.add(new Element("e".repeat(60) + String.format("%04d", e), UiExport.Kind.COMPONENT, 0xFFFFFF, 255, 0xFFFFFF, 0, 0));
            }
            screens.add(new Screen("s".repeat(60) + String.format("%04d", s), elements));
        }
        return new UiExport(longest(120), longest(120), longest(120), screens, 0, ExportReader.MAX_ELEMENTS, 0);
    }

    private static Map<String, Object> pair() {
        Map<String, Object> pair = new LinkedHashMap<>();
        pair.put("fg", "#ffffff");
        pair.put("bg", "#ffffff");
        pair.put("ratioHundredths", 2100L);
        pair.put("collapses", false);
        return pair;
    }

    private static Map<String, Object> widestItem() {
        Map<String, Object> simulated = new LinkedHashMap<>();
        simulated.put("protanopia", pair());
        simulated.put("deuteranopia", pair());
        simulated.put("tritanopia", pair());
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("screenId", "s".repeat(64));
        item.put("id", "e".repeat(64));
        item.put("kind", "component");
        item.put("sizeClass", null);
        item.put("fg", "#ffffff");
        item.put("bg", "#ffffff");
        item.put("ratioHundredths", 2100L);
        item.put("requiredHundredths", 700L);
        item.put("passes", false);
        item.put("simulated", simulated);
        return item;
    }

    private static Map<String, Object> widestScreen() {
        Map<String, Object> screen = new LinkedHashMap<>();
        screen.put("id", "s".repeat(64));
        screen.put("judged", 5000L);
        screen.put("failing", 5000L);
        screen.put("collapsing", 5000L);
        return screen;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> worst(boolean widest) throws InterruptedException {
        UiExport export = worstExport();
        Thresholds level = new Thresholds(Thresholds.Level.AAA);
        Rules.Analysis analysis = Rules.analyze(export, level, () -> false);
        List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 0; i < UiContrastModule.MAX_EXPORTS; i++) {
            Map<String, Object> entry = Summary.of(longest(1024), export, analysis);
            if (widest) {
                entry.put("screens", 5000L);
                entry.put("textElements", 5000L);
                entry.put("componentElements", 5000L);
                entry.put("exemptElements", 5000L);
                entry.put("failingText", 5000L);
                entry.put("failingComponent", 5000L);
                Map<String, Object> collapsing = new LinkedHashMap<>();
                collapsing.put("protanopia", 5000L);
                collapsing.put("deuteranopia", 5000L);
                collapsing.put("tritanopia", 5000L);
                entry.put("collapsing", collapsing);
                entry.put("worstRatioHundredths", 2100L);
                List<Object> screens = new ArrayList<>();
                List<Object> items = new ArrayList<>();
                for (int n = 0; n < 12; n++) {
                    items.add(widestItem());
                    if (n < 8) {
                        screens.add(widestScreen());
                    }
                }
                entry.put("screenList", screens);
                entry.put("screensOmitted", 5000L);
                entry.put("items", items);
                entry.put("itemsOmitted", 5000L);
            }
            entries.add(entry);
        }
        Map<String, Object> thresholds = level.toDocument();
        return Summary.document(Integer.MAX_VALUE, entries, thresholds);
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
        RunResultSink sink = new RunResultSink(UiContrastModule.ID);

        sink.put(UiContrastModule.SUMMARY_SCHEMA, document);

        String json = sink.result().orElseThrow().json();
        JsonNode tree = JSON.readTree(json);
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        System.out.println("UiContrastResultSizeTest: " + bytes + " bytes, " + (values(tree) - 1) + " values, depth " + depth(tree));
        assertTrue(bytes < LIMIT_BYTES, bytes + " bytes");
        assertTrue(values(tree) - 1 < LIMIT_VALUES, (values(tree) - 1) + " values");
        assertTrue(depth(tree) <= LIMIT_DEPTH, "depth " + depth(tree));
        assertEquals(UiContrastModule.MAX_EXPORTS, tree.get("exports").size());
        return tree;
    }

    @Test
    void givenTheLargestExportTheReaderAccepts_whenJudgedAndSummarisedByTheProductionPath_thenItIsBelowTheThreeLimitsOfTheChannel()
            throws Exception {
        assertBelowTheLimits(worst(false));
    }

    @Test
    void givenTheWorstDocumentWithEveryStatisticAtItsWidest_whenStored_thenItIsBelowTheThreeLimitsOfTheChannel()
            throws Exception {
        JsonNode tree = assertBelowTheLimits(worst(true));

        int bytes = tree.toString().getBytes(StandardCharsets.UTF_8).length;
        assertTrue(bytes > 40_000, "the worst case must really be large, it is " + bytes + " bytes");
        // the nesting is exactly seven levels: document, exports, entry, items, item, simulated, mode
        assertEquals(7, depth(tree));
    }
}
