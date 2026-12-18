package io.shipcheck.backend.modules.ui_contrast;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Element;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Kind;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Screen;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * An independent naive model of the rules (docs/ui-contrast.md, section 4) against {@link Rules} on the two samples and
 * 400 random exports: the model works with {@code BigDecimal} from the definitions (a table of 60-digit decimals built
 * with an exact power and a Newton root, the printed decimals of the three matrices, rounding by {@code floor(x + 1/2)}),
 * walks the elements once per severity and code instead of sorting, and shares no code with {@link Colors}, {@link
 * VisionMode} or {@link Rules}. Both must give the same findings, the same counts and the same described elements.
 */
@Tag("unit")
class RulesReferenceTest {

    private static final MathContext PRECISE = new MathContext(60);
    private static final BigDecimal UNIT = BigDecimal.TEN.pow(10);

    /** The table of the definition, in 10^-10 units. */
    private static final long[] LIN = new long[256];

    static {
        for (int c = 0; c < 256; c++) {
            BigDecimal x = new BigDecimal(c).divide(new BigDecimal(255), PRECISE);
            BigDecimal lin = x.compareTo(new BigDecimal("0.04045")) <= 0
                    ? x.divide(new BigDecimal("12.92"), PRECISE)
                    : power24(x.add(new BigDecimal("0.055")).divide(new BigDecimal("1.055"), PRECISE));
            LIN[c] = floor(lin.multiply(UNIT).add(new BigDecimal("0.5"))).longValueExact();
        }
    }

    private static final String[][][] PRINTED = {
        {{"0.152286", "1.052583", "-0.204868"}, {"0.114503", "0.786281", "0.099216"}, {"-0.003882", "-0.048116", "1.051998"}},
        {{"0.367322", "0.860646", "-0.227968"}, {"0.280085", "0.672501", "0.047413"}, {"-0.011820", "0.042940", "0.968881"}},
        {{"1.255528", "-0.076749", "-0.178779"}, {"-0.078411", "0.930809", "0.147602"}, {"0.004733", "0.691367", "0.303900"}}
    };
    private static final String[] MODES = {"protanopia", "deuteranopia", "tritanopia"};

    private static BigDecimal power24(BigDecimal y) {
        BigDecimal a = y.pow(12, PRECISE);
        BigDecimal root = BigDecimal.ONE;
        for (int i = 0; i < 200; i++) {
            BigDecimal next = root.multiply(new BigDecimal(4))
                    .add(a.divide(root.pow(4), PRECISE))
                    .divide(new BigDecimal(5), PRECISE);
            if (next.subtract(root).abs().compareTo(new BigDecimal("1e-50")) < 0) {
                return next;
            }
            root = next;
        }
        return root;
    }

    private static BigDecimal floor(BigDecimal value) {
        return value.setScale(0, RoundingMode.FLOOR);
    }

    // ---- the model ---------------------------------------------------------------------------------------------------

    private static BigDecimal luminance(BigDecimal[] linear) {
        return new BigDecimal("0.2126").multiply(linear[0])
                .add(new BigDecimal("0.7152").multiply(linear[1]))
                .add(new BigDecimal("0.0722").multiply(linear[2]));
    }

    private static BigDecimal[] linear(int rgb) {
        return new BigDecimal[] {
            new BigDecimal(LIN[(rgb >> 16) & 255]).divide(UNIT),
            new BigDecimal(LIN[(rgb >> 8) & 255]).divide(UNIT),
            new BigDecimal(LIN[rgb & 255]).divide(UNIT)
        };
    }

    private static long ratio(BigDecimal l1, BigDecimal l2) {
        BigDecimal hi = l1.max(l2).add(new BigDecimal("0.05"));
        BigDecimal lo = l1.min(l2).add(new BigDecimal("0.05"));
        return floor(hi.multiply(new BigDecimal(100)).divide(lo, 40, RoundingMode.DOWN)).longValueExact();
    }

    private static BigDecimal[] simulate(int rgb, int mode) {
        BigDecimal[] v = linear(rgb);
        BigDecimal[] s = new BigDecimal[3];
        for (int i = 0; i < 3; i++) {
            BigDecimal sum = BigDecimal.ZERO;
            for (int j = 0; j < 3; j++) {
                sum = sum.add(new BigDecimal(PRINTED[mode][i][j]).multiply(v[j]));
            }
            // round to 10^-10 by floor(x + 1/2), then clamp to the gamut
            BigDecimal rounded = floor(sum.multiply(UNIT).add(new BigDecimal("0.5"))).divide(UNIT);
            s[i] = rounded.max(BigDecimal.ZERO).min(BigDecimal.ONE);
        }
        return s;
    }

