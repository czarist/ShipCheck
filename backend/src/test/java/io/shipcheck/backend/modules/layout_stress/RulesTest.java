package io.shipcheck.backend.modules.layout_stress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Element;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Kind;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Layout;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Rect;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The rules LS4 to LS7 of docs/layout-stress.md (section 4), one test per rule and code at the edge of its threshold and
 * one over: the position against the viewport, the safe area and the clips, the hit target at both levels, the overlap at 9,
 * 10 and 11 percent, covering against overlap, the exemptions, the text-overflow report, the bound of 200 findings with its
 * order and the bound of the pair tests.
 */
@Tag("unit")
class RulesTest {

    private static final Thresholds AA = Thresholds.defaults();
    private static final Thresholds AAA = new Thresholds(Thresholds.Level.AAA);

    // ---- building an export in the format, reading it with the production reader -----------------------------

    private static String el(String id, String kind, boolean interactive, int x, int y, int w, int h, String extra) {
        return "{\"id\":\"" + id + "\",\"kind\":\"" + kind + "\",\"interactive\":" + interactive + ",\"x\":" + x + ",\"y\":" + y
                + ",\"w\":" + w + ",\"h\":" + h + extra + "}";
    }

    private static String button(String id, int x, int y, int w, int h) {
        return el(id, "button", true, x, y, w, h, "");
    }

    private static String clip(int x, int y, int w, int h) {
        return ",\"clip\":{\"x\":" + x + ",\"y\":" + y + ",\"w\":" + w + ",\"h\":" + h + "}";
    }

    private static String layout(String screen, int width, int height, String safe, String... elements) {
        return "{\"screen\":\"" + screen + "\",\"viewport\":{\"width\":" + width + ",\"height\":" + height + "}"
                + (safe == null ? "" : ",\"safeArea\":" + safe) + ",\"elements\":[" + String.join(",", elements) + "]}";
    }

    private static LayoutExport read(String... layouts) {
        String document = "{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":1,\"layouts\":[" + String.join(",", layouts) + "]}";
        ExportReader.Result result = ExportReader.read(document.getBytes(StandardCharsets.UTF_8));
        assertTrue(result.valid(), result.problems().toString());
        return result.export();
    }

    private static Rules.Analysis analyze(Thresholds thresholds, String... layouts) throws InterruptedException {
        return Rules.analyze(read(layouts), thresholds, () -> false);
    }

    /** One layout of 1280 by 720. */
    private static Rules.Analysis one(String... elements) throws InterruptedException {
        return analyze(AA, layout("s", 1280, 720, null, elements));
    }

    private static List<String> codes(Rules.Analysis analysis) {
        return analysis.findings().stream().map(Rules.Finding::code).map(code -> code.substring("layout_stress.".length())).toList();
    }

    private static Rules.Finding only(Rules.Analysis analysis) {
        assertEquals(1, analysis.findings().size(), analysis.findings().toString());
        return analysis.findings().get(0);
    }

    private static void assertFinding(Rules.Finding finding, String code, Severity severity, Map<String, Object> params) {
        assertEquals("layout_stress." + code, finding.code());
        assertEquals(severity, finding.severity());
        assertEquals(params, finding.params());
    }

    private static Map<String, Object> at(String element, Object... more) {
        Map<String, Object> params = new java.util.TreeMap<>();
        params.put("screenId", "s");
        params.put("viewportWidthPx", 1280L);
        params.put("viewportHeightPx", 720L);
        params.put("elementId", element);
        for (int i = 0; i < more.length; i += 2) {
            params.put((String) more[i], more[i + 1]);
        }
        return new java.util.TreeMap<>(params);
    }

    private static void assertFinding(Rules.Finding finding, String code, Severity severity, String element, Object... more) {
        assertEquals("layout_stress." + code, finding.code());
        assertEquals(severity, finding.severity());
        assertEquals(at(element, more), new java.util.TreeMap<>(finding.params()));
    }

    // ---- LS4: the viewport -------------------------------------------------------------------------------------

    @Test
    void givenABoxThatOnlyTouchesTheViewportEdge_whenJudged_thenItIsOffscreen() throws Exception {
        for (String box : List.of(button("a", 1280, 100, 50, 50), button("a", 100, 720, 50, 50), button("a", -50, 100, 50, 50), button("a", 100, -50, 50, 50))) {
            assertFinding(only(one(box)), "element_offscreen", Severity.HIGH, "a");
        }
    }

