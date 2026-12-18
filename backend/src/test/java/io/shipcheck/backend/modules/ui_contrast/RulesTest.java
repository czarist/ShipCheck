package io.shipcheck.backend.modules.ui_contrast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Element;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Kind;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Screen;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Rules UC4 to UC6 of docs/ui-contrast.md, one by one, at the edge of each threshold and one over: the requirement of a
 * normal text, a large text and a component at both levels, the severities, the collapse of each mode, a failing pair not
 * evaluated, the bound of 200 findings and its order, the described items and screens.
 */
@Tag("unit")
class RulesTest {

    private static final Thresholds AA = Thresholds.defaults();
    private static final Thresholds AAA = new Thresholds(Thresholds.Level.AAA);

    private static Element text(String id, int fg, int bg, int sizePx, int weight) {
        return new Element(id, Kind.TEXT, fg, 255, bg, sizePx, weight);
    }

    private static Element component(String id, int fg, int bg) {
        return new Element(id, Kind.COMPONENT, fg, 255, bg, 0, 0);
    }

    private static UiExport export(Element... elements) {
        return export(List.of(new Screen("s", List.of(elements))));
    }

    private static UiExport export(List<Screen> screens) {
        int text = 0;
        int component = 0;
        for (Screen screen : screens) {
            for (Element element : screen.elements()) {
                text += element.kind() == Kind.TEXT ? 1 : 0;
                component += element.kind() == Kind.COMPONENT ? 1 : 0;
            }
        }
        return new UiExport(null, null, null, screens, text, component, 0);
    }

    private static Rules.Analysis analyze(Thresholds thresholds, Element... elements) throws InterruptedException {
        return Rules.analyze(export(elements), thresholds, () -> false);
    }

    /** A grey foreground on a grey background whose ratio is exactly {@code ratio}, searched in the whole space of greys. */
    static int[] greyPair(long ratio) {
        for (int bg = 255; bg >= 0; bg--) {
            for (int fg = 0; fg < 256; fg++) {
                if (Colors.ratio(grey(fg), grey(bg)) == ratio) {
                    return new int[] {grey(fg), grey(bg)};
                }
            }
        }
        throw new AssertionError("no pair of greys has the ratio " + ratio);
    }

    private static int grey(int channel) {
        return channel << 16 | channel << 8 | channel;
    }

    private static String codes(Rules.Analysis analysis) {
        return analysis.findings().stream().map(Rules.Finding::code).toList().toString();
    }

    // ---- text and component contrast (UC4) --------------------------------------------------------------------

    @Test
    void aNormalTextAtTheEdgeOfFourPointFive() throws Exception {
        int[] below = greyPair(449);
        int[] at = greyPair(450);

        Rules.Analysis low = analyze(AA, text("t", below[0], below[1], 16, 400));
        Rules.Analysis ok = analyze(AA, text("t", at[0], at[1], 16, 400));

        assertEquals(1, low.findings().size());
        assertEquals(Rules.TEXT_LOW, low.findings().get(0).code());
        assertEquals(Severity.MEDIUM, low.findings().get(0).severity());
        assertEquals(449L, low.findings().get(0).params().get("ratioHundredths"));
        assertEquals(450L, low.findings().get(0).params().get("requiredHundredths"));
        assertEquals("normal", low.findings().get(0).params().get("sizeClass"));
        assertEquals(1, low.failingText());
        assertEquals(0, ok.failingText());
        assertTrue(ok.judged().get(0).passes());
    }

    @Test
    void aLargeTextAtTheEdgeOfThreeAndTheSeverityBoundary() throws Exception {
        int[] below = greyPair(299);
        int[] at = greyPair(300);

        Rules.Analysis large = analyze(AA, text("t", below[0], below[1], 24, 400));
        Rules.Analysis passes = analyze(AA, text("t", at[0], at[1], 24, 400));
        Rules.Analysis normal = analyze(AA, text("t", at[0], at[1], 16, 400));
        Rules.Analysis boldLarge = analyze(AA, text("t", at[0], at[1], 19, 700));
        Rules.Analysis boldSmall = analyze(AA, text("t", at[0], at[1], 18, 700));

        assertEquals(Severity.HIGH, large.findings().get(0).severity(), "299 is under 3:1");
        assertEquals("large", large.findings().get(0).params().get("sizeClass"));
        assertEquals(300L, large.findings().get(0).params().get("requiredHundredths"));
        assertEquals("[]", codes(passes));
        assertEquals(Severity.MEDIUM, normal.findings().get(0).severity(), "300 passes 3:1 and fails 4.5:1");
        assertEquals("[]", codes(boldLarge), "bold from 19 px is large");
        assertEquals(Severity.MEDIUM, boldSmall.findings().get(0).severity(), "bold at 18 px is normal");
    }

