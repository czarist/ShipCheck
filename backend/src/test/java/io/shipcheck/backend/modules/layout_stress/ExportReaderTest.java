package io.shipcheck.backend.modules.layout_stress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.modules.layout_stress.ExportReader.Problem;
import io.shipcheck.backend.modules.layout_stress.ExportReader.Result;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Element;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Kind;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Layout;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Rect;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The strict reader of docs/layout-stress.md 2: every row of the table of 8.6, the grammars, the limits at their edge and
 * one over, and what a valid export becomes (the boxes, the inherited clip and the scroll exemption).
 */
@Tag("unit")
class ExportReaderTest {

    private static final String H = "\"format\":\"shipcheck.layout-stress\",\"formatVersion\":1";
    private static final String V = "\"viewport\":{\"width\":1280,\"height\":720}";
    private static final String B = "{\"id\":\"a\",\"kind\":\"button\",\"interactive\":true,\"x\":0,\"y\":0,\"w\":100,\"h\":50}";
    private static final String S = "\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[" + B + "]}]";
    private static final String P = "/layouts/0/elements/0";

    private static Result read(String json) {
        return ExportReader.read(json.getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> problems(String json) {
        Result result = read(json);
        assertFalse(result.valid(), json);
        return result.problems().stream().map(p -> p.problem().wire() + "@" + p.pointer()).toList();
    }

    private static String problem(String json) {
        List<String> found = problems(json);
        assertEquals(1, found.size(), found.toString());
        return found.get(0);
    }

    /** A document of one layout whose elements are {@code elements}. */
    private static String withElements(String elements) {
        return "{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[" + elements + "]}]}";
    }

    /** A document of one layout with one element made of {@code B} with its members replaced or added. */
    private static String element(String from, String to) {
        return withElements(B.replace(from, to));
    }

    private static String layoutWith(String members) {
        return "{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[]," + members + "}]}";
    }

    private static LayoutExport valid(String json) {
        Result result = read(json);
        assertTrue(result.valid(), result.problems().toString());
        return result.export();
    }

    private static String el(String id, String extra) {
        return "{\"id\":\"" + id + "\",\"kind\":\"container\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":10,\"h\":10" + extra + "}";
    }

    // ---- what a valid export becomes -------------------------------------------------------------------------

    @Test
    void givenTheCompleteSample_whenRead_thenTheModelHoldsTheLabelsTheBoxesAndTheClips() {
        LayoutExport export = valid(new String(SampleLayoutExports.complete(), StandardCharsets.UTF_8));

        assertEquals("Inventory and HUD", export.name());
        assertNull(export.engine());
        assertNull(export.build());
        assertEquals(3, export.layouts().size());
        Layout inventory = export.layouts().get(0);
        assertEquals("inventory", inventory.screen());
        assertEquals(1920, inventory.width());
        assertEquals(1080, inventory.height());
        assertNull(inventory.safeArea());
        assertEquals(new Rect(120, 0, 3200, 1440), export.layouts().get(1).safeArea());
        Element backdrop = inventory.elements().get(0);
        assertEquals(Kind.DECOR, backdrop.kind());
        assertFalse(backdrop.judged());
        assertEquals(new Rect(-40, -40, 2000, 1160), backdrop.box());
        Element panel = inventory.elements().get(1);
        assertFalse(panel.judged());
        assertEquals(new Rect(360, 140, 1200, 800), panel.clip());
        assertNull(panel.inheritedClip());
        Element title = inventory.elements().get(2);
        assertEquals(1, title.parent());
        assertEquals(1, title.ancestors());
        assertEquals(new Rect(360, 140, 1200, 800), title.inheritedClip());
        assertFalse(title.underScroll());
        Element use = inventory.elements().get(5);
        assertTrue(use.judged());
        assertTrue(use.interactive());
        assertEquals(1, use.z());
        assertEquals(new Rect(1360, 860, 180, 56), use.box());
        Layout hud = export.layouts().get(2);
        assertFalse(hud.elements().get(0).textOverflow());
        Element list = hud.elements().get(3);
        assertTrue(list.scrolls());
        assertFalse(list.underScroll(), "the scroll container itself is judged: only its content is exempt");
        Element ninth = hud.elements().get(6);
        assertTrue(ninth.underScroll());
        assertEquals(new Rect(64, 120, 320, 240), ninth.inheritedClip());
        assertEquals(19, export.elementsTotal());
        assertEquals(14, export.judgedElements());
        assertEquals(5, export.interactiveElements());
        assertEquals(2, export.decorElements());
        assertEquals(4, inventory.judged());
    }

    @Test
    void givenAChainOfClips_whenRead_thenTheInheritedClipIsTheIntersectionAndAnEmptyOneHasNoArea() {
        LayoutExport export = valid(withElements(
                "{\"id\":\"a\",\"kind\":\"container\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":100,\"h\":100,"
                        + "\"clip\":{\"x\":0,\"y\":0,\"w\":100,\"h\":100}},"
                        + "{\"id\":\"b\",\"kind\":\"container\",\"interactive\":false,\"x\":50,\"y\":50,\"w\":100,\"h\":100,\"parent\":\"a\","
                        + "\"clip\":{\"x\":50,\"y\":50,\"w\":100,\"h\":100}},"
                        + "{\"id\":\"c\",\"kind\":\"container\",\"interactive\":false,\"x\":60,\"y\":60,\"w\":10,\"h\":10,\"parent\":\"b\","
                        + "\"clip\":{\"x\":500,\"y\":500,\"w\":10,\"h\":10}},"
                        + "{\"id\":\"d\",\"kind\":\"text\",\"interactive\":false,\"x\":60,\"y\":60,\"w\":10,\"h\":10,\"parent\":\"c\"},"
                        + "{\"id\":\"e\",\"kind\":\"text\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":10,\"h\":10,\"parent\":\"a\","
                        + "\"clip\":{\"x\":0,\"y\":0,\"w\":0,\"h\":0}}"
                        + ",{\"id\":\"f\",\"kind\":\"text\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":10,\"h\":10,\"parent\":\"e\"}"));
        List<Element> elements = export.layouts().get(0).elements();

        assertEquals(new Rect(50, 50, 50, 50), elements.get(2).inheritedClip());
        assertEquals(3, elements.get(3).ancestors());
        assertEquals(0, elements.get(3).inheritedClip().area(), "the clip of c shares no pixel with the clips above it");
        assertEquals(0, elements.get(5).inheritedClip().area(), "a zero-size clip clips everything");
        assertFalse(elements.get(3).underScroll());
    }

    @Test
    void givenAScrollingClipAboveAChain_whenRead_thenEveryDescendantIsUnderScrollAndASiblingIsNot() {
        LayoutExport export = valid(withElements(
                "{\"id\":\"l\",\"kind\":\"container\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":100,\"h\":100,"
                        + "\"clip\":{\"x\":0,\"y\":0,\"w\":100,\"h\":100},\"scrolls\":true},"
                        + "{\"id\":\"m\",\"kind\":\"container\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":100,\"h\":100,\"parent\":\"l\"},"
                        + "{\"id\":\"n\",\"kind\":\"text\",\"interactive\":false,\"x\":0,\"y\":500,\"w\":10,\"h\":10,\"parent\":\"m\"},"
                        + "{\"id\":\"o\",\"kind\":\"text\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":10,\"h\":10}"));
        List<Element> elements = export.layouts().get(0).elements();

        assertFalse(elements.get(0).underScroll());
        assertTrue(elements.get(1).underScroll());
        assertTrue(elements.get(2).underScroll());
        assertEquals(new Rect(0, 0, 100, 100), elements.get(2).inheritedClip());
        assertFalse(elements.get(3).underScroll());
        assertNull(elements.get(3).inheritedClip());
    }

    @Test
    void givenAllTheKindsOfElement_whenJudged_thenOnlyDecorAndPlainContainersAreLeftOut() {
        LayoutExport export = valid(withElements(
                "{\"id\":\"a\",\"kind\":\"button\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":1,\"h\":1},"
                        + "{\"id\":\"b\",\"kind\":\"text\",\"interactive\":true,\"x\":0,\"y\":0,\"w\":1,\"h\":1},"
                        + "{\"id\":\"c\",\"kind\":\"image\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":1,\"h\":1},"
                        + "{\"id\":\"d\",\"kind\":\"container\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":1,\"h\":1},"
                        + "{\"id\":\"e\",\"kind\":\"container\",\"interactive\":true,\"x\":0,\"y\":0,\"w\":1,\"h\":1},"
                        + "{\"id\":\"f\",\"kind\":\"decor\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":1,\"h\":1}"));

        assertEquals(List.of(true, true, true, false, true, false), export.layouts().get(0).elements().stream().map(Element::judged).toList());
        assertEquals(2, export.interactiveElements());
        assertEquals(1, export.decorElements());
    }

    @Test
    void givenAnExportWithOnlyLabels_whenRead_thenTheLabelsAreKept() {
        LayoutExport export = valid("{" + H + ",\"export\":{\"name\":\"Menu\",\"engine\":\"godot 4.4\",\"build\":\"0.2.1\"}," + S.substring(0) + "}");

        assertEquals("Menu", export.name());
        assertEquals("godot 4.4", export.engine());
        assertEquals("0.2.1", export.build());
    }

    @Test
    void givenTheSmallestUsefulExport_whenRead_thenItIsValid() {
        assertTrue(read("{" + H + "," + S + "}").valid());
    }

    // ---- the first reading: syntax, encoding, format and version --------------------------------------------------

    @Test
    void givenADocumentThatIsNotJson_whenRead_thenItIsASyntaxProblemWithItsLine() {
        for (String separator : List.of("\n", "\r\n", "\r")) {
            Result result = read("{" + separator + "\"format\": x" + separator + "}");
            Problem found = result.problems().get(0);

            assertEquals(LayoutProblem.SYNTAX, found.problem(), separator);
            assertEquals("", found.pointer());
            assertEquals(2, found.line(), "line numbers with " + separator.replace("\r", "CR").replace("\n", "LF"));
        }
        assertEquals(1, read("{ \"format\": ").problems().get(0).line());
        assertEquals(1, read("").problems().get(0).line());
        assertEquals(LayoutProblem.SYNTAX, read("").problems().get(0).problem());
        assertEquals("syntax@", problem("{" + H + "," + S + ",\"x-n\":+1}"));
    }

    @Test
    void givenAPlusSignOrALeadingZero_whenRead_thenThePlusIsSyntaxAndTheZeroIsAnInvalidValue() {
        assertEquals("syntax@", problem(element("\"x\":0", "\"x\":+1")));
        assertEquals("invalid_value@" + P + "/x", problem(element("\"x\":0", "\"x\":007")));
    }

    @Test
    void givenATopLevelThatIsNotAnObject_whenRead_thenItIsWrongType() {
        assertEquals("wrong_type@", problem("[]"));
        assertEquals("wrong_type@", problem("1"));
        assertEquals("wrong_type@", problem("\"x\""));
    }

    @Test
    void givenAWrongOrMissingFormat_whenRead_thenThatOneProblemEndsTheRead() {
        assertEquals("invalid_value@/format", problem("{\"format\":\"other\",\"formatVersion\":1}"));
        assertEquals("missing_member@/format", problem("{\"formatVersion\":1}"));
        assertEquals("wrong_type@/format", problem("{\"format\":1,\"formatVersion\":1}"));
        assertEquals("missing_member@/formatVersion", problem("{\"format\":\"shipcheck.layout-stress\"}"));
        assertEquals("wrong_type@/formatVersion", problem("{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":\"1\"}"));
        assertEquals("invalid_value@/formatVersion", problem("{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":1.0}"));
        assertEquals("invalid_value@/formatVersion", problem("{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":-1}"));
        assertEquals("unsupported_version@/formatVersion", problem("{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":2,\"layouts\":[[true]]}"));
        assertEquals("unsupported_version@/formatVersion", problem("{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":0}"));
    }

    @Test
    void givenAVersion2ExportWithTooManyElements_whenRead_thenTheVersionIsCheckedFirst() {
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 10001; i++) {
            many.append(i == 0 ? "" : ",").append(el("e" + i, ""));
        }

        assertEquals("unsupported_version@/formatVersion", problem(
                "{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":2,\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[" + many + "]}]}"));
    }

    // ---- the layouts -----------------------------------------------------------------------------------------------

    @Test
    void givenTheLayoutsMember_whenItIsWrong_thenItIsMissingEmptyOrOfTheWrongType() {
        assertEquals("missing_member@/layouts", problem("{" + H + "}"));
        assertEquals("invalid_value@/layouts", problem("{" + H + ",\"layouts\":[]}"));
        assertEquals("wrong_type@/layouts", problem("{" + H + ",\"layouts\":{}}"));
        assertEquals("wrong_type@/layouts/0", problem("{" + H + ",\"layouts\":[1]}"));
        assertEquals("duplicate_key@/layouts", problem("{" + H + "," + S + ",\"layouts\":[]}"));
    }

    @Test
    void givenALayoutThatLacksAMember_whenRead_thenThatMemberIsMissing() {
        assertEquals("missing_member@/layouts/0/screen", problem("{" + H + ",\"layouts\":[{" + V + ",\"elements\":[]}]}"));
        assertEquals("missing_member@/layouts/0/viewport", problem("{" + H + ",\"layouts\":[{\"screen\":\"s\",\"elements\":[]}]}"));
        assertEquals("missing_member@/layouts/0/elements", problem("{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + "}]}"));
    }

    @Test
    void givenAScreenId_whenItIsNotAnIdentifier_thenItIsInvalidOrOfTheWrongType() {
        for (String bad : List.of("a b", "../x", "", "-a", "é", "a".repeat(65))) {
            assertEquals(
                    "invalid_value@/layouts/0/screen",
                    problem("{" + H + ",\"layouts\":[{\"screen\":\"" + bad + "\"," + V + ",\"elements\":[]}]}"),
                    bad);
        }
        assertEquals("wrong_type@/layouts/0/screen", problem("{" + H + ",\"layouts\":[{\"screen\":1," + V + ",\"elements\":[]}]}"));
        assertTrue(read("{" + H + ",\"layouts\":[{\"screen\":\"Inventory/Panel:Use.v-1_x\"," + V + ",\"elements\":[]}]}").valid());
        assertTrue(read("{" + H + ",\"layouts\":[{\"screen\":\"" + "a".repeat(64) + "\"," + V + ",\"elements\":[]}]}").valid());
    }

    @Test
    void givenTheViewport_whenItIsWrong_thenThePointerNamesTheMember() {
        for (String width : List.of("0", "32769", "-1", "1.5", "1e3", "01")) {
            assertEquals(
                    "invalid_value@/layouts/0/viewport/width",
                    problem("{" + H + ",\"layouts\":[{\"screen\":\"s\",\"viewport\":{\"width\":" + width + ",\"height\":720},\"elements\":[]}]}"),
                    width);
        }
        assertEquals(
                "missing_member@/layouts/0/viewport/height",
                problem("{" + H + ",\"layouts\":[{\"screen\":\"s\",\"viewport\":{\"width\":1280},\"elements\":[]}]}"));
        assertEquals(
                "missing_member@/layouts/0/viewport/width",
                problem("{" + H + ",\"layouts\":[{\"screen\":\"s\",\"viewport\":{\"height\":720},\"elements\":[]}]}"));
        assertEquals(
                "unknown_member@/layouts/0/viewport/depth",
                problem("{" + H + ",\"layouts\":[{\"screen\":\"s\",\"viewport\":{\"width\":1,\"height\":1,\"depth\":1},\"elements\":[]}]}"));
        assertEquals(
                "wrong_type@/layouts/0/viewport/width",
                problem("{" + H + ",\"layouts\":[{\"screen\":\"s\",\"viewport\":{\"width\":\"1\",\"height\":1},\"elements\":[]}]}"));
        assertEquals("wrong_type@/layouts/0/viewport", problem("{" + H + ",\"layouts\":[{\"screen\":\"s\",\"viewport\":[],\"elements\":[]}]}"));
        assertTrue(read("{" + H + ",\"layouts\":[{\"screen\":\"s\",\"viewport\":{\"width\":32768,\"height\":1},\"elements\":[]}]}").valid());
    }

    private static String withSafeArea(String safe) {
        return "{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"safeArea\":" + safe + ",\"elements\":[]}]}";
    }

    @Test
    void givenTheSafeArea_whenItIsNotInsideTheViewport_thenThePointerNamesTheMemberThatBreaksIt() {
        assertEquals("invalid_value@/layouts/0/safeArea/w", problem(withSafeArea("{\"x\":0,\"y\":0,\"w\":1281,\"h\":720}")));
        assertEquals("invalid_value@/layouts/0/safeArea/h", problem(withSafeArea("{\"x\":0,\"y\":0,\"w\":1280,\"h\":721}")));
        assertEquals("invalid_value@/layouts/0/safeArea/w", problem(withSafeArea("{\"x\":1,\"y\":0,\"w\":1280,\"h\":720}")));
        assertEquals("invalid_value@/layouts/0/safeArea/x", problem(withSafeArea("{\"x\":-1,\"y\":0,\"w\":10,\"h\":10}")));
        assertEquals("invalid_value@/layouts/0/safeArea/y", problem(withSafeArea("{\"x\":0,\"y\":-1,\"w\":10,\"h\":10}")));
        assertEquals("invalid_value@/layouts/0/safeArea/w", problem(withSafeArea("{\"x\":0,\"y\":0,\"w\":0,\"h\":10}")));
        assertEquals("invalid_value@/layouts/0/safeArea/h", problem(withSafeArea("{\"x\":0,\"y\":0,\"w\":10,\"h\":0}")));
        assertEquals("invalid_value@/layouts/0/safeArea/x", problem(withSafeArea("{\"x\":1.5,\"y\":0,\"w\":10,\"h\":10}")));
        assertEquals("missing_member@/layouts/0/safeArea/h", problem(withSafeArea("{\"x\":0,\"y\":0,\"w\":10}")));
        assertEquals("unknown_member@/layouts/0/safeArea/z", problem(withSafeArea("{\"x\":0,\"y\":0,\"w\":10,\"h\":10,\"z\":1}")));
        assertEquals("unknown_member@/layouts/0/safeArea/x-a", problem(withSafeArea("{\"x\":0,\"y\":0,\"w\":10,\"h\":10,\"x-a\":1}")));
        assertEquals("wrong_type@/layouts/0/safeArea", problem(withSafeArea("[]")));
        assertEquals("wrong_type@/layouts/0/safeArea/x", problem(withSafeArea("{\"x\":\"0\",\"y\":0,\"w\":10,\"h\":10}")));
        LayoutExport edge = valid(withSafeArea("{\"x\":0,\"y\":0,\"w\":1280,\"h\":720}"));
        assertEquals(new Rect(0, 0, 1280, 720), edge.layouts().get(0).safeArea());
    }

    @Test
    void givenTwoLayoutsOfOneScreenAtOneResolution_whenRead_thenTheSecondIsADuplicate() {
        String one = "{\"screen\":\"s\"," + V + ",\"elements\":[]}";
        String other = "{\"screen\":\"s\",\"viewport\":{\"width\":1920,\"height\":1080},\"elements\":[]}";
        String another = "{\"screen\":\"t\"," + V + ",\"elements\":[]}";

        assertEquals("duplicate_name@/layouts/1/screen", problem("{" + H + ",\"layouts\":[" + one + "," + one + "]}"));
        assertTrue(read("{" + H + ",\"layouts\":[" + one + "," + other + "," + another + "]}").valid());
    }

    // ---- the elements ----------------------------------------------------------------------------------------------

    @Test
    void givenAnElementThatLacksAMember_whenRead_thenEachMissingOneIsAProblem() {
        assertEquals("missing_member@" + P + "/kind", problem(element("\"kind\":\"button\",", "")));
        assertEquals("missing_member@" + P + "/id", problem(element("\"id\":\"a\",", "")));
        assertEquals("missing_member@" + P + "/interactive", problem(element("\"interactive\":true,", "")));
        assertEquals(
                List.of("missing_member@" + P + "/x", "missing_member@" + P + "/y", "missing_member@" + P + "/w", "missing_member@" + P + "/h"),
                problems(withElements("{\"id\":\"a\",\"kind\":\"button\",\"interactive\":true}")));
    }

    @Test
    void givenAKind_whenItIsNotOneOfTheFive_thenItIsInvalidOrOfTheWrongType() {
        for (String kind : List.of("label", "Button", "", "decor ")) {
            assertEquals("invalid_value@" + P + "/kind", problem(element("\"button\"", "\"" + kind + "\"")), kind);
        }
        assertEquals("wrong_type@" + P + "/kind", problem(element("\"button\"", "1")));
        for (String kind : List.of("button", "text", "image", "container", "decor")) {
            assertTrue(read(element("\"button\"", "\"" + kind + "\"").replace("\"interactive\":true", "\"interactive\":false")).valid(), kind);
        }
    }

    @Test
    void givenInteractive_whenItIsNotABooleanOrIsTrueOnDecor_thenItIsAProblem() {
        assertEquals("wrong_type@" + P + "/interactive", problem(element("true", "\"yes\"")));
        assertEquals("wrong_type@" + P + "/interactive", problem(element("true", "1")));
        assertEquals("wrong_type@" + P + "/interactive", problem(element("true", "null")));
        assertEquals("invalid_value@" + P + "/interactive", problem(element("\"button\"", "\"decor\"")));
        assertTrue(read(element("\"button\"", "\"decor\"").replace("true", "false")).valid());
        // the kind may come after: order does not matter
        assertEquals("invalid_value@" + P + "/interactive", problem(withElements(
                "{\"id\":\"a\",\"interactive\":true,\"kind\":\"decor\",\"x\":0,\"y\":0,\"w\":1,\"h\":1}")));
    }

    @Test
    void givenTheBoxMembers_whenOutsideTheirGrammarOrRange_thenTheyAreInvalidValuesAndAWrongTypeIsWrongType() {
        for (String x : List.of("1.5", "1e3", "-0", "1000001", "-1000001", "01", "-01", "1E3", "12345678901234567")) {
            assertEquals("invalid_value@" + P + "/x", problem(element("\"x\":0", "\"x\":" + x)), x);
        }
        for (String w : List.of("0", "-5", "1000001", "-0", "1.0")) {
            assertEquals("invalid_value@" + P + "/w", problem(element("\"w\":100", "\"w\":" + w)), w);
            assertEquals("invalid_value@" + P + "/h", problem(element("\"h\":50", "\"h\":" + w)), w);
        }
        assertEquals("wrong_type@" + P + "/x", problem(element("\"x\":0", "\"x\":\"10\"")));
        assertEquals("wrong_type@" + P + "/y", problem(element("\"y\":0", "\"y\":true")));
        assertEquals("wrong_type@" + P + "/w", problem(element("\"w\":100", "\"w\":[]")));
        // the edges are valid
        LayoutExport edges = valid(element("\"x\":0,\"y\":0,\"w\":100,\"h\":50", "\"x\":-1000000,\"y\":1000000,\"w\":1000000,\"h\":1"));
        assertEquals(new Rect(-1_000_000, 1_000_000, 1_000_000, 1), edges.layouts().get(0).elements().get(0).box());
        assertTrue(read(element("\"x\":0", "\"x\":-5")).valid());
    }

    @Test
    void givenTheDrawOrder_whenOutsideTheRange_thenItIsInvalid() {
        assertEquals("invalid_value@" + P + "/z", problem(element("\"h\":50", "\"h\":50,\"z\":2000000")));
        assertEquals("invalid_value@" + P + "/z", problem(element("\"h\":50", "\"h\":50,\"z\":1000001")));
        assertEquals("wrong_type@" + P + "/z", problem(element("\"h\":50", "\"h\":50,\"z\":\"1\"")));
        assertEquals(-1_000_000, valid(element("\"h\":50", "\"h\":50,\"z\":-1000000")).layouts().get(0).elements().get(0).z());
        assertEquals(0, valid(withElements(B)).layouts().get(0).elements().get(0).z());
    }

    @Test
    void givenAParent_whenItNamesNoEarlierElement_thenItIsAnInvalidReference() {
        assertEquals("invalid_reference@/layouts/0/elements/0/parent", problem(element("\"h\":50", "\"h\":50,\"parent\":\"missing\"")));
        assertEquals("invalid_reference@/layouts/0/elements/0/parent", problem(element("\"h\":50", "\"h\":50,\"parent\":\"a\"")));
        assertEquals("invalid_reference@/layouts/0/elements/0/parent", problem(withElements(
                B.replace("\"h\":50", "\"h\":50,\"parent\":\"b\"") + "," + B.replace("\"a\"", "\"b\""))));
        assertEquals("invalid_reference@" + P + "/parent", problem(element("\"h\":50", "\"h\":50,\"parent\":\"../x\"")));
        assertEquals("wrong_type@" + P + "/parent", problem(element("\"h\":50", "\"h\":50,\"parent\":1")));
        assertTrue(read(withElements(B + "," + B.replace("\"a\"", "\"b\"").replace("\"h\":50", "\"h\":50,\"parent\":\"a\""))).valid());
        // a reference is to the same layout: an element of another layout is not a parent
        assertEquals("invalid_reference@/layouts/1/elements/0/parent", problem(
                "{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[" + B + "]},{\"screen\":\"t\"," + V + ",\"elements\":["
                        + B.replace("\"h\":50", "\"h\":50,\"parent\":\"a\"") + "]}]}"));
    }

    private static String chain(int length) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < length; i++) {
            out.append(i == 0 ? "" : ",").append(el("e" + i, i == 0 ? "" : ",\"parent\":\"e" + (i - 1) + "\""));
        }
        return withElements(out.toString());
    }