    @Test
    void givenAnOffscreenElementThatIsNotInteractive_whenJudged_thenItIsMedium() throws Exception {
        assertFinding(only(one(el("t", "text", false, 1280, 0, 10, 10, ""))), "element_offscreen", Severity.MEDIUM, "t");
        assertFinding(only(one(el("i", "image", false, -10, 0, 10, 10, ""))), "element_offscreen", Severity.MEDIUM, "i");
    }

    @Test
    void givenABoxWithOneColumnOfPixelsInside_whenJudged_thenItIsPartlyOutsideAtNineHundredPermille() throws Exception {
        Rules.Finding finding = only(one(el("a", "image", false, 1279, 100, 10, 10, "")));

        assertFinding(finding, "element_outside_viewport", Severity.MEDIUM, "a", "outsideViewportPermille", 900L);
    }

    @Test
    void givenAnInteractiveBoxLostByFourHundredNinetyNineAndFiveHundredPermille_whenJudged_thenTheSeverityChangesAtFiveHundred() throws Exception {
        // 1000 by 100 at x = 280 + k has k pixels outside to the right: k / 1000 of it
        assertFinding(only(one(button("a", 779, 100, 1000, 100))), "element_outside_viewport", Severity.MEDIUM, "a", "outsideViewportPermille", 499L);
        assertFinding(only(one(button("a", 780, 100, 1000, 100))), "element_outside_viewport", Severity.HIGH, "a", "outsideViewportPermille", 500L);
        assertFinding(only(one(button("a", 781, 100, 1000, 100))), "element_outside_viewport", Severity.HIGH, "a", "outsideViewportPermille", 501L);
    }

    @Test
    void givenAnElementThatIsNotInteractiveAndMostlyOutside_whenJudged_thenItIsAlwaysMedium() throws Exception {
        Rules.Finding finding = only(one(el("t", "text", false, 1200, 100, 1000, 100, "")));

        assertFinding(finding, "element_outside_viewport", Severity.MEDIUM, "t", "outsideViewportPermille", 920L);
    }

    @Test
    void givenAPartOutsideThatRoundsToZeroOrToAThousand_whenJudged_thenTheFigureIsLimitedToOneAndNineHundredNinetyNine() throws Exception {
        // 1281 by 720: only the last column is outside, 720 of 922320 pixels = 0.78 permille
        assertFinding(only(one(button("a", 0, 0, 1281, 720))), "element_outside_viewport", Severity.MEDIUM, "a", "outsideViewportPermille", 1L);
        // 1000000 by 1 with one pixel inside: 999999 of 1000000 = 999.999
        assertFinding(
                only(one(el("a", "image", false, -999_999, 0, 1_000_000, 1, ""))), "element_outside_viewport", Severity.MEDIUM, "a", "outsideViewportPermille", 999L);
    }

    // ---- LS4: the safe area ------------------------------------------------------------------------------------

    private static final String SAFE = "{\"x\":64,\"y\":36,\"w\":1152,\"h\":648}";

    private static Rules.Analysis withSafe(String... elements) throws InterruptedException {
        return analyze(AA, layout("s", 1280, 720, SAFE, elements));
    }

    @Test
    void givenAnElementInsideTheViewportButOutsideTheSafeArea_whenJudged_thenItIsMediumEvenWhenInteractive() throws Exception {
        // [40, 240) x [36, 68) against [64, 1216): 176 of 200 columns inside, 24 of 200 = 120 permille
        Rules.Finding finding = only(withSafe(button("a", 40, 36, 200, 32)));

        assertFinding(finding, "element_outside_safe_area", Severity.MEDIUM, "a", "outsideSafeAreaPermille", 120L);
    }

    @Test
    void givenAnElementOnTheEdgesOfTheSafeArea_whenJudged_thenItIsInside() throws Exception {
        assertEquals(List.of(), codes(withSafe(button("a", 64, 36, 1152, 648))));
        assertEquals(List.of("element_outside_safe_area"), codes(withSafe(button("a", 63, 36, 1152, 648))));
        assertEquals(List.of("element_outside_safe_area"), codes(withSafe(button("a", 64, 36, 1152, 649))));
    }

