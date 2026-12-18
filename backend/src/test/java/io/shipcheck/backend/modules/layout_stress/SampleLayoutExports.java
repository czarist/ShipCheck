package io.shipcheck.backend.modules.layout_stress;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The generated exports of docs/layout-stress.md 8.2, built in memory by the exact generator of the document: two profiles
 * of one script, {@code complete} (three layouts, every judged element where it should be) and {@code broken} (the four
 * layouts and the faults of 8.4). All numbers are integers; the file is {@code {}, one layout head or element per line and
 * one LF, the members of an element in the order of 8.2.
 */
public final class SampleLayoutExports {

    public static final String NAME = "layouts.layout-stress.json";

    private record Layout(String screen, int width, int height, String safe, List<String> elements) {}

    private static final String HUD_SAFE = rect(64, 36, 1152, 648);
    private static final String WIDE_SAFE = rect(120, 0, 3200, 1440);

    private SampleLayoutExports() {}

    public static byte[] complete() {
        return export(
                "Inventory and HUD",
                List.of(
                        inventory(1920, 1080, null, 360, 140, false, null, null),
                        inventory(3440, 1440, WIDE_SAFE, 1120, 320, false, null, null),
                        new Layout(
                                "hud",
                                1280,
                                720,
                                HUD_SAFE,
                                List.of(
                                        el("health_text", "text", false, 64, 36, 200, 32, ", \"textOverflow\": false"),
                                        el("minimap", "image", false, 1000, 36, 216, 216, ""),
                                        el("pause_button", "button", true, 1128, 600, 80, 48, ", \"z\": 1"),
                                        el(
                                                "quest_list",
                                                "container",
                                                false,
                                                64,
                                                120,
                                                320,
                                                240,
                                                ", \"clip\": " + rect(64, 120, 320, 240) + ", \"scrolls\": true"),
                                        el("quest_1", "text", false, 64, 120, 320, 32, ", \"parent\": \"quest_list\""),
                                        el("quest_2", "text", false, 64, 160, 320, 32, ", \"parent\": \"quest_list\""),
                                        el("quest_9", "text", false, 64, 400, 320, 32, ", \"parent\": \"quest_list\"")))));
    }

    public static byte[] broken() {
        return export(
                "Inventory and HUD, stressed",
                List.of(
                        inventory(1920, 1080, null, 360, 140, false, null, null),
                        inventory(3440, 1440, WIDE_SAFE, 1120, 320, true, -20, 3400),
                        new Layout(
                                "hud",
                                1280,
                                720,
                                HUD_SAFE,
                                List.of(
                                        el("health_text", "text", false, 40, 36, 200, 32, ""),
                                        el("heal_button", "button", true, 500, 600, 100, 48, ", \"z\": 1"),
                                        el("buff_button", "button", true, 560, 600, 100, 48, ", \"z\": 1"),
                                        el("shop_button", "button", true, 700, 500, 40, 40, ", \"z\": 1"),
                                        el("shop_popup_button", "button", true, 690, 490, 100, 100, ", \"z\": 2"),
                                        el("menu_button", "button", true, 900, 600, 80, 20, ", \"z\": 1"),
                                        el("mute_button", "button", true, 1000, 600, 10, 10, ", \"z\": 1"))),
                        new Layout(
                                "inventory",
                                1280,
                                720,
                                null,
                                List.of(
                                        el("panel", "container", false, 40, 60, 1200, 600, ""),
                                        el("use_button", "button", true, 1300, 600, 120, 56, ", \"z\": 1")))));
    }

    private static String rect(int x, int y, int w, int h) {
        return "{\"x\": " + x + ", \"y\": " + y + ", \"w\": " + w + ", \"h\": " + h + "}";
    }

    /** One element; {@code extra} is the rest of the members, already in the order of 8.2 and with its leading separator. */
    private static String el(String id, String kind, boolean interactive, int x, int y, int w, int h, String extra) {
        return "{\"id\": \"" + id + "\", \"kind\": \"" + kind + "\", \"interactive\": " + interactive + ", \"x\": " + x
                + ", \"y\": " + y + ", \"w\": " + w + ", \"h\": " + h + extra + "}";
    }

    /**
     * The inventory panel (1200 by 800, a clipping container over a decor backdrop that bleeds 40 px) at one resolution;
     * the three last arguments are the faults of {@code broken}: the title that overflows, the icon 20 px off the left edge
     * and the "Use" button anchored to a 16:9 offset (null: not at fault).
     */
    private static Layout inventory(
            int width, int height, String safe, int px, int py, boolean overflow, Integer iconX, Integer useX) {
        List<String> elements = new ArrayList<>();
        elements.add(el("backdrop", "decor", false, -40, -40, width + 80, height + 80, ""));
        elements.add(el("panel", "container", false, px, py, 1200, 800, ", \"clip\": " + rect(px, py, 1200, 800)));
        elements.add(el(
                "title", "text", false, px + 20, py + 10, 400, 48, ", \"parent\": \"panel\"" + (overflow ? ", \"textOverflow\": true" : "")));
        elements.add(el(
                "item_icon",
                "image",
                false,
                iconX == null ? px + 40 : iconX,
                py + 80,
                96,
                96,
                iconX == null ? ", \"parent\": \"panel\"" : ""));
        elements.add(el("close_button", "button", true, px + 1140, py + 10, 48, 48, ", \"z\": 1, \"parent\": \"panel\""));
        elements.add(el(
                "use_button", "button", true, useX == null ? px + 1000 : useX, py + 720, 180, 56, ", \"z\": 1, \"parent\": \"panel\""));
        return new Layout("inventory", width, height, safe, elements);
    }

    private static byte[] export(String name, List<Layout> layouts) {
        StringBuilder out = new StringBuilder();
        out.append("{\n\"format\": \"shipcheck.layout-stress\",\n\"formatVersion\": 1,\n");
        out.append("\"export\": {\"name\": \"").append(name).append("\"},\n\"layouts\": [\n");
        for (int l = 0; l < layouts.size(); l++) {
            Layout layout = layouts.get(l);
            out.append("{\"screen\": \"").append(layout.screen()).append("\", \"viewport\": {\"width\": ")
                    .append(layout.width()).append(", \"height\": ").append(layout.height()).append("}");
            if (layout.safe() != null) {
                out.append(", \"safeArea\": ").append(layout.safe());
            }
            out.append(", \"elements\": [\n");
            for (int e = 0; e < layout.elements().size(); e++) {
                out.append(layout.elements().get(e)).append(e + 1 < layout.elements().size() ? ",\n" : "\n");
            }
            out.append("]}").append(l + 1 < layouts.size() ? ",\n" : "\n");
        }
        out.append("]\n}\n");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }
}