    @Test
    void givenAChainOfParents_whenItHasSixteenAncestors_thenItIsValidAndSeventeenIsTooDeep() {
        LayoutExport edge = valid(chain(17));
        assertEquals(16, edge.layouts().get(0).elements().get(16).ancestors());
        assertEquals("too_deep@/layouts/0/elements/17/parent", problem(chain(18)));
    }

    @Test
    void givenAClip_whenItIsWrong_thenThePointerNamesTheMember() {
        String ok = "\"clip\":{\"x\":0,\"y\":0,\"w\":10,\"h\":10}";
        assertTrue(read(element("\"h\":50", "\"h\":50," + ok)).valid());
        assertTrue(read(element("\"h\":50", "\"h\":50,\"clip\":{\"x\":0,\"y\":0,\"w\":0,\"h\":0}")).valid());
        assertEquals("invalid_value@" + P + "/clip/w", problem(element("\"h\":50", "\"h\":50,\"clip\":{\"x\":0,\"y\":0,\"w\":-1,\"h\":10}")));
        assertEquals("invalid_value@" + P + "/clip/h", problem(element("\"h\":50", "\"h\":50,\"clip\":{\"x\":0,\"y\":0,\"w\":10,\"h\":1000001}")));
        assertEquals("invalid_value@" + P + "/clip/x", problem(element("\"h\":50", "\"h\":50,\"clip\":{\"x\":-1000001,\"y\":0,\"w\":10,\"h\":10}")));
        assertEquals("unknown_member@" + P + "/clip/zz", problem(element("\"h\":50", "\"h\":50,\"clip\":{\"x\":0,\"y\":0,\"w\":10,\"h\":10,\"zz\":1}")));
        assertEquals("unknown_member@" + P + "/clip/x-a", problem(element("\"h\":50", "\"h\":50,\"clip\":{\"x\":0,\"y\":0,\"w\":10,\"h\":10,\"x-a\":1}")));
        assertEquals("missing_member@" + P + "/clip/h", problem(element("\"h\":50", "\"h\":50,\"clip\":{\"x\":0,\"y\":0,\"w\":10}")));
        assertEquals("wrong_type@" + P + "/clip", problem(element("\"h\":50", "\"h\":50,\"clip\":1")));
        assertEquals("wrong_type@" + P + "/clip/y", problem(element("\"h\":50", "\"h\":50,\"clip\":{\"x\":0,\"y\":\"0\",\"w\":10,\"h\":10}")));
    }