    @Test
    void givenAnElementWhollyInTheMarginOfTheSafeArea_whenJudged_thenThePartOutsideIsAThousandPermille() throws Exception {
        assertFinding(only(withSafe(button("a", 0, 0, 40, 30))), "element_outside_safe_area", Severity.MEDIUM, "a", "outsideSafeAreaPermille", 1000L);
    }

    @Test
    void givenAnElementPartlyOutsideTheViewport_whenTheLayoutHasASafeArea_thenOnlyTheViewportFindingIsMade() throws Exception {
        assertEquals(List.of("element_outside_viewport"), codes(withSafe(button("a", 1250, 300, 100, 50))));
        assertEquals(List.of("element_offscreen"), codes(withSafe(button("a", 1300, 300, 100, 50))));
    }

    @Test
    void givenNoSafeArea_whenAnElementIsAtTheEdge_thenThereIsNoSafeAreaFinding() throws Exception {
        assertEquals(List.of(), codes(one(button("a", 0, 0, 100, 50))));
    }

    // ---- LS4: the clips ----------------------------------------------------------------------------------------

    @Test
    void givenAChainOfThreeClips_whenAnElementCrossesThem_thenItIsJudgedAgainstTheirIntersection() throws Exception {
        // grand clips to [0, 500)^2, mid to [100, 400)^2: the leaf sees [100, 400)^2; its box [350, 450)^2 keeps 50 by 50 of 100 by 100
        Rules.Analysis analysis = one(
                el("grand", "container", false, 0, 0, 500, 500, clip(0, 0, 500, 500)),
                el("mid", "container", false, 100, 100, 300, 300, ",\"parent\":\"grand\"" + clip(100, 100, 300, 300)),
                el("leaf", "button", true, 350, 350, 100, 100, ",\"parent\":\"mid\""));

        assertFinding(only(analysis), "element_clipped", Severity.HIGH, "leaf", "clippedPermille", 750L);
    }

    @Test
    void givenAZeroSizeClip_whenADescendantIsJudged_thenEverythingIsClipped() throws Exception {
        Rules.Analysis analysis = one(
                el("p", "container", false, 0, 0, 500, 500, clip(0, 0, 0, 0)),
                el("c", "text", false, 10, 10, 50, 20, ",\"parent\":\"p\""));

        assertFinding(only(analysis), "element_clipped", Severity.MEDIUM, "c", "clippedPermille", 1000L);
    }

    @Test
    void givenTwoClipsThatShareNoPixel_whenADescendantIsJudged_thenItIsClippedCompletely() throws Exception {
        Rules.Analysis analysis = one(
                el("a", "container", false, 0, 0, 100, 100, clip(0, 0, 100, 100)),
                el("b", "container", false, 200, 200, 100, 100, ",\"parent\":\"a\"" + clip(200, 200, 100, 100)),
                el("c", "button", true, 210, 210, 30, 30, ",\"parent\":\"b\""));

        assertFinding(only(analysis), "element_clipped", Severity.HIGH, "c", "clippedPermille", 1000L);
    }

    @Test
    void givenAnElementWithItsOwnClipAndNoClippingAncestor_whenJudged_thenItIsNotClipped() throws Exception {
        assertEquals(List.of(), codes(one(el("p", "button", true, 0, 0, 300, 300, clip(0, 0, 10, 10)))));
    }

    @Test
    void givenAnElementOutsideTheViewportAndItsPanel_whenJudged_thenBothCausesAreReported() throws Exception {
        Rules.Analysis analysis = one(
                el("panel", "container", false, 100, 100, 200, 200, clip(100, 100, 200, 200)),
                el("b", "button", true, 1280, 100, 50, 50, ",\"parent\":\"panel\""));

        assertEquals(List.of("element_offscreen", "element_clipped"), codes(analysis));
        assertEquals(1, analysis.failingElements());
        assertEquals(9, analysis.layouts().get(0).bits()[1]);
    }

    @Test
    void givenAScrollingClip_whenItsContentIsOutside_thenTheContentIsExemptAndTheContainerIsStillJudged() throws Exception {
        // an interactive container is judged: here it is wholly outside the viewport; its content is far below its own clip
        Rules.Analysis analysis = one(
                el("list", "container", true, 1300, 0, 300, 240, clip(1300, 0, 300, 240) + ",\"scrolls\":true"),
                el("row_1", "text", false, 1300, 0, 300, 32, ",\"parent\":\"list\""),
                el("row_9", "text", false, 1300, 400, 300, 32, ",\"parent\":\"list\""));

        assertEquals(List.of("element_offscreen"), codes(analysis));
        assertEquals("list", analysis.findings().get(0).params().get("elementId"));
    }