    @Test
    void aComponentIsJudgedAtThreeToOneAtBothLevels() throws Exception {
        int[] below = greyPair(299);
        int[] at = greyPair(300);

        for (Thresholds level : List.of(AA, AAA)) {
            Rules.Analysis low = analyze(level, component("c", below[0], below[1]));
            Rules.Analysis ok = analyze(level, component("c", at[0], at[1]));

            assertEquals(1, low.findings().size());
            assertEquals(Rules.COMPONENT_LOW, low.findings().get(0).code());
            assertEquals(Severity.HIGH, low.findings().get(0).severity());
            assertEquals(300L, low.findings().get(0).params().get("requiredHundredths"));
            assertFalse(low.findings().get(0).params().containsKey("sizeClass"));
            assertEquals(1, low.failingComponent());
            assertEquals(0, ok.failingComponent());
        }
    }

    @Test
    void levelAAAMovesTheRequirementsOfTheTextToSevenAndFourPointFive() throws Exception {
        int[] below = greyPair(699);
        int[] at = greyPair(700);
        int[] largeBelow = greyPair(449);
        int[] largeAt = greyPair(450);

        assertEquals(1, analyze(AAA, text("t", below[0], below[1], 16, 400)).findings().size());
        assertEquals(0, analyze(AAA, text("t", at[0], at[1], 16, 400)).findings().size());
        Rules.Analysis large = analyze(AAA, text("t", largeBelow[0], largeBelow[1], 24, 400));
        assertEquals(450L, large.findings().get(0).params().get("requiredHundredths"));
        assertEquals(0, analyze(AAA, text("t", largeAt[0], largeAt[1], 24, 400)).findings().size());
        assertEquals(700, AAA.text());
        assertEquals(450, AAA.largeText());
        assertEquals(300, AAA.component());
        // the same pair passes at AA and fails at AAA
        assertEquals(0, analyze(AA, text("t", largeAt[0], largeAt[1], 16, 400)).findings().size());
        assertEquals(1, analyze(AAA, text("t", largeAt[0], largeAt[1], 16, 400)).findings().size());
    }

    @Test
    void aTranslucentTextIsJudgedOnTheColourItShows() throws Exception {
        // 8.3: white at alpha 0xcc over #202020 shows #d2d2d2, 1077
        Element ammo = new Element("ammo", Kind.TEXT, 0xFFFFFF, 0xCC, 0x202020, 16, 400);
        // fully transparent white shows the background itself: ratio 1 and a finding
        Element invisible = new Element("ghost", Kind.TEXT, 0xFFFFFF, 0, 0x202020, 16, 400);

        Rules.Analysis analysis = analyze(AA, ammo, invisible);

        assertEquals(0xD2D2D2, analysis.judged().get(0).fg());
        assertEquals(1077L, analysis.judged().get(0).ratio());
        assertEquals(100L, analysis.judged().get(1).ratio());
        assertEquals(1, analysis.findings().size());
        assertEquals("ghost", analysis.findings().get(0).params().get("elementId"));
        assertEquals(Severity.HIGH, analysis.findings().get(0).severity());
    }

    // ---- colour-vision collapse (UC5) --------------------------------------------------------------------------

    @Test
    void redOnBlackCollapsesForProtanopiaOnlyAndRedOnDarkGreenIsHigh() throws Exception {
        Rules.Analysis analysis =
                analyze(AA, text("danger", 0xFF0000, 0x000000, 18, 400), component("icon", 0xFF0000, 0x004000));

        assertEquals(2, analysis.findings().size());
        Rules.Finding danger = analysis.findings().stream().filter(f -> f.params().get("elementId").equals("danger")).findFirst().orElseThrow();
        assertEquals(Rules.COLLAPSE, danger.code());
        assertEquals(Severity.MEDIUM, danger.severity());
        assertEquals("protanopia", danger.params().get("visionMode"));
        assertEquals(525L, danger.params().get("ratioHundredths"));
        assertEquals(328L, danger.params().get("simulatedRatioHundredths"));
        assertEquals(450L, danger.params().get("requiredHundredths"));
        Rules.Finding icon = analysis.findings().stream().filter(f -> f.params().get("elementId").equals("icon")).findFirst().orElseThrow();
        assertEquals(Severity.HIGH, icon.severity());
        assertEquals(181L, icon.params().get("simulatedRatioHundredths"));
        assertEquals(302L, icon.params().get("ratioHundredths"));
        assertEquals(2, analysis.collapsing()[0]);
        assertEquals(0, analysis.collapsing()[1]);
        assertEquals(0, analysis.collapsing()[2]);
    }

