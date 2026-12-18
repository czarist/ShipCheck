package io.shipcheck.backend.modules.layout_stress;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Element;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Layout;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Rect;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * The rules LS4 to LS7 of docs/layout-stress.md (section 4) on one export that is {@code ok}: the position of each judged
 * element against the viewport, the safe area and the clips of its ancestors (4.3, 4.4), the hit target (4.5), the overlap
 * and covering of the interactive elements (4.6), the engine's text-overflow report (4.7) and the bound of 200 element
 * findings (4.9). Integers only, in 64 bits, no {@code double}; nothing depends on the clock, the locale or the
 * environment, so the same export and level give the same findings and the same statistics.
 *
 * <p>Memory and work are bounded whatever the boxes are: the pair tests of a layout run over at most 256 candidates (the
 * reader refuses more), and only the best 200 findings are ever held, in a heap, so an export whose every pair conflicts
 * (up to 1273080 findings) costs the time of the tests and never their memory.
 */
final class Rules {

    static final String OFFSCREEN = "layout_stress.element_offscreen";
    static final String OUTSIDE_VIEWPORT = "layout_stress.element_outside_viewport";
    static final String OUTSIDE_SAFE_AREA = "layout_stress.element_outside_safe_area";
    static final String CLIPPED = "layout_stress.element_clipped";
    static final String OVERLAP = "layout_stress.interactive_overlap";
    static final String COVERED = "layout_stress.interactive_covered";
    static final String TARGET_TOO_SMALL = "layout_stress.target_too_small";
    static final String TEXT_OVERFLOW = "layout_stress.text_overflow";
    static final String TRUNCATED = "layout_stress.findings_truncated";

    /** The rules in the order of {@code byRule} and of the bits of {@code issueBits} (5.2): the index is the bit position. */
    static final int R_OFFSCREEN = 0;

    static final int R_OUTSIDE_VIEWPORT = 1;
    static final int R_OUTSIDE_SAFE_AREA = 2;
    static final int R_CLIPPED = 3;
    static final int R_OVERLAP = 4;
    static final int R_COVERED = 5;
    static final int R_TOO_SMALL = 6;
    static final int R_TEXT_OVERFLOW = 7;

    /** The finding code of each rule, by the index above. */
    static final String[] CODES = {
        OFFSCREEN, OUTSIDE_VIEWPORT, OUTSIDE_SAFE_AREA, CLIPPED, OVERLAP, COVERED, TARGET_TOO_SMALL, TEXT_OVERFLOW
    };

    /** The place of each rule in the order of the bound of 4.9: offscreen, outside viewport, clipped, safe area, covered, overlap, too small, overflow. */
    private static final int[] CODE_ORDER = {0, 1, 3, 2, 5, 4, 6, 7};

    /** Element findings kept per export (4.9), layouts and elements described in the result (5.2). */
    static final int MAX_FINDINGS = 200;

    static final int MAX_LAYOUTS = 8;
    static final int MAX_ITEMS = 4;

    /** An interactive element at least this much lost is {@code high} (4.2), in permille. */
    static final long HIGH_PERMILLE = 500;

    /** How often the run is asked whether it was cancelled: every 1000 pair tests and every 1000 elements (4.9). */
    private static final int CANCEL_EVERY = 1000;

    private Rules() {}

    /** A finding without its place: the module adds the path. */
    record Finding(String code, Severity severity, Map<String, Object> params) {}

    /**
     * The statistics of one layout (5.2): which elements are named by a finding, and by which rules.
     *
     * @param layout the layout
     * @param bits for each element of the layout, the {@code issueBits} of the findings that name it (0 for none)
     * @param failing how many elements have a bit set
     */
    record LayoutStat(Layout layout, int[] bits, long failing) {

        /** The indexes of the failing elements in the order of the document, at most {@link Rules#MAX_ITEMS}. */
        List<Integer> items() {
            List<Integer> items = new ArrayList<>();
            for (int i = 0; i < bits.length && items.size() < MAX_ITEMS; i++) {
                if (bits[i] != 0) {
                    items.add(i);
                }
            }
            return items;
        }
    }