    @Test
    void givenAClippingParentThatDoesNotScroll_whenAChildIsBelowTheClip_thenItIsClipped() throws Exception {
        Rules.Analysis analysis = one(
                el("list", "container", false, 0, 0, 300, 240, clip(0, 0, 300, 240)),
                el("row_9", "text", false, 0, 400, 300, 32, ",\"parent\":\"list\""));

        assertFinding(only(analysis), "element_clipped", Severity.MEDIUM, "row_9", "clippedPermille", 1000L);
    }

    @Test
    void givenAScrollingClipWithGrandchildren_whenJudged_thenTheyAreExemptToo() throws Exception {
        Rules.Analysis analysis = one(
                el("list", "container", false, 0, 0, 300, 240, clip(0, 0, 300, 240) + ",\"scrolls\":true"),
                el("row", "container", false, 0, 300, 300, 40, ",\"parent\":\"list\""),
                el("cell", "text", false, 0, 300, 100, 40, ",\"parent\":\"row\""));

        assertEquals(List.of(), codes(analysis));
    }

    // ---- LS5: the hit target ------------------------------------------------------------------------------------

    private static Rules.Analysis target(Thresholds thresholds, int w, int h) throws InterruptedException {
        return analyze(thresholds, layout("s", 1280, 720, null, button("a", 100, 100, w, h)));
    }

    @Test
    void givenTheDefaultLevel_whenTargetsAreJudged_thenTheShorterSideDecidesAndTheSeverityChangesUnderHalf() throws Exception {
        assertEquals(List.of(), codes(target(AA, 24, 24)));
        assertEquals(List.of(), codes(target(AA, 500, 24)));
        assertFinding(only(target(AA, 23, 500)), "target_too_small", Severity.MEDIUM, "a", "widthPx", 23L, "heightPx", 500L, "requiredPx", 24L);
        assertFinding(only(target(AA, 100, 12)), "target_too_small", Severity.MEDIUM, "a", "widthPx", 100L, "heightPx", 12L, "requiredPx", 24L);
        assertFinding(only(target(AA, 11, 11)), "target_too_small", Severity.HIGH, "a", "widthPx", 11L, "heightPx", 11L, "requiredPx", 24L);
    }

    @Test
    void givenLevelAAA_whenTargetsAreJudged_thenTheMinimumIsFortyFour() throws Exception {
        assertEquals(List.of(), codes(target(AAA, 44, 44)));
        assertFinding(only(target(AAA, 43, 50)), "target_too_small", Severity.MEDIUM, "a", "widthPx", 43L, "heightPx", 50L, "requiredPx", 44L);
        assertFinding(only(target(AAA, 50, 22)), "target_too_small", Severity.MEDIUM, "a", "widthPx", 50L, "heightPx", 22L, "requiredPx", 44L);
        assertFinding(only(target(AAA, 21, 60)), "target_too_small", Severity.HIGH, "a", "widthPx", 21L, "heightPx", 60L, "requiredPx", 44L);
    }

    @Test
    void givenASmallElementThatIsNotInteractive_whenJudged_thenThereIsNoTargetFinding() throws Exception {
        assertEquals(List.of(), codes(one(el("t", "text", false, 100, 100, 5, 5, ""), el("i", "image", false, 200, 100, 5, 5, ""))));
    }

    @Test
    void givenATargetThatIsAlsoHalfOutside_whenJudged_thenTheSmallnessIsOfTheDeclaredBoxAndBothAreReported() throws Exception {
        Rules.Analysis analysis = one(button("a", 1270, 100, 20, 20));

        assertEquals(List.of("element_outside_viewport", "target_too_small"), codes(analysis));
        assertEquals(List.of(Severity.HIGH, Severity.MEDIUM), analysis.findings().stream().map(Rules.Finding::severity).toList());
    }