    @Test
    void givenScrollsAndTextOverflow_whenTheyAreOnTheWrongElement_thenTheyAreInvalidValues() {
        String clip = "\"clip\":{\"x\":0,\"y\":0,\"w\":10,\"h\":10}";
        assertEquals("invalid_value@" + P + "/scrolls", problem(element("\"h\":50", "\"h\":50,\"scrolls\":true")));
        assertTrue(read(element("\"h\":50", "\"h\":50," + clip + ",\"scrolls\":true")).valid());
        assertTrue(read(element("\"h\":50", "\"h\":50,\"scrolls\":false")).valid());
        assertEquals("wrong_type@" + P + "/scrolls", problem(element("\"h\":50", "\"h\":50," + clip + ",\"scrolls\":\"true\"")));
        assertEquals("invalid_value@" + P + "/textOverflow", problem(element("\"h\":50", "\"h\":50,\"textOverflow\":true")));
        assertTrue(read(element("\"button\"", "\"text\"").replace("\"h\":50", "\"h\":50,\"textOverflow\":true")).valid());
        assertTrue(read(element("\"h\":50", "\"h\":50,\"textOverflow\":false")).valid());
        assertEquals("wrong_type@" + P + "/textOverflow", problem(element("\"h\":50", "\"h\":50,\"textOverflow\":1")));
        LayoutExport flags = valid(element("\"button\"", "\"text\"").replace("\"h\":50", "\"h\":50,\"textOverflow\":true"));
        assertTrue(flags.layouts().get(0).elements().get(0).textOverflow());
    }