    /**
     * What the rules found out about one export.
     *
     * @param findings the element findings kept (at most 200) and, last, {@code findings_truncated} when some were dropped
     * @param layouts the statistics of every layout in the order of the export
     * @param failingElements how many judged elements are named by a finding (also by a dropped one)
     * @param byRule how many findings each rule has, complete when findings were dropped, by {@code R_*}
     * @param pairTests how many pair tests of LS6 ran
     */
    record Analysis(List<Finding> findings, List<LayoutStat> layouts, long failingElements, long[] byRule, long pairTests) {

        /** The layouts with a failing element first, then the others, each group in the order of the export; at most 8. */
        List<LayoutStat> layoutList() {
            List<LayoutStat> list = new ArrayList<>();
            for (boolean failing : new boolean[] {true, false}) {
                for (LayoutStat stat : layouts) {
                    if (list.size() < MAX_LAYOUTS && (stat.failing() > 0) == failing) {
                        list.add(stat);
                    }
                }
            }
            return list;
        }
    }

    /** One finding before the bound of 4.9: the sort key and what the params need. */
    private record Candidate(
            Severity severity, int rule, int layout, int first, int second, int subject, int other, long value) {}

    /** The order of 4.9: severity (high first), then code, then the document (layout, first element, second element). */
    private static final Comparator<Candidate> ORDER = Comparator.<Candidate>comparingInt(c -> -c.severity().rank())
            .thenComparingInt(c -> CODE_ORDER[c.rule()])
            .thenComparingInt(Candidate::layout)
            .thenComparingInt(Candidate::first)
            .thenComparingInt(Candidate::second);

    /** Only the best {@link #MAX_FINDINGS} candidates are held; the others are counted. */
    private static final class Kept {
        private final PriorityQueue<Candidate> worstFirst = new PriorityQueue<>(MAX_FINDINGS + 1, ORDER.reversed());
        private final long[] byRule = new long[CODES.length];
        private long total;

        void offer(Candidate candidate) {
            total++;
            byRule[candidate.rule()]++;
            if (worstFirst.size() >= MAX_FINDINGS && ORDER.compare(candidate, worstFirst.peek()) >= 0) {
                return;
            }
            worstFirst.add(candidate);
            if (worstFirst.size() > MAX_FINDINGS) {
                worstFirst.poll();
            }
        }

        List<Candidate> best() {
            List<Candidate> best = new ArrayList<>(worstFirst);
            best.sort(ORDER);
            return best;
        }
    }