    @Test
    void givenSmallInteractiveContentInsideAScroll_whenJudged_thenItsSizeIsStillJudged() throws Exception {
        Rules.Analysis analysis = one(
                el("list", "container", false, 0, 0, 300, 240, clip(0, 0, 300, 240) + ",\"scrolls\":true"),
                el("row", "button", true, 0, 500, 10, 10, ",\"parent\":\"list\""));

        assertEquals(List.of("target_too_small"), codes(analysis));
    }

    // ---- LS6: overlap and covering ------------------------------------------------------------------------------

    /** Two 100 by 100 buttons; the second is {@code rows} rows lower than 100 minus its size, so they share {@code rows} rows. */
    private static Rules.Analysis sharing(int rows) throws InterruptedException {
        return one(button("a", 0, 0, 100, 100), button("b", 0, 100 - rows, 100, 100));
    }

    @Test
    void givenTwoButtonsSharingNineTenAndElevenPercent_whenJudged_thenTenPercentOfTheSmallerIsTheFirstConflict() throws Exception {
        assertEquals(List.of(), codes(sharing(9)));
        assertEquals(0, sharing(9).failingElements());
        assertFinding(only(sharing(10)), "interactive_overlap", Severity.MEDIUM, "a", "otherElementId", "b", "overlapPermille", 100L);
        assertFinding(only(sharing(11)), "interactive_overlap", Severity.MEDIUM, "a", "otherElementId", "b", "overlapPermille", 110L);
    }

    @Test
    void givenTwoButtonsThatOnlyTouch_whenJudged_thenThereIsNoConflict() throws Exception {
        assertEquals(List.of(), codes(one(button("a", 0, 0, 100, 100), button("b", 100, 0, 100, 100))));
        assertEquals(List.of(), codes(sharing(0)));
    }

    @Test
    void givenABigButtonAndASmallOneAboveItInside_whenJudged_thenTheLowerIsNotWhollyUnderTheUpperAndItIsAnOverlapOfAThousand() throws Exception {
        Rules.Analysis analysis = one(button("big", 0, 0, 200, 200), button("small", 50, 50, 30, 30));

        assertFinding(only(analysis), "interactive_overlap", Severity.MEDIUM, "big", "otherElementId", "small", "overlapPermille", 1000L);
    }

    @Test
    void givenASmallButtonUnderABiggerOneByDocumentOrderOrByZ_whenJudged_thenItIsCovered() throws Exception {
        // equal z: the later is above
        assertFinding(
                only(one(button("under", 50, 50, 30, 30), button("over", 0, 0, 200, 200))),
                "interactive_covered", Severity.HIGH, "under", "coveringElementId", "over");
        // a higher z before it in the file is above it
        assertFinding(
                only(one(el("over", "button", true, 0, 0, 200, 200, ",\"z\":2"), el("under", "button", true, 50, 50, 30, 30, ",\"z\":1"))),
                "interactive_covered", Severity.HIGH, "under", "coveringElementId", "over");
        // a lower z after it in the file is below it: the earlier, bigger one is above and covers it
        assertFinding(
                only(one(el("over", "button", true, 0, 0, 200, 200, ",\"z\":5"), el("under", "button", true, 50, 50, 30, 30, ",\"z\":-5"))),
                "interactive_covered", Severity.HIGH, "under", "coveringElementId", "over");
    }

    @Test
    void givenABigButtonDrawnBelowASmallOne_whenJudged_thenItIsAnOverlapAndNotCovered() throws Exception {
        Rules.Analysis analysis = one(el("big", "button", true, 0, 0, 200, 200, ",\"z\":1"), el("small", "button", true, 50, 50, 30, 30, ",\"z\":2"));

        assertEquals(List.of("interactive_overlap"), codes(analysis));
    }

    @Test
    void givenAButtonInsideItsClickablePanel_whenJudged_thenAnAncestorAndItsDescendantAreNotAConflict() throws Exception {
        Rules.Analysis analysis = one(
                el("panel", "container", true, 0, 0, 300, 300, ""),
                el("mid", "container", false, 10, 10, 280, 280, ",\"parent\":\"panel\""),
                el("ok", "button", true, 50, 50, 100, 100, ",\"parent\":\"mid\""),
                el("sibling", "button", true, 60, 60, 100, 100, ",\"parent\":\"mid\""));

        // panel against ok and sibling: ancestors, skipped; ok against sibling: a conflict
        assertEquals(List.of("interactive_overlap"), codes(analysis));
        assertEquals(2, analysis.failingElements());
    }

