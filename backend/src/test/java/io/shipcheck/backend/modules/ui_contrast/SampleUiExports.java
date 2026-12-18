package io.shipcheck.backend.modules.ui_contrast;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The generated exports of docs/ui-contrast.md 8.2, built in memory by the exact generator of the document: two profiles
 * of one script, {@code complete} (every element meets its requirement, in normal vision and under the three simulations)
 * and {@code broken} (the faults of 8.4). All numbers are integers; the file is {@code {}, one member or element per line
 * and one LF.
 */
public final class SampleUiExports {

    public static final String NAME = "screens.ui-contrast.json";

    private record Screen(String id, List<String> elements) {}

    private static final List<Screen> COMPLETE = List.of(
            new Screen(
                    "main_menu",
                    List.of(
                            text("title", "#ffffff", "#202020", 32, 700),
                            text("subtitle", "#e0e0e0", "#202020", 18, 0),
                            text("play_label", "#202020", "#e0e0e0", 18, 700),
                            component("play_border", "#e0e0e0", "#202020"),
                            "{\"id\": \"version_label\", \"kind\": \"exempt\"}")),
            new Screen(
                    "hud",
                    List.of(
                            text("health_text", "#00ff00", "#000000", 20, 0),
                            text("ammo_text", "#ffffffcc", "#202020", 16, 0),
                            text("score_text", "#949494", "#ffffff", 24, 0),
                            component("health_icon", "#ff0000", "#000000"))));

    private static final List<Screen> BROKEN = List.of(
            new Screen(
                    "main_menu",
                    List.of(
                            text("title", "#ffffff", "#202020", 32, 700),
                            text("error_text", "#ff0000", "#202020", 16, 0),
                            component("play_border", "#e0e0e0", "#202020"),
                            component("divider", "#404040", "#202020"))),
            new Screen(
                    "hud",
                    List.of(
                            text("danger_label", "#ff0000", "#000000", 18, 0),
                            component("health_icon", "#ff0000", "#004000"))),
            new Screen(
                    "settings",
                    List.of(
                            text("label_hint", "#777777", "#ffffff", 16, 0),
                            text("label_ok", "#767676", "#ffffff", 16, 0),
                            text("caption_large", "#959595", "#ffffff", 24, 0),
                            "{\"id\": \"old_logo\", \"kind\": \"exempt\"}")));

    private SampleUiExports() {}

    public static byte[] complete() {
        return export("Menu and HUD", COMPLETE);
    }

    public static byte[] broken() {
        return export("Menu, HUD and settings", BROKEN);
    }

    /** A text element; a {@code weight} of 0 is not written. */
    private static String text(String id, String fg, String bg, int sizePx, int weight) {
        return "{\"id\": \"" + id + "\", \"kind\": \"text\", \"fg\": \"" + fg + "\", \"bg\": \"" + bg + "\", \"sizePx\": " + sizePx
                + (weight == 0 ? "" : ", \"weight\": " + weight) + "}";
    }

    private static String component(String id, String fg, String bg) {
        return "{\"id\": \"" + id + "\", \"kind\": \"component\", \"fg\": \"" + fg + "\", \"bg\": \"" + bg + "\"}";
    }

    private static byte[] export(String name, List<Screen> screens) {
        StringBuilder out = new StringBuilder();
        out.append("{\n\"format\": \"shipcheck.ui-contrast\",\n\"formatVersion\": 1,\n");
        out.append("\"export\": {\"name\": \"").append(name).append("\"},\n\"screens\": [\n");
        for (int s = 0; s < screens.size(); s++) {
            out.append("{\"id\": \"").append(screens.get(s).id()).append("\", \"elements\": [\n");
            List<String> elements = screens.get(s).elements();
            for (int e = 0; e < elements.size(); e++) {
                out.append(elements.get(e)).append(e + 1 < elements.size() ? ",\n" : "\n");
            }
            out.append("]}").append(s + 1 < screens.size() ? ",\n" : "\n");
        }
        out.append("]\n}\n");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }
}
