package io.shipcheck.backend.modules.ui_contrast;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Element;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Kind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The rules UC4 to UC6 of docs/ui-contrast.md (section 4) on one export that is {@code ok}: the contrast of every judged
 * element against the requirement of its class (4.3, 4.4), the colour-vision collapse of the elements that passed (4.5)
 * and the bound of 200 element findings (4.6). Integers only, in 64 bits; nothing depends on the clock, the locale or the
 * environment, so the same export and level give the same findings and the same statistics.
 */
final class Rules {

    static final String TEXT_LOW = "ui_contrast.text_contrast_low";
    static final String COMPONENT_LOW = "ui_contrast.component_contrast_low";
    static final String COLLAPSE = "ui_contrast.cvd_collapse";
    static final String TRUNCATED = "ui_contrast.findings_truncated";

    /** Element findings kept per export (4.6), elements and screens described in the result (5.2). */
    static final int MAX_FINDINGS = 200;

    static final int MAX_ITEMS = 12;
    static final int MAX_SCREENS = 8;

    /** A text ratio under this is {@code high} (4.3), a simulated one under {@link #COLLAPSE_HIGH_UNDER} is {@code high} (4.5). */
    static final long TEXT_HIGH_UNDER = 300;

    static final long COLLAPSE_HIGH_UNDER = 200;
    /** The margin of the collapse rule (4.5): the simulated ratio must be more than 0.01 under the requirement. */
    static final long COLLAPSE_MARGIN = 2;

    /** How often the run is asked whether it was cancelled (4.8: at least every 1000 elements). */
    private static final int CANCEL_EVERY = 1000;

    private static final VisionMode[] MODES = VisionMode.values();

    private Rules() {}

    /** A finding without its place: the module adds the path. */
    record Finding(String code, Severity severity, Map<String, Object> params) {}

    /**
     * One judged element: its composited foreground, the ratio in normal vision, the requirement and, per mode, the
     * simulated ratio and whether the pair collapses.
     */
    record Judged(
            String screenId,
            Element element,
            int fg,
            long ratio,
            long required,
            boolean passes,
            long[] simulated,
            boolean[] collapses) {

        boolean collapsesAny() {
            return collapses[0] || collapses[1] || collapses[2];
        }

        /** Has a finding: below its requirement, or a collapse under some mode (also when UC6 dropped the finding). */
        boolean flagged() {
            return !passes || collapsesAny();
        }

        /** The sizeClass of a text element, {@code null} for a component. */
        String sizeClass() {
            return element.kind() == Kind.TEXT ? (element.large() ? "large" : "normal") : null;
        }
    }

    /** The statistics of one screen (5.2): judged elements, failing ones, ones that collapse under some mode. */
    record ScreenStat(String id, long judged, long failing, long collapsing) {
        boolean flagged() {
            return failing > 0 || collapsing > 0;
        }
    }

    /**
     * What the rules found out about one export.
     *
     * @param findings the element findings kept (at most 200) and, last, {@code findings_truncated} when some were dropped
     * @param judged every judged element in the order of the export
     * @param screens the statistics of every screen in the order of the export
     * @param collapsing how many elements collapse under each mode, in the order of {@link VisionMode}
     * @param worst the lowest ratio of the judged elements (0 when nothing was judged)
     */
    record Analysis(
            List<Finding> findings,
            List<Judged> judged,
            List<ScreenStat> screens,
            long failingText,
            long failingComponent,
            long[] collapsing,
            long worst) {

        /** The judged elements that have a finding first, then the others, each group in the order of the export; at most 12. */
        List<Judged> items() {
            List<Judged> items = new ArrayList<>();
            for (boolean flagged : new boolean[] {true, false}) {
                for (Judged element : judged) {
                    if (items.size() < MAX_ITEMS && element.flagged() == flagged) {
                        items.add(element);
                    }
                }
            }
            return items;
        }

        /** The screens with a failing or collapsing element first, then the others; at most 8. */
        List<ScreenStat> screenList() {
            List<ScreenStat> list = new ArrayList<>();
            for (boolean flagged : new boolean[] {true, false}) {
                for (ScreenStat screen : screens) {
                    if (list.size() < MAX_SCREENS && screen.flagged() == flagged) {
                        list.add(screen);
                    }
                }
            }
            return list;
        }

        /** The worst ratio, or {@code null} when nothing was judged. */
        Long worstRatio() {
            return judged.isEmpty() ? null : worst;
        }
    }

    /** An export with nothing to judge: no finding, no statistic. */
    static Analysis none() {
        return new Analysis(List.of(), List.of(), List.of(), 0, 0, new long[MODES.length], 0);
    }

    /** One finding before the bound of UC6: what it is about, in the order that bound uses. */
    private record Candidate(String code, Severity severity, Judged element, int mode) {
        int codeOrder() {
            return code.equals(TEXT_LOW) ? 0 : code.equals(COMPONENT_LOW) ? 1 : 2;
        }
    }