    @Test
    void givenTwoElementsWithOneId_whenInOneLayout_thenTheSecondIsADuplicateAndTwoLayoutsMayRepeatAnId() {
        assertEquals("duplicate_name@/layouts/0/elements/1/id", problem(withElements(B + "," + B)));
        assertTrue(read("{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":[" + B + "]},{\"screen\":\"t\"," + V + ",\"elements\":["
                + B + "]}]}").valid());
        assertEquals("invalid_value@" + P + "/id", problem(element("\"a\"", "\"a b\"")));
        assertEquals("wrong_type@" + P + "/id", problem(element("\"a\"", "1")));
        assertEquals("invalid_value@" + P + "/id", problem(element("\"a\"", "\"" + "a".repeat(65) + "\"")));
    }

    @Test
    void givenAnElementThatIsNotAnObject_whenRead_thenItIsWrongType() {
        assertEquals("wrong_type@/layouts/0/elements/0", problem(withElements("1")));
        assertEquals("wrong_type@/layouts/0/elements", problem("{" + H + ",\"layouts\":[{\"screen\":\"s\"," + V + ",\"elements\":{}}]}"));
    }

    // ---- unknown members and the extension notes ---------------------------------------------------------------------

    @Test
    void givenAMemberThatTheFormatDoesNotKnow_whenRead_thenItIsUnknownExceptAnXNoteWhereTheFormatAllowsOne() {
        assertEquals("unknown_member@" + P + "/opacity", problem(element("\"h\":50", "\"h\":50,\"opacity\":1")));
        assertEquals("unknown_member@/extra", problem("{" + H + "," + S + ",\"extra\":1}"));
        assertEquals("unknown_member@/layouts/0/extra", problem(layoutWith("\"extra\":1")));
        // notes in the top-level object, a layout and an element (and they still count for the limits)
        assertTrue(read("{" + H + "," + S + ",\"x-note\":{\"a\":[1,2]}}").valid());
        assertTrue(read(layoutWith("\"x-note\":\"n\"")).valid());
        assertTrue(read(element("\"h\":50", "\"h\":50,\"x-note\":[1]")).valid());
        // and nowhere else
        assertEquals("unknown_member@/export/x-a", problem("{" + H + ",\"export\":{\"x-a\":1}," + S + "}"));
        assertEquals("unknown_member@/export/mood", problem("{" + H + ",\"export\":{\"mood\":\"x\"}," + S + "}"));
    }

