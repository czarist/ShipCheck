package io.shipcheck.backend.modules.layout_stress;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The result document {@code layout_stress.summary/1} (docs/layout-stress.md, 5.2): the state of each export, its labels and
 * the sizes of the export. The members that the rules LS4 to LS7 will fill (the failing count, the count per rule, the
 * described layouts) and {@code thresholds} are {@code null} for an {@code ok} export until then: the document never says 0
 * or "fine" for a statistic that was not computed. An export with nothing to judge has nothing to compute, so its members of
 * the rules are final: 0, eight zeros and empty lists.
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

    /** The eight rules of {@code byRule} (5.2), by the member name. */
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

    /** An export that was read: {@code ok}, or {@code empty} when it has no element to judge. */
    static Map<String, Object> of(String path, LayoutExport export) {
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
            entry.put("failingElements", null);
            entry.put("byRule", null);
            entry.put("layouts", null);
            entry.put("layoutsOmitted", null);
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
}