    @Test
    void anElementThatFailsContrastHasNoCollapseFindingEvenIfItWouldCollapse() throws Exception {
        Rules.Analysis analysis = analyze(AA, text("error", 0xFF0000, 0x202020, 16, 400));

        assertEquals(1, analysis.findings().size());
        assertEquals(Rules.TEXT_LOW, analysis.findings().get(0).code());
        assertArrayEquals(new boolean[] {false, false, false}, analysis.judged().get(0).collapses());
        assertEquals(254L, analysis.judged().get(0).simulated()[0], "the simulated ratio is still described");
    }

    @Test
    void everyModeHasAPairThatCollapsesOnlyForIt_andAPairCanCollapseUnderTwoModes() throws Exception {
        boolean[] seen = new boolean[3];
        boolean two = false;
        int[] steps = {0, 64, 128, 192, 255};
        outer:
        for (int fg : colours(steps)) {
            for (int bg : colours(steps)) {
                Rules.Judged judged = Rules.judge("s", text("t", fg, bg, 16, 400), AA);
                int count = 0;
                for (int m = 0; m < 3; m++) {
                    count += judged.collapses()[m] ? 1 : 0;
                }
                for (int m = 0; m < 3; m++) {
                    seen[m] |= judged.collapses()[m] && count == 1;
                }
                two |= count == 2;
                if (seen[0] && seen[1] && seen[2] && two) {
                    break outer;
                }
            }
        }
        assertTrue(seen[0], "protanopia alone");
        assertTrue(seen[1], "deuteranopia alone");
        assertTrue(seen[2], "tritanopia alone");
        assertTrue(two, "two modes at once");
    }

    @Test
    void aPairUnderTwoModesGivesTwoFindingsThatNameDifferentModesInTheOrderOfTheModes() throws Exception {
        int[] steps = {0, 64, 128, 192, 255};
        for (int fg : colours(steps)) {
            for (int bg : colours(steps)) {
                Rules.Judged judged = Rules.judge("s", text("t", fg, bg, 16, 400), AA);
                if (judged.collapses()[0] && judged.collapses()[1] && !judged.collapses()[2]) {
                    Rules.Analysis analysis = analyze(AA, text("t", fg, bg, 16, 400));
                    assertEquals(2, analysis.findings().size());
                    assertEquals("protanopia", analysis.findings().get(0).params().get("visionMode"));
                    assertEquals("deuteranopia", analysis.findings().get(1).params().get("visionMode"));
                    return;
                }
            }
        }
        throw new AssertionError("no pair collapses under protanopia and deuteranopia but not tritanopia");
    }

    private static List<Integer> colours(int[] steps) {
        List<Integer> colours = new ArrayList<>();
        for (int r : steps) {
            for (int g : steps) {
                for (int b : steps) {
                    colours.add(r << 16 | g << 8 | b);
                }
            }
        }
        return colours;
    }

    private static void assertArrayEquals(boolean[] expected, boolean[] actual) {
        org.junit.jupiter.api.Assertions.assertArrayEquals(expected, actual);
    }

    // ---- bounded findings (UC6) -------------------------------------------------------------------------------

    @Test
    void moreThanTwoHundredFindingsKeepTheMostSevereFirstThenTheCodeThenTheDocumentOrder() throws Exception {
        List<Element> elements = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            elements.add(text("m" + i, 0x777777, 0xFFFFFF, 16, 400)); // 447, medium
        }
        for (int i = 0; i < 100; i++) {
            elements.add(component("c" + i, 0x404040, 0x202020)); // 157, high
        }
        for (int i = 0; i < 50; i++) {
            elements.add(text("h" + i, 0x959595, 0xFFFFFF, 16, 400)); // 299, high
        }
        UiExport export = export(List.of(new Screen("s", elements)));

        Rules.Analysis analysis = Rules.analyze(export, AA, () -> false);

