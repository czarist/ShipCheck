package io.shipcheck.backend.modules.ui_contrast;

import java.util.List;

/**
 * A valid UI export, as the rules see it (docs/ui-contrast.md, 2.8): the labels, the screens that hold the elements to
 * judge, and the sizes of the document. Every colour is integers, every class is decided; nothing is stored as text but
 * the ids. {@code exempt} elements are counted and never kept: no rule judges them.
 *
 * @param name a label, or null
 * @param engine a label, or null
 * @param build a label, or null
 * @param screens every screen of the export in the order of the document, each with its judged elements
 * @param textElements how many {@code text} elements the export has
 * @param componentElements how many {@code component} elements the export has
 * @param exemptElements how many {@code exempt} elements the export has
 */
record UiExport(
        String name,
        String engine,
        String build,
        List<Screen> screens,
        int textElements,
        int componentElements,
        int exemptElements) {

    /** The elements of a screen that a rule judges ({@code text} and {@code component}), in the order of the document. */
    record Screen(String id, List<Element> elements) {}

    enum Kind {
        TEXT,
        COMPONENT
    }

    /** What the weight of a bold text must reach to be large together with {@link #LARGE_BOLD_PX}, and the size that is large alone. */
    static final int LARGE_PX = 24;

    static final int LARGE_BOLD_WEIGHT = 700;
    static final int LARGE_BOLD_PX = 19;

    /**
     * One judged element.
     *
     * @param fg the foreground as {@code 0xRRGGBB}, before any compositing
     * @param fgAlpha the alpha of the foreground, 0 to 255 (255 when it was written with six digits)
     * @param bg the opaque background as {@code 0xRRGGBB}
     * @param sizePx the size of a text element, 1 to 1000; 0 for a component
     * @param weight the weight of a text element, 1 to 1000 (400 when absent); 0 for a component
     */
    record Element(String id, Kind kind, int fg, int fgAlpha, int bg, int sizePx, int weight) {

        /** Large text (docs/ui-contrast.md, 2.8): 24 px, or bold and 19 px; a component has no size class. */
        boolean large() {
            return kind == Kind.TEXT && (sizePx >= LARGE_PX || (weight >= LARGE_BOLD_WEIGHT && sizePx >= LARGE_BOLD_PX));
        }
    }

    /** How many elements a rule judges. */
    int judged() {
        return textElements + componentElements;
    }
}
