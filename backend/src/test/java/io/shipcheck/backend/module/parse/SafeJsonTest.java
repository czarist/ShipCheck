package io.shipcheck.backend.module.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.parse.SafeJson.Event;
import io.shipcheck.backend.module.parse.SafeJson.JsonException;
import io.shipcheck.backend.module.parse.SafeJson.Kind;
import io.shipcheck.backend.module.parse.SafeJson.Limits;
import io.shipcheck.backend.module.parse.SafeJson.Problem;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The strict JSON profile of docs/manifest.md 3.1 and 3.8, at the level of the events: what is read, what ends the read and
 * with which problem and line. The profile is the contract of every module that parses, so each rule has its own case.
 */
@Tag("unit")
class SafeJsonTest {

    private static final Limits LIMITS = new Limits(1024 * 1024, 6, 1024);

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static List<Event> events(String json) throws JsonException {
        return events(utf8(json), LIMITS);
    }

    private static List<Event> events(byte[] bytes, Limits limits) throws JsonException {
        List<Event> events = new ArrayList<>();
        try (SafeJson.Reader reader = SafeJson.open(bytes, limits)) {
            Event event;
            while ((event = reader.next()) != null) {
                events.add(event);
            }
        }
        return events;
    }

    private static JsonException refused(byte[] bytes, Limits limits) {
        return assertThrows(JsonException.class, () -> events(bytes, limits));
    }

    private static JsonException refused(String json) {
        return refused(utf8(json), LIMITS);
    }

    // ---- what is read -----------------------------------------------------------------------------

    @Test
    void givenADocumentWithEveryKindOfValue_whenRead_thenTheEventsCarryKindTextAndPointer() throws Exception {
        List<Event> events = events("{\"a\":[1,\"x\",true,false,null,{\"b/c~d\":2.50}],\"e\":{}}");

        assertEquals(
                List.of(
                        new Event(Kind.START_OBJECT, null, ""),
                        new Event(Kind.NAME, "a", "/a"),
                        new Event(Kind.START_ARRAY, null, "/a"),
                        new Event(Kind.NUMBER, "1", "/a/0"),
                        new Event(Kind.STRING, "x", "/a/1"),
                        new Event(Kind.TRUE, null, "/a/2"),
                        new Event(Kind.FALSE, null, "/a/3"),
                        new Event(Kind.NULL, null, "/a/4"),
                        new Event(Kind.START_OBJECT, null, "/a/5"),
                        new Event(Kind.NAME, "b/c~d", "/a/5/b~1c~0d"),
                        new Event(Kind.NUMBER, "2.50", "/a/5/b~1c~0d"),
                        new Event(Kind.END_OBJECT, null, "/a/5"),
                        new Event(Kind.END_ARRAY, null, "/a"),
                        new Event(Kind.NAME, "e", "/e"),
                        new Event(Kind.START_OBJECT, null, "/e"),
                        new Event(Kind.END_OBJECT, null, "/e"),
                        new Event(Kind.END_OBJECT, null, "")),
                events);
    }

    @Test
    void givenANumber_whenRead_thenItIsTheTextAsWrittenAndNothingIsConverted() throws Exception {
        String huge = "9".repeat(5000);

        assertEquals(huge, events("[" + huge + "]").get(1).text());
        assertEquals("007", events("[007]").get(1).text(), "a leading zero is the caller's to refuse, not a syntax error");
        assertEquals("-1e5", events("[-1e5]").get(1).text());
    }

    @Test
    void givenATopLevelScalar_whenRead_thenItIsOneEvent() throws Exception {
        assertEquals(List.of(new Event(Kind.STRING, "x", "")), events("\"x\""));
        assertEquals(List.of(new Event(Kind.NUMBER, "1", "")), events(" 1 "));
    }

    @Test
    void givenAnEscapedPairOfSurrogates_whenRead_thenItIsOneCodePointAndIsValid() throws Exception {
        assertEquals("\uD83D\uDE00", events("[\"\\ud83d\\ude00\"]").get(1).text());
    }