    @Test
    void givenTheLabels_whenTheyAreWrong_thenTheyAreInvalidOrOfTheWrongType() {
        assertEquals("invalid_value@/export/name", problem("{" + H + ",\"export\":{\"name\":\"\"}," + S + "}"));
        assertEquals("invalid_value@/export/engine", problem("{" + H + ",\"export\":{\"engine\":\"a\\nb\"}," + S + "}"));
        assertEquals("invalid_value@/export/build", problem("{" + H + ",\"export\":{\"build\":\"" + "b".repeat(121) + "\"}," + S + "}"));
        assertEquals("wrong_type@/export/name", problem("{" + H + ",\"export\":{\"name\":1}," + S + "}"));
        assertEquals("wrong_type@/export", problem("{" + H + ",\"export\":[]," + S + "}"));
        assertTrue(read("{" + H + ",\"export\":{\"name\":\"" + "n".repeat(120) + "\"}," + S + "}").valid());
        assertEquals(120, valid("{" + H + ",\"export\":{\"build\":\"" + "\uD834\uDD1E".repeat(120) + "\"}," + S + "}").build().codePointCount(0, 240));
    }

    // ---- the token level -----------------------------------------------------------------------------------------------

    @Test
    void givenDuplicateNames_whenAnywhere_thenTheyAreDuplicateKeys() {
        assertEquals("duplicate_key@" + P + "/id", problem(withElements(B.replace("}", ",\"id\":\"u\"}"))));
        assertEquals("duplicate_key@/x-a/b", problem("{" + H + "," + S + ",\"x-a\":{\"b\":1,\"b\":2}}"));
        assertEquals("duplicate_key@/layouts/0/viewport/width", problem(layoutWith("\"x\":1").replace("\"width\":1280", "\"width\":1280,\"width\":2")));
    }