    @Test
    void givenAnElementWithNoVisiblePixel_whenPairsAreJudged_thenItIsNotComparedAndOnlyItsOwnFindingRemains() throws Exception {
        Rules.Analysis analysis = one(button("gone", 1300, 0, 100, 100), button("a", 1280, 0, 100, 100));

        assertEquals(List.of("element_offscreen", "element_offscreen"), codes(analysis));
        assertEquals(0, analysis.pairTests());
    }

    @Test
    void givenTwoButtonsOverlappingOnlyOutsideTheirClip_whenJudged_thenTheVisibleRegionsDecide() throws Exception {
        Rules.Analysis analysis = one(
                el("p1", "container", false, 0, 0, 100, 100, clip(0, 0, 100, 100)),
                el("p2", "container", false, 300, 0, 100, 100, clip(300, 0, 100, 100)),
                el("a", "button", true, 50, 0, 100, 100, ",\"parent\":\"p1\""),
                el("b", "button", true, 60, 0, 300, 100, ",\"parent\":\"p2\""));

        // the boxes share [60, 150) but a shows [50, 100) and b shows [300, 360): no shared pixel
        assertEquals(List.of("element_clipped", "element_clipped"), codes(analysis));
    }

    // ---- the exemptions ------------------------------------------------------------------------------------------

    @Test
    void givenDecorAndPlainContainers_whenTheyAreOutsideEverything_thenTheyAreNeverJudged() throws Exception {
        Rules.Analysis analysis = one(
                el("bg", "decor", false, -40, -40, 2000, 1000, ""),
                el("panel", "container", false, 2000, 2000, 10, 10, ""));

        assertEquals(List.of(), codes(analysis));
        assertEquals(0, analysis.failingElements());
    }

    @Test
    void givenAnInteractiveContainer_whenItIsOffscreen_thenItIsJudgedLikeAButton() throws Exception {
        assertEquals(List.of("element_offscreen"), codes(one(el("c", "container", true, 2000, 0, 100, 100, ""))));
    }

    // ---- LS5: text overflow ---------------------------------------------------------------------------------------

    @Test
    void givenATextTheEngineSaysOverflows_whenJudged_thenItIsMediumAndHighWhenTheTextIsInteractive() throws Exception {
        assertFinding(only(one(el("t", "text", false, 0, 0, 100, 30, ",\"textOverflow\":true"))), "text_overflow", Severity.MEDIUM, "t");
        assertFinding(only(one(el("link", "text", true, 0, 0, 100, 30, ",\"textOverflow\":true"))), "text_overflow", Severity.HIGH, "link");
        assertEquals(List.of(), codes(one(el("t", "text", false, 0, 0, 100, 30, ",\"textOverflow\":false"))));
    }

    @Test
    void givenATextUnderAScroll_whenItOverflows_thenItIsStillReported() throws Exception {
        Rules.Analysis analysis = one(
                el("list", "container", false, 0, 0, 300, 240, clip(0, 0, 300, 240) + ",\"scrolls\":true"),
                el("t", "text", false, 0, 500, 100, 30, ",\"parent\":\"list\",\"textOverflow\":true"));

        assertEquals(List.of("text_overflow"), codes(analysis));
    }

    // ---- LS7: the bound of 200 findings, in its order ---------------------------------------------------------------

    /** 250 interactive buttons on a grid with gaps in one layout: the first 150 are 16 by 16 (medium), the last 100 are 10 by 10 (high). */
    private static LayoutExport grid() {
        List<String> elements = new ArrayList<>();
        for (int i = 0; i < 250; i++) {
            int size = i < 150 ? 16 : 10;
            elements.add(button(String.format("b%03d", i), i % 25 * 40, i / 25 * 40, size, size));
        }
        return read(layout("s", 1280, 720, null, elements.toArray(String[]::new)));
    }