    static Analysis analyze(UiExport export, Thresholds thresholds, Cancellation cancellation) throws InterruptedException {
        List<Judged> all = new ArrayList<>();
        List<ScreenStat> screens = new ArrayList<>();
        List<Candidate> candidates = new ArrayList<>();
        long failingText = 0;
        long failingComponent = 0;
        long[] collapsing = new long[MODES.length];
        long worst = Long.MAX_VALUE;
        int seen = 0;
        for (UiExport.Screen screen : export.screens()) {
            long failing = 0;
            long collapsed = 0;
            for (Element element : screen.elements()) {
                if (seen++ % CANCEL_EVERY == 0) {
                    cancellation.throwIfCancelled();
                }
                Judged judged = judge(screen.id(), element, thresholds);
                all.add(judged);
                worst = Math.min(worst, judged.ratio());
                if (!judged.passes()) {
                    failing++;
                    boolean text = element.kind() == Kind.TEXT;
                    failingText += text ? 1 : 0;
                    failingComponent += text ? 0 : 1;
                    candidates.add(new Candidate(
                            text ? TEXT_LOW : COMPONENT_LOW,
                            text ? textSeverity(judged.ratio()) : Severity.HIGH,
                            judged,
                            -1));
                }
                if (judged.collapsesAny()) {
                    collapsed++;
                }
                for (int m = 0; m < MODES.length; m++) {
                    if (judged.collapses()[m]) {
                        collapsing[m]++;
                        candidates.add(new Candidate(
                                COLLAPSE,
                                collapseSeverity(judged.simulated()[m]),
                                judged,
                                m));
                    }
                }
            }
            screens.add(new ScreenStat(screen.id(), screen.elements().size(), failing, collapsed));
        }
        // stable: the order of the export and of the modes is kept inside one severity and code (4.6)
        candidates.sort(Comparator.<Candidate>comparingInt(c -> -c.severity().rank()).thenComparingInt(Candidate::codeOrder));
        List<Finding> findings = new ArrayList<>();
        for (int i = 0; i < Math.min(MAX_FINDINGS, candidates.size()); i++) {
            findings.add(finding(candidates.get(i)));
        }
        if (candidates.size() > MAX_FINDINGS) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("maxFindings", (long) MAX_FINDINGS);
            params.put("findingsTotal", (long) candidates.size());
            findings.add(new Finding(TRUNCATED, Severity.MEDIUM, params));
        }
        return new Analysis(
                List.copyOf(findings), List.copyOf(all), List.copyOf(screens), failingText, failingComponent, collapsing,
                all.isEmpty() ? 0 : worst);
    }

    /** UC3 to UC5 for one element: composite, ratio, requirement, and the three simulations (a collapse only for a pair that passed). */
    static Judged judge(String screenId, Element element, Thresholds thresholds) {
        int fg = Colors.composite(element.fg(), element.fgAlpha(), element.bg());
        long ratio = Colors.ratio(Colors.luminance(fg), Colors.luminance(element.bg()));
        long required = required(element, thresholds);
        boolean passes = ratio >= required;
        long[] simulated = new long[MODES.length];
        boolean[] collapses = new boolean[MODES.length];
        for (int m = 0; m < MODES.length; m++) {
            simulated[m] = Colors.ratio(
                    Colors.luminance(MODES[m].simulate(fg)), Colors.luminance(MODES[m].simulate(element.bg())));
            collapses[m] = collapses(passes, simulated[m], required);
        }
        return new Judged(screenId, element, fg, ratio, required, passes, simulated, collapses);
    }

    /** A text element below its requirement: {@code high} under 3:1, {@code medium} from there to the requirement (4.3). */
    static Severity textSeverity(long ratioHundredths) {
        return ratioHundredths < TEXT_HIGH_UNDER ? Severity.HIGH : Severity.MEDIUM;
    }

    /** A collapse: {@code high} when the simulated ratio is under 2:1, {@code medium} otherwise (4.5). */
    static Severity collapseSeverity(long simulatedRatioHundredths) {
        return simulatedRatioHundredths < COLLAPSE_HIGH_UNDER ? Severity.HIGH : Severity.MEDIUM;
    }

    /** A pair that passed collapses when its simulated ratio is more than 0.01 under the requirement: {@code simulated + 2 <= R} (4.5). */
    static boolean collapses(boolean passes, long simulatedRatioHundredths, long requiredHundredths) {
        return passes && simulatedRatioHundredths + COLLAPSE_MARGIN <= requiredHundredths;
    }

    private static long required(Element element, Thresholds thresholds) {
        if (element.kind() == Kind.COMPONENT) {
            return thresholds.component();
        }
        return element.large() ? thresholds.largeText() : thresholds.text();
    }

    private static Finding finding(Candidate candidate) {
        Judged element = candidate.element();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("screenId", element.screenId());
        params.put("elementId", element.element().id());
        if (candidate.mode() >= 0) {
            params.put("visionMode", MODES[candidate.mode()].wire());
        }
        params.put("ratioHundredths", element.ratio());
        if (candidate.mode() >= 0) {
            params.put("simulatedRatioHundredths", element.simulated()[candidate.mode()]);
        }
        params.put("requiredHundredths", element.required());
        if (candidate.code().equals(TEXT_LOW)) {
            params.put("sizeClass", element.sizeClass());
        }
        return new Finding(candidate.code(), candidate.severity(), params);
    }
}