    @Test
    void givenNestingBeyondTheLimit_whenRead_thenItIsTooDeepAndSixLevelsAreAccepted() {
        assertEquals("too_deep@", problem("{" + H + "," + S + ",\"x-a\":[[[[[[1]]]]]]}"));
        assertTrue(read("{" + H + "," + S + ",\"x-a\":[[[[[1]]]]]}").valid());
        assertTrue(read(element("\"h\":50", "\"h\":50,\"x-a\":[1]")).valid());
        assertTrue(read(element("\"h\":50", "\"h\":50,\"clip\":{\"x\":0,\"y\":0,\"w\":1,\"h\":1}")).valid());
        assertEquals("too_deep@", problem(element("\"h\":50", "\"h\":50,\"x-a\":[[1]]")));
    }

    @Test
    void givenLongStringsAndNumbers_whenRead_thenTheyAreTooLongOrInvalid() {
        assertEquals("too_long@", problem("{" + H + "," + S + ",\"x-a\":\"" + "x".repeat(1025) + "\"}"));
        assertEquals("too_long@", problem("{" + H + "," + S + ",\"x-a\":" + "1".repeat(1001) + "}"));
        assertTrue(read("{" + H + "," + S + ",\"x-a\":" + "1".repeat(1000) + "}").valid());
        assertEquals("too_long@", problem("{" + H + "," + S + ",\"" + "n".repeat(1025) + "\":1}"));
        assertEquals("invalid_value@" + P + "/x", problem(element("\"x\":0", "\"x\":" + "9".repeat(5000))));
    }