    @Test
    void givenMoreThanTwoHundredFindings_whenBounded_thenTheHighOnesComeFirstThenTheDocumentOrderAndOneMarkerSaysTheTotal() throws Exception {
        Rules.Analysis analysis = Rules.analyze(grid(), AA, () -> false);

        assertEquals(201, analysis.findings().size());
        List<Rules.Finding> kept = analysis.findings().subList(0, 200);
        for (int i = 0; i < 100; i++) {
            assertEquals(Severity.HIGH, kept.get(i).severity());
            assertEquals(String.format("b%03d", 150 + i), kept.get(i).params().get("elementId"));
        }
        for (int i = 100; i < 200; i++) {
            assertEquals(Severity.MEDIUM, kept.get(i).severity());
            assertEquals(String.format("b%03d", i - 100), kept.get(i).params().get("elementId"));
        }
        Rules.Finding marker = analysis.findings().get(200);
        assertFinding(marker, "findings_truncated", Severity.MEDIUM, Map.of("maxFindings", 200L, "findingsTotal", 250L));
        assertEquals(250, analysis.byRule()[Rules.R_TOO_SMALL], "the counts are complete");
        assertEquals(250, analysis.failingElements());
        assertEquals(250, analysis.layouts().get(0).failing());
        assertEquals(4, analysis.layouts().get(0).items().size());
    }

    @Test
    void givenTwoHundredFindingsExactly_whenBounded_thenThereIsNoMarker() throws Exception {
        List<String> elements = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            elements.add(button("b" + i, i % 25 * 40, i / 25 * 40, 10, 10));
        }
        Rules.Analysis analysis = analyze(AA, layout("s", 1280, 720, null, elements.toArray(String[]::new)));

