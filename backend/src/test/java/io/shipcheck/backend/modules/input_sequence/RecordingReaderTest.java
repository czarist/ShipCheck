package io.shipcheck.backend.modules.input_sequence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.modules.input_sequence.Recording.DeviceKind;
import io.shipcheck.backend.modules.input_sequence.RecordingReader.Problem;
import io.shipcheck.backend.modules.input_sequence.RecordingReader.Result;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The reader of docs/input-sequence.md, section 3: the strict JSON profile, the structure, the rows and their limits.
 * {@code H} and {@code D} are the fragments of section 8.6.
 */
@Tag("unit")
class RecordingReaderTest {

    private static final String H = "\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1";
    private static final String D = "\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\",\"controls\":"
            + "[{\"name\":\"left_x\",\"type\":\"axis\"},{\"name\":\"a\",\"type\":\"button\"}]}]";

    private static Result read(String document) {
        return RecordingReader.read(document.getBytes(StandardCharsets.UTF_8));
    }

    /** The findings as {@code problem@pointer}, in the order the reader produced them. */
    private static List<String> found(Result result) {
        List<String> found = new ArrayList<>();
        for (Problem problem : result.problems()) {
            found.add(problem.problem().wire() + "@" + problem.pointer());
        }
        return found;
    }

    private static List<String> found(String document) {
        return found(read(document));
    }

    // ---- the valid recording ----------------------------------------------------------------------