    @Test
    void givenBadEncodings_whenRead_thenTheyAreEncodingProblems() {
        byte[] utf16 = ("{" + H + "," + S + "}").getBytes(StandardCharsets.UTF_16);
        assertEquals(LayoutProblem.ENCODING, ExportReader.read(utf16).problems().get(0).problem());
        assertEquals(LayoutProblem.ENCODING, ExportReader.read(new byte[] {'{', 0, '}'}).problems().get(0).problem());
        assertEquals(LayoutProblem.ENCODING, ExportReader.read(new byte[] {'{', (byte) 0xC3, '}'}).problems().get(0).problem());
        assertEquals("encoding@", problem("{" + H + "," + S + ",\"x-a\":\"\\ud800\"}"));
        byte[] withBom = ("\uFEFF{" + H + "," + S + "}").getBytes(StandardCharsets.UTF_8);
        assertTrue(ExportReader.read(withBom).valid());
    }

    @Test
    void givenMoreProblemsThanAreReported_whenRead_thenTwentyAreKeptAndAMarkerFollows() {
        StringBuilder elements = new StringBuilder();
        for (int i = 0; i < 25; i++) {
            elements.append(i == 0 ? "" : ",").append(B.replace("\"a\"", "\"e" + i + "\"").replace("\"button\"", "\"label\""));
        }

        List<String> found = problems(withElements(elements.toString()));

        assertEquals(21, found.size());
        assertEquals("invalid_value@/layouts/0/elements/0/kind", found.get(0));
        assertEquals("invalid_value@/layouts/0/elements/19/kind", found.get(19));
        assertEquals("more_problems@", found.get(20));
        // exactly twenty is not more
        StringBuilder twenty = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            twenty.append(i == 0 ? "" : ",").append(B.replace("\"a\"", "\"e" + i + "\"").replace("\"button\"", "\"label\""));
        }
        assertEquals(20, problems(withElements(twenty.toString())).size());
    }

    // ---- the caps of the format -----------------------------------------------------------------------------------------

    private static String layouts(int layouts, int elementsPerLayout, boolean interactive) {
        StringBuilder out = new StringBuilder("{" + H + ",\"layouts\":[");
        for (int l = 0; l < layouts; l++) {
            out.append(l == 0 ? "" : ",").append("{\"screen\":\"s").append(l).append("\",").append(V).append(",\"elements\":[");
            for (int e = 0; e < elementsPerLayout; e++) {
                out.append(e == 0 ? "" : ",")
                        .append("{\"id\":\"e")
                        .append(e)
                        .append("\",\"kind\":\"button\",\"interactive\":")
                        .append(interactive)
                        .append(",\"x\":0,\"y\":0,\"w\":10,\"h\":10}");
            }
            out.append("]}");
        }
        return out.append("]}").toString();
    }

    @Test
    void givenTheCapsOfTheFormat_whenTheyAreReachedAndPassed_thenTheEdgeIsValidAndOneOverIsTooManyItems() {
        assertTrue(read(layouts(120, 0, false)).valid());
        assertEquals("too_many_items@/layouts", problem(layouts(121, 0, false)));
        assertTrue(read(layouts(1, 1000, false)).valid());
        assertEquals("too_many_items@/layouts/0/elements", problem(layouts(1, 1001, false)));
        assertTrue(read(layouts(10, 1000, false)).valid());
        // the total counts across layouts: the pointer is the elements array of the layout where it passes
        assertEquals("too_many_items@/layouts/10/elements", problem(layouts(11, 1000, false)));
    }

    @Test
    void givenTheInteractiveCap_whenTheEdgeIsReachedAndPassed_thenItIsPerLayout() {
        assertTrue(read(layouts(1, 256, true)).valid());
        assertEquals("too_many_items@/layouts/0/elements", problem(layouts(1, 257, true)));
        assertTrue(read(layouts(2, 256, true)).valid());
        assertEquals(1, problems(layouts(1, 400, true)).size(), "one problem for the layout, not one for each element past the cap");
    }

    @Test
    void givenTheElementCapPassedInThreeLayouts_whenRead_thenEachLayoutReportsItsOwn() {
        List<String> found = problems(layouts(3, 1001, false));

        assertEquals(List.of("too_many_items@/layouts/0/elements", "too_many_items@/layouts/1/elements", "too_many_items@/layouts/2/elements"), found);
    }

    @Test
    void givenAFileOfTheLimitAndOneByteMore_whenRead_thenTheEdgeIsReadAndOneOverIsTooLarge() {
        String json = "{" + H + "," + S + "}";
        byte[] edge = new byte[ExportReader.MAX_BYTES];
        Arrays.fill(edge, (byte) ' ');
        System.arraycopy(json.getBytes(StandardCharsets.UTF_8), 0, edge, 0, json.length());
        assertTrue(ExportReader.read(edge).valid());

        byte[] over = Arrays.copyOf(edge, ExportReader.MAX_BYTES + 1);
        over[over.length - 1] = ' ';
        assertEquals(LayoutProblem.TOO_LARGE, ExportReader.read(over).problems().get(0).problem());
    }

    @Test
    void givenAnInventedLongMemberName_whenRead_thenThePointerIsCutAt128CodePoints() {
        String name = "u".repeat(200);

        Problem found = read("{" + H + "," + S + ",\"" + name + "\":1}").problems().get(0);

        assertEquals(LayoutProblem.UNKNOWN_MEMBER, found.problem());
        assertEquals(128, found.pointer().codePointCount(0, found.pointer().length()));
        assertEquals("/" + "u".repeat(127), found.pointer());
        assertEquals(128, ExportReader.cut("\uD83D\uDE00".repeat(200)).codePointCount(0, 256));
    }

    @Test
    void givenTheGrammarsOnTheirOwn_whenAsked_thenTheyAnswerAsTheDocumentSays() {
        assertEquals(0L, ExportReader.integer("0", false));
        assertEquals(0L, ExportReader.integer("0", true));
        assertEquals(1234567890123456L, ExportReader.integer("1234567890123456", false));
        assertEquals(-123456789012345L, ExportReader.integer("-123456789012345", true));
        assertNull(ExportReader.integer("-1", false));
        assertEquals(-1L, ExportReader.integer("-1", true));
        assertNull(ExportReader.integer("-0", true));
        assertNull(ExportReader.integer("01", true));
        assertNull(ExportReader.integer("-01", true));
        assertNull(ExportReader.integer("1.0", true));
        assertNull(ExportReader.integer("1e3", true));
        assertNull(ExportReader.integer("+1", true));
        assertNull(ExportReader.integer("12345678901234567", true));
        assertNull(ExportReader.integer("-1234567890123456", true));
        assertTrue(ExportReader.isId("a"));
        assertTrue(ExportReader.isId("Inventory/Panel/UseButton"));
        assertFalse(ExportReader.isId("a\n"));
        assertFalse(ExportReader.isId("_a"));
        assertFalse(ExportReader.isId(""));
        assertFalse(ExportReader.isId("a".repeat(65)));
    }

    // ---- the stop of a run --------------------------------------------------------------------------------------------

    @Test
    void givenARunAskedToStop_whenALargeExportIsRead_thenTheReadingStopsWithTheInterruption() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            out.append(i == 0 ? "" : ",").append(el("e" + i, ""));
        }
        byte[] bytes = withElements(out.toString()).getBytes(StandardCharsets.UTF_8);

        // the first reading looks, and so does the second: asked at the first look and at the second one
        assertThrows(InterruptedException.class, () -> ExportReader.read(bytes, () -> true));
        AtomicInteger looks = new AtomicInteger();
        List<Integer> seen = new ArrayList<>();
        assertThrows(InterruptedException.class, () -> ExportReader.read(bytes, () -> {
            seen.add(looks.incrementAndGet());
            return looks.get() > 5;
        }));
        assertTrue(seen.size() >= 6, seen.toString());
    }
}