        assertEquals(201, analysis.findings().size());
        Rules.Finding marker = analysis.findings().get(200);
        assertEquals(Rules.TRUNCATED, marker.code());
        assertEquals(Severity.MEDIUM, marker.severity());
        assertEquals(200L, marker.params().get("maxFindings"));
        assertEquals(250L, marker.params().get("findingsTotal"));
        // high first: the 50 high texts (code text before component), then the 100 components, then 50 mediums
        for (int i = 0; i < 50; i++) {
            assertEquals("h" + i, analysis.findings().get(i).params().get("elementId"));
        }
        for (int i = 0; i < 100; i++) {
            assertEquals("c" + i, analysis.findings().get(50 + i).params().get("elementId"));
        }
        for (int i = 0; i < 50; i++) {
            assertEquals("m" + i, analysis.findings().get(150 + i).params().get("elementId"));
        }
        // the counts are complete either way
        assertEquals(150, analysis.failingText());
        assertEquals(100, analysis.failingComponent());
        assertEquals(157L, analysis.worstRatio());
    }

    @Test
    void exactlyTwoHundredFindingsHaveNoMarker() throws Exception {
        List<Element> elements = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            elements.add(component("c" + i, 0x404040, 0x202020));
        }

        Rules.Analysis analysis = Rules.analyze(export(List.of(new Screen("s", elements))), AA, () -> false);

        assertEquals(200, analysis.findings().size());
        assertTrue(analysis.findings().stream().noneMatch(f -> f.code().equals(Rules.TRUNCATED)));
    }

    // ---- the described items and screens -----------------------------------------------------------------

    @Test
    void theItemsAreTheFlaggedFirstThenTheOthersInTheOrderOfTheExportAtMostTwelve() throws Exception {
        List<Element> elements = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            elements.add(i % 4 == 0
                    ? text("bad" + i, 0x777777, 0xFFFFFF, 16, 400)
                    : text("ok" + i, 0x000000, 0xFFFFFF, 16, 400));
        }

        Rules.Analysis analysis = Rules.analyze(export(List.of(new Screen("s", elements))), AA, () -> false);
        List<Rules.Judged> items = analysis.items();

        assertEquals(12, items.size());
        assertEquals(List.of("bad0", "bad4", "bad8", "bad12", "bad16"), items.subList(0, 5).stream().map(i -> i.element().id()).toList());
        assertEquals("ok1", items.get(5).element().id());
        assertEquals("ok9", items.get(11).element().id());
        assertEquals(20, analysis.judged().size());
    }

    @Test
    void theScreenListHasTheFlaggedScreensFirstAtMostEightAndCountsWhatIsOmitted() throws Exception {
        List<Screen> screens = new ArrayList<>();
        for (int s = 0; s < 12; s++) {
            screens.add(new Screen("s" + s, List.of(s % 3 == 0
                    ? component("c", 0x404040, 0x202020)
                    : component("c", 0xFFFFFF, 0x000000))));
        }

        Rules.Analysis analysis = Rules.analyze(export(screens), AA, () -> false);
        List<Rules.ScreenStat> list = analysis.screenList();

        assertEquals(8, list.size());
        assertEquals(List.of("s0", "s3", "s6", "s9", "s1", "s2", "s4", "s5"), list.stream().map(Rules.ScreenStat::id).toList());
        assertEquals(1, list.get(0).failing());
        assertEquals(0, list.get(4).failing());
        assertEquals(12, analysis.screens().size());
    }

    @Test
    void anExportWithNoJudgedElementHasNothingAndNoWorstRatio() throws Exception {
        Rules.Analysis none = Rules.none();

        assertEquals(List.of(), none.findings());
        assertNull(none.worstRatio());
        assertEquals(0, none.failingText());
        assertEquals(List.of(), none.items());
        assertEquals(List.of(), none.screenList());
        assertEquals(1, Rules.analyze(export(text("t", 0, 0xFFFFFF, 16, 400)), AA, () -> false).judged().size());
    }

    @Test
    void theWorstRatioIsTheLowestOfTheJudgedElements() throws Exception {
        Rules.Analysis analysis = analyze(AA, text("a", 0x000000, 0xFFFFFF, 16, 400), component("b", 0x404040, 0x202020));

        assertEquals(157L, analysis.worstRatio());
        assertNotNull(analysis.judged().get(0).sizeClass());
        assertNull(analysis.judged().get(1).sizeClass());
    }

    // ---- stopping --------------------------------------------------------------------------------------------

    @Test
    void aStopRequestIsHonouredBeforeTheFirstElement() {
        UiExport one = export(text("a", 0, 0xFFFFFF, 16, 400));

        assertThrows(InterruptedException.class, () -> Rules.analyze(one, AA, () -> true));
    }

    @Test
    void theRunIsAskedWhetherItWasCancelledAtLeastEveryThousandElements() throws Exception {
        List<Element> elements = new ArrayList<>();
        for (int i = 0; i < 5000; i++) {
            elements.add(text("e" + i, 0x000000, 0xFFFFFF, 16, 400));
        }
        AtomicInteger asked = new AtomicInteger();

        Rules.analyze(export(List.of(new Screen("s", elements))), AA, () -> {
            asked.incrementAndGet();
            return false;
        });

        assertTrue(asked.get() >= 5, "asked " + asked.get() + " times");
    }
}