    static Analysis analyze(LayoutExport export, Thresholds thresholds, Cancellation cancellation) throws InterruptedException {
        Kept kept = new Kept();
        List<LayoutStat> stats = new ArrayList<>();
        long failingElements = 0;
        long pairTests = 0;
        int seen = 0;
        for (int l = 0; l < export.layouts().size(); l++) {
            cancellation.throwIfCancelled();
            Layout layout = export.layouts().get(l);
            int[] bits = new int[layout.elements().size()];
            Rect viewport = new Rect(0, 0, layout.width(), layout.height());
            for (int i = 0; i < layout.elements().size(); i++) {
                if (seen++ % CANCEL_EVERY == 0) {
                    cancellation.throwIfCancelled();
                }
                element(layout, l, i, viewport, thresholds, bits, kept);
            }
            pairTests += pairs(layout, l, bits, kept, cancellation, pairTests);
            long failing = 0;
            for (int bit : bits) {
                failing += bit != 0 ? 1 : 0;
            }
            failingElements += failing;
            stats.add(new LayoutStat(layout, bits, failing));
        }
        List<Finding> findings = new ArrayList<>();
        for (Candidate candidate : kept.best()) {
            findings.add(finding(export, candidate, thresholds));
        }
        if (kept.total > MAX_FINDINGS) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("maxFindings", (long) MAX_FINDINGS);
            params.put("findingsTotal", kept.total);
            findings.add(new Finding(TRUNCATED, Severity.MEDIUM, params));
        }
        return new Analysis(List.copyOf(findings), List.copyOf(stats), failingElements, kept.byRule.clone(), pairTests);
    }

    // ---- LS4, LS5: one element -----------------------------------------------------------------------

    private static void element(
            Layout layout, int l, int i, Rect viewport, Thresholds thresholds, int[] bits, Kept kept) {
        Element element = layout.elements().get(i);
        if (!element.judged()) {
            return;
        }
        Rect box = element.box();
        long area = box.area();
        if (!element.underScroll()) {
            long inViewport = box.intersect(viewport).area();
            if (inViewport == 0) {
                emit(kept, bits, severity(element, 1000), R_OFFSCREEN, l, i, -1, i, -1, 1000);
            } else if (inViewport < area) {
                long permille = permille(area - inViewport, area, 1, 999);
                emit(kept, bits, severity(element, permille), R_OUTSIDE_VIEWPORT, l, i, -1, i, -1, permille);
            } else if (layout.safeArea() != null) {
                long inSafe = box.intersect(layout.safeArea()).area();
                if (inSafe < area) {
                    long permille = permille(area - inSafe, area, 1, 1000);
                    emit(kept, bits, Severity.MEDIUM, R_OUTSIDE_SAFE_AREA, l, i, -1, i, -1, permille);
                }
            }
            if (element.inheritedClip() != null) {
                long inClip = box.intersect(element.inheritedClip()).area();
                if (inClip < area) {
                    long permille = permille(area - inClip, area, 1, 1000);
                    emit(kept, bits, severity(element, permille), R_CLIPPED, l, i, -1, i, -1, permille);
                }
            }
        }
        if (element.interactive()) {
            long shorter = Math.min(box.w(), box.h());
            long minimum = thresholds.minTargetPx();
            if (shorter < minimum) {
                Severity severity = 2 * shorter < minimum ? Severity.HIGH : Severity.MEDIUM;
                emit(kept, bits, severity, R_TOO_SMALL, l, i, -1, i, -1, 0);
            }
        }
        if (element.textOverflow()) {
            emit(kept, bits, element.interactive() ? Severity.HIGH : Severity.MEDIUM, R_TEXT_OVERFLOW, l, i, -1, i, -1, 0);
        }
    }

    /** 4.2: {@code high} when the element is interactive and at least half of it is lost, {@code medium} otherwise. */
    private static Severity severity(Element element, long permille) {
        return element.interactive() && permille >= HIGH_PERMILLE ? Severity.HIGH : Severity.MEDIUM;
    }

    private static void emit(
            Kept kept,
            int[] bits,
            Severity severity,
            int rule,
            int layout,
            int first,
            int second,
            int subject,
            int other,
            long value) {
        bits[subject] |= 1 << rule;
        if (other >= 0) {
            bits[other] |= 1 << rule;
        }
        kept.offer(new Candidate(severity, rule, layout, first, second, subject, other, value));
    }

    // ---- LS6: pairs of interactive elements ------------------------------------------------------------

    /**
     * The overlap and covering of 4.6 in one layout. Returns how many pair tests ran. {@code before} is the number that ran in
     * the earlier layouts, so that the cancellation check is made every 1000 tests of the export.
     */
    private static long pairs(Layout layout, int l, int[] bits, Kept kept, Cancellation cancellation, long before)
            throws InterruptedException {
        List<Element> elements = layout.elements();
        int count = 0;
        for (Element element : elements) {
            count += element.judged() && element.interactive() ? 1 : 0;
        }
        int[] index = new int[count];
        int[] left = new int[count];
        int[] top = new int[count];
        int[] right = new int[count];
        int[] bottom = new int[count];
        long[] area = new long[count];
        int n = 0;
        for (int i = 0; i < elements.size(); i++) {
            Element element = elements.get(i);
            if (!element.judged() || !element.interactive()) {
                continue;
            }
            // Vis = box, viewport and the clips of the ancestors (4.6)
            Rect box = element.box();
            Rect clip = element.inheritedClip();
            long x0 = Math.max(0, box.x());
            long y0 = Math.max(0, box.y());
            long x1 = Math.min(layout.width(), (long) box.x() + box.w());
            long y1 = Math.min(layout.height(), (long) box.y() + box.h());
            if (clip != null) {
                x0 = Math.max(x0, clip.x());
                y0 = Math.max(y0, clip.y());
                x1 = Math.min(x1, (long) clip.x() + clip.w());
                y1 = Math.min(y1, (long) clip.y() + clip.h());
            }
            if (x1 <= x0 || y1 <= y0) {
                continue; // no visible pixel: already offscreen or clipped, not compared
            }
            index[n] = i;
            left[n] = (int) x0;
            top[n] = (int) y0;
            right[n] = (int) x1;
            bottom[n] = (int) y1;
            area[n] = (x1 - x0) * (y1 - y0);
            n++;
        }
        long tests = 0;
        for (int a = 0; a < n; a++) {
            for (int b = a + 1; b < n; b++) {
                if ((before + ++tests) % CANCEL_EVERY == 0) {
                    cancellation.throwIfCancelled();
                }
                long shareX = Math.min(right[a], right[b]) - Math.max(left[a], left[b]);
                long shareY = Math.min(bottom[a], bottom[b]) - Math.max(top[a], top[b]);
                if (shareX <= 0 || shareY <= 0) {
                    continue;
                }
                long shared = shareX * shareY;
                long smaller = Math.min(area[a], area[b]);
                if (Thresholds.OVERLAP_MIN_PERCENT * shared < smaller) {
                    continue; // under 10 percent of the smaller visible region: a hairline of padding
                }
                if (isAncestor(elements, index[a], index[b])) {
                    continue; // a button inside a clickable panel is not a conflict
                }
                // the lower is drawn first: by z, then by the order of the document (the later is above)
                boolean firstIsLower = elements.get(index[a]).z() <= elements.get(index[b]).z();
                int lower = firstIsLower ? a : b;
                int upper = firstIsLower ? b : a;
                if (shared == area[lower]) {
                    emit(kept, bits, Severity.HIGH, R_COVERED, l, index[a], index[b], index[lower], index[upper], 0);
                } else {
                    emit(kept, bits, Severity.MEDIUM, R_OVERLAP, l, index[a], index[b], index[a], index[b],
                            Math.floorDiv(1000 * shared, smaller));
                }
            }
        }
        return tests;
    }

    /** Whether {@code ancestor} is on the chain of parents of {@code descendant} (a parent is always an earlier element). */
    private static boolean isAncestor(List<Element> elements, int ancestor, int descendant) {
        for (int p = elements.get(descendant).parent(); p >= 0; p = elements.get(p).parent()) {
            if (p == ancestor) {
                return true;
            }
        }
        return false;
    }

    // ---- findings ----------------------------------------------------------------------------------------

    /**
     * 3.2: a part of a whole in permille, rounded down and limited to {@code [min, max]}, so that a figure never says "none" or
     * "all" when it is not.
     */
    static long permille(long part, long whole, long min, long max) {
        return Math.max(min, Math.min(max, Math.floorDiv(1000 * part, whole)));
    }

    private static Finding finding(LayoutExport export, Candidate candidate, Thresholds thresholds) {
        Layout layout = export.layouts().get(candidate.layout());
        Element subject = layout.elements().get(candidate.subject());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("screenId", layout.screen());
        params.put("viewportWidthPx", (long) layout.width());
        params.put("viewportHeightPx", (long) layout.height());
        params.put("elementId", subject.id());
        switch (candidate.rule()) {
            case R_OUTSIDE_VIEWPORT -> params.put("outsideViewportPermille", candidate.value());
            case R_OUTSIDE_SAFE_AREA -> params.put("outsideSafeAreaPermille", candidate.value());
            case R_CLIPPED -> params.put("clippedPermille", candidate.value());
            case R_OVERLAP -> {
                params.put("otherElementId", layout.elements().get(candidate.other()).id());
                params.put("overlapPermille", candidate.value());
            }
            case R_COVERED -> params.put("coveringElementId", layout.elements().get(candidate.other()).id());
            case R_TOO_SMALL -> {
                params.put("widthPx", (long) subject.box().w());
                params.put("heightPx", (long) subject.box().h());
                params.put("requiredPx", (long) thresholds.minTargetPx());
            }
            default -> {
                // offscreen and text_overflow carry the four params of the layout and the element only
            }
        }
        return new Finding(CODES[candidate.rule()], candidate.severity(), params);
    }
}
