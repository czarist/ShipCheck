package io.shipcheck.backend.modules.ui_contrast;

import io.shipcheck.backend.modules.ui_contrast.Rules.Judged;
import io.shipcheck.backend.modules.ui_contrast.Rules.ScreenStat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The result document {@code ui_contrast.summary/1} (docs/ui-contrast.md, 5.2): the state of each export, its labels, the
 * sizes of the export, and for an {@code ok} export the statistics of the rules, the screens and the described elements
 * with the colours as the three vision modes show them. An export with nothing to judge ({@code empty}) or that could
 * not be read ({@code invalid}) has the final values: 0, empty lists and no worst ratio, never a statistic that was not
 * computed. Nesting is exactly 7 levels at the deepest (document, {@code exports}, an entry, {@code items}, an item,
 * {@code simulated}, a mode): no member may be added below a mode.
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

    private static final VisionMode[] MODES = VisionMode.values();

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
        statistics(entry, Rules.none());
        return entry;
    }

    /** An export that was read: {@code ok}, or {@code empty} when it has no element to judge ({@link Rules#none()}). */
    static Map<String, Object> of(String path, UiExport export, Rules.Analysis analysis) {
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
        statistics(entry, empty ? Rules.none() : analysis);
        return entry;
    }

    /** The members of the rules (5.2). */
    private static void statistics(Map<String, Object> entry, Rules.Analysis analysis) {
        entry.put("failingText", analysis.failingText());
        entry.put("failingComponent", analysis.failingComponent());
        Map<String, Object> collapsing = new LinkedHashMap<>();
        for (int m = 0; m < MODES.length; m++) {
            collapsing.put(MODES[m].wire(), analysis.collapsing()[m]);
        }
        entry.put("collapsing", collapsing);
        entry.put("worstRatioHundredths", analysis.worstRatio());
        List<ScreenStat> screens = analysis.screenList();
        List<Map<String, Object>> screenList = new ArrayList<>();
        for (ScreenStat screen : screens) {
            Map<String, Object> described = new LinkedHashMap<>();
            described.put("id", screen.id());
            described.put("judged", screen.judged());
            described.put("failing", screen.failing());
            described.put("collapsing", screen.collapsing());
            screenList.add(described);
        }
        entry.put("screenList", List.copyOf(screenList));
        entry.put("screensOmitted", (long) (analysis.screens().size() - screens.size()));
        List<Judged> items = analysis.items();
        List<Map<String, Object>> described = new ArrayList<>();
        for (Judged item : items) {
            described.add(item(item));
        }
        entry.put("items", List.copyOf(described));
        entry.put("itemsOmitted", (long) (analysis.judged().size() - items.size()));
    }

    /** One described element: the composited colours, the ratio and what each mode shows (5.2). */
    private static Map<String, Object> item(Judged judged) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("screenId", judged.screenId());
        item.put("id", judged.element().id());
        item.put("kind", judged.element().kind().name().toLowerCase(Locale.ROOT));
        item.put("sizeClass", judged.sizeClass());
        item.put("fg", Colors.hex(judged.fg()));
        item.put("bg", Colors.hex(judged.element().bg()));
        item.put("ratioHundredths", judged.ratio());
        item.put("requiredHundredths", judged.required());
        item.put("passes", judged.passes());
        Map<String, Object> simulated = new LinkedHashMap<>();
        for (int m = 0; m < MODES.length; m++) {
            Map<String, Object> mode = new LinkedHashMap<>();
            mode.put("fg", Colors.hex(Colors.toRgb(MODES[m].simulate(judged.fg()))));
            mode.put("bg", Colors.hex(Colors.toRgb(MODES[m].simulate(judged.element().bg()))));
            mode.put("ratioHundredths", judged.simulated()[m]);
            mode.put("collapses", judged.collapses()[m]);
            simulated.put(MODES[m].wire(), mode);
        }
        item.put("simulated", simulated);
        return item;
    }
}