    @Test
    void givenTheSmallestUsefulRecording_whenRead_thenItIsValidAndTheRowsAreConverted() {
        Result result = read("{ \"format\": \"shipcheck.input-sequence\", \"formatVersion\": 1,\n"
                + "  \"devices\": [ { \"id\": \"kb\", \"kind\": \"keyboard\", \"controls\": [ { \"name\": \"space\", \"type\": \"button\" } ] } ],\n"
                + "  \"events\":  [ [1000000,0,0,0], [1500000,0,0,1], [1700000,0,0,0] ],\n"
                + "  \"applied\": [ [1000000,0,0,0], [1532000,0,0,1], [1732000,0,0,0] ] }\n");

        assertTrue(result.valid(), found(result).toString());
        assertEquals(3, result.recording().events().size);
        assertEquals(3, result.recording().applied().size);
        assertEquals(1_500_000L, result.recording().events().time[1]);
        assertEquals(1_000_000, result.recording().events().value[1]);
        assertEquals(DeviceKind.KEYBOARD, result.recording().devices().get(0).kind());
        assertNull(result.recording().name());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "1", "-1", "0.5", "-0.5", "0.123456", "0.000001", "1.0", "1.000000", "-0", "0.100000"})
    void givenAnAxisValue_whenItIsADecimalOfAtMostSixDigits_thenItIsAccepted(String value) {
        assertTrue(read(withEvent("[1,0,0," + value + "]")).valid(), value);
    }

    @Test
    void givenDecimals_whenConverted_thenTheyAreExactMillionths() {
        Result result = read(withEvent("[1,0,0,0.123456],[2,0,0,0.000001],[3,0,0,1],[4,0,0,-0.8],[5,0,0,-0],[6,0,0,1.000000]"));

        assertTrue(result.valid(), found(result).toString());
        int[] expected = {123_456, 1, 1_000_000, -800_000, 0, 1_000_000};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], result.recording().events().value[i], "row " + i);
        }
    }

    @Test
    void givenTheDecimalReader_whenGivenTheGrammar_thenItConvertsOrRefuses() {
        assertEquals(123_456, RecordingReader.decimal("0.123456"));
        assertEquals(-1_000_000, RecordingReader.decimal("-1"));
        assertEquals(0, RecordingReader.decimal("-0"));
        assertNull(RecordingReader.decimal("0.1234567"));
        assertNull(RecordingReader.decimal("01"));
        assertNull(RecordingReader.decimal("+1"));
        assertNull(RecordingReader.decimal("1e-1"));
        assertNull(RecordingReader.decimal("1."));
        assertNull(RecordingReader.decimal(".5"));
        assertNull(RecordingReader.decimal(""));
        assertNull(RecordingReader.decimal("1.5"), "above 1 is out of the range of a value");
        assertEquals(RecordingReader.integer("9007199254740991"), 9_007_199_254_740_991L);
        assertNull(RecordingReader.integer("9007199254740992"));
        assertNull(RecordingReader.integer("-1"));
        assertNull(RecordingReader.integer("01"));
        assertNull(RecordingReader.integer("1.0"));
        assertNull(RecordingReader.integer("12345678901234567"));
    }

    private static String withEvent(String rows) {
        return "{" + H + "," + D + ",\"events\":[" + rows + "]}";
    }

    @Test
    void givenLabelsAndExtensionMembers_whenRead_thenTheLabelsAreKeptAndTheExtensionsIgnoredAtEveryLevel() {
        Result result = read("{" + H + ",\"x-note\":{\"deep\":[1,2,{\"a\":null}]},"
                + "\"recording\":{\"name\":\"Racer\",\"profile\":\"p\",\"x-tool\":\"t\"},"
                + "\"devices\":[{\"id\":\"pad\",\"x-a\":1,\"kind\":\"gamepad\",\"controls\":"
                + "[{\"name\":\"a\",\"type\":\"button\",\"x-b\":true}]}],\"events\":[],\"applied\":[]}");

        assertTrue(result.valid(), found(result).toString());
        assertEquals("Racer", result.recording().name());
        assertEquals("p", result.recording().profile());
    }

    @Test
    void givenAnEmptyRecording_whenRead_thenItIsValidWithNoRow() {
        Result result = read("{" + H + "," + D + ",\"events\":[]}");

        assertTrue(result.valid());
        assertEquals(0, result.recording().events().size);
        assertEquals(0, result.recording().applied().size);
    }

    @Test
    void givenOneLeadingByteOrderMark_whenRead_thenItIsSkipped() {
        byte[] json = ("{" + H + "," + D + ",\"events\":[]}").getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[json.length + 3];
        bytes[0] = (byte) 0xEF;
        bytes[1] = (byte) 0xBB;
        bytes[2] = (byte) 0xBF;
        System.arraycopy(json, 0, bytes, 3, json.length);

        assertTrue(RecordingReader.read(bytes).valid());
    }

    // ---- the table of docs/input-sequence.md 8.6 --------------------------------------------------

    static Stream<Arguments> theInvalidRecordingsOfTheDocument() {
        return Stream.of(
                Arguments.of("{ \"format\": ", List.of("syntax@")),
                Arguments.of("", List.of("syntax@")),
                Arguments.of("   \n  ", List.of("syntax@")),
                Arguments.of("[]", List.of("wrong_type@")),
                Arguments.of("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":2,\"events\":[[true]]}", List.of("unsupported_version@/formatVersion")),
                Arguments.of("{\"format\":\"other\",\"formatVersion\":1}", List.of("invalid_value@/format")),
                Arguments.of("{" + H + ",\"events\":[]}", List.of("missing_member@/devices")),
                Arguments.of("{" + H + "," + D + ",\"events\":[[200,0,0,0],[100,0,0,0.5]]}", List.of("time_order@/events/1/0")),
                Arguments.of("{" + H + "," + D + ",\"events\":[[1,5,0,0],[2,0,9,0]]}", List.of("invalid_reference@/events/0/1", "invalid_reference@/events/1/2")),
                Arguments.of(
                        "{" + H + "," + D + ",\"events\":[[1,0,0,1.5],[2,0,0,1e-1],[3,0,0,0.1234567],[4,0,1,0.5],[5,0,0,\"x\"]]}",
                        List.of(
                                "invalid_value@/events/0/3",
                                "invalid_value@/events/1/3",
                                "invalid_value@/events/2/3",
                                "invalid_value@/events/3/3",
                                "wrong_type@/events/4/3")),
                Arguments.of("{" + H + "," + D + ",\"events\":[[1,0,0],5]}", List.of("invalid_value@/events/0", "wrong_type@/events/1")),
                Arguments.of(
                        "{" + H + "," + D + ",\"events\":[[1,0,0,0]],\"applied\":[[2,0,0,0],[1,0,0,0]]}",
                        List.of("time_order@/applied/1/0")),
                Arguments.of(
                        "{" + H + ",\"devices\":[{\"id\":\"kb\",\"kind\":\"keyboard\",\"controls\":[{\"name\":\"w\",\"type\":\"axis\"}]}],\"events\":[]}",
                        List.of("invalid_value@/devices/0/controls/0/type")),
                Arguments.of(
                        "{" + H + ",\"devices\":[{\"id\":\"p\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"a\",\"type\":\"button\"},{\"name\":\"a\",\"type\":\"button\"}]}],\"events\":[]}",
                        List.of("duplicate_name@/devices/0/controls/1/name")),
                Arguments.of(
                        "{" + H + ",\"devices\":[{\"id\":\"p\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"x\",\"type\":\"axis\",\"stick\":\"left\"}]}],\"events\":[]}",
                        List.of("invalid_value@/devices/0/controls/0/stick")),
                Arguments.of(
                        "{" + H + ",\"recording\":{\"name\":\"a\"},\"recording\":{\"name\":\"b\"}," + D + ",\"events\":[]}",
                        List.of("duplicate_key@/recording")),
                Arguments.of("{" + H + ",\"deadZone\":1," + D + ",\"events\":[]}", List.of("unknown_member@/deadZone")),
                Arguments.of("{" + H + ",\"recording\":{\"name\":\"\\ud800\"}," + D + ",\"events\":[]}", List.of("encoding@")),
                Arguments.of("{" + H + ",\"x-a\":[[[[[[1]]]]]]}", List.of("too_deep@")),
                Arguments.of(
                        "{" + H + "," + D + ",\"events\":[[" + "1".repeat(5000) + ",0,0,0]]}",
                        List.of("invalid_value@/events/0/0")));
    }

    @ParameterizedTest
    @MethodSource("theInvalidRecordingsOfTheDocument")
    void givenAnInvalidRecordingOfTheDocument_whenRead_thenTheFindingsAreTheOnesOfTheTable(String document, List<String> expected) {
        Result result = read(document);

        assertEquals(expected, found(result), document.length() > 200 ? "a long document" : document);
        assertTrue(!result.valid());
        assertNull(result.recording());
    }

    @Test
    void givenAFileThatStartsWithAUtf16ByteOrderMark_whenRead_thenItIsAnEncodingProblem() {
        assertEquals(List.of("encoding@"), found(RecordingReader.read(new byte[] {(byte) 0xFF, (byte) 0xFE, '{', 0, '}', 0})));
        assertEquals(List.of("encoding@"), found(RecordingReader.read(new byte[] {(byte) 0xFE, (byte) 0xFF, 0, '{', 0, '}'})));
    }

    @Test
    void givenInvalidUtf8AndANulByte_whenRead_thenTheyAreEncodingProblems() {
        assertEquals(List.of("encoding@"), found(RecordingReader.read(new byte[] {'{', (byte) 0xC3, 0x28, '}'})));
        assertEquals(List.of("encoding@"), found(RecordingReader.read(new byte[] {'{', 0, '}'})));
    }

    @Test
    void givenTwentyFiveRowsThatAreNotArrays_whenRead_thenTwentyProblemsAreReportedAndTheMarkerEndsTheRead() {
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < 25; i++) {
            rows.append(i == 0 ? "" : ",").append("[\"a\",0,0,0]");
        }
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            expected.add("wrong_type@/events/" + i + "/0");
        }
        expected.add("more_problems@");

        assertEquals(expected, found(withEvent(rows.toString())));
    }

    @Test
    void givenExactlyTwentyProblems_whenRead_thenThereIsNoMarker() {
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            rows.append(i == 0 ? "" : ",").append("[\"a\",0,0,0]");
        }

        List<String> found = found(withEvent(rows.toString()));

        assertEquals(20, found.size());
        assertTrue(found.stream().noneMatch(problem -> problem.startsWith("more_problems")), found.toString());
    }

    // ---- limits at the edge and one over ----------------------------------------------------------

    @Test
    void givenTheSizeLimit_whenTheFileIsExactlyAtItAndOneOver_thenOnlyTheSecondIsTooLarge() {
        byte[] json = ("{" + H + "," + D + ",\"events\":[]}").getBytes(StandardCharsets.UTF_8);
        byte[] atLimit = new byte[RecordingReader.MAX_BYTES];
        Arrays.fill(atLimit, (byte) ' ');
        System.arraycopy(json, 0, atLimit, 0, json.length);

        assertTrue(RecordingReader.read(atLimit).valid());
        assertEquals(List.of("too_large@"), found(RecordingReader.read(new byte[RecordingReader.MAX_BYTES + 1])));
    }

    @Test
    void givenTheDepthLimit_whenSixAndSevenLevelsAreRead_thenOnlySevenIsTooDeep() {
        assertTrue(read("{" + H + "," + D + ",\"events\":[],\"x-a\":[[[[[1]]]]]}").valid());
        assertEquals(List.of("too_deep@"), found("{" + H + "," + D + ",\"events\":[],\"x-a\":[[[[[[1]]]]]]}"));
    }

    @Test
    void givenAStringOf1024AndOf1025CodePoints_whenRead_thenOnlyTheSecondIsTooLong() {
        assertTrue(read("{" + H + "," + D + ",\"events\":[],\"x-s\":\"" + "é".repeat(1000) + "\"}").valid());
        assertEquals(
                List.of("too_long@"),
                found("{" + H + "," + D + ",\"events\":[],\"x-s\":\"" + "a".repeat(1025) + "\"}"));
        assertEquals(
                List.of("too_long@"),
                found("{" + H + "," + D + ",\"events\":[],\"" + "n".repeat(1025) + "\":1}"));
    }

    @Test
    void givenALongExtensionNumber_whenRead_thenItIsTooLong() {
        assertEquals(
                List.of("too_long@"),
                found("{" + H + "," + D + ",\"events\":[],\"x-n\":" + "1".repeat(1001) + "}"));
    }

    @Test
    void givenALabelOf120And121CodePoints_whenRead_thenOnlyTheSecondIsInvalid() {
        assertTrue(read("{" + H + ",\"recording\":{\"name\":\"" + "a".repeat(120) + "\"}," + D + ",\"events\":[]}").valid());
        assertEquals(
                List.of("invalid_value@/recording/name"),
                found("{" + H + ",\"recording\":{\"name\":\"" + "a".repeat(121) + "\"}," + D + ",\"events\":[]}"));
        assertEquals(
                List.of("invalid_value@/recording/profile"),
                found("{" + H + ",\"recording\":{\"profile\":\"\"}," + D + ",\"events\":[]}"));
    }

    @Test
    void givenTheDeviceAndControlLimits_whenTheyAreExceeded_thenTheArrayIsTooManyItems() {
        assertTrue(read("{" + H + "," + devices(8, 1) + ",\"events\":[]}").valid());
        assertEquals(List.of("too_many_items@/devices"), found("{" + H + "," + devices(9, 1) + ",\"events\":[]}"));
        assertTrue(read("{" + H + "," + devices(1, 64) + ",\"events\":[]}").valid());
        assertEquals(
                List.of("too_many_items@/devices/0/controls"), found("{" + H + "," + devices(1, 65) + ",\"events\":[]}"));
    }

    private static String devices(int devices, int controls) {
        StringBuilder text = new StringBuilder("\"devices\":[");
        for (int d = 0; d < devices; d++) {
            text.append(d == 0 ? "" : ",").append("{\"id\":\"d").append(d).append("\",\"kind\":\"gamepad\",\"controls\":[");
            for (int c = 0; c < controls; c++) {
                text.append(c == 0 ? "" : ",").append("{\"name\":\"c").append(c).append("\",\"type\":\"button\"}");
            }
            text.append("]}");
        }
        return text.append(']').toString();
    }

    @Test
    void givenTheEmptyDeviceAndControlLists_whenRead_thenTheyAreInvalidValues() {
        assertEquals(List.of("invalid_value@/devices"), found("{" + H + ",\"devices\":[],\"events\":[]}"));
        assertEquals(
                List.of("invalid_value@/devices/0/controls"),
                found("{" + H + ",\"devices\":[{\"id\":\"a\",\"kind\":\"gamepad\",\"controls\":[]}],\"events\":[]}"));
    }

    @Test
    void givenTheRowCap_whenTheRowsAreAtItAndOneOver_thenOnlyTheSecondIsTooManyItems() {
        assertTrue(read(manyRows(RecordingReader.MAX_ROWS, 0)).valid());
        assertEquals(List.of("too_many_items@/events"), found(manyRows(RecordingReader.MAX_ROWS + 1, 0)));
    }

    @Test
    void givenTheRowCapCountedOverBothArrays_whenTheSecondArrayPassesIt_thenThePointerIsThatArray() {
        assertEquals(List.of("too_many_items@/applied"), found(manyRows(RecordingReader.MAX_ROWS - 1, 2)));
        assertTrue(read(manyRows(RecordingReader.MAX_ROWS - 2, 2)).valid());
    }

    private static String manyRows(int events, int applied) {
        StringBuilder text = new StringBuilder("{" + H + "," + D + ",\"events\":[");
        for (int i = 0; i < events; i++) {
            text.append(i == 0 ? "" : ",").append("[0,0,0,0]");
        }
        text.append("],\"applied\":[");
        for (int i = 0; i < applied; i++) {
            text.append(i == 0 ? "" : ",").append("[0,0,0,0]");
        }
        return text.append("]}").toString();
    }

    @Test
    void givenAVersionTwoFileWithTooManyRows_whenRead_thenTheVersionIsTheOnlyFinding() {
        StringBuilder text = new StringBuilder("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":2,\"events\":[");
        for (int i = 0; i < RecordingReader.MAX_ROWS + 1; i++) {
            text.append(i == 0 ? "" : ",").append("[0,0,0,0]");
        }
        text.append("]}");

        assertEquals(List.of("unsupported_version@/formatVersion"), found(text.toString()));
    }

    // ---- the JSON profile --------------------------------------------------------------------------

    @Test
    void givenSyntaxErrors_whenReadWithEachLineEnding_thenTheLineIsOneBased() {
        assertEquals(2, read("{\n\"format\": x").problems().get(0).line());
        assertEquals(2, read("{\r\n\"format\": x").problems().get(0).line());
        assertEquals(2, read("{\r\"format\": x").problems().get(0).line());
        assertEquals(3, read("{\n\r\n  x").problems().get(0).line());
        assertEquals(1, read("").problems().get(0).line());
        assertEquals(1, read("{ \"format\": ").problems().get(0).line());
    }

    @Test
    void givenTheProblemsThatHaveNoLine_whenRead_thenTheLineIsZero() {
        assertEquals(0, read("[]").problems().get(0).line());
        assertEquals(0, read("{" + H + ",\"deadZone\":1," + D + ",\"events\":[]}").problems().get(0).line());
    }

    @Test
    void givenTrailingCommasCommentsAndSingleQuotes_whenRead_thenTheyAreSyntaxErrors() {
        assertEquals(List.of("syntax@"), found("{" + H + ",}"));
        assertEquals(List.of("syntax@"), found("{" + H + "} // note"));
        assertEquals(List.of("syntax@"), found("{'format':1}"));
        assertEquals(List.of("syntax@"), found("{" + H + "} {}"));
    }

    @Test
    void givenDuplicateNamesAtEveryLevel_whenRead_thenTheSecondIsTheDuplicate() {
        assertEquals(List.of("duplicate_key@/devices"), found("{" + H + "," + D + "," + D + ",\"events\":[]}"));
        assertEquals(
                List.of("duplicate_key@/devices/0/id"),
                found("{" + H + ",\"devices\":[{\"id\":\"a\",\"id\":\"b\",\"kind\":\"gamepad\",\"controls\":[]}],\"events\":[]}"));
        assertEquals(List.of("duplicate_key@/x-a/b"), found("{" + H + "," + D + ",\"events\":[],\"x-a\":{\"b\":1,\"b\":2}}"));
    }

    @Test
    void givenANameThatIsDuplicatedAfterUnescaping_whenRead_thenItIsADuplicate() {
        assertEquals(List.of("duplicate_key@/events"), found("{" + H + "," + D + ",\"events\":[],\"ev\\u0065nts\":[]}"));
    }

    @Test
    void givenAnEscapedLoneSurrogateAndAControlCharacter_whenRead_thenTheyAreRefused() {
        assertEquals(List.of("encoding@"), found("{" + H + "," + D + ",\"events\":[],\"x-a\":\"\\udc00\"}"));
        assertEquals(List.of("syntax@"), found("{" + H + "," + D + ",\"events\":[],\"x-a\":\"a\tb\"}"));
        assertEquals(
                List.of("invalid_value@/recording/name"),
                found("{" + H + ",\"recording\":{\"name\":\"a\\u0001b\"}," + D + ",\"events\":[]}"));
    }

    @Test
    void givenAnEscapedPairOfSurrogates_whenRead_thenItIsOneCodePoint() {
        assertTrue(read("{" + H + ",\"recording\":{\"name\":\"\\ud83c\\udfae\"}," + D + ",\"events\":[]}").valid());
    }

    // ---- format and version first ------------------------------------------------------------------

    @Test
    void givenAWrongFormatOrVersion_whenRead_thenItIsTheOnlyFindingWhateverElseIsWrong() {
        assertEquals(
                List.of("missing_member@/format"),
                found("{\"formatVersion\":1,\"nonsense\":1,\"events\":5}"));
        assertEquals(
                List.of("missing_member@/formatVersion"), found("{\"format\":\"shipcheck.input-sequence\",\"events\":5}"));
        assertEquals(
                List.of("wrong_type@/format"), found("{\"format\":1,\"formatVersion\":1}"));
        assertEquals(
                List.of("wrong_type@/formatVersion"), found("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":\"1\"}"));
        assertEquals(
                List.of("invalid_value@/formatVersion"), found("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1.5}"));
        assertEquals(
                List.of("unsupported_version@/formatVersion"),
                found("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":0}"));
    }

    // ---- the structure ------------------------------------------------------------------------------

    @Test
    void givenStructureProblemsAndRowProblems_whenRead_thenTheStructureComesFirstInDocumentOrder() {
        List<String> found = found("{" + H + ",\"events\":[[1,9,0,0]],\"extra\":1,\"devices\":[{\"id\":\"A\",\"kind\":\"gamepad\",\"controls\":"
                + "[{\"name\":\"a\",\"type\":\"button\"}]}]}");

        assertEquals(List.of("unknown_member@/extra", "invalid_value@/devices/0/id", "invalid_reference@/events/0/1"), found);
    }

    @Test
    void givenRowsBeforeTheDevices_whenRead_thenTheyAreStillChecked() {
        assertEquals(
                List.of("invalid_reference@/events/0/2"),
                found("{" + H + ",\"events\":[[1,0,2,0]]," + D + "}"));
    }

    @Test
    void givenBadDeviceMembers_whenRead_thenEachHasItsPointer() {
        assertEquals(
                List.of(
                        "invalid_value@/devices/0/id",
                        "invalid_value@/devices/0/kind",
                        "unknown_member@/devices/0/color",
                        "wrong_type@/devices/0/controls/0"),
                found("{" + H + ",\"devices\":[{\"id\":\"1x\",\"kind\":\"pedal\",\"color\":1,\"controls\":[5]}],\"events\":[]}"));
        assertEquals(
                List.of("missing_member@/devices/0/id", "missing_member@/devices/0/kind", "missing_member@/devices/0/controls"),
                found("{" + H + ",\"devices\":[{}],\"events\":[]}"));
        assertEquals(List.of("wrong_type@/devices/0"), found("{" + H + ",\"devices\":[1],\"events\":[]}"));
        assertEquals(List.of("wrong_type@/devices"), found("{" + H + ",\"devices\":{},\"events\":[]}"));
        assertEquals(
                List.of("missing_member@/devices/0/controls/0/name", "missing_member@/devices/0/controls/0/type"),
                found("{" + H + ",\"devices\":[{\"id\":\"a\",\"kind\":\"gamepad\",\"controls\":[{}]}],\"events\":[]}"));
    }

    @Test
    void givenTwoDevicesWithTheSameId_whenRead_thenTheSecondIsADuplicateName() {
        assertEquals(
                List.of("duplicate_name@/devices/1/id"),
                found("{" + H + ",\"devices\":[{\"id\":\"a\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"b\",\"type\":\"button\"}]},"
                        + "{\"id\":\"a\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"b\",\"type\":\"button\"}]}],\"events\":[]}"));
    }

    @Test
    void givenControlTypesPerKind_whenRead_thenTheKindsAllowWhatTheDocumentSays() {
        String keyboardTrigger = "{" + H + ",\"devices\":[{\"id\":\"k\",\"kind\":\"keyboard\",\"controls\":[{\"name\":\"w\",\"type\":\"trigger\"}]}],\"events\":[]}";
        String mouse = "{" + H + ",\"devices\":[{\"id\":\"m\",\"kind\":\"mouse\",\"controls\":[{\"name\":\"x\",\"type\":\"axis\"},{\"name\":\"b\",\"type\":\"button\"}]}],\"events\":[]}";
        String mouseTrigger = "{" + H + ",\"devices\":[{\"id\":\"m\",\"kind\":\"mouse\",\"controls\":[{\"name\":\"x\",\"type\":\"trigger\"}]}],\"events\":[]}";

        assertEquals(List.of("invalid_value@/devices/0/controls/0/type"), found(keyboardTrigger));
        assertTrue(read(mouse).valid());
        assertEquals(List.of("invalid_value@/devices/0/controls/0/type"), found(mouseTrigger));
    }

    @Test
    void givenSticks_whenTwoControlsShareALabel_thenTheyFormAStickAndOtherCountsAreInvalid() {
        String two = "{" + H + ",\"devices\":[{\"id\":\"p\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"x\",\"type\":\"axis\",\"stick\":\"left\"},"
                + "{\"name\":\"y\",\"type\":\"axis\",\"stick\":\"left\"}]}],\"events\":[]}";
        String three = "{" + H + ",\"devices\":[{\"id\":\"p\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"x\",\"type\":\"axis\",\"stick\":\"left\"},"
                + "{\"name\":\"y\",\"type\":\"axis\",\"stick\":\"left\"},{\"name\":\"z\",\"type\":\"axis\",\"stick\":\"left\"}]}],\"events\":[]}";
        String onButton = "{" + H + ",\"devices\":[{\"id\":\"p\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"b\",\"type\":\"button\",\"stick\":\"left\"}]}],\"events\":[]}";
        String badLabel = "{" + H + ",\"devices\":[{\"id\":\"p\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"x\",\"type\":\"axis\",\"stick\":\"Left\"}]}],\"events\":[]}";

        assertTrue(read(two).valid(), found(two).toString());
        assertEquals(List.of("invalid_value@/devices/0/controls/2/stick"), found(three));
        assertEquals(List.of("invalid_value@/devices/0/controls/0/stick"), found(onButton));
        assertEquals(List.of("invalid_value@/devices/0/controls/0/stick"), found(badLabel));
    }

    // ---- the rows ------------------------------------------------------------------------------------

    @Test
    void givenValuesOutsideTheRangeOfTheirType_whenRead_thenTheyAreInvalidValues() {
        String triggerAndButton = "{" + H + ",\"devices\":[{\"id\":\"p\",\"kind\":\"gamepad\",\"controls\":"
                + "[{\"name\":\"t\",\"type\":\"trigger\"},{\"name\":\"b\",\"type\":\"button\"}]}],\"events\":[%s]}";

        assertTrue(read(String.format(triggerAndButton, "[1,0,0,0.5],[2,0,0,1],[3,0,1,0],[4,0,1,1]")).valid());
        assertEquals(List.of("invalid_value@/events/0/3"), found(String.format(triggerAndButton, "[1,0,0,-0.5]")));
        assertEquals(List.of("invalid_value@/events/0/3"), found(String.format(triggerAndButton, "[1,0,1,1.0]")));
        assertEquals(List.of("invalid_value@/events/0/3"), found(String.format(triggerAndButton, "[1,0,1,0.0]")));
    }

    @Test
    void givenNumbersThatBreakTheGrammar_whenRead_thenTheyAreInvalidValuesAtTheirItem() {
        for (String time : List.of("-1", "1.5", "1e3", "9007199254740992", "12345678901234567")) {
            assertEquals(
                    List.of("invalid_value@/events/0/0"),
                    found(withEvent("[" + time + ",0,0,0]")),
                    "time " + time);
        }
        for (String value : List.of("1e0", "0.1234567", "-1.5", "2", "1E-1")) {
            assertEquals(
                    List.of("invalid_value@/events/0/3"),
                    found(withEvent("[1,0,0," + value + "]")),
                    "value " + value);
        }
        assertEquals(List.of("invalid_value@/events/0/1"), found(withEvent("[1,-1,0,0]")));
    }

    @Test
    void givenNumbersThatAreNotJson_whenRead_thenTheyAreSyntaxErrors() {
        for (String number : List.of("+1", ".5", "1.", "0x10", "NaN", "-")) {
            assertEquals(List.of("syntax@"), found(withEvent("[1,0,0," + number + "]")), number);
        }
    }

    @Test
    void givenALeadingZero_whenRead_thenTheGrammarOfTheProfileRefusesIt() {
        assertEquals(List.of("invalid_value@/events/0/3"), found(withEvent("[1,0,0,01]")));
        assertEquals(List.of("invalid_value@/events/0/0"), found(withEvent("[01,0,0,0]")));
        assertEquals(List.of("invalid_value@/events/0/3"), found(withEvent("[1,0,0,00.5]")));
    }

    @Test
    void givenItemsThatAreNotNumbers_whenRead_thenTheyAreWrongTypesAtTheItem() {
        for (String item : List.of("\"1\"", "null", "true", "[]", "{}")) {
            assertEquals(
                    List.of("wrong_type@/events/0/2"),
                    found(withEvent("[1,0," + item + ",0]")),
                    "item " + item);
        }
    }

    @Test
    void givenRowsOfAnotherLength_whenRead_thenTheRowIsAnInvalidValue() {
        assertEquals(List.of("invalid_value@/events/0"), found(withEvent("[]")));
        assertEquals(List.of("invalid_value@/events/0"), found(withEvent("[1,0,0,0,0]")));
        assertEquals(List.of("wrong_type@/events/0"), found(withEvent("{}")));
        assertEquals(List.of("wrong_type@/events"), found("{" + H + "," + D + ",\"events\":{}}"));
        assertEquals(List.of("wrong_type@/applied"), found("{" + H + "," + D + ",\"events\":[],\"applied\":5}"));
        assertEquals(List.of("missing_member@/events"), found("{" + H + "," + D + "}"));
    }

    @Test
    void givenEqualTimes_whenRead_thenTheyAreLegalAndKeepTheirOrder() {
        Result result = read(withEvent("[5,0,0,0.1],[5,0,0,0.2],[5,0,1,1]"));

        assertTrue(result.valid(), found(result).toString());
        assertEquals(100_000, result.recording().events().value[0]);
        assertEquals(200_000, result.recording().events().value[1]);
    }

    @Test
    void givenATimeThatGoesBackInsideEitherArray_whenRead_thenItIsTimeOrderButTheTwoArraysAreIndependent() {
        assertTrue(read("{" + H + "," + D + ",\"events\":[[100,0,0,0]],\"applied\":[[1,0,0,0]]}").valid());
        assertEquals(List.of("time_order@/events/1/0"), found(withEvent("[2,0,0,0],[1,0,1,0]")));
    }

    @Test
    void givenRowsThatAreAllWrong_whenReadWithAnotherArrayAfter_thenTheCapCountsBothArrays() {
        List<String> found = found("{" + H + "," + D + ",\"events\":[" + "[\"a\",0,0,0],".repeat(15) + "[\"a\",0,0,0]],\"applied\":["
                + "[\"b\",0,0,0],".repeat(9) + "[\"b\",0,0,0]]}");

        assertEquals(21, found.size());
        assertEquals("more_problems@", found.get(20));
        assertEquals("wrong_type@/events/15/0", found.get(15));
        assertEquals("wrong_type@/applied/3/0", found.get(19));
    }

    // ---- pointers ------------------------------------------------------------------------------------

    @Test
    void givenALongPointer_whenAProblemIsReported_thenItIsCutTo128Characters() {
        String name = "n".repeat(100);
        String document = "{" + H + ",\"x-a\":{\"" + name + "\":{\"" + name + "\":1,\"" + name + "\":2}}}";

        Problem problem = read(document).problems().get(0);

        assertEquals("duplicate_key", problem.problem().wire());
        assertEquals(128, problem.pointer().length());
        assertEquals(RecordingReader.cut("/" + "x".repeat(300)), "/" + "x".repeat(127));
        assertEquals("/short", RecordingReader.cut("/short"));
    }

    @Test
    void givenAPointerWithSpecialCharacters_whenReported_thenItIsEscapedAsRfc6901() {
        String document = "{" + H + ",\"x-a/b~c\":{\"k\":1,\"k\":2}}";

        assertEquals(List.of("duplicate_key@/x-a~1b~0c/k"), found(document));
    }

    // ---- the hostile fixtures of docs/input-sequence.md 7 --------------------------------------------

    @Test
    void givenAnIndexOfTwoToThe53Minus1_whenARowUsesIt_thenItIsAnInvalidReferenceAndNothingIsIndexedWithIt() {
        assertEquals(List.of("invalid_reference@/events/0/1"), found(withEvent("[1,9007199254740991,0,0]")));
        assertEquals(List.of("invalid_reference@/events/0/2"), found(withEvent("[1,0,9007199254740991,0]")));
        assertEquals(List.of("invalid_value@/events/0/1"), found(withEvent("[1,9007199254740992,0,0]")));
        // 2^31 and 2^32 are the values that a narrowing to int would turn into a valid index
        assertEquals(List.of("invalid_reference@/events/0/1"), found(withEvent("[1,2147483648,0,0]")));
        assertEquals(List.of("invalid_reference@/events/0/1"), found(withEvent("[1,4294967296,0,0]")));
        assertEquals(List.of("invalid_reference@/events/0/2"), found(withEvent("[1,0,4294967296,0]")));
    }

    @Test
    void givenATimestampOfTwoToThe53Minus1_whenRead_thenItIsValidAndOneMoreIsNot() {
        Result result = read(withEvent("[9007199254740991,0,0,0]"));

        assertTrue(result.valid(), found(result).toString());
        assertEquals(9_007_199_254_740_991L, result.recording().events().time[0]);
        assertEquals(List.of("invalid_value@/events/0/0"), found(withEvent("[9007199254740992,0,0,0]")));
    }

    @Test
    void givenAHundredThousandLevelsOfNesting_whenRead_thenItIsTooDeepWhetherOrNotItIsClosed() {
        String arrays = "[".repeat(100_000);
        String objects = "{\"a\":".repeat(100_000);

        assertEquals(List.of("too_deep@"), found("{" + H + ",\"x-a\":" + arrays + "1" + "]".repeat(100_000) + "}"));
        assertEquals(List.of("too_deep@"), found("{" + H + ",\"x-a\":" + arrays));
        assertEquals(List.of("too_deep@"), found("{" + H + ",\"x-a\":" + objects));
        assertEquals(List.of("too_deep@"), found(arrays));
    }

    @Test
    void givenATinyFileThatPromisesABillionRows_whenRead_thenOnlyWhatItHoldsIsRead() {
        // JSON has no count to trust: the promise is a number, or an array that is opened and never closed
        Result counted = read("{" + H + "," + D + ",\"x-rows\":1000000000,\"x-more\":[1000000000],\"events\":[[1000000000,0,0,0]]}");

        assertTrue(counted.valid(), found(counted).toString());
        assertEquals(1, counted.recording().events().size);
        assertEquals(List.of("syntax@"), found("{" + H + "," + D + ",\"events\":[[0,0,0,0],[1,0,0,0],"));
        assertEquals(List.of("syntax@"), found("{" + H + "," + D + ",\"events\":["));
    }

    @Test
    void givenOneArrayThatIsNotAnArray_whenTheOtherHasTooManyRows_thenTheRowsAreStillCounted() {
        // regression: -1 (not an array) was added to the other array's rows, so 500001 rows were let through
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < RecordingReader.MAX_ROWS + 1; i++) {
            rows.append(i == 0 ? "" : ",").append("[0,0,0,0]");
        }

        assertEquals(
                List.of("wrong_type@/events", "too_many_items@/applied"),
                found("{" + H + "," + D + ",\"events\":5,\"applied\":[" + rows + "]}"));
        assertEquals(
                List.of("wrong_type@/applied", "too_many_items@/events"),
                found("{" + H + "," + D + ",\"applied\":5,\"events\":[" + rows + "]}"));
    }

    // ---- the stop request inside a reading (docs/input-sequence.md 3.7 and 4.8) ----------------------

    @Test
    void givenARunThatIsNotStopped_whenAHundredThousandRowsAreRead_thenTheStopIsLookedAtAtLeastOncePerTenThousandRows()
            throws Exception {
        AtomicInteger looks = new AtomicInteger();

        Result result = RecordingReader.read(manyRows(100_000, 0).getBytes(StandardCharsets.UTF_8), () -> {
            looks.incrementAndGet();
            return false;
        });

        assertTrue(result.valid(), found(result).toString());
        // three readings of 100000 rows (about 600000 tokens each), a look every 8192 tokens
        assertTrue(looks.get() >= 3 * 10, "looks: " + looks.get());
    }

    @Test
    void givenAStopRequestAtTheFirstLook_whenTheRowsAreMany_thenTheFirstReadingEndsAfterFewerThanTenThousandRows() {
        AtomicInteger looks = new AtomicInteger();

        assertThrows(InterruptedException.class, () -> RecordingReader.read(manyRows(100_000, 0).getBytes(StandardCharsets.UTF_8), () -> {
            looks.incrementAndGet();
            return true;
        }));

        assertEquals(1, looks.get());
    }

    @Test
    void givenAStopRequestInTheLaterReadings_whenTheRowsAreMany_thenTheValidatorEndsWithTheStop() {
        AtomicInteger looks = new AtomicInteger();
        byte[] bytes = manyRows(100_000, 0).getBytes(StandardCharsets.UTF_8);

        // each of the three readings looks about 73 times (600000 tokens): the 100th look is inside the second reading
        // and the 180th inside the third
        for (int stopAt : new int[] {100, 180}) {
            looks.set(0);
            assertThrows(InterruptedException.class, () -> RecordingReader.read(bytes, () -> looks.incrementAndGet() >= stopAt));
            assertEquals(stopAt, looks.get());
        }
    }
}
