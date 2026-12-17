package io.shipcheck.backend.modules.performance_budget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.modules.performance_budget.Capture.BudgetEntry;
import io.shipcheck.backend.modules.performance_budget.Capture.Metric;
import io.shipcheck.backend.modules.performance_budget.CaptureReader.Problem;
import io.shipcheck.backend.modules.performance_budget.CaptureReader.Result;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
 * The reader of docs/performance-budget.md, section 2: the strict JSON profile, the structure, the budget, the markers,
 * the frame rows and their limits. {@code H} and {@code S} are the fragments of section 8.6.
 */
@Tag("unit")
class CaptureReaderTest {

    private static final String H = "\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1";
    private static final String S = "\"scenes\":[\"a\"]";

    private static Result read(String document) {
        return CaptureReader.read(document.getBytes(StandardCharsets.UTF_8));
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

    // ---- the valid capture -------------------------------------------------------------------------

    @Test
    void givenTheSmallestUsefulCapture_whenRead_thenItIsValidAndEverythingIsKept() {
        Result result = read("{ \"format\": \"shipcheck.perf-capture\", \"formatVersion\": 1,\n"
                + "  \"capture\": { \"name\": \"Boss fight, first try\", \"engine\": \"godot 4.4\", \"hardware\": \"Steam Deck\" },\n"
                + "  \"scenes\": [\"forest\", \"boss_arena\"],\n"
                + "  \"metrics\": [\"drawCalls\"],\n"
                + "  \"budget\": { \"default\": { \"minFps\": 30 },\n"
                + "     \"scenes\": [ { \"id\": \"boss_arena\", \"minFps\": 45, \"sustainMs\": 2000, \"maxDrawCalls\": 3000 } ] },\n"
                + "  \"markers\": [ [0, 0], [40000, 1] ],\n"
                + "  \"frames\": [ [0, 20000, 900], [20000, 20000, 900], [40000, 20000, 1800], [60000, 20000, 1850] ] }\n");

        assertTrue(result.valid(), found(result).toString());
        Capture capture = result.capture();
        assertEquals("Boss fight, first try", capture.name());
        assertEquals("godot 4.4", capture.engine());
        assertEquals("Steam Deck", capture.hardware());
        assertEquals(List.of("forest", "boss_arena"), capture.scenes());
        assertEquals(List.of(Metric.DRAW_CALLS), capture.metrics());
        assertEquals(new BudgetEntry(30, null, null, null, null, null, null), capture.budget().defaults());
        assertEquals(new BudgetEntry(45, 2000, null, null, 3000, null, null), capture.budget().scenes().get(1));
        assertNull(capture.budget().scenes().get(0));
        assertEquals(2, capture.markers().size);
        assertEquals(40_000, capture.markers().time[1]);
        assertEquals(1, capture.markers().scene[1]);
        assertEquals(4, capture.frames().size);
        assertEquals(60_000, capture.frames().time[3]);
        assertEquals(20_000, capture.frames().frameTime[3]);
        assertEquals(1850, capture.frames().drawCalls[3]);
        assertNull(capture.frames().memory);
    }

    @Test
    void givenBothMetricsInTheOtherOrder_whenRead_thenRowsAreReadByPosition() {
        Result result = read("{" + H + "," + S + ",\"metrics\":[\"memoryBytes\",\"drawCalls\"],\"frames\":[[5,10,2048,7]]}");

        assertTrue(result.valid(), found(result).toString());
        assertEquals(2048, result.capture().frames().memory[0]);
        assertEquals(7, result.capture().frames().drawCalls[0]);
        assertEquals(List.of(Metric.MEMORY_BYTES, Metric.DRAW_CALLS), result.capture().metrics());
    }

    @Test
    void givenOneSceneWithoutMarkers_whenRead_thenItIsValid() {
        for (String markers : List.of("", ",\"markers\":[]", ",\"markers\":[[0,0]]")) {
            Result result = read("{" + H + "," + S + markers + ",\"frames\":[[1,10]]}");

            assertTrue(result.valid(), markers + found(result));
        }
    }

    @Test
    void givenAValidCaptureWithNothingInIt_whenRead_thenItIsValidWithNoFrame() {
        Result result = read("{" + H + "," + S + ",\"frames\":[]}");

        assertTrue(result.valid());
        assertEquals(0, result.capture().frames().size);
        assertEquals(0, result.capture().metrics().size());
        assertNull(result.capture().name());
    }

    @Test
    void givenAByteOrderMark_whenRead_thenItIsSkipped() {
        byte[] body = ("{" + H + "," + S + ",\"frames\":[]}").getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[body.length + 3];
        bytes[0] = (byte) 0xEF;
        bytes[1] = (byte) 0xBB;
        bytes[2] = (byte) 0xBF;
        System.arraycopy(body, 0, bytes, 3, body.length);

        assertTrue(CaptureReader.read(bytes).valid());
    }

    @Test
    void givenExtensionMembersAtEveryLevel_whenRead_thenTheyAreIgnored() {
        Result result = read("{" + H + "," + S + ",\"x-a\":[1,{\"b\":2}],\"capture\":{\"x-n\":1,\"name\":\"n\"},"
                + "\"budget\":{\"x-b\":1,\"default\":{\"x-c\":[1],\"minFps\":30},\"scenes\":[{\"x-d\":1,\"id\":\"a\"}]},\"frames\":[]}");

        assertTrue(result.valid(), found(result).toString());
        assertEquals("n", result.capture().name());
    }

    // ---- the documents of 8.6 ---------------------------------------------------------------------------

    static Stream<Arguments> documentsThatAreNotValid() {
        return Stream.of(
                Arguments.of("", List.of("syntax@")),
                Arguments.of("{ \"format\": ", List.of("syntax@")),
                Arguments.of("[]", List.of("wrong_type@")),
                Arguments.of("{\"format\":\"other\",\"formatVersion\":1}", List.of("invalid_value@/format")),
                Arguments.of("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":2,\"frames\":[[true]]}", List.of("unsupported_version@/formatVersion")),
                Arguments.of("{" + H + "}", List.of("missing_member@/scenes", "missing_member@/frames")),
                Arguments.of("{" + H + "," + S + "}", List.of("missing_member@/frames")),
                Arguments.of("{" + H + ",\"scenes\":[\"a\",\"b\"],\"frames\":[]}", List.of("missing_member@/markers")),
                Arguments.of("{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[],\"frames\":[]}", List.of("invalid_value@/markers")),
                Arguments.of("{" + H + ",\"scenes\":[\"a\",\"a\"],\"markers\":[[0,0]],\"frames\":[]}", List.of("duplicate_name@/scenes/1")),
                Arguments.of("{" + H + ",\"scenes\":[\"Boss\"],\"frames\":[]}", List.of("invalid_value@/scenes/0")),
                Arguments.of("{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[0,2]],\"frames\":[]}", List.of("invalid_reference@/markers/0/1")),
                Arguments.of("{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[5,0],[4,1]],\"frames\":[]}", List.of("time_order@/markers/1/0")),
                Arguments.of("{" + H + "," + S + ",\"metrics\":[\"gpuMs\"],\"frames\":[]}", List.of("invalid_value@/metrics/0")),
                Arguments.of("{" + H + "," + S + ",\"metrics\":[\"drawCalls\",\"drawCalls\"],\"frames\":[]}", List.of("duplicate_name@/metrics/1")),
                Arguments.of("{" + H + "," + S + ",\"budget\":{\"scenes\":[{\"id\":\"zz\",\"minFps\":30}]},\"frames\":[]}", List.of("invalid_reference@/budget/scenes/0/id")),
                Arguments.of("{" + H + "," + S + ",\"budget\":{\"default\":{\"minFps\":0}},\"frames\":[]}", List.of("invalid_value@/budget/default/minFps")),
                Arguments.of("{" + H + "," + S + ",\"budget\":{\"default\":{\"fps\":30}},\"frames\":[]}", List.of("unknown_member@/budget/default/fps")),
                Arguments.of("{" + H + "," + S + ",\"frames\":[[2,10],[1,10]]}", List.of("time_order@/frames/1/0")),
                Arguments.of("{" + H + "," + S + ",\"frames\":[[5,10],[5,10]]}", List.of("time_order@/frames/1/0")),
                Arguments.of("{" + H + "," + S + ",\"frames\":[[1,10,5]]}", List.of("invalid_value@/frames/0")),
                Arguments.of("{" + H + "," + S + ",\"frames\":[[1,0]]}", List.of("invalid_value@/frames/0/1")),
                Arguments.of("{" + H + "," + S + ",\"frames\":[[1.5,10],[2,-1],[3,\"x\"]]}", List.of("invalid_value@/frames/0/0", "invalid_value@/frames/1/1", "wrong_type@/frames/2/1")),
                Arguments.of("{" + H + "," + S + ",\"frames\":[],\"frames\":[]}", List.of("duplicate_key@/frames")),
                Arguments.of("{" + H + "," + S + ",\"x-a\":[[[[[[1]]]]]]}", List.of("too_deep@")));
    }

    @ParameterizedTest
    @MethodSource("documentsThatAreNotValid")
    void givenADocumentOfSection86_whenRead_thenTheFindingsAreTheOnesOfTheTable(String document, List<String> expected) {
        assertEquals(expected, found(document));
    }

    @Test
    void givenTwentyFiveBadRows_whenRead_thenTwentyAreReportedAndAMarker() {
        StringBuilder text = new StringBuilder("{" + H + "," + S + ",\"frames\":[");
        for (int i = 0; i < 25; i++) {
            text.append(i == 0 ? "" : ",").append("[\"a\",10]");
        }
        List<String> found = found(text.append("]}").toString());

        assertEquals(21, found.size());
        assertEquals("wrong_type@/frames/0/0", found.get(0));
        assertEquals("wrong_type@/frames/19/0", found.get(19));
        assertEquals("more_problems@", found.get(20));
    }

    @Test
    void givenTwoHundredFiftyThousandAndOneFrames_whenRead_thenTheFramesAreRefusedAndNoneIsKept() {
        StringBuilder text = new StringBuilder("{" + H + "," + S + ",\"frames\":[");
        for (int i = 0; i <= CaptureReader.MAX_FRAMES; i++) {
            text.append(i == 0 ? "" : ",").append("[").append(i).append(",1]");
        }

        assertEquals(List.of("too_many_items@/frames"), found(text.append("]}").toString()));
    }

    @Test
    void givenTheFrameLimit_whenReadAtTheLimit_thenTheCaptureIsValid() {
        StringBuilder text = new StringBuilder("{" + H + "," + S + ",\"frames\":[");
        for (int i = 0; i < CaptureReader.MAX_FRAMES; i++) {
            text.append(i == 0 ? "" : ",").append("[").append(i).append(",1]");
        }

        Result result = read(text.append("]}").toString());

        assertTrue(result.valid(), found(result).toString());
        assertEquals(CaptureReader.MAX_FRAMES, result.capture().frames().size);
    }

    @Test
    void givenAVersionTwoFileWithTooManyFrames_whenRead_thenTheVersionIsTheOnlyFinding() {
        StringBuilder text = new StringBuilder("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":2,\"frames\":[");
        for (int i = 0; i <= CaptureReader.MAX_FRAMES; i++) {
            text.append(i == 0 ? "" : ",").append("[0,1]");
        }

        assertEquals(List.of("unsupported_version@/formatVersion"), found(text.append("]}").toString()));
    }

    @Test
    void givenMarkersAndScenesAtAndOverTheirLimits_whenRead_thenTheLimitsAreExact() {
        StringBuilder scenes = new StringBuilder();
        for (int i = 0; i < 33; i++) {
            scenes.append(i == 0 ? "" : ",").append("\"s").append(i).append("\"");
        }
        String upTo32 = scenes.substring(0, scenes.lastIndexOf(",")) ;
        assertTrue(read("{" + H + ",\"scenes\":[" + upTo32 + "],\"markers\":[[0,0]],\"frames\":[]}").valid());
        assertEquals(
                List.of("too_many_items@/scenes"),
                found("{" + H + ",\"scenes\":[" + scenes + "],\"markers\":[[0,0]],\"frames\":[]}"));

        StringBuilder markers = new StringBuilder();
        for (int i = 0; i <= CaptureReader.MAX_MARKERS; i++) {
            markers.append(i == 0 ? "" : ",").append("[").append(i).append(",0]");
        }
        String atLimit = markers.substring(0, markers.lastIndexOf("],[") + 1);
        assertTrue(read("{" + H + "," + S + ",\"markers\":[" + atLimit + "],\"frames\":[]}").valid());
        assertEquals(
                List.of("too_many_items@/markers"), found("{" + H + "," + S + ",\"markers\":[" + markers + "],\"frames\":[]}"));
    }

    @Test
    void givenThirtyThreeBudgetEntries_whenRead_thenTheyAreRefused() {
        StringBuilder entries = new StringBuilder();
        for (int i = 0; i < 33; i++) {
            entries.append(i == 0 ? "" : ",").append("{\"id\":\"a\"}");
        }

        List<String> found = found("{" + H + "," + S + ",\"budget\":{\"scenes\":[" + entries + "]},\"frames\":[]}");

        assertEquals("too_many_items@/budget/scenes", found.get(0));
        assertTrue(found.contains("duplicate_name@/budget/scenes/1/id"), found.toString());
    }

    // ---- format first, structure before rows -----------------------------------------------------------

    @Test
    void givenWrongOrMissingFormat_whenRead_thenItIsTheOnlyFinding() {
        assertEquals(List.of("missing_member@/format"), found("{\"formatVersion\":1,\"nonsense\":1,\"frames\":5}"));
        assertEquals(List.of("missing_member@/formatVersion"), found("{\"format\":\"shipcheck.perf-capture\",\"frames\":5}"));
        assertEquals(List.of("wrong_type@/format"), found("{\"format\":1,\"formatVersion\":1}"));
        assertEquals(List.of("wrong_type@/formatVersion"), found("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":\"1\"}"));
        assertEquals(List.of("invalid_value@/formatVersion"), found("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1.0}"));
        assertEquals(List.of("invalid_value@/formatVersion"), found("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":-1}"));
        assertEquals(List.of("unsupported_version@/formatVersion"), found("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":0}"));
    }

    @Test
    void givenAProblemInFramesBeforeOneInTheStructure_whenRead_thenTheStructureComesFirstThenMarkersThenFrames() {
        assertEquals(
                List.of("unknown_member@/nonsense", "invalid_reference@/markers/0/1", "wrong_type@/frames/0"),
                found("{" + H + ",\"frames\":[5],\"markers\":[[0,3]],\"scenes\":[\"a\",\"b\"],\"nonsense\":1}"));
    }

    @Test
    void givenARowCheckedBeforeTheMembersItNeeds_whenRead_thenTheOrderOfTheMembersDoesNotMatter() {
        Result result = read("{" + H + ",\"frames\":[[1,10,5]],\"metrics\":[\"drawCalls\"],\"markers\":[[0,1]],\"scenes\":[\"a\",\"b\"]}");

        assertTrue(result.valid(), found(result).toString());
        assertEquals(5, result.capture().frames().drawCalls[0]);
    }

    // ---- the integer grammar ----------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"-1", "1.0", "1e3", "1E3", "01", "00", "+1", "9007199254740992", "12345678901234567", ".5", "0x10"})
    void givenANumberThatIsNotANonNegativeInteger_whenUsedAsATime_thenItIsInvalidValue(String number) {
        List<String> found = found("{" + H + "," + S + ",\"frames\":[[" + number + ",10]]}");

        assertEquals(1, found.size(), found.toString());
        assertTrue(found.get(0).endsWith("@/frames/0/0") || found.get(0).startsWith("syntax@"), found.toString());
    }

    @Test
    void givenTheEdgesOfEveryRange_whenRead_thenTheLargestIsValidAndOneOverIsNot() {
        assertTrue(read("{" + H + "," + S + ",\"frames\":[[9007199254740991,60000000]]}").valid());
        assertEquals(List.of("invalid_value@/frames/0/1"), found("{" + H + "," + S + ",\"frames\":[[1,60000001]]}"));
        assertEquals(List.of("invalid_value@/frames/0/0"), found("{" + H + "," + S + ",\"frames\":[[9007199254740992,1]]}"));
        assertTrue(read("{" + H + "," + S + ",\"metrics\":[\"drawCalls\"],\"frames\":[[0,1,100000000]]}").valid());
        assertEquals(
                List.of("invalid_value@/frames/0/2"),
                found("{" + H + "," + S + ",\"metrics\":[\"drawCalls\"],\"frames\":[[0,1,100000001]]}"));
        assertTrue(read("{" + H + "," + S + ",\"metrics\":[\"memoryBytes\"],\"frames\":[[0,1,1099511627775]]}").valid());
        assertEquals(
                List.of("invalid_value@/frames/0/2"),
                found("{" + H + "," + S + ",\"metrics\":[\"memoryBytes\"],\"frames\":[[0,1,1099511627776]]}"));
        assertTrue(read("{" + H + "," + S + ",\"frames\":[[0,1]],\"x-n\":" + "1".repeat(1000) + "}").valid());
        assertEquals(List.of("too_long@"), found("{" + H + "," + S + ",\"frames\":[[0,1]],\"x-n\":" + "1".repeat(1001) + "}"));
    }

    @Test
    void givenEveryBudgetMember_whenAtItsEdges_thenTheRangesAreTheOnesOfSection32() {
        String[][] edges = {
            {"minFps", "1", "1000"},
            {"sustainMs", "0", "600000"},
            {"spikeMs", "1", "60000"},
            {"maxSpikes", "0", "1000000"},
            {"maxDrawCalls", "1", "100000000"},
            {"maxMemoryMiB", "1", "1048576"},
            {"maxMemoryGrowthMiBPerMin", "1", "1048576"},
        };
        for (String[] edge : edges) {
            for (String valid : List.of(edge[1], edge[2])) {
                assertTrue(
                        read("{" + H + "," + S + ",\"budget\":{\"default\":{\"" + edge[0] + "\":" + valid + "}},\"frames\":[]}").valid(),
                        edge[0] + " " + valid);
            }
            long over = Long.parseLong(edge[2]) + 1;
            assertEquals(
                    List.of("invalid_value@/budget/default/" + edge[0]),
                    found("{" + H + "," + S + ",\"budget\":{\"default\":{\"" + edge[0] + "\":" + over + "}},\"frames\":[]}"));
            assertEquals(
                    List.of("wrong_type@/budget/default/" + edge[0]),
                    found("{" + H + "," + S + ",\"budget\":{\"default\":{\"" + edge[0] + "\":\"1\"}},\"frames\":[]}"));
        }
        assertEquals(
                List.of("invalid_value@/budget/default/minFps"),
                found("{" + H + "," + S + ",\"budget\":{\"default\":{\"minFps\":1.5}},\"frames\":[]}"));
    }

    // ---- the types of the members -------------------------------------------------------------------------

    @Test
    void givenMembersOfTheWrongType_whenRead_thenEachIsWrongTypeAtItsPointer() {
        assertEquals(List.of("wrong_type@/capture"), found("{" + H + "," + S + ",\"capture\":[],\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/capture/name"), found("{" + H + "," + S + ",\"capture\":{\"name\":1},\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/scenes", "missing_member@/frames"), found("{" + H + ",\"scenes\":5}"));
        assertEquals(List.of("wrong_type@/scenes/0"), found("{" + H + ",\"scenes\":[1],\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/metrics"), found("{" + H + "," + S + ",\"metrics\":{},\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/metrics/0"), found("{" + H + "," + S + ",\"metrics\":[[]],\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/budget"), found("{" + H + "," + S + ",\"budget\":[],\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/budget/default"), found("{" + H + "," + S + ",\"budget\":{\"default\":1},\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/budget/scenes"), found("{" + H + "," + S + ",\"budget\":{\"scenes\":{}},\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/budget/scenes/0"), found("{" + H + "," + S + ",\"budget\":{\"scenes\":[1]},\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/budget/scenes/0/id"), found("{" + H + "," + S + ",\"budget\":{\"scenes\":[{\"id\":1}]},\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/markers"), found("{" + H + "," + S + ",\"markers\":{},\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/frames"), found("{" + H + "," + S + ",\"frames\":{}}"));
        assertEquals(List.of("wrong_type@/markers/0", "wrong_type@/frames/0"), found("{" + H + "," + S + ",\"markers\":[1],\"frames\":[1]}"));
        assertEquals(
                List.of("wrong_type@/markers/0/0", "wrong_type@/frames/0/1"),
                found("{" + H + "," + S + ",\"markers\":[[null,0]],\"frames\":[[1,[2]]]}"));
    }

    @Test
    void givenBudgetEntriesThatNameScenesBadly_whenRead_thenMissingDuplicateAndUnknownAreFindings() {
        assertEquals(
                List.of("missing_member@/budget/scenes/0/id"),
                found("{" + H + "," + S + ",\"budget\":{\"scenes\":[{\"minFps\":30}]},\"frames\":[]}"));
        assertEquals(
                List.of("duplicate_name@/budget/scenes/1/id"),
                found("{" + H + "," + S + ",\"budget\":{\"scenes\":[{\"id\":\"a\"},{\"id\":\"a\"}]},\"frames\":[]}"));
        assertEquals(
                List.of("unknown_member@/budget/default/id"),
                found("{" + H + "," + S + ",\"budget\":{\"default\":{\"id\":\"a\"}},\"frames\":[]}"));
        assertEquals(
                List.of("unknown_member@/budget/other"),
                found("{" + H + "," + S + ",\"budget\":{\"other\":1},\"frames\":[]}"));
        assertEquals(List.of("unknown_member@/capture/os"), found("{" + H + "," + S + ",\"capture\":{\"os\":\"x\"},\"frames\":[]}"));
        assertEquals(List.of("unknown_member@/frame"), found("{" + H + "," + S + ",\"frames\":[],\"frame\":[]}"));
    }

    @Test
    void givenABudgetThatNamesAScene_whenTheScenesHaveAProblem_thenNoReferenceIsJudged() {
        assertEquals(
                List.of("invalid_value@/scenes/0"),
                found("{" + H + ",\"scenes\":[\"Bad\"],\"budget\":{\"scenes\":[{\"id\":\"a\"}]},\"frames\":[]}"));
    }

    @Test
    void givenBudgetEntriesForTwoScenes_whenRead_thenEachIsKeptByTheIndexOfItsScene() {
        Result result = read("{" + H + ",\"scenes\":[\"a\",\"b\",\"c\"],\"markers\":[[0,0]],"
                + "\"budget\":{\"scenes\":[{\"id\":\"c\",\"maxSpikes\":3},{\"id\":\"b\",\"spikeMs\":50}]},\"frames\":[]}");

        assertTrue(result.valid(), found(result).toString());
        assertEquals(new BudgetEntry(null, null, null, 3, null, null, null), result.capture().budget().scenes().get(2));
        assertEquals(new BudgetEntry(null, null, 50, null, null, null, null), result.capture().budget().scenes().get(1));
        assertNull(result.capture().budget().defaults());
    }

    @Test
    void givenLabelsAtTheirLimits_whenRead_thenOneToOneHundredTwentyCodePointsWithoutControlCharacters() {
        String max = "🎮".repeat(120);
        assertTrue(read("{" + H + "," + S + ",\"capture\":{\"name\":\"" + max + "\"},\"frames\":[]}").valid());
        assertEquals(List.of("invalid_value@/capture/name"), found("{" + H + "," + S + ",\"capture\":{\"name\":\"" + max + "a\"},\"frames\":[]}"));
        assertEquals(List.of("invalid_value@/capture/engine"), found("{" + H + "," + S + ",\"capture\":{\"engine\":\"\"},\"frames\":[]}"));
        assertEquals(List.of("invalid_value@/capture/hardware"), found("{" + H + "," + S + ",\"capture\":{\"hardware\":\"a\\u0001b\"},\"frames\":[]}"));
        assertEquals(List.of("too_long@"), found("{" + H + "," + S + ",\"capture\":{\"name\":\"" + "a".repeat(1025) + "\"},\"frames\":[]}"));
    }

    @Test
    void givenSceneIdsThatAreNotTokens_whenRead_thenTheyAreInvalidValue() {
        for (String id : List.of("", "A", "1a", "a-b", "a b", "a".repeat(33), "é")) {
            assertEquals(
                    List.of("invalid_value@/scenes/0"),
                    found("{" + H + ",\"scenes\":[\"" + id + "\"],\"frames\":[]}"),
                    id);
        }
        assertTrue(read("{" + H + ",\"scenes\":[\"" + "a".repeat(32) + "\"],\"frames\":[]}").valid());
        assertEquals(List.of("invalid_value@/scenes"), found("{" + H + ",\"scenes\":[],\"frames\":[]}"));
    }

    @Test
    void givenRowsOfTheWrongShape_whenRead_thenTheLengthAndTheTypesAreJudged() {
        assertEquals(List.of("invalid_value@/frames/0"), found("{" + H + "," + S + ",\"frames\":[[1]]}"));
        assertEquals(List.of("invalid_value@/frames/0"), found("{" + H + "," + S + ",\"metrics\":[\"drawCalls\"],\"frames\":[[1,10]]}"));
        assertEquals(List.of("invalid_value@/markers/0"), found("{" + H + "," + S + ",\"markers\":[[1]],\"frames\":[]}"));
        assertEquals(List.of("invalid_value@/markers/0/0"), found("{" + H + "," + S + ",\"markers\":[[1.5,0]],\"frames\":[]}"));
        assertEquals(List.of("invalid_value@/markers/0/1"), found("{" + H + "," + S + ",\"markers\":[[1,-1]],\"frames\":[]}"));
        assertEquals(List.of("wrong_type@/frames/0/1"), found("{" + H + "," + S + ",\"frames\":[[1,true]]}"));
    }

    @Test
    void givenMarkersAtTheSameTime_whenRead_thenTheyAreLegalAndKeptInOrder() {
        Result result = read("{" + H + ",\"scenes\":[\"a\",\"b\"],\"markers\":[[5,0],[5,1]],\"frames\":[[5,1]]}");

        assertTrue(result.valid(), found(result).toString());
        assertEquals(2, result.capture().markers().size);
        assertEquals(1, result.capture().markers().scene[1]);
    }

    @Test
    void givenAMetricsMemberWithAProblem_whenTheRowsAreRead_thenOnlyTheTimeAndTheFrameTimeAreJudged() {
        assertEquals(
                List.of("invalid_value@/metrics/0"),
                found("{" + H + "," + S + ",\"metrics\":[\"gpu\"],\"frames\":[[1,10,5],[2,10,5,6]]}"));
        assertEquals(
                List.of("invalid_value@/metrics/0", "invalid_value@/frames/0"),
                found("{" + H + "," + S + ",\"metrics\":[\"gpu\"],\"frames\":[[1],[2,10,5,6,7]]}").subList(0, 2));
    }

    // ---- the JSON profile ----------------------------------------------------------------------------------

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
        byte[] utf16 = "{}".getBytes(StandardCharsets.UTF_16);
        assertEquals("encoding", CaptureReader.read(utf16).problems().get(0).problem().wire());
        byte[] nul = "{\"format\":\"a\u0000\"}".getBytes(StandardCharsets.UTF_8);
        assertEquals("encoding", CaptureReader.read(nul).problems().get(0).problem().wire());
        assertEquals("encoding", read("{" + H + ",\"x-a\":\"\\ud800\"}").problems().get(0).problem().wire());
        byte[] invalid = {'{', '"', (byte) 0xC3, (byte) 0x28, '"', '}'};
        assertEquals("encoding", CaptureReader.read(invalid).problems().get(0).problem().wire());
    }

    @Test
    void givenDuplicateNamesAtEveryLevel_whenRead_thenDuplicateKeyEvenInsideAnExtensionMember() {
        assertEquals(List.of("duplicate_key@/capture/name"), found("{" + H + "," + S + ",\"capture\":{\"name\":\"a\",\"name\":\"b\"},\"frames\":[]}"));
        assertEquals(List.of("duplicate_key@/x-a/b"), found("{" + H + "," + S + ",\"x-a\":{\"b\":1,\"b\":2},\"frames\":[]}"));
        assertEquals(List.of("duplicate_key@/budget/default/minFps"), found("{" + H + "," + S + ",\"budget\":{\"default\":{\"minFps\":1,\"minFps\":2}},\"frames\":[]}"));
    }

    @Test
    void givenDocumentsOverTheLimitsOfTheProfile_whenRead_thenTheyAreRefusedAtTheTokenLevel() {
        assertEquals(List.of("too_large@"), found(CaptureReader.read(new byte[CaptureReader.MAX_BYTES + 1])));
        assertEquals(List.of("too_deep@"), found("{" + H + "," + S + ",\"frames\":[[[[[[1]]]]]]}"));
        assertEquals(List.of("too_long@"), found("{" + H + "," + S + ",\"x-s\":\"" + "a".repeat(1025) + "\"}"));
        assertEquals(List.of("too_long@"), found("{" + H + "," + S + ",\"" + "n".repeat(1025) + "\":1}"));
        StringBuilder deep = new StringBuilder("{" + H + ",\"x-d\":");
        deep.append("[".repeat(100_000));
        assertEquals(List.of("too_deep@"), found(deep.toString()));
    }

    @Test
    void givenABillionElementHeader_whenRead_thenItIsAnErrorAndNotAnAllocation() {
        // a document that only claims a huge array ends in a syntax error long before anything is allocated for it
        assertEquals(List.of("syntax@"), found("{" + H + "," + S + ",\"frames\":[" + "[1,1],".repeat(10) + "[1,1"));
    }

    @Test
    void givenAnUnknownMemberWithAVeryLongName_whenRead_thenThePointerIsCutAtOneHundredTwentyEightCodePoints() {
        String name = "u".repeat(500);

        Problem problem = read("{" + H + "," + S + ",\"" + name + "\":1,\"frames\":[]}").problems().get(0);

        assertEquals("unknown_member", problem.problem().wire());
        assertEquals(128, problem.pointer().length());
        assertEquals(128, CaptureReader.cut("/" + "é".repeat(200)).codePointCount(0, 128));
        String emoji = "/" + "🎮".repeat(200);
        assertEquals(128, CaptureReader.cut(emoji).codePointCount(0, CaptureReader.cut(emoji).length()));
    }

    // ---- the stop request ----------------------------------------------------------------------------------

    @Test
    void givenAStopRequestInTheMiddleOfAHugeCapture_whenRead_thenTheReaderStopsInsideIt() {
        StringBuilder text = new StringBuilder("{" + H + "," + S + ",\"frames\":[");
        for (int i = 0; i < 100_000; i++) {
            text.append(i == 0 ? "" : ",").append("[").append(i).append(",1]");
        }
        byte[] bytes = text.append("]}").toString().getBytes(StandardCharsets.UTF_8);
        AtomicInteger looks = new AtomicInteger();

        assertThrows(InterruptedException.class, () -> CaptureReader.read(bytes, () -> looks.incrementAndGet() >= 20));

        assertEquals(20, looks.get());
        assertFalse(looks.get() > 20);
    }

    @Test
    void givenAStopRequestAtTheStartOfTheSecondReading_whenRead_thenTheStopIsNotSwallowed() {
        // the first reading looks every 8192 tokens; the structure and the rows readings look again
        StringBuilder text = new StringBuilder("{" + H + "," + S + ",\"frames\":[");
        for (int i = 0; i < 10_000; i++) {
            text.append(i == 0 ? "" : ",").append("[").append(i).append(",1]");
        }
        byte[] bytes = text.append("]}").toString().getBytes(StandardCharsets.UTF_8);
        AtomicInteger looks = new AtomicInteger();

        assertThrows(InterruptedException.class, () -> CaptureReader.read(bytes, () -> looks.incrementAndGet() > 5));
    }
}
