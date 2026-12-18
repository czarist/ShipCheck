package io.shipcheck.backend.modules.session_stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.modules.session_stability.SessionLog.Kind;
import io.shipcheck.backend.modules.session_stability.SessionLog.Resource;
import io.shipcheck.backend.modules.session_stability.SessionLog.Unit;
import io.shipcheck.backend.modules.session_stability.SessionLog.Window;
import io.shipcheck.backend.modules.session_stability.SessionReader.Problem;
import io.shipcheck.backend.modules.session_stability.SessionReader.Result;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The reader of docs/session-stability.md, section 2: the strict JSON profile, the structure, the samples and their limits,
 * and the model (2.7, 4.2). {@code H} and {@code R} are the fragments of section 8.6.
 */
@Tag("unit")
class SessionReaderTest {

    private static final String H = "\"format\":\"shipcheck.session-stability\",\"formatVersion\":1";
    private static final String R = "\"resources\":[{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[[0,1],[1000,2]]}]";

    private static Result read(String document) {
        return SessionReader.read(document.getBytes(StandardCharsets.UTF_8));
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

    private static String doc(String... members) {
        return "{" + H + "," + String.join(",", members) + "}";
    }

    /** One resource with the given extra members and the given samples text. */
    private static String resource(String id, String kind, String unit, String samples, String... more) {
        String extra = more.length == 0 ? "" : "," + String.join(",", more);
        return "{\"id\":\"" + id + "\",\"kind\":\"" + kind + "\",\"unit\":\"" + unit + "\",\"samples\":[" + samples + "]" + extra + "}";
    }

    private static String res(String... resources) {
        return "\"resources\":[" + String.join(",", resources) + "]";
    }

    private static String rows(int count) {
        return IntStream.range(0, count).mapToObj(n -> "[" + n + ",0]").collect(Collectors.joining(","));
    }

    // ---- the smallest file and the model --------------------------------------------------------------------

    @Test
    void givenTheSmallestUsefulFileOfSection81_whenRead_thenItIsValidWithItsLabelsAndSamples() {
        Result result = read("{ \"format\": \"shipcheck.session-stability\", \"formatVersion\": 1,\n"
                + "  \"session\": { \"name\": \"Soak test\", \"engine\": \"godot 4.4\", \"warmupMs\": 0 },\n"
                + "  \"resources\": [ { \"id\": \"process_memory\", \"kind\": \"memory\", \"unit\": \"bytes\",\n"
                + "                   \"samples\": [ [0, 838860800], [10000, 841482240], [20000, 844103680] ] } ] }\n");

        assertTrue(result.valid(), result.problems().toString());
        SessionLog log = result.log();
        assertEquals("Soak test", log.name());
        assertEquals("godot 4.4", log.engine());
        assertNull(log.build());
        assertEquals(0, log.warmupMs());
        assertEquals(1, log.resources().size());
        Resource resource = log.resources().get(0);
        assertEquals("process_memory", resource.id());
        assertEquals(Kind.MEMORY, resource.kind());
        assertEquals(Unit.BYTES, resource.unit());
        assertNull(resource.maxGrowthPerMinute());
        assertEquals(3, resource.samples());
        assertEquals(841482240L, resource.values()[1]);
        assertEquals(20000L, resource.times()[2]);
        assertEquals(3, log.samplesTotal());
        assertEquals(20000, log.durationMs());
        Window window = log.window(resource);
        assertEquals(3, window.windowSamples());
        assertEquals(20000, window.analyzedMs());
        assertEquals(3, window.binsFilled());
    }

    @Test
    void givenAClockThatStartsLate_whenRead_thenTheOriginIsTheSmallestTimeOfAnyResourceAndTheDurationIsFromIt() {
        Result result = read(doc(
                "\"session\":{\"warmupMs\":0}",
                res(resource("a", "handles", "count", "[7200000,1],[7210000,2]"),
                        resource("b", "threads", "count", "[7195000,1],[7300000,3]"))));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(7195000, result.log().origin());
        assertEquals(105000, result.log().durationMs());
        assertEquals(0, new SessionLog(null, null, null, 0, List.of()).origin());
        assertEquals(0, new SessionLog(null, null, null, 0, List.of()).durationMs());
    }

    @Test
    void givenTheDefaultAndTheDeclaredWarmup_whenRead_thenTheOneInForceIsInTheModel() {
        assertEquals(300_000, read(doc(R)).log().warmupMs());
        assertEquals(1234, read(doc("\"session\":{\"warmupMs\":1234}", R)).log().warmupMs());
        assertEquals(3_600_000, read(doc("\"session\":{\"warmupMs\":3600000}", R)).log().warmupMs());
        assertEquals(0, read(doc("\"session\":{\"warmupMs\":0}", R)).log().warmupMs());
    }

    @Test
    void givenEveryKindAndUnit_whenRead_thenTheyAgreeOrTheFileIsInvalidAtTheUnit() {
        for (String kind : List.of("memory", "gpu_memory")) {
            assertTrue(read(doc(res(resource("a", kind, "bytes", "")))).valid(), kind);
            assertEquals(List.of("invalid_value@/resources/0/unit"), found(doc(res(resource("a", kind, "count", "")))), kind);
        }
        for (String kind : List.of("handles", "threads", "objects")) {
            assertTrue(read(doc(res(resource("a", kind, "count", "")))).valid(), kind);
            assertEquals(List.of("invalid_value@/resources/0/unit"), found(doc(res(resource("a", kind, "bytes", "")))), kind);
        }
        assertTrue(read(doc(res(resource("a", "other", "count", "")))).valid());
        assertTrue(read(doc(res(resource("a", "other", "bytes", "")))).valid());
    }

    @Test
    void givenTheLimitsOfAResource_whenRead_thenTheEdgesAreAcceptedAndOneOverIsNot() {
        assertEquals(
                1L,
                read(doc(res(resource("a", "memory", "bytes", "", "\"maxGrowthPerMinute\":1")))).log().resources().get(0).maxGrowthPerMinute());
        assertEquals(
                1L << 40,
                read(doc(res(resource("a", "memory", "bytes", "", "\"maxGrowthPerMinute\":1099511627776"))))
                        .log().resources().get(0).maxGrowthPerMinute());
        assertEquals(
                List.of("invalid_value@/resources/0/maxGrowthPerMinute"),
                found(doc(res(resource("a", "memory", "bytes", "", "\"maxGrowthPerMinute\":0")))));
        assertEquals(
                List.of("invalid_value@/resources/0/maxGrowthPerMinute"),
                found(doc(res(resource("a", "memory", "bytes", "", "\"maxGrowthPerMinute\":1099511627777")))));
        assertEquals(
                List.of("wrong_type@/resources/0/maxGrowthPerMinute"),
                found(doc(res(resource("a", "memory", "bytes", "", "\"maxGrowthPerMinute\":\"5\"")))));
    }

    @Test
    void givenIds_whenRead_thenOnlyTheGrammarOfSection24IsValid() {
        for (String id : List.of("a", "mem", "a_1", "z".repeat(40), "a0_b1")) {
            assertTrue(read(doc(res(resource(id, "memory", "bytes", "")))).valid(), id);
        }
        for (String id : List.of("Mem", "1a", "_a", "a-b", "a b", "z".repeat(41), "", "é")) {
            assertEquals(List.of("invalid_value@/resources/0/id"), found(doc(res(resource(id, "memory", "bytes", "")))), id);
        }
        assertEquals(
                List.of("wrong_type@/resources/0/id"),
                found(doc("\"resources\":[{\"id\":1,\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[]}]")));
        assertTrue(SessionReader.isId("a"));
        assertFalse(SessionReader.isId(""));
    }

    // ---- section 8.6: files that are not valid -------------------------------------------------------------

    static Stream<Arguments> invalidDocuments() {
        String s = "\"samples\":[]";
        return Stream.of(
                Arguments.of("{ \"format\": ", List.of("syntax@")),
                Arguments.of("", List.of("syntax@")),
                Arguments.of("[]", List.of("wrong_type@")),
                Arguments.of("{\"format\":\"other\",\"formatVersion\":1}", List.of("invalid_value@/format")),
                Arguments.of("{\"format\":\"shipcheck.session-stability\",\"formatVersion\":2,\"resources\":[[true]]}", List.of("unsupported_version@/formatVersion")),
                Arguments.of("{" + H + "}", List.of("missing_member@/resources")),
                Arguments.of(doc("\"resources\":[]"), List.of("invalid_value@/resources")),
                Arguments.of(doc("\"resources\":5"), List.of("wrong_type@/resources")),
                Arguments.of(doc("\"resources\":[5]"), List.of("wrong_type@/resources/0")),
                Arguments.of(doc(res("{\"id\":\"mem\",\"unit\":\"bytes\"," + s + "}")), List.of("missing_member@/resources/0/kind")),
                Arguments.of(doc(res("{\"id\":\"mem\",\"kind\":\"cpu\",\"unit\":\"bytes\"," + s + "}")), List.of("invalid_value@/resources/0/kind")),
                Arguments.of(doc(res("{\"id\":\"mem\",\"kind\":5,\"unit\":\"bytes\"," + s + "}")), List.of("wrong_type@/resources/0/kind")),
                Arguments.of(doc(res("{\"id\":\"mem\",\"kind\":\"memory\"," + s + "}")), List.of("missing_member@/resources/0/unit")),
                Arguments.of(doc(res("{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"mb\"," + s + "}")), List.of("invalid_value@/resources/0/unit")),
                Arguments.of(doc(res("{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":false," + s + "}")), List.of("wrong_type@/resources/0/unit")),
                Arguments.of(doc(res("{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\"}")), List.of("missing_member@/resources/0/samples")),
                Arguments.of(doc(res("{\"kind\":\"memory\",\"unit\":\"bytes\"," + s + "}")), List.of("missing_member@/resources/0/id")),
                Arguments.of(
                        doc(res("{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":3}")),
                        List.of("wrong_type@/resources/0/samples")),
                Arguments.of(
                        doc(res("{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[],\"colour\":1}")),
                        List.of("unknown_member@/resources/0/colour")),
                Arguments.of(
                        doc(res(resource("mem", "memory", "bytes", ""), resource("mem", "memory", "bytes", ""))),
                        List.of("duplicate_name@/resources/1/id")),
                Arguments.of(doc(res(resource("m", "memory", "bytes", "[0]"))), List.of("invalid_value@/resources/0/samples/0")),
                Arguments.of(doc(res(resource("m", "memory", "bytes", "[0,1,2]"))), List.of("invalid_value@/resources/0/samples/0")),
                Arguments.of(doc(res(resource("m", "memory", "bytes", "5"))), List.of("wrong_type@/resources/0/samples/0")),
                Arguments.of(doc(res(resource("m", "memory", "bytes", "[5,1],[5,2]"))), List.of("time_order@/resources/0/samples/1/0")),
                Arguments.of(doc(res(resource("m", "memory", "bytes", "[5,1],[4,2]"))), List.of("time_order@/resources/0/samples/1/0")),
                Arguments.of(
                        doc(res(resource("m", "memory", "bytes", "[1.5,1],[2,-1],[3,\"x\"]"))),
                        List.of(
                                "invalid_value@/resources/0/samples/0/0",
                                "invalid_value@/resources/0/samples/1/1",
                                "wrong_type@/resources/0/samples/2/1")),
                Arguments.of(
                        doc(res(resource("m", "memory", "bytes", "[1099511627776,1]"))), List.of("invalid_value@/resources/0/samples/0/0")),
                Arguments.of(
                        doc(res(resource("m", "memory", "bytes", "[0,9007199254740992]"))), List.of("invalid_value@/resources/0/samples/0/1")),
                Arguments.of(
                        doc(res(resource("m", "memory", "bytes", "[0,[1]]"))), List.of("wrong_type@/resources/0/samples/0/1")),
                Arguments.of(doc("\"session\":{\"warmupMs\":3600001}", R), List.of("invalid_value@/session/warmupMs")),
                Arguments.of(doc("\"session\":{\"warmupMs\":-1}", R), List.of("invalid_value@/session/warmupMs")),
                Arguments.of(doc("\"session\":{\"warmupMs\":\"5\"}", R), List.of("wrong_type@/session/warmupMs")),
                Arguments.of(doc("\"session\":{\"name\":\"\"}", R), List.of("invalid_value@/session/name")),
                Arguments.of(doc("\"session\":{\"engine\":5}", R), List.of("wrong_type@/session/engine")),
                Arguments.of(doc("\"session\":{\"build\":\"a\\u0001b\"}", R), List.of("invalid_value@/session/build")),
                Arguments.of(doc("\"session\":5", R), List.of("wrong_type@/session")),
                Arguments.of(doc("\"session\":{\"mood\":\"x\"}", R), List.of("unknown_member@/session/mood")),
                Arguments.of(doc(R, "\"mood\":1"), List.of("unknown_member@/mood")),
                Arguments.of(doc(R, R), List.of("duplicate_key@/resources")),
                Arguments.of(doc(R, "\"x-a\":[[[[[[1]]]]]]"), List.of("too_deep@")));
    }

    @ParameterizedTest
    @MethodSource("invalidDocuments")
    void givenTheInvalidFilesOfSection86_whenRead_thenEachHasItsProblemAndPointerAndNothingIsUsed(String document, List<String> expected) {
        Result result = read(document);

        assertFalse(result.valid());
        assertNull(result.log());
        assertEquals(expected, found(result));
    }

    @Test
    void givenTheTwentyFivePointFile_whenRead_thenTwentyProblemsAndTheMarkerAreReportedInTheOrderOfTheRead() {
        String rows = IntStream.range(0, 25).mapToObj(n -> "[\"a\",0]").collect(Collectors.joining(","));
        List<String> expected = new ArrayList<>(IntStream.range(0, 20).mapToObj(n -> "wrong_type@/resources/0/samples/" + n + "/0").toList());
        expected.add("more_problems@");

        assertEquals(expected, found(doc(res(resource("m", "memory", "bytes", rows)))));
    }

    @Test
    void givenExactlyTwentyProblems_whenRead_thenThereIsNoMarker() {
        String rows = IntStream.range(0, 20).mapToObj(n -> "[\"a\",0]").collect(Collectors.joining(","));

        List<String> found = found(doc(res(resource("m", "memory", "bytes", rows))));

        assertEquals(20, found.size());
        assertFalse(found.contains("more_problems@"));
    }

    @Test
    void givenStructureAndSampleProblemsInAnyMemberOrder_whenRead_thenTheStructureIsReportedBeforeTheSamples() {
        String text = doc("\"resources\":[{\"samples\":[[1,\"x\"]],\"id\":\"Mem\",\"unit\":\"count\",\"kind\":\"memory\",\"zzz\":1}]");

        assertEquals(
                List.of("invalid_value@/resources/0/id", "unknown_member@/resources/0/zzz", "invalid_value@/resources/0/unit",
                        "wrong_type@/resources/0/samples/0/1"),
                found(text));
    }

    @Test
    void givenSamplesBeforeTheKindAndUnitInTheFile_whenRead_thenTheRowsAreStillChecked() {
        Result result = read(doc("\"resources\":[{\"samples\":[[0,1],[5,2]],\"unit\":\"bytes\",\"kind\":\"memory\",\"id\":\"mem\"}]"));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(2, result.log().resources().get(0).samples());
    }

    @Test
    void givenAFormatVersionThatIsNotOne_whenTheFileAlsoHasTooManySamples_thenOnlyTheVersionIsReported() {
        String text = "{\"format\":\"shipcheck.session-stability\",\"formatVersion\":2,\"resources\":[{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":["
                + rows(SessionReader.MAX_RESOURCE_SAMPLES + 1) + "]}]}";

        assertEquals(List.of("unsupported_version@/formatVersion"), found(text));
    }

    @Test
    void givenTheTopLevelMembers_whenTheirTypesAreWrong_thenTheyAreWrongTypeOrMissing() {
        assertEquals(List.of("missing_member@/format"), found("{\"formatVersion\":1,\"nonsense\":1}"));
        assertEquals(List.of("missing_member@/formatVersion"), found("{\"format\":\"shipcheck.session-stability\"}"));
        assertEquals(List.of("wrong_type@/format"), found("{\"format\":1,\"formatVersion\":1}"));
        assertEquals(List.of("wrong_type@/formatVersion"), found("{\"format\":\"shipcheck.session-stability\",\"formatVersion\":\"1\"}"));
        assertEquals(List.of("invalid_value@/formatVersion"), found("{\"format\":\"shipcheck.session-stability\",\"formatVersion\":1.0}"));
        assertEquals(List.of("invalid_value@/formatVersion"), found("{\"format\":\"shipcheck.session-stability\",\"formatVersion\":-1}"));
        assertEquals(List.of("unsupported_version@/formatVersion"), found("{\"format\":\"shipcheck.session-stability\",\"formatVersion\":0}"));
    }

    // ---- the integer grammar ---------------------------------------------------------------------------------

    @Test
    void givenIntegersWrittenInEveryWay_whenReadAsATime_thenOnlyDigitsWithoutSignFractionExponentOrLeadingZeroAreValid() {
        for (String ok : List.of("0", "7", "10", "9007199254740991".substring(0, 12))) {
            assertTrue(read(doc(res(resource("m", "memory", "bytes", "[" + ok + ",1]")))).valid(), ok);
        }
        for (String bad : List.of("007", "00", "-0", "-1", "1.0", "1e3", "1E3", "0.5", "12345678901234567", "1099511627776")) {
            assertEquals(
                    List.of("invalid_value@/resources/0/samples/0/0"),
                    found(doc(res(resource("m", "memory", "bytes", "[" + bad + ",1]")))),
                    bad);
        }
        assertEquals(List.of("syntax@"), found(doc(res(resource("m", "memory", "bytes", "[+1,1]")))));
    }

    @Test
    void givenTheExtremesOfTheRanges_whenRead_thenTheEdgesAreValid() {
        Result result = read(doc(res(resource("m", "memory", "bytes", "[0,0],[1099511627775,9007199254740991]"))));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(1099511627775L, result.log().resources().get(0).times()[1]);
        assertEquals(9007199254740991L, result.log().resources().get(0).values()[1]);
        assertNull(SessionReader.integer("9007199254740992"));
        assertEquals(9007199254740991L, SessionReader.integer("9007199254740991"));
        assertNull(SessionReader.integer(""));
        assertNull(SessionReader.integer("1a"));
    }

    // ---- the limits --------------------------------------------------------------------------------------------

    @Test
    void givenSixteenAndSeventeenResources_whenRead_thenSeventeenIsTooManyItemsAtTheArray() {
        List<String> sixteen = IntStream.range(0, 16).mapToObj(n -> resource("r" + n, "handles", "count", "")).toList();
        assertTrue(read(doc(res(sixteen.toArray(String[]::new)))).valid());

        List<String> seventeen = new ArrayList<>(sixteen);
        seventeen.add(resource("r16", "handles", "count", ""));
        seventeen.add(resource("r17", "handles", "count", ""));
        assertEquals(List.of("too_many_items@/resources"), found(doc(res(seventeen.toArray(String[]::new)))));
    }

    @Test
    void givenTheSampleCaps_whenRead_thenTheEdgeIsValidAndOneOverIsTooManyItemsAtTheRightPointer() {
        Result atCap = read(doc(res(resource("m", "memory", "bytes", rows(SessionReader.MAX_RESOURCE_SAMPLES)))));
        assertTrue(atCap.valid(), atCap.problems().toString());
        assertEquals(50000, atCap.log().resources().get(0).samples());
        assertEquals(
                List.of("too_many_items@/resources/0/samples"),
                found(doc(res(resource("m", "memory", "bytes", rows(SessionReader.MAX_RESOURCE_SAMPLES + 1))))));
        assertEquals(
                List.of("too_many_items@/resources/1/samples"),
                found(doc(res(resource("a", "memory", "bytes", "[0,0]"), resource("b", "memory", "bytes", rows(50_001))))));
    }

    @Test
    void givenTheFileCap_whenFourResourcesFillItAndAFifthAddsOne_thenTheFileIsTooManyItemsAtResources() {
        String full = rows(SessionReader.MAX_RESOURCE_SAMPLES);
        String four = res(
                resource("a", "handles", "count", full),
                resource("b", "handles", "count", full),
                resource("c", "handles", "count", full),
                resource("d", "handles", "count", full));
        Result atCap = read(doc(four));
        assertTrue(atCap.valid(), atCap.problems().toString());
        assertEquals(200_000, atCap.log().samplesTotal());

        String five = res(
                resource("a", "handles", "count", full),
                resource("b", "handles", "count", full),
                resource("c", "handles", "count", full),
                resource("d", "handles", "count", full),
                resource("e", "handles", "count", "[0,0]"),
                resource("f", "handles", "count", "[0,0]"));
        assertEquals(List.of("too_many_items@/resources"), found(doc(five)));
    }

    @Test
    void givenALabelAtTheEdge_whenRead_thenOneTwentyIsValidAndOneTwentyOneIsNot() {
        String edge = "a".repeat(120);
        assertEquals(edge, read(doc("\"session\":{\"name\":\"" + edge + "\"}", R)).log().name());
        assertEquals("🎮".repeat(120), read(doc("\"session\":{\"build\":\"" + "🎮".repeat(120) + "\"}", R)).log().build());
        assertEquals(List.of("invalid_value@/session/name"), found(doc("\"session\":{\"name\":\"" + edge + "a\"}", R)));
    }

    @Test
    void givenAnUnknownMemberWithAVeryLongName_whenRead_thenThePointerIsCutAtOneHundredTwentyEightCodePoints() {
        Problem problem = read(doc(R, "\"" + "u".repeat(500) + "\":1")).problems().get(0);

        assertEquals(SessionReader.MAX_POINTER, problem.pointer().codePointCount(0, problem.pointer().length()));
        assertTrue(problem.pointer().startsWith("/uuu"));
        assertEquals(SessionReader.MAX_POINTER, SessionReader.cut("/" + "🎮".repeat(300)).codePointCount(0, SessionReader.cut("/" + "🎮".repeat(300)).length()));
        assertEquals("/a", SessionReader.cut("/a"));
    }

    // ---- the JSON profile ------------------------------------------------------------------------------------

    @Test
    void givenSyntaxErrors_whenReadWithEachLineEnding_thenTheLineIsOneBased() {
        assertEquals(2, read("{\n\"format\": x").problems().get(0).line());
        assertEquals(2, read("{\r\n\"format\": x").problems().get(0).line());
        assertEquals(2, read("{\r\"format\": x").problems().get(0).line());
        assertEquals(1, read("").problems().get(0).line());
        assertEquals(0, read("[]").problems().get(0).line());
    }

    @Test
    void givenEncodingsThatAreNotUtf8_whenRead_thenTheyAreEncodingProblems() {
        assertEquals("encoding", SessionReader.read("{}".getBytes(StandardCharsets.UTF_16)).problems().get(0).problem().wire());
        assertEquals(
                "encoding", SessionReader.read("{\"format\":\"a\u0000\"}".getBytes(StandardCharsets.UTF_8)).problems().get(0).problem().wire());
        assertEquals("encoding", read(doc("\"x-a\":\"\\ud800\"")).problems().get(0).problem().wire());
        byte[] invalid = {'{', '"', (byte) 0xC3, (byte) 0x28, '"', '}'};
        assertEquals("encoding", SessionReader.read(invalid).problems().get(0).problem().wire());
    }

    @Test
    void givenAByteOrderMark_whenRead_thenOneLeadingUtf8MarkIsSkipped() {
        byte[] text = doc(R).getBytes(StandardCharsets.UTF_8);
        byte[] marked = new byte[text.length + 3];
        marked[0] = (byte) 0xEF;
        marked[1] = (byte) 0xBB;
        marked[2] = (byte) 0xBF;
        System.arraycopy(text, 0, marked, 3, text.length);

        assertTrue(SessionReader.read(marked).valid());
    }

    @Test
    void givenDuplicateNamesAtEveryLevel_whenRead_thenDuplicateKeyEvenInsideAnExtensionMember() {
        assertEquals(List.of("duplicate_key@/session/name"), found(doc("\"session\":{\"name\":\"a\",\"name\":\"b\"}", R)));
        assertEquals(List.of("duplicate_key@/x-a/b"), found(doc("\"x-a\":{\"b\":1,\"b\":2}", R)));
        assertEquals(
                List.of("duplicate_key@/resources/0/kind"),
                found(doc("\"resources\":[{\"id\":\"a\",\"kind\":\"memory\",\"kind\":\"handles\",\"unit\":\"bytes\",\"samples\":[]}]")));
    }

    @Test
    void givenExtensionMembers_whenRead_thenTheyAreIgnoredAtEveryLevelOfAnObjectButStillCountForTheLimits() {
        Result result = read(doc(
                "\"x-a\":[1,{\"b\":2}]",
                "\"session\":{\"x-n\":1,\"name\":\"n\"}",
                "\"resources\":[{\"x-c\":[1],\"id\":\"a\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[[0,1]]}]"));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals("n", result.log().name());
        assertTrue(read(doc(R, "\"x-n\":" + "1".repeat(1000))).valid());
        assertEquals(List.of("too_long@"), found(doc(R, "\"x-n\":" + "1".repeat(1001))));
    }

    @Test
    void givenDocumentsOverTheLimitsOfTheProfile_whenRead_thenTheyAreRefusedAtTheTokenLevel() {
        assertEquals(List.of("too_large@"), found(SessionReader.read(new byte[SessionReader.MAX_BYTES + 1])));
        assertEquals(List.of("too_long@"), found(doc("\"x-s\":\"" + "a".repeat(1025) + "\"")));
        assertEquals(List.of("too_long@"), found(doc("\"" + "n".repeat(1025) + "\":1")));
        assertEquals(List.of("too_deep@"), found("{" + H + ",\"x-d\":" + "[".repeat(100_000)));
    }

    @Test
    void givenABillionElementHeader_whenRead_thenItIsAnErrorAndNotAnAllocation() {
        assertEquals(List.of("syntax@"), found(doc(res("{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[" + "[1,0],".repeat(10) + "[1,0"))));
    }

    // ---- cancellation ----------------------------------------------------------------------------------------

    @Test
    void givenAStopRequest_whenAFileWithManyTokensIsRead_thenTheReadEndsWithTheInterruption() {
        byte[] bytes = doc(res(resource("m", "memory", "bytes", rows(20_000)))).getBytes(StandardCharsets.UTF_8);
        AtomicInteger asked = new AtomicInteger();

        assertThrows(InterruptedException.class, () -> SessionReader.read(bytes, () -> asked.incrementAndGet() > 1));
        AtomicInteger late = new AtomicInteger();
        assertThrows(InterruptedException.class, () -> SessionReader.read(bytes, () -> late.incrementAndGet() > 8));
    }

    // ---- the window and the bins of 4.2 (what the file alone tells) ---------------------------------------------

    private static Window window(long warmup, String samples) {
        Result result = read(doc("\"session\":{\"warmupMs\":" + warmup + "}", res(resource("a", "handles", "count", samples))));
        assertTrue(result.valid(), result.problems().toString());
        return result.log().window(result.log().resources().get(0));
    }

    @Test
    void givenTheWarmup_whenTheWindowIsTaken_thenASampleAtExactlyTheWarmupIsInAndOneMillisecondBeforeIsOut() {
        Window window = window(1000, "[0,1],[999,1],[1000,1],[2000,1]");

        assertEquals(2, window.windowSamples());
        assertEquals(1000, window.analyzedMs());
        assertEquals(2, window.binsFilled());
    }

    @Test
    void givenNoSampleAfterTheWarmup_whenTheWindowIsTaken_thenEverythingIsZero() {
        assertEquals(new Window(0, 0, 0, 0, 0), window(5000, "[0,1],[10,1]"));
        assertEquals(new Window(0, 0, 0, 0, 0), window(0, ""));
    }

    @Test
    void givenTheOnlyWindowSampleAtTheStartOfTheWindow_whenTheBinsAreTaken_thenTheLengthIsZeroAndTheSampleIsInTheFirstBin() {
        Window window = window(1000, "[0,1],[1000,1]");

        assertEquals(new Window(1, 0, 1, 0, 0), window);
    }

    @Test
    void givenOneWindowSampleAfterTheStart_whenTheBinsAreTaken_thenItIsInTheLastBin() {
        assertEquals(new Window(1, 500, 1, 0, 0), window(500, "[0,1],[1000,1]"));
    }

    @Test
    void givenSamplesOnTheBoundariesOfTheBins_whenTheBinsAreTaken_thenTheLastSampleIsInBinThirtyOneAndEachBoundaryStartsTheNextBin() {
        // a window of 3200 ms from 0: a bin is 100 ms; the samples 0, 99, 100, 3199 and 3200 are in bins 0, 0, 1, 31 and 31
        Window window = window(0, "[0,1],[99,1],[100,1],[3199,1],[3200,1]");

        assertEquals(5, window.windowSamples());
        assertEquals(3200, window.analyzedMs());
        assertEquals(3, window.binsFilled());
    }

    @Test
    void givenSamplesInEveryBin_whenTheBinsAreTaken_thenThirtyTwoAreFilledAndNoMoreThanThat() {
        String samples = IntStream.range(0, 33).mapToObj(n -> "[" + n * 100 + ",1]").collect(Collectors.joining(","));

        assertEquals(32, window(0, samples).binsFilled());
    }

    @Test
    void givenGaps_whenTheWindowIsTaken_thenOnlyMoreThanSixtySecondsIsAGapAndTheLongestIsAlwaysKept() {
        Window atEdge = window(0, "[0,1],[60000,1],[120000,1]");
        assertEquals(0, atEdge.gaps());
        assertEquals(60000, atEdge.longestGapMs());

        Window over = window(0, "[0,1],[60001,1],[70000,1],[200000,1]");
        assertEquals(2, over.gaps());
        assertEquals(130000, over.longestGapMs());

        assertEquals(new Window(2, 30, 2, 0, 30), window(0, "[0,1],[30,1]"));
    }

    @Test
    void givenAGapBeforeTheWindow_whenTheWindowIsTaken_thenItIsNotCounted() {
        Window window = window(100000, "[0,1],[90000,1],[100000,1],[110000,1]");

        assertEquals(0, window.gaps());
        assertEquals(10000, window.longestGapMs());
    }
}