        assertEquals(200, analysis.findings().size());
        assertFalse(codes(analysis).contains("findings_truncated"));
    }

    @Test
    void givenSeveralCodesOnTheSameSeverity_whenBounded_thenTheOrderIsTheOneOfTheDocumentOfTheFormat() throws Exception {
        // medium: outside viewport (x), clipped, safe area, overlap, too small (z), text overflow; high: offscreen
        Rules.Analysis analysis = analyze(
                AA,
                layout(
                        "s", 1280, 720, "{\"x\":64,\"y\":36,\"w\":1152,\"h\":648}",
                        el("overflow", "text", false, 100, 100, 100, 30, ",\"textOverflow\":true"),
                        el("small", "button", true, 600, 400, 20, 30, ""),
                        el("safe", "text", false, 0, 100, 100, 30, ""),
                        el("p", "container", false, 500, 500, 100, 100, clip(500, 500, 100, 100)),
                        el("clipped", "text", false, 550, 550, 100, 20, ",\"parent\":\"p\""),
                        el("edge", "text", false, 1250, 300, 100, 30, ""),
                        el("gone", "button", true, 2000, 0, 100, 100, ""),
                        button("o1", 900, 100, 100, 100),
                        button("o2", 900, 150, 100, 100)));

        assertEquals(
                List.of(
                        "element_offscreen",
                        "element_outside_viewport",
                        "element_clipped",
                        "element_outside_safe_area",
                        "interactive_overlap",
                        "target_too_small",
                        "text_overflow"),
                codes(analysis));
    }

    // ---- the statistics of the layouts -----------------------------------------------------------------------------

    @Test
    void givenLayoutsWithAndWithoutFailures_whenListed_thenTheFailingOnesComeFirstAtMostEightAndTheRestIsCounted() throws Exception {
        List<String> layouts = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            // layouts 3, 7 and 10 fail; each has the next index as its width so that they are told apart
            boolean fails = i == 3 || i == 7 || i == 10;
            layouts.add(layout("s" + i, 1000 + i, 700, null, button("a", fails ? 5000 : 10, 10, 100, 100)));
        }
        Rules.Analysis analysis = Rules.analyze(read(layouts.toArray(String[]::new)), AA, () -> false);

        List<Rules.LayoutStat> listed = analysis.layoutList();

        assertEquals(8, listed.size());
        assertEquals(List.of("s3", "s7", "s10", "s0", "s1", "s2", "s4", "s5"), listed.stream().map(stat -> stat.layout().screen()).toList());
        assertEquals(3, analysis.failingElements());
    }

    @Test
    void givenAnElementNamedByASeverelyAndAnOverlap_whenTheBitsAreSet_thenTheSumIsTheOneOfTheTable() throws Exception {
        // a: 5 pixels outside the right edge and overlapped by b: bits 2 (outsideViewport) + 16 (overlap)
        Rules.Analysis analysis = one(button("a", 1180, 100, 105, 100), button("b", 1100, 100, 100, 100));

        assertEquals(18, analysis.layouts().get(0).bits()[0]);
        assertEquals(16, analysis.layouts().get(0).bits()[1]);
        assertEquals(2, analysis.layouts().get(0).failing());
    }

    @Test
    void givenCoveredAndTooSmallAndOverflow_whenTheBitsAreSet_thenEachRuleHasItsBitOnBothElementsOfAPair() throws Exception {
        Rules.Analysis analysis = one(
                button("under", 50, 50, 10, 10),
                button("over", 0, 0, 200, 200),
                el("t", "text", true, 300, 300, 100, 30, ",\"textOverflow\":true"));

        int[] bits = analysis.layouts().get(0).bits();
        assertEquals(32 + 64, bits[0]);
        assertEquals(32, bits[1]);
        assertEquals(128, bits[2]);
    }

    // ---- bounded work -------------------------------------------------------------------------------------------------

    private static Element square(String id, int x, int y, int size) {
        return new Element(id, Kind.BUTTON, true, new Rect(x, y, size, size), 0, -1, 0, null, false, false, null, false);
    }

    /** {@code layouts} layouts of {@code each} interactive buttons of 50 by 50 at one position: every pair is a conflict. */
    private static LayoutExport allOverlapping(int layouts, int each, int lastEach) {
        List<Layout> list = new ArrayList<>();
        for (int l = 0; l < layouts; l++) {
            int count = l == layouts - 1 && lastEach >= 0 ? lastEach : each;
            List<Element> elements = new ArrayList<>();
            for (int e = 0; e < count; e++) {
                elements.add(square("e" + e, 50, 50, 50));
            }
            list.add(new Layout("s" + l, 1280, 720, null, elements));
        }
        return new LayoutExport(null, null, null, list);
    }

    @Test
    void given39LayoutsOf256AndOneOf16InteractiveElementsAllOverlapping_whenJudged_thenThereAreExactlyTheBoundedNumberOfPairTests() {
        LayoutExport export = allOverlapping(40, 256, 16);

        Rules.Analysis analysis = Assertions.assertTimeoutPreemptively(Duration.ofSeconds(120), () -> Rules.analyze(export, AA, () -> false));

        assertEquals(1_273_080, analysis.pairTests(), "39 * 32640 + 120");
        assertEquals(1_273_080, analysis.byRule()[Rules.R_COVERED]);
        assertEquals(0, analysis.byRule()[Rules.R_OVERLAP]);
        assertEquals(39 * 256 + 16, analysis.failingElements());
        assertEquals(201, analysis.findings().size());
        // the first 200 are the first pairs of the first layout, by the order of the document
        assertEquals("e0", analysis.findings().get(0).params().get("elementId"));
        assertEquals("e1", analysis.findings().get(0).params().get("coveringElementId"));
        assertEquals("e0", analysis.findings().get(198).params().get("elementId"));
        assertEquals("e199", analysis.findings().get(198).params().get("coveringElementId"));
        assertEquals(1_273_080L, analysis.findings().get(200).params().get("findingsTotal"));
    }

    @Test
    void givenARunThatIsAskedToStop_whenTheRulesRun_thenTheyStopWithTheInterruption() {
        assertThrows(InterruptedException.class, () -> Rules.analyze(grid(), AA, () -> true));
    }

    @Test
    void givenALayoutOfPairTests_whenTheRunIsAskedToStopInTheMiddle_thenTheLoopChecksAtLeastEveryThousandTests() {
        LayoutExport export = allOverlapping(1, 256, -1);
        AtomicInteger asked = new AtomicInteger();

        assertThrows(InterruptedException.class, () -> Rules.analyze(export, AA, () -> asked.incrementAndGet() > 3));

        // the entry check, the first element check, then one check per 1000 pair tests: the fourth ends the run
        assertEquals(4, asked.get());
    }

    @Test
    void givenTheSameExportTwice_whenJudged_thenTheFindingsAreEqualInAnyLocale() throws Exception {
        java.util.Locale before = java.util.Locale.getDefault();
        try {
            Rules.Analysis first = Rules.analyze(grid(), AA, () -> false);
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"));
            Rules.Analysis second = Rules.analyze(grid(), AA, () -> false);

            assertEquals(first.findings(), second.findings());
        } finally {
            java.util.Locale.setDefault(before);
        }
    }
}