    @Test
    void givenAReaderThatFinished_whenAskedAgain_thenItStaysFinished() throws Exception {
        try (SafeJson.Reader reader = SafeJson.open(utf8("1"), LIMITS)) {
            assertEquals(Kind.NUMBER, reader.next().kind());
            assertNull(reader.next());
            assertNull(reader.next());
        }
    }

    // ---- bytes ------------------------------------------------------------------------------------

    @Test
    void givenAByteOrderMark_whenRead_thenOneIsSkippedAndTwoAreAnError() throws Exception {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        ByteArrayOutputStream one = new ByteArrayOutputStream();
        one.writeBytes(bom);
        one.writeBytes(utf8("{}"));
        ByteArrayOutputStream two = new ByteArrayOutputStream();
        two.writeBytes(bom);
        two.writeBytes(bom);
        two.writeBytes(utf8("{}"));

        assertEquals(2, events(one.toByteArray(), LIMITS).size());
        JsonException second = refused(two.toByteArray(), LIMITS);
        assertEquals(Problem.SYNTAX, second.problem(), "the second mark is not JSON");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "UTF-16 big endian mark, 'FE FF 00 7B 00 7D'",
        "UTF-16 little endian mark, 'FF FE 7B 00 7D 00'",
        "UTF-32 big endian mark, '00 00 FE FF 00 00 00 7B'",
        "UTF-32 little endian mark, 'FF FE 00 00 7B 00 00 00'",
        "UTF-16 without a mark (NUL bytes), '7B 00 7D 00'",
        "a NUL byte in a string, '5B 22 61 00 62 22 5D'",
        "an overlong sequence, '5B 22 C0 80 22 5D'",
        "a truncated sequence, '5B 22 E2 82 22 5D'",
        "a surrogate written as UTF-8, '5B 22 ED A0 80 22 5D'",
        "a byte that is not UTF-8, '5B 22 FF 22 5D'",
        "above U+10FFFF, '5B 22 F4 90 80 80 22 5D'"
    })
    void givenBytesThatAreNotUtf8_whenOpened_thenTheProblemIsEncoding(String name, String hex) {
        String[] parts = hex.split(" ");
        byte[] bytes = new byte[parts.length];
        for (int i = 0; i < parts.length; i++) {
            bytes[i] = (byte) Integer.parseInt(parts[i], 16);
        }

        assertEquals(Problem.ENCODING, refused(bytes, LIMITS).problem(), name);
    }

    @Test
    void givenALoneSurrogateWrittenAsAnEscape_whenRead_thenTheProblemIsEncodingForAStringAndForAName() {
        assertEquals(Problem.ENCODING, refused("[\"\\ud800\"]").problem());
        assertEquals(Problem.ENCODING, refused("[\"x\\udc00\"]").problem());
        assertEquals(Problem.ENCODING, refused("{\"\\ud800\":1}").problem());
    }

    @Test
    void givenADocumentLongerThanTheLimit_whenOpened_thenItIsTooLargeBeforeAnythingIsRead() {
        byte[] bytes = new byte[1025];

        assertEquals(Problem.TOO_LARGE, refused(bytes, new Limits(1024, 6, 1024)).problem());
    }

    @Test
    void givenADocumentExactlyAsLongAsTheLimit_whenRead_thenItIsRead() throws Exception {
        assertEquals(2, events(utf8("{}"), new Limits(2, 6, 1024)).size());
    }

    // ---- syntax -----------------------------------------------------------------------------------

    static Stream<Arguments> notStrictJson() {
        return Stream.of(
                Arguments.of("a comment", "{/*x*/}"),
                Arguments.of("a line comment", "{} // x"),
                Arguments.of("a trailing comma in an object", "{\"a\":1,}"),
                Arguments.of("a trailing comma in an array", "[1,]"),
                Arguments.of("single quotes", "{'a':1}"),
                Arguments.of("an unquoted name", "{a:1}"),
                Arguments.of("NaN", "[NaN]"),
                Arguments.of("Infinity", "[Infinity]"),
                Arguments.of("a plus sign", "[+1]"),
                Arguments.of("a leading dot", "[.5]"),
                Arguments.of("a hex number", "[0x10]"),
                Arguments.of("nothing at all", ""),
                Arguments.of("only white space", "  \n "),
                Arguments.of("two top-level values", "{} {}"),
                Arguments.of("a value after the top-level one", "[1] 2"),
                Arguments.of("an unclosed object", "{\"a\":1"),
                Arguments.of("an unclosed array", "[1,2"),
                Arguments.of("an unterminated string", "[\"abc"),
                Arguments.of("a bad escape", "[\"\\q\"]"),
                Arguments.of("a bad unicode escape", "[\"\\u12\"]"),
                Arguments.of("a missing colon", "{\"a\" 1}"),
                Arguments.of("a missing comma", "[1 2]"),
                Arguments.of("a bare word", "[nul]"),
                Arguments.of("an unquoted value", "[abc]"),
                Arguments.of("a byte order mark that is not at the start", "\uFEFF\uFEFF{}"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("notStrictJson")
    void givenInputThatIsNotStrictJson_whenRead_thenTheProblemIsSyntax(String what, String json) {
        assertEquals(Problem.SYNTAX, refused(json).problem(), what);
    }

    @Test
    void givenARawControlCharacterInAString_whenRead_thenTheProblemIsSyntax() {
        assertEquals(Problem.SYNTAX, refused("[\"a\tb\"]").problem());
        assertEquals(Problem.SYNTAX, refused("[\"a\nb\"]").problem());
    }

    @Test
    void givenASyntaxError_whenRead_thenTheLineIsOneBasedAndAnyTerminatorIsOne() {
        assertEquals(1, refused("{").line());
        assertEquals(3, refused("{\n  \"a\": 1,\n  oops\n}").line());
        assertEquals(3, refused("{\r\n  \"a\": 1,\r\n  oops\r\n}").line());
        assertEquals(3, refused("{\r  \"a\": 1,\r  oops\r}").line());
        assertEquals(1, refused("[1,\n").line(), "the error at the end is on the last line, not after the terminator");
        assertEquals(2, refused("[1,\n\n").line());
    }

    @Test
    void givenTheOffsetsOfADocument_whenTheLineIsCounted_thenTerminatorsAreCountedOnceAndTheEndIsTheLastLine() {
        assertEquals(1, SafeJson.lineOf("abc", 0));
        assertEquals(2, SafeJson.lineOf("a\nb", 2));
        assertEquals(2, SafeJson.lineOf("a\r\nb", 3));
        assertEquals(2, SafeJson.lineOf("a\rb", 2));
        assertEquals(1, SafeJson.lineOf("a\r\n", 3), "a terminator that ends the document does not start a line");
        assertEquals(1, SafeJson.lineOf("a\n", 100));
        assertEquals(1, SafeJson.lineOf("a\r", 2));
        assertEquals(1, SafeJson.lineOf("", 5));
        assertEquals(3, SafeJson.lineOf("a\n\nb", 99));
    }

    // ---- limits -----------------------------------------------------------------------------------

    @Test
    void givenNestingAboveTheLimit_whenRead_thenTheProblemIsTooDeepAndNothingDeeperIsRead() throws Exception {
        assertEquals(6, events("[[[[[[1]]]]]]").stream().filter(e -> e.kind() == Kind.START_ARRAY).count());
        assertEquals(Problem.TOO_DEEP, refused("[[[[[[[1]]]]]]]").problem());
        assertEquals(Problem.TOO_DEEP, refused("[".repeat(100_000)).problem(), "a document that only opens containers");
        assertEquals(Problem.TOO_DEEP, refused("{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{\"a\":{}}}}}}}").problem());
    }

    @Test
    void givenAStringOrANameAboveTheLimit_whenRead_thenTheProblemIsTooLongCountedInCodePoints() throws Exception {
        String within = "x".repeat(1024);
        String emoji = "\uD83D\uDE00".repeat(1024);

        assertEquals(within, events("[\"" + within + "\"]").get(1).text());
        assertEquals(emoji, events("[\"" + emoji + "\"]").get(1).text(), "1024 code points of two units each are within the limit");
        assertEquals(Problem.TOO_LONG, refused("[\"" + within + "x\"]").problem());
        assertEquals(Problem.TOO_LONG, refused("[\"" + emoji + "\uD83D\uDE00\"]").problem());
        assertEquals(Problem.TOO_LONG, refused("{\"" + within + "x\":1}").problem());
    }

    @Test
    void givenAStringThatIsTooLongAndHasAControlCharacter_whenRead_thenTheLengthIsTheProblem() {
        String text = "\\u0001" + "x".repeat(1100);

        assertEquals(Problem.TOO_LONG, refused("[\"" + text + "\"]").problem());
    }

    // ---- duplicate names --------------------------------------------------------------------------

    @Test
    void givenAnObjectWithTheSameNameTwice_whenRead_thenTheProblemIsDuplicateKeyAtTheSecondOccurrence() {
        JsonException top = refused("{\"a\":1,\"a\":2}");
        JsonException nested = refused("{\"files\":[{\"path\":\"x\"},{\"path\":\"y\",\"size\":1,\"size\":2}]}");
        JsonException spelledOtherwise = refused("{\"a\":1,\"\\u0061\":2}");
        JsonException slash = refused("{\"a/b\":1,\"a/b\":2}");

        assertEquals(Problem.DUPLICATE_KEY, top.problem());
        assertEquals("/a", top.pointer());
        assertEquals(Problem.DUPLICATE_KEY, nested.problem());
        assertEquals("/files/1/size", nested.pointer());
        assertEquals(Problem.DUPLICATE_KEY, spelledOtherwise.problem(), "an escape does not make a different name");
        assertEquals("/a~1b", slash.pointer());
    }

    @Test
    void givenTheSameNameInTwoObjects_whenRead_thenItIsNotADuplicate() throws Exception {
        assertEquals(10, events("[{\"a\":1},{\"a\":1}]").size());
        assertEquals(7, events("{\"a\":{\"a\":1}}").size());
    }

    @Test
    void givenADuplicateInsideAnExtensionMember_whenRead_thenItIsStillADuplicate() {
        assertEquals(Problem.DUPLICATE_KEY, refused("{\"x-notes\":{\"k\":1,\"k\":2}}").problem());
    }

    @Test
    void givenAMemberNameLongerThanTheParsersOwnLimit_whenRead_thenItIsTooLongNotASyntaxError() {
        Limits limits = new Limits(1024 * 1024, 6, 1024);

        assertEquals(Problem.TOO_LONG, refused(utf8("{\"" + "n".repeat(60_000) + "\":1}"), limits).problem());
        assertEquals(Problem.TOO_LONG, refused(utf8("{\"" + "n".repeat(600_000) + "\":1}"), limits).problem());
        assertEquals(Problem.TOO_LONG, refused(utf8("[\"" + "s".repeat(600_000) + "\"]"), limits).problem());
    }

    // ---- the names of an object are tracked compactly -----------------------------------------------

    @Test
    void givenManyNamesInOneObject_whenRead_thenEveryRepeatIsFoundAfterTheTableGrew() throws Exception {
        StringBuilder json = new StringBuilder("{");
        for (int i = 0; i < 5000; i++) {
            json.append(i == 0 ? "" : ",").append("\"n").append(i).append("\":0");
        }
        String valid = json + "}";
        assertEquals(5000 * 2 + 2, events(utf8(valid), new Limits(1024 * 1024, 6, 1024)).size());

        // each name that was added at some size of the table is found again once the table is bigger
        for (int repeated : new int[] {0, 1, 7, 8, 9, 16, 31, 32, 33, 1000, 4999}) {
            String text = valid.substring(0, valid.length() - 1) + ",\"n" + repeated + "\":1}";
            JsonException error = refused(utf8(text), new Limits(1024 * 1024, 6, 1024));
            assertEquals(Problem.DUPLICATE_KEY, error.problem(), "n" + repeated);
            assertEquals("/n" + repeated, error.pointer());
        }
    }

    @Test
    void givenNamesThatCollideOrDifferOnlyInLength_whenRead_thenOnlyEqualNamesAreDuplicates() throws Exception {
        // "Aa" and "BB" have the same String hash code; the empty name, a long name and a name with a supplementary character are names
        assertEquals("Aa".hashCode(), "BB".hashCode());
        assertEquals(1 + 2 * 7 + 1, events("{\"Aa\":0,\"BB\":0,\"\":0,\"A\":0,\"AA\":0,\"\uD83D\uDE00\":0,\"\\u00e9\":0}").size());

        assertEquals(Problem.DUPLICATE_KEY, refused("{\"Aa\":0,\"BB\":0,\"Aa\":0}").problem());
        assertEquals(Problem.DUPLICATE_KEY, refused("{\"\":0,\"x\":0,\"\":0}").problem());
        assertEquals(Problem.DUPLICATE_KEY, refused("{\"\uD83D\uDE00\":0,\"\uD83D\uDE00\":0}").problem());
        assertEquals(Problem.DUPLICATE_KEY, refused("{\"\\u00e9\":0,\"\u00e9\":0}").problem());
    }

    @Test
    void givenSixteenThousandNamesWithOneStringHashCode_whenRead_thenTheTableIsNotSlowedDown() throws Exception {
        // every combination of seven "Aa" / "BB" blocks has the same String.hashCode: a table keyed by it would be one long chain
        int blocks = 14;
        List<String> names = new ArrayList<>();
        for (int bits = 0; bits < (1 << blocks); bits++) {
            StringBuilder name = new StringBuilder();
            for (int block = 0; block < blocks; block++) {
                name.append((bits >> block & 1) == 0 ? "Aa" : "BB");
            }
            names.add(name.toString());
        }
        assertEquals(1, names.stream().mapToInt(String::hashCode).distinct().count());
        StringBuilder json = new StringBuilder("{");
        for (String name : names) {
            json.append(json.length() == 1 ? "" : ",").append('"').append(name).append("\":0");
        }
        String valid = json + "}";
        Limits limits = new Limits(1024 * 1024, 6, 1024);

        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(10), () -> {
            assertEquals(names.size() * 2 + 2, events(utf8(valid), limits).size());
            JsonException error = refused(utf8(valid.substring(0, valid.length() - 1) + ",\"" + names.get(9000) + "\":1}"), limits);
            assertEquals(Problem.DUPLICATE_KEY, error.problem());
        });
    }

    @Test
    void givenNamesInSeparateObjects_whenRead_thenTheSameNameIsNotADuplicate() throws Exception {
        List<Event> events = events("{\"a\":0,\"b\":{\"a\":0},\"c\":[{\"a\":0},{\"a\":0}]}");

        assertEquals(4, events.stream().filter(e -> e.kind() == Kind.NAME && e.text().equals("a")).count());
    }

    // ---- the first problem ends the read ----------------------------------------------------------

    @Test
    void givenAProblemAfterGoodEvents_whenRead_thenTheGoodEventsCameFirstAndThenTheOneProblem() throws Exception {
        try (SafeJson.Reader reader = SafeJson.open(utf8("[1,2,oops]"), LIMITS)) {
            assertEquals(Kind.START_ARRAY, reader.next().kind());
            assertEquals("1", reader.next().text());
            assertEquals("2", reader.next().text());
            assertEquals(Problem.SYNTAX, assertThrows(JsonException.class, reader::next).problem());
        }
    }
}
