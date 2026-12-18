package io.shipcheck.backend.modules.layout_stress;

import java.util.List;

/**
 * A valid layout export, as the rules see it (docs/layout-stress.md, 2.7): the labels and the layouts, each with its
 * elements as integers. Nothing is stored as text but the ids; the inherited clip and {@code underScroll} of every element
 * are computed once, when the document is read, so a rule never walks a chain.
 *
 * @param name a label, or null
 * @param engine a label, or null
 * @param build a label, or null
 * @param layouts every layout of the export in the order of the document
 */
record LayoutExport(String name, String engine, String build, List<Layout> layouts) {

    /** A rectangle in viewport pixels, the half-open set {@code [x, x + w) x [y, y + h)} (3.1). */
    record Rect(int x, int y, int w, int h) {

        static final Rect EMPTY = new Rect(0, 0, 0, 0);

        /** The area in pixels; 0 when {@code w} or {@code h} is 0. */
        long area() {
            return (long) w * h;
        }

        /** The intersection (3.1); {@link #EMPTY} when the two share no pixel. */
        Rect intersect(Rect other) {
            long left = Math.max(x, other.x);
            long top = Math.max(y, other.y);
            long right = Math.min((long) x + w, (long) other.x + other.w);
            long bottom = Math.min((long) y + h, (long) other.y + other.h);
            if (right <= left || bottom <= top) {
                return EMPTY;
            }
            return new Rect((int) left, (int) top, (int) (right - left), (int) (bottom - top));
        }
    }

    enum Kind {
        BUTTON,
        TEXT,
        IMAGE,
        CONTAINER,
        DECOR
    }

    /**
     * One element of a layout.
     *
     * @param id the element id, unique inside its layout
     * @param kind what the game says it is
     * @param interactive whether the player can click, tap or select it
     * @param box the box in viewport pixels
     * @param z the draw order, 0 when absent
     * @param parent the index of the parent in {@link Layout#elements()}, or -1 for none (a parent is always an earlier element)
     * @param ancestors how many parents the chain has (0 without a parent), at most 16
     * @param clip the rectangle to which this element clips its descendants, or null
     * @param scrolls whether the content under the clip scrolls
     * @param textOverflow whether the engine reported that the text did not fit
     * @param inheritedClip the clip of the ancestors (their intersection), or null when none clips; empty when they share no pixel
     * @param underScroll whether an ancestor has a clip that scrolls
     */
    record Element(
            String id,
            Kind kind,
            boolean interactive,
            Rect box,
            int z,
            int parent,
            int ancestors,
            Rect clip,
            boolean scrolls,
            boolean textOverflow,
            Rect inheritedClip,
            boolean underScroll) {

        /** What a rule judges (2.7): a button, a text, an image, or an interactive container; never decor. */
        boolean judged() {
            return kind == Kind.BUTTON
                    || kind == Kind.TEXT
                    || kind == Kind.IMAGE
                    || (kind == Kind.CONTAINER && interactive);
        }
    }

    /**
     * One screen state at one resolution.
     *
     * @param screen the screen id
     * @param width the viewport width, 1 to 32768
     * @param height the viewport height, 1 to 32768
     * @param safeArea the safe area, or null
     * @param elements the elements in the order of the document
     */
    record Layout(String screen, int width, int height, Rect safeArea, List<Element> elements) {

        int judged() {
            int count = 0;
            for (Element element : elements) {
                if (element.judged()) {
                    count++;
                }
            }
            return count;
        }

        int interactive() {
            int count = 0;
            for (Element element : elements) {
                if (element.interactive()) {
                    count++;
                }
            }
            return count;
        }

        int decor() {
            int count = 0;
            for (Element element : elements) {
                if (element.kind() == Kind.DECOR) {
                    count++;
                }
            }
            return count;
        }
    }

    int elementsTotal() {
        return layouts.stream().mapToInt(layout -> layout.elements().size()).sum();
    }

    /** How many elements a rule judges. */
    int judgedElements() {
        return layouts.stream().mapToInt(Layout::judged).sum();
    }

    int interactiveElements() {
        return layouts.stream().mapToInt(Layout::interactive).sum();
    }

    int decorElements() {
        return layouts.stream().mapToInt(Layout::decor).sum();
    }
}