    private static int composite(int fg, int alpha, int bg) {
        int out = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            BigDecimal f = new BigDecimal((fg >> shift) & 255);
            BigDecimal b = new BigDecimal((bg >> shift) & 255);
            BigDecimal mixed = new BigDecimal(alpha).multiply(f).add(new BigDecimal(255 - alpha).multiply(b)).divide(new BigDecimal(255), 30, RoundingMode.HALF_UP);
            out |= floor(mixed.add(new BigDecimal("0.5"))).intValueExact() << shift;
        }
        return out;
    }

    /** A finding of the model: severity rank, code order, the key to sort and the printed form. */
    private record Expected(Severity severity, String code, Map<String, Object> params) {}

    private record Model(List<Expected> findings, long failingText, long failingComponent, long[] collapsing, long worst, int flagged) {}

    private static Model model(UiExport export, Thresholds thresholds) {
        // one entry per element and what the definitions say about it
        List<Object[]> rows = new ArrayList<>();
        long failingText = 0;
        long failingComponent = 0;
        long[] collapsing = new long[3];
        long worst = Long.MAX_VALUE;
        int flagged = 0;
        for (Screen screen : export.screens()) {
            for (Element e : screen.elements()) {
                int fg = composite(e.fg(), e.fgAlpha(), e.bg());
                long ratio = ratio(luminance(linear(fg)), luminance(linear(e.bg())));
                boolean text = e.kind() == Kind.TEXT;
                boolean large = text && (e.sizePx() >= 24 || (e.weight() >= 700 && e.sizePx() >= 19));
                long required = !text ? 300 : large ? thresholds.largeText() : thresholds.text();
                boolean passes = ratio >= required;
                long[] simulated = new long[3];
                boolean[] collapses = new boolean[3];
                boolean any = false;
                for (int m = 0; m < 3; m++) {
                    simulated[m] = ratio(luminance(simulate(fg, m)), luminance(simulate(e.bg(), m)));
                    collapses[m] = passes && simulated[m] <= required - 2;
                    any |= collapses[m];
                    collapsing[m] += collapses[m] ? 1 : 0;
                }
                worst = Math.min(worst, ratio);
                failingText += !passes && text ? 1 : 0;
                failingComponent += !passes && !text ? 1 : 0;
                flagged += !passes || any ? 1 : 0;
                rows.add(new Object[] {screen.id(), e, ratio, required, passes, simulated, collapses, large});
            }
        }
        List<Expected> all = new ArrayList<>();
        for (Severity severity : new Severity[] {Severity.HIGH, Severity.MEDIUM}) {
            for (String code : new String[] {Rules.TEXT_LOW, Rules.COMPONENT_LOW, Rules.COLLAPSE}) {
                for (Object[] row : rows) {
                    Element e = (Element) row[1];
                    long ratio = (Long) row[2];
                    long required = (Long) row[3];
                    boolean passes = (Boolean) row[4];
                    long[] simulated = (long[]) row[5];
                    boolean[] collapses = (boolean[]) row[6];
                    boolean large = (Boolean) row[7];
                    Map<String, Object> params = new LinkedHashMap<>();
                    params.put("screenId", row[0]);
                    params.put("elementId", e.id());
                    if (code.equals(Rules.TEXT_LOW) && e.kind() == Kind.TEXT && !passes) {
                        Severity expected = ratio < 300 ? Severity.HIGH : Severity.MEDIUM;
                        if (expected == severity) {
                            params.put("ratioHundredths", ratio);
                            params.put("requiredHundredths", required);
                            params.put("sizeClass", large ? "large" : "normal");
                            all.add(new Expected(severity, code, params));
                        }
                    } else if (code.equals(Rules.COMPONENT_LOW) && e.kind() == Kind.COMPONENT && !passes) {
                        if (severity == Severity.HIGH) {
                            params.put("ratioHundredths", ratio);
                            params.put("requiredHundredths", required);
                            all.add(new Expected(severity, code, params));
                        }
                    } else if (code.equals(Rules.COLLAPSE)) {
                        for (int m = 0; m < 3; m++) {
                            if (collapses[m] && (simulated[m] < 200 ? Severity.HIGH : Severity.MEDIUM) == severity) {
                                Map<String, Object> p = new LinkedHashMap<>(params);
                                p.put("visionMode", MODES[m]);
                                p.put("ratioHundredths", ratio);
                                p.put("simulatedRatioHundredths", simulated[m]);
                                p.put("requiredHundredths", required);
                                all.add(new Expected(severity, code, p));
                            }
                        }
                    }
                }
            }
        }
        List<Expected> kept = new ArrayList<>(all.subList(0, Math.min(200, all.size())));
        if (all.size() > 200) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("maxFindings", 200L);
            params.put("findingsTotal", (long) all.size());
            kept.add(new Expected(Severity.MEDIUM, Rules.TRUNCATED, params));
        }
        return new Model(kept, failingText, failingComponent, collapsing, rows.isEmpty() ? 0 : worst, flagged);
    }

    // ---- the comparison --------------------------------------------------------------------------------------

    private static void assertSame(UiExport export, Thresholds thresholds, String what) throws InterruptedException {
        Model model = model(export, thresholds);

        Rules.Analysis actual = Rules.analyze(export, thresholds, () -> false);

        assertEquals(model.findings().size(), actual.findings().size(), what + ": number of findings");
        for (int i = 0; i < model.findings().size(); i++) {
            Expected expected = model.findings().get(i);
            Rules.Finding found = actual.findings().get(i);
            assertEquals(expected.code(), found.code(), what + " #" + i);
            assertEquals(expected.severity(), found.severity(), what + " #" + i);
            assertEquals(expected.params(), found.params(), what + " #" + i);
        }
        assertEquals(model.failingText(), actual.failingText(), what);
        assertEquals(model.failingComponent(), actual.failingComponent(), what);
        assertEquals(model.collapsing()[0], actual.collapsing()[0], what);
        assertEquals(model.collapsing()[1], actual.collapsing()[1], what);
        assertEquals(model.collapsing()[2], actual.collapsing()[2], what);
        assertEquals(model.worst(), actual.worst(), what);
        assertEquals(model.flagged(), actual.judged().stream().filter(Rules.Judged::flagged).count(), what);
    }

    @Test
    void theTwoSamplesGiveWhatTheModelSays() throws Exception {
        for (byte[] sample : List.of(SampleUiExports.complete(), SampleUiExports.broken())) {
            UiExport export = ExportReader.read(sample).export();
            assertSame(export, Thresholds.defaults(), "sample at AA");
            assertSame(export, new Thresholds(Thresholds.Level.AAA), "sample at AAA");
        }
    }

    @Test
    void fourHundredRandomExportsGiveWhatTheModelSays() throws Exception {
        Random random = new Random(26);
        int[] palette = {
            0x000000, 0xFFFFFF, 0x202020, 0x777777, 0x767676, 0x959595, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0x004000,
            0x800000, 0x008080, 0xFF8800, 0x404040, 0xE0E0E0
        };
        for (int round = 0; round < 400; round++) {
            List<Screen> screens = new ArrayList<>();
            int screenCount = 1 + random.nextInt(3);
            int text = 0;
            int component = 0;
            for (int s = 0; s < screenCount; s++) {
                List<Element> elements = new ArrayList<>();
                int size = round % 50 == 0 ? 120 : random.nextInt(25);
                for (int i = 0; i < size; i++) {
                    int fg = random.nextBoolean() ? palette[random.nextInt(palette.length)] : random.nextInt(0x1000000);
                    int bg = random.nextBoolean() ? palette[random.nextInt(palette.length)] : random.nextInt(0x1000000);
                    int alpha = random.nextInt(4) == 0 ? random.nextInt(256) : 255;
                    if (random.nextInt(3) == 0) {
                        elements.add(new Element("c" + i, Kind.COMPONENT, fg, alpha, bg, 0, 0));
                        component++;
                    } else {
                        int[] sizes = {12, 16, 18, 19, 23, 24, 32};
                        int[] weights = {400, 699, 700};
                        elements.add(new Element(
                                "t" + i, Kind.TEXT, fg, alpha, bg, sizes[random.nextInt(sizes.length)], weights[random.nextInt(weights.length)]));
                        text++;
                    }
                }
                screens.add(new Screen("s" + s, elements));
            }
            UiExport export = new UiExport(null, null, null, screens, text, component, 0);
            assertSame(export, round % 2 == 0 ? Thresholds.defaults() : new Thresholds(Thresholds.Level.AAA), "round " + round);
        }
    }
}
