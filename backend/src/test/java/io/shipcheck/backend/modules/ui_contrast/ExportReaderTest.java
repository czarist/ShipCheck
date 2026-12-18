package io.shipcheck.backend.modules.ui_contrast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.modules.ui_contrast.ExportReader.Problem;
import io.shipcheck.backend.modules.ui_contrast.ExportReader.Result;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Element;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The strict reader of docs/ui-contrast.md 2: every row of the table of 8.6, the grammars, the limits at their edge and one
 * over, and what a valid export becomes.
 */
@Tag("unit")
class ExportReaderTest {

    private static final String H = "\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":1";
    private static final String T = "{\"id\":\"t\",\"kind\":\"text\",\"fg\":\"#000000\",\"bg\":\"#ffffff\",\"sizePx\":16}";
    private static final String S = "\"screens\":[{\"id\":\"a\",\"elements\":[" + T + "]}]";
    private static final String P = "/screens/0/elements/0";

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

    private static String screenWith(String element) {
        return "{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":[" + element + "]}]}";
    }

    private static UiExport valid(String json) {
        Result result = read(json);
        assertTrue(result.valid(), result.problems().toString());
        return result.export();
    }

    // ---- what a valid export becomes -------------------------------------------------------------------------

    @Test
    void givenTheCompleteSample_whenRead_thenTheModelHoldsTheLabelsTheSizesAndTheIntegers() {
        UiExport export = valid(new String(SampleUiExports.complete(), StandardCharsets.UTF_8));

        assertEquals("Menu and HUD", export.name());
        assertNull(export.engine());
        assertNull(export.build());
        assertEquals(2, export.screens().size());
        assertEquals(6, export.textElements());
        assertEquals(2, export.componentElements());
        assertEquals(1, export.exemptElements());
        assertEquals(8, export.judged());
        assertEquals("main_menu", export.screens().get(0).id());
        assertEquals(4, export.screens().get(0).elements().size());
        Element ammo = export.screens().get(1).elements().get(1);
        assertEquals("ammo_text", ammo.id());
        assertEquals(UiExport.Kind.TEXT, ammo.kind());
        assertEquals(0xFFFFFF, ammo.fg());
        assertEquals(0xCC, ammo.fgAlpha());
        assertEquals(0x202020, ammo.bg());
        assertEquals(16, ammo.sizePx());
        assertEquals(400, ammo.weight());
        Element icon = export.screens().get(1).elements().get(3);
        assertEquals(UiExport.Kind.COMPONENT, icon.kind());
        assertEquals(255, icon.fgAlpha());
        assertEquals(0, icon.sizePx());
    }

    @Test
    void givenSizesAndWeights_whenTheClassIsAsked_thenLargeIs24PxOrBoldAnd19Px() {
        int[][] cases = {{18, 400, 0}, {19, 400, 0}, {23, 400, 0}, {24, 400, 1}, {18, 700, 0}, {19, 699, 0}, {19, 700, 1}, {23, 1000, 1}};
        for (int[] c : cases) {
            Element element = new Element("x", UiExport.Kind.TEXT, 0, 255, 0, c[0], c[1]);
            assertEquals(c[2] == 1, element.large(), Arrays.toString(c));
        }
        assertFalse(new Element("x", UiExport.Kind.COMPONENT, 0, 255, 0, 0, 0).large());
    }

    @Test
    void givenAnExemptElementWithEveryMember_whenRead_thenItIsCountedAndNeverKept() {
        UiExport export = valid(screenWith(
                "{\"id\":\"e\",\"kind\":\"exempt\",\"fg\":\"#fff\"}".replace("#fff", "#ffffff")
                        + ",{\"id\":\"f\",\"kind\":\"exempt\",\"fg\":\"#ffffff\",\"bg\":\"#000000\",\"sizePx\":12,\"weight\":900}"
                        + ",{\"id\":\"g\",\"kind\":\"exempt\"}"));

        assertEquals(3, export.exemptElements());
        assertEquals(0, export.judged());
        assertEquals(List.of(), export.screens().get(0).elements());
    }

    @Test
    void givenColoursInEveryCaseAndLength_whenRead_thenSixAndEightDigitsAreAcceptedAndAlphaIsKept() {
        UiExport export = valid(screenWith(
                "{\"id\":\"a\",\"kind\":\"component\",\"fg\":\"#AbCdEf\",\"bg\":\"#ffffffFF\"},"
                        + "{\"id\":\"b\",\"kind\":\"component\",\"fg\":\"#12345600\",\"bg\":\"#000000\"}"));

        Element a = export.screens().get(0).elements().get(0);
        Element b = export.screens().get(0).elements().get(1);
        assertEquals(0xABCDEF, a.fg());
        assertEquals(255, a.fgAlpha());
        assertEquals(0xFFFFFF, a.bg());
        assertEquals(0x123456, b.fg());
        assertEquals(0, b.fgAlpha());
    }

    @Test
    void givenAnExportWithNothingToJudgeOrNoElementAtAll_whenRead_thenItIsValid() {
        assertEquals(0, valid("{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":[]}]}").judged());
        UiExport labelled = valid("{" + H + ",\"export\":{\"name\":\"n\",\"engine\":\"e\",\"build\":\"b\"},\"x-note\":[1,[2]],"
                + "\"screens\":[{\"id\":\"a\",\"elements\":[],\"x-1\":2}]}");
        assertEquals("n", labelled.name());
        assertEquals("e", labelled.engine());
        assertEquals("b", labelled.build());
    }

    @Test
    void givenABomAndAnyLineEnding_whenRead_thenTheExportIsRead() {
        String body = "{" + H + ",\n" + S.replace(",", ",\r\n") + "}";
        byte[] plain = body.getBytes(StandardCharsets.UTF_8);
        byte[] bom = new byte[plain.length + 3];
        bom[0] = (byte) 0xEF;
        bom[1] = (byte) 0xBB;
        bom[2] = (byte) 0xBF;
        System.arraycopy(plain, 0, bom, 3, plain.length);

        assertTrue(ExportReader.read(bom).valid());
    }

    // ---- the rows of 8.6 ------------------------------------------------------------------------------------------

    @Test
    void givenADocumentCutOffOrEmpty_whenRead_thenItIsASyntaxErrorWithItsLine() {
        for (String json : List.of("{ \"format\": ", "")) {
            Problem found = read(json).problems().get(0);
            assertEquals(ExportProblem.SYNTAX, found.problem(), json);
            assertEquals(1, found.line());
            assertEquals("", found.pointer());
        }
        assertEquals(3, read("{\r\n\n  x}").problems().get(0).line());
        assertEquals(3, read("{\r\r  x}").problems().get(0).line());
    }

    @Test
    void givenADocumentThatIsNotAnObject_whenRead_thenItIsWrongType() {
        assertEquals("wrong_type@", problem("[]"));
        assertEquals("wrong_type@", problem("42"));
    }

    @Test
    void givenAWrongFormatOrVersion_whenRead_thenThatIsTheOnlyFinding() {
        assertEquals("invalid_value@/format", problem("{\"format\":\"other\",\"formatVersion\":1}"));
        assertEquals("missing_member@/format", problem("{\"formatVersion\":1}"));
        assertEquals("wrong_type@/format", problem("{\"format\":1,\"formatVersion\":1}"));
        assertEquals("missing_member@/formatVersion", problem("{\"format\":\"shipcheck.ui-contrast\"}"));
        assertEquals("wrong_type@/formatVersion", problem("{\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":\"1\"}"));
        assertEquals("invalid_value@/formatVersion", problem("{\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":1.0}"));
        assertEquals(
                "unsupported_version@/formatVersion",
                problem("{\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":2,\"screens\":[[true]]}"));
        assertEquals("unsupported_version@/formatVersion", problem("{\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":0}"));
    }

    @Test
    void givenAVersionTwoExportWithTooManyElements_whenRead_thenTheVersionIsCheckedFirst() {
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 5001; i++) {
            many.append(i == 0 ? "" : ",").append("{\"id\":\"e").append(i).append("\",\"kind\":\"exempt\"}");
        }

        assertEquals(
                "unsupported_version@/formatVersion",
                problem("{\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":2,\"screens\":[{\"id\":\"a\",\"elements\":[" + many + "]}]}"));
    }

    @Test
    void givenTheScreens_whenTheyAreWrong_thenTheProblemsArePointedAt() {
        assertEquals("missing_member@/screens", problem("{" + H + "}"));
        assertEquals("invalid_value@/screens", problem("{" + H + ",\"screens\":[]}"));
        assertEquals("wrong_type@/screens", problem("{" + H + ",\"screens\":{}}"));
        assertEquals("wrong_type@/screens/0", problem("{" + H + ",\"screens\":[[]]}"));
        assertEquals("missing_member@/screens/0/id", problem("{" + H + ",\"screens\":[{\"elements\":[]}]}"));
        assertEquals("missing_member@/screens/0/elements", problem("{" + H + ",\"screens\":[{\"id\":\"a\"}]}"));
        assertEquals("invalid_value@/screens/0/id", problem("{" + H + ",\"screens\":[{\"id\":\"a b\",\"elements\":[]}]}"));
        assertEquals("wrong_type@/screens/0/id", problem("{" + H + ",\"screens\":[{\"id\":4,\"elements\":[]}]}"));
        assertEquals("wrong_type@/screens/0/elements", problem("{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":3}]}"));
        assertEquals(
                "duplicate_name@/screens/1/id",
                problem("{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":[]},{\"id\":\"a\",\"elements\":[]}]}"));
        assertEquals("unknown_member@/screens/0/mood", problem("{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":[],\"mood\":1}]}"));
    }

    @Test
    void givenAnElementWithoutItsMembers_whenRead_thenEveryMissingMemberIsAFinding() {
        assertEquals("missing_member@" + P + "/kind", problem(screenWith(T.replace("\"kind\":\"text\",", ""))));
        assertEquals("missing_member@" + P + "/id", problem(screenWith(T.replace("\"id\":\"t\",", ""))));
        assertEquals(
                List.of("missing_member@" + P + "/fg", "missing_member@" + P + "/bg", "missing_member@" + P + "/sizePx"),
                problems(screenWith("{\"id\":\"t\",\"kind\":\"text\"}")));
        assertEquals(
                "missing_member@" + P + "/bg", problem(screenWith("{\"id\":\"t\",\"kind\":\"component\",\"fg\":\"#000000\"}")));
        assertEquals("invalid_value@" + P + "/kind", problem(screenWith(T.replace("\"text\"", "\"label\""))));
        assertEquals("wrong_type@" + P + "/kind", problem(screenWith(T.replace("\"text\"", "7"))));
    }

    @Test
    void givenColoursThatAreNotTheGrammar_whenRead_thenTheyAreInvalidValues() {
        for (String colour : List.of("#fff", "red", "#ff00001", "rgb(0,0,0)", "#GGGGGG", "ffffff", "#ffff", "", "#ffffff0", "# 00000", "#ff００００")) {
            assertEquals("invalid_value@" + P + "/fg", problem(screenWith(T.replace("#000000", colour))), colour);
        }
        assertEquals("wrong_type@" + P + "/fg", problem(screenWith(T.replace("\"#000000\"", "12"))));
        assertEquals("invalid_value@" + P + "/bg", problem(screenWith(T.replace("#ffffff", "#ffffff80"))));
        assertEquals("invalid_value@" + P + "/bg", problem(screenWith(T.replace("#ffffff", "#ffffff00"))));
        assertTrue(read(screenWith(T.replace("#ffffff", "#ffffffff"))).valid());
    }

    @Test
    void givenSizesAndWeightsOutsideTheirGrammar_whenRead_thenTheyAreInvalidValuesOrWrongTypes() {
        for (String size : List.of("0", "1001", "-1", "1.5", "16.0", "1e1", "016", "9007199254740992", "99999999999999999999")) {
            assertEquals("invalid_value@" + P + "/sizePx", problem(screenWith(T.replace("16", size))), size);
        }
        assertEquals("wrong_type@" + P + "/sizePx", problem(screenWith(T.replace("16", "\"16\""))));
        assertEquals("invalid_value@" + P + "/weight", problem(screenWith(T.replace("}", ",\"weight\":0}"))));
        assertEquals("invalid_value@" + P + "/weight", problem(screenWith(T.replace("}", ",\"weight\":1001}"))));
        assertEquals("wrong_type@" + P + "/weight", problem(screenWith(T.replace("}", ",\"weight\":true}"))));
        assertTrue(read(screenWith(T.replace("16", "1000").replace("}", ",\"weight\":1000}"))).valid());
        assertTrue(read(screenWith(T.replace("16", "1"))).valid());
    }

    @Test
    void givenAComponentWithATextMember_whenRead_thenItIsAnInvalidValueAtThatMember() {
        String component = "{\"id\":\"c\",\"kind\":\"component\",\"fg\":\"#000000\",\"bg\":\"#ffffff\"";
        assertEquals("invalid_value@" + P + "/sizePx", problem(screenWith(component + ",\"sizePx\":16}")));
        assertEquals("invalid_value@" + P + "/weight", problem(screenWith(component + ",\"weight\":400}")));
        // the member comes before the kind: the same finding
        assertEquals(
                "invalid_value@" + P + "/sizePx",
                problem(screenWith("{\"sizePx\":16,\"id\":\"c\",\"kind\":\"component\",\"fg\":\"#000000\",\"bg\":\"#ffffff\"}")));
        // a size that is wrong in itself is reported once, as what it is
        assertEquals("invalid_value@" + P + "/sizePx", problem(screenWith(component + ",\"sizePx\":0}")));
    }

    @Test
    void givenIdsThatAreNotTheGrammar_whenRead_thenTheyAreInvalidAndRepeatedElementIdsAreDuplicates() {
        for (String id : List.of("../x", "a".repeat(65), "", "_a", "-a", "a b", "é", "a\\n")) {
            assertEquals("invalid_value@" + P + "/id", problem(screenWith(T.replace("\"t\"", "\"" + id + "\""))), id);
        }
        assertTrue(read(screenWith(T.replace("\"t\"", "\"" + "a".repeat(64) + "\""))).valid());
        assertTrue(read(screenWith(T.replace("\"t\"", "\"Menu/Panel.2:PlayButton_x-y\""))).valid());
        assertEquals(
                "duplicate_name@/screens/0/elements/1/id",
                problem(screenWith(T + "," + T)));
        // two screens may repeat an element id
        assertTrue(read("{" + H + ",\"screens\":[{\"id\":\"a\",\"elements\":[" + T + "]},{\"id\":\"b\",\"elements\":[" + T + "]}]}").valid());
    }

    @Test
    void givenUnknownMembers_whenRead_thenTheyAreProblemsExceptThoseThatStartWithX() {
        assertEquals("unknown_member@" + P + "/opacity", problem(screenWith(T.replace("}", ",\"opacity\":1}"))));
        assertEquals("unknown_member@/mood", problem("{" + H + "," + S + ",\"mood\":1}"));
        assertEquals("unknown_member@/export/mood", problem("{" + H + "," + S + ",\"export\":{\"mood\":\"x\"}}"));
        assertTrue(read(screenWith(T.replace("}", ",\"x-opacity\":{\"a\":1}}"))).valid());
    }

    @Test
    void givenTheLabelsOfTheExport_whenTheyAreWrong_thenTheyAreInvalidValuesOrWrongTypes() {
        assertEquals("invalid_value@/export/name", problem("{" + H + "," + S + ",\"export\":{\"name\":\"\"}}"));
        assertEquals("invalid_value@/export/engine", problem("{" + H + "," + S + ",\"export\":{\"engine\":\"" + "x".repeat(121) + "\"}}"));
        assertEquals("invalid_value@/export/build", problem("{" + H + "," + S + ",\"export\":{\"build\":\"a\\u0001b\"}}"));
        assertEquals("wrong_type@/export/name", problem("{" + H + "," + S + ",\"export\":{\"name\":3}}"));
        assertEquals("wrong_type@/export", problem("{" + H + "," + S + ",\"export\":[]}"));
        assertTrue(read("{" + H + "," + S + ",\"export\":{\"name\":\"" + "é".repeat(120) + "\"}}").valid());
    }

    @Test
    void givenADuplicateMemberName_whenRead_thenItIsADuplicateKeyAtEveryLevel() {
        assertEquals("duplicate_key@/screens", problem("{" + H + "," + S + ",\"screens\":[]}"));
        assertEquals("duplicate_key@" + P + "/id", problem(screenWith(T.replace("}", ",\"id\":\"u\"}"))));
        assertEquals("duplicate_key@/x-a/b", problem("{" + H + "," + S + ",\"x-a\":{\"b\":1,\"b\":2}}"));
    }

    @Test
    void givenNestingBeyondTheLimit_whenRead_thenItIsTooDeepAndSixLevelsAreAccepted() {
        assertEquals("too_deep@", problem("{" + H + "," + S + ",\"x-a\":[[[[[[1]]]]]]}"));
        assertTrue(read("{" + H + "," + S + ",\"x-a\":[[[[[1]]]]]}").valid());
        assertTrue(read(screenWith(T.replace("}", ",\"x-a\":[1]}"))).valid());
    }

    @Test
    void givenLongStringsAndNumbers_whenRead_thenTheyAreTooLongOrInvalid() {
        assertEquals("too_long@", problem("{" + H + "," + S + ",\"x-a\":\"" + "x".repeat(1025) + "\"}"));
        assertEquals("too_long@", problem("{" + H + "," + S + ",\"x-a\":" + "1".repeat(1001) + "}"));
        assertTrue(read("{" + H + "," + S + ",\"x-a\":" + "1".repeat(1000) + "}").valid());
        assertEquals("too_long@", problem("{" + H + "," + S + ",\"" + "n".repeat(1025) + "\":1}"));
    }

    @Test
    void givenBadEncodings_whenRead_thenTheyAreEncodingProblems() {
        byte[] utf16 = ("{" + H + "," + S + "}").getBytes(StandardCharsets.UTF_16);
        assertEquals(ExportProblem.ENCODING, ExportReader.read(utf16).problems().get(0).problem());
        assertEquals(ExportProblem.ENCODING, ExportReader.read(new byte[] {'{', 0, '}'}).problems().get(0).problem());
        assertEquals(ExportProblem.ENCODING, ExportReader.read(new byte[] {'{', (byte) 0xC3, '}'}).problems().get(0).problem());
        assertEquals("encoding@", problem("{" + H + "," + S + ",\"x-a\":\"\\ud800\"}"));
    }

    @Test
    void givenMoreProblemsThanAreReported_whenRead_thenTwentyAreKeptAndAMarkerFollows() {
        StringBuilder elements = new StringBuilder();
        for (int i = 0; i < 25; i++) {
            elements.append(i == 0 ? "" : ",").append("{\"id\":\"e").append(i).append("\",\"kind\":\"label\"}");
        }

        List<String> found = problems(screenWith(elements.toString()));

        assertEquals(21, found.size());
        assertEquals("invalid_value@/screens/0/elements/0/kind", found.get(0));
        assertEquals("invalid_value@/screens/0/elements/19/kind", found.get(19));
        assertEquals("more_problems@", found.get(20));
        // exactly twenty is not more
        StringBuilder twenty = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            twenty.append(i == 0 ? "" : ",").append("{\"id\":\"e").append(i).append("\",\"kind\":\"label\"}");
        }
        assertEquals(20, problems(screenWith(twenty.toString())).size());
    }

    @Test
    void givenTheCapsOfTheFormat_whenTheyAreReachedAndPassed_thenTheEdgeIsValidAndOneOverIsTooManyItems() {
        assertTrue(read(screens(100, 1)).valid());
        assertEquals("too_many_items@/screens", problem(screens(101, 1)));
        assertTrue(read(screens(1, 5000)).valid());
        assertEquals("too_many_items@/screens/0/elements", problem(screens(1, 5001)));
        // the total counts across screens: the pointer is the elements array of the screen where it passes
        assertEquals("too_many_items@/screens/1/elements", problem(screens(2, 2501)));
        assertTrue(read(screens(2, 2500)).valid());
    }

    private static String screens(int screens, int elementsPerScreen) {
        StringBuilder out = new StringBuilder("{" + H + ",\"screens\":[");
        for (int s = 0; s < screens; s++) {
            out.append(s == 0 ? "" : ",").append("{\"id\":\"s").append(s).append("\",\"elements\":[");
            for (int e = 0; e < elementsPerScreen; e++) {
                out.append(e == 0 ? "" : ",").append("{\"id\":\"e").append(e).append("\",\"kind\":\"exempt\"}");
            }
            out.append("]}");
        }
        return out.append("]}").toString();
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
        assertEquals(ExportProblem.TOO_LARGE, ExportReader.read(over).problems().get(0).problem());
    }

    @Test
    void givenAnInventedLongMemberName_whenRead_thenThePointerIsCutAt128CodePoints() {
        String name = "u".repeat(200);

        Problem found = read("{" + H + "," + S + ",\"" + name + "\":1}").problems().get(0);

        assertEquals(ExportProblem.UNKNOWN_MEMBER, found.problem());
        assertEquals(128, found.pointer().codePointCount(0, found.pointer().length()));
        assertEquals("/" + "u".repeat(127), found.pointer());
        assertEquals(128, ExportReader.cut("\uD83D\uDE00".repeat(200)).codePointCount(0, 256));
    }

    @Test
    void givenTheGrammarsOnTheirOwn_whenAsked_thenTheyAnswerAsTheDocumentSays() {
        assertEquals(0L, ExportReader.integer("0"));
        assertEquals(9_007_199_254_740_991L, ExportReader.integer("9007199254740991"));
        assertNull(ExportReader.integer("9007199254740992"));
        assertNull(ExportReader.integer("01"));
        assertNull(ExportReader.integer("-1"));
        assertNull(ExportReader.integer("1.0"));
        assertNull(ExportReader.integer("12345678901234567"));
        assertTrue(ExportReader.isId("a"));
        assertFalse(ExportReader.isId("a\n"));
        assertEquals(-1, ExportReader.colour("#ffffff\n"));
        assertEquals((255L << 24) | 0x0A0B0C, ExportReader.colour("#0a0b0c"));
        assertEquals((0x0DL << 24) | 0x0A0B0C, ExportReader.colour("#0a0b0c0d"));
    }

    // ---- the stop of a run --------------------------------------------------------------------------------------------

    @Test
    void givenARunAskedToStop_whenALargeExportIsRead_thenTheReadingStopsWithTheInterruption() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            out.append(i == 0 ? "" : ",").append("{\"id\":\"e").append(i).append("\",\"kind\":\"exempt\"}");
        }
        byte[] bytes = screenWith(out.toString()).getBytes(StandardCharsets.UTF_8);

        // the first reading looks, and so does the second: asked at the first look and at the second one
        assertThrows(InterruptedException.class, () -> ExportReader.read(bytes, () -> true));
        AtomicInteger looks = new AtomicInteger();
        List<Integer> seen = new ArrayList<>();
        assertThrows(InterruptedException.class, () -> ExportReader.read(bytes, () -> {
            seen.add(looks.incrementAndGet());
            return looks.get() > 2;
        }));
        assertTrue(seen.size() >= 3, seen.toString());
    }
}
