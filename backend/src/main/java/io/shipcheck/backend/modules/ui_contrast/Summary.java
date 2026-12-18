package io.shipcheck.backend.modules.ui_contrast;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The result document {@code ui_contrast.summary/1} (docs/ui-contrast.md, 5.2): the state of each export, its labels and
 * the sizes of the export. The members that the rules of UC4 to UC6 will fill (the failing counts, the collapse counts, the
 * worst ratio, the list of screens and the described elements) and {@code thresholds} are {@code null} for an {@code ok}
 * export until then: the document never says 0 or "fine" for a statistic that was not computed. An export with nothing to
 * judge has nothing to compute, so its members of the rules are final: 0, empty lists and no worst ratio.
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
        entry.put("screens", 0L);
        entry.put("textElements", 0L);
        entry.put("componentElements", 0L);
        entry.put("exemptElements", 0L);
        settled(entry);
        return entry;
    }

    /** An export that was read: {@code ok}, or {@code empty} when it has no element to judge. */
    static Map<String, Object> of(String path, UiExport export) {
        boolean empty = export.judged() == 0;
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", (empty ? State.EMPTY : State.OK).wire());
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("name", export.name());
        labels.put("engine", export.engine());
        labels.put("build", export.build());
        entry.put("export", labels);
        entry.put("screens", (long) export.screens().size());
        entry.put("textElements", (long) export.textElements());
        entry.put("componentElements", (long) export.componentElements());
        entry.put("exemptElements", (long) export.exemptElements());
        if (empty) {
            settled(entry);
        } else {
            entry.put("failingText", null);
            entry.put("failingComponent", null);
            entry.put("collapsing", null);
            entry.put("worstRatioHundredths", null);
            entry.put("screenList", null);
            entry.put("screensOmitted", null);
            entry.put("items", null);
            entry.put("itemsOmitted", null);
        }
        return entry;
    }

    /** The members of the rules of an export that no rule judges: the final values, not an absent statistic. */
    private static void settled(Map<String, Object> entry) {
        entry.put("failingText", 0L);
        entry.put("failingComponent", 0L);
        Map<String, Object> collapsing = new LinkedHashMap<>();
        collapsing.put("protanopia", 0L);
        collapsing.put("deuteranopia", 0L);
        collapsing.put("tritanopia", 0L);
        entry.put("collapsing", collapsing);
        entry.put("worstRatioHundredths", null);
        entry.put("screenList", List.of());
        entry.put("screensOmitted", 0L);
        entry.put("items", List.of());
        entry.put("itemsOmitted", 0L);
    }
}
