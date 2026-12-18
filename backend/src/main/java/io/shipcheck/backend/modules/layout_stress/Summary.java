package io.shipcheck.backend.modules.layout_stress;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The result document {@code layout_stress.summary/1} (docs/layout-stress.md, 5.2): the state of each export, its labels, the
 * sizes of the export and, for an {@code ok} export, the statistics of the rules LS4 to LS7: the failing count, the count per
 * rule, the layouts (at most 8, the failing ones first) and in each the failing elements (at most 4) with their
 * {@code issueBits}. An export with nothing to judge ({@code empty}) or that could not be read ({@code invalid}) has the
 * final values: 0, eight zeros and empty lists, never a statistic that was not computed. Nesting is exactly 7 levels at the
 * deepest (document, {@code exports}, an entry, {@code layouts}, a layout, {@code items}, an item): no member may be added
 * below an item.
 */
final class Summary {

    enum State {
        OK,
        EMPTY,
        INVALID;

        String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The eight rules of {@code byRule} (5.2), by the member name, in the order of the bits of {@code issueBits}. */
    static final List<String> RULES = List.of(
            "offscreen", "outsideViewport", "outsideSafeArea", "clipped", "overlap", "covered", "tooSmall", "textOverflow");

    private Summary() {}

    /** The whole document of a run: {@code entries} are the judged exports, in the order of the path. */
    static Map<String, Object> document(int total, List<Map<String, Object>> entries, Map<String, Object> thresholds) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("exportsTotal", (long) total);
        document.put("exportsAnalyzed", (long) entries.size());
        document.put("thresholds", thresholds);
        document.put("exports", List.copyOf(entries));
        return document;
    }

    /** An export that has a problem, or a file that could not be read: no labels and every number 0 (5.2). */
    static Map<String, Object> invalid(String path) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", State.INVALID.wire());
        entry.put("export", null);
        entry.put("layoutsTotal", 0L);
        entry.put("elementsTotal", 0L);
        entry.put("judgedElements", 0L);
        entry.put("interactiveElements", 0L);
        entry.put("decorElements", 0L);
        settled(entry);
        return entry;
    }

    /**
     * An export that was read: {@code ok}, or {@code empty} when it has no element to judge. {@code analysis} is what the
     * rules found out; it is ignored (and may be null) for an {@code empty} export.
     */
    static Map<String, Object> of(String path, LayoutExport export, Rules.Analysis analysis) {
        boolean empty = export.judgedElements() == 0;
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", (empty ? State.EMPTY : State.OK).wire());
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("name", export.name());
        labels.put("engine", export.engine());
        labels.put("build", export.build());
        entry.put("export", labels);
        entry.put("layoutsTotal", (long) export.layouts().size());
        entry.put("elementsTotal", (long) export.elementsTotal());
        entry.put("judgedElements", (long) export.judgedElements());
        entry.put("interactiveElements", (long) export.interactiveElements());
        entry.put("decorElements", (long) export.decorElements());
        if (empty) {
            settled(entry);
        } else {
            statistics(entry, analysis);
        }
        return entry;
    }

    /** The members of the rules of an export that no rule judges: the final values, not an absent statistic. */
    private static void settled(Map<String, Object> entry) {
        entry.put("failingElements", 0L);
        Map<String, Object> byRule = new LinkedHashMap<>();
        for (String rule : RULES) {
            byRule.put(rule, 0L);
        }
        entry.put("byRule", byRule);
        entry.put("layouts", List.of());
        entry.put("layoutsOmitted", 0L);
    }

    /** The members of the rules of an export that was judged (5.2). */
    private static void statistics(Map<String, Object> entry, Rules.Analysis analysis) {
        entry.put("failingElements", analysis.failingElements());
        Map<String, Object> byRule = new LinkedHashMap<>();
        for (int rule = 0; rule < RULES.size(); rule++) {
            byRule.put(RULES.get(rule), analysis.byRule()[rule]);
        }
        entry.put("byRule", byRule);
        List<Rules.LayoutStat> listed = analysis.layoutList();
        List<Map<String, Object>> layouts = new ArrayList<>();
        for (Rules.LayoutStat stat : listed) {
            layouts.add(layout(stat));
        }
        entry.put("layouts", List.copyOf(layouts));
        entry.put("layoutsOmitted", (long) (analysis.layouts().size() - listed.size()));
    }

    private static Map<String, Object> layout(Rules.LayoutStat stat) {
        LayoutExport.Layout layout = stat.layout();
        Map<String, Object> described = new LinkedHashMap<>();
        described.put("screenId", layout.screen());
        described.put("width", (long) layout.width());
        described.put("height", (long) layout.height());
        described.put("safeArea", layout.safeArea() == null ? null : box(layout.safeArea()));
        described.put("judged", (long) layout.judged());
        described.put("failing", stat.failing());
        List<Map<String, Object>> items = new ArrayList<>();
        for (int index : stat.items()) {
            LayoutExport.Element element = layout.elements().get(index);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", element.id());
            item.put("kind", element.kind().name().toLowerCase(Locale.ROOT));
            item.put("interactive", element.interactive());
            item.putAll(box(element.box()));
            item.put("issueBits", (long) stat.bits()[index]);
            items.add(item);
        }
        described.put("items", List.copyOf(items));
        described.put("itemsOmitted", stat.failing() - items.size());
        return described;
    }

    private static Map<String, Object> box(LayoutExport.Rect rect) {
        Map<String, Object> box = new LinkedHashMap<>();
        box.put("x", (long) rect.x());
        box.put("y", (long) rect.y());
        box.put("w", (long) rect.w());
        box.put("h", (long) rect.h());
        return box;
    }
}
