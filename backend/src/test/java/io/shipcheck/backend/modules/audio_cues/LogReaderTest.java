package io.shipcheck.backend.modules.audio_cues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.modules.audio_cues.AudioLog.Cue;
import io.shipcheck.backend.modules.audio_cues.LogReader.Problem;
import io.shipcheck.backend.modules.audio_cues.LogReader.Result;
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
 * The reader of docs/audio-cues.md, section 2: the strict JSON profile, the structure, the catalogue, the rows and their
 * limits. {@code H}, {@code C}, {@code V} and {@code E} are the fragments of section 8.6.
 */
@Tag("unit")
class LogReaderTest {

    private static final String H = "\"format\":\"shipcheck.audio-cues\",\"formatVersion\":1";
    private static final String C = "\"cues\":[{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"v\"]}]";
    private static final String V = "\"visuals\":[\"v\"]";
    private static final String E = "\"audioEvents\":[],\"visualEvents\":[]";

    private static Result read(String document) {
        return LogReader.read(document.getBytes(StandardCharsets.UTF_8));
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

    private static String cue(String members) {
        return "\"cues\":[{" + members + "}]";
    }

    private static String doc(String... members) {
        return "{" + H + "," + String.join(",", members) + "}";
    }

    // ---- the valid log -------------------------------------------------------------------------------

    @Test
    void givenTheSmallestUsefulLog_whenRead_thenItIsValidAndEverythingIsKept() {
        Result result = read("{ \"format\": \"shipcheck.audio-cues\", \"formatVersion\": 1,\n"
                + "  \"log\": { \"name\": \"Tutorial, first try\", \"engine\": \"godot 4.4\", \"build\": \"0.2.1\" },\n"
                + "  \"cues\": [ { \"id\": \"enemy_footstep_near\", \"role\": \"gameplay\", \"alternatives\": [\"radar_ping\"], \"directional\": true },\n"
                + "              { \"id\": \"ambient_wind\", \"role\": \"flavor\", \"alternatives\": [] } ],\n"
                + "  \"visuals\": [\"radar_ping\"],\n"
                + "  \"audioEvents\": [ [1000000, 0, 3], [1500000, 1, 0], [3000000, 0, 7] ],\n"
                + "  \"visualEvents\": [ [1050000, 0, 3] ] }\n");

        assertTrue(result.valid(), found(result).toString());
        AudioLog log = result.log();
        assertEquals("Tutorial, first try", log.name());
        assertEquals("godot 4.4", log.engine());
        assertEquals("0.2.1", log.build());
        assertEquals(List.of("radar_ping"), log.visuals());
        Cue footstep = log.cues().get(0);
        assertEquals("enemy_footstep_near", footstep.id());
        assertTrue(footstep.gameplay());
        assertTrue(footstep.directional());
        assertEquals(0, footstep.windowMs());
        assertEquals(1, footstep.alternatives().length);
        assertFalse(log.cues().get(1).gameplay());
        assertFalse(log.cues().get(1).directional());
        assertEquals(3, log.audio().size);
        assertEquals(3_000_000, log.audio().time[2]);
        assertEquals(1, log.audio().cue[1]);
        assertEquals(7, log.audio().direction[2]);
        assertEquals(1, log.visual().size);
        assertEquals(1_050_000, log.visual().time[0]);
        assertEquals(3, log.visual().direction[0]);
    }

    @Test
    void givenACueWithItsOwnWindow_whenRead_thenItIsKept() {
        Result result = read(doc(cue("\"id\":\"d\",\"role\":\"gameplay\",\"alternatives\":[],\"windowMs\":500"), V, E));

        assertTrue(result.valid(), found(result).toString());
        assertEquals(500, result.log().cues().get(0).windowMs());
    }

    @Test
    void givenAValidLogWithNothingInIt_whenRead_thenItIsValidWithNoEvent() {
        Result result = read(doc(C, V, E));

        assertTrue(result.valid(), found(result).toString());
        assertEquals(0, result.log().audio().size);
        assertEquals(0, result.log().visual().size);
        assertNull(result.log().name());
    }

    @Test
    void givenNoVisualAtAll_whenRead_thenItIsValid() {
        Result result = read(doc(cue("\"id\":\"a\",\"role\":\"flavor\",\"alternatives\":[]"), "\"visuals\":[]", E));

        assertTrue(result.valid(), found(result).toString());
    }

    @Test
    void givenEqualTimes_whenRead_thenTheyAreLegalAndKeptInOrder() {
        Result result = read(doc(C, V, "\"audioEvents\":[[5,0,0],[5,0,0]],\"visualEvents\":[[5,0,0],[5,0,0]]"));

        assertTrue(result.valid(), found(result).toString());
        assertEquals(2, result.log().audio().size);
        assertEquals(2, result.log().visual().size);
    }

    @Test
    void givenAByteOrderMark_whenRead_thenItIsSkipped() {
        byte[] body = doc(C, V, E).getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[body.length + 3];
        bytes[0] = (byte) 0xEF;
        bytes[1] = (byte) 0xBB;
        bytes[2] = (byte) 0xBF;
        System.arraycopy(body, 0, bytes, 3, body.length);

        assertTrue(LogReader.read(bytes).valid());
    }

    @Test
    void givenExtensionMembersAtEveryLevel_whenRead_thenTheyAreIgnored() {
        Result result = read(doc(
                "\"x-a\":[1,{\"b\":2}]",
                "\"log\":{\"x-n\":1,\"name\":\"n\"}",
                "\"cues\":[{\"x-c\":[1],\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[]}]",
                V,
                E));

        assertTrue(result.valid(), found(result).toString());
        assertEquals("n", result.log().name());
    }

    @Test
    void givenMembersInAnyOrder_whenRead_thenTheOrderDoesNotMatter() {
        Result result = read(doc(
                "\"visualEvents\":[[1,0,2]]",
                "\"audioEvents\":[[1,0,1]]",
                "\"visuals\":[\"v\"]",
                "\"cues\":[{\"alternatives\":[\"v\"],\"directional\":true,\"role\":\"gameplay\",\"id\":\"a\"}]"));

        assertTrue(result.valid(), found(result).toString());
        assertEquals(1, result.log().audio().direction[0]);
    }

    // ---- the documents of 8.6 ------------------------------------------------------------------------

    static Stream<Arguments> documentsThatAreNotValid() {
        String directionalCue = "\"cues\":[{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[],\"directional\":true}]";
        String plain = "\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[]";
        return Stream.of(
                Arguments.of("", List.of("syntax@")),
                Arguments.of("{ \"format\": ", List.of("syntax@")),
                Arguments.of("[]", List.of("wrong_type@")),
                Arguments.of("{\"format\":\"other\",\"formatVersion\":1}", List.of("invalid_value@/format")),
                Arguments.of(
                        "{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":2,\"audioEvents\":[[true]]}",
                        List.of("unsupported_version@/formatVersion")),
                Arguments.of(
                        "{" + H + "}",
                        List.of("missing_member@/cues", "missing_member@/visuals", "missing_member@/audioEvents", "missing_member@/visualEvents")),
                Arguments.of(doc("\"cues\":[]", V, E), List.of("invalid_value@/cues")),
                Arguments.of(doc(cue("\"id\":\"A\",\"role\":\"gameplay\",\"alternatives\":[]"), V, E), List.of("invalid_value@/cues/0/id")),
                Arguments.of(
                        doc("\"cues\":[{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[]},{\"id\":\"a\",\"role\":\"flavor\",\"alternatives\":[]}]", V, E),
                        List.of("duplicate_name@/cues/1/id")),
                Arguments.of(doc(cue("\"id\":\"a\",\"alternatives\":[]"), V, E), List.of("missing_member@/cues/0/role")),
                Arguments.of(doc(cue("\"id\":\"a\",\"role\":\"critical\",\"alternatives\":[]"), V, E), List.of("invalid_value@/cues/0/role")),
                Arguments.of(doc(cue("\"id\":\"a\",\"role\":\"gameplay\""), V, E), List.of("missing_member@/cues/0/alternatives")),
                Arguments.of(doc(cue("\"role\":\"gameplay\",\"alternatives\":[]"), V, E), List.of("missing_member@/cues/0/id")),
                Arguments.of(
                        doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"zz\"]"), V, E),
                        List.of("invalid_reference@/cues/0/alternatives/0")),
                Arguments.of(
                        doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"v\",\"v\"]"), V, E),
                        List.of("duplicate_name@/cues/0/alternatives/1")),
                Arguments.of(
                        doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[1]"), V, E),
                        List.of("wrong_type@/cues/0/alternatives/0")),
                Arguments.of(
                        doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":\"v\""), V, E),
                        List.of("wrong_type@/cues/0/alternatives")),
                Arguments.of(doc(cue(plain + ",\"directional\":\"yes\""), V, E), List.of("wrong_type@/cues/0/directional")),
                Arguments.of(doc(cue(plain + ",\"windowMs\":0"), V, E), List.of("invalid_value@/cues/0/windowMs")),
                Arguments.of(doc(cue(plain + ",\"windowMs\":10001"), V, E), List.of("invalid_value@/cues/0/windowMs")),
                Arguments.of(doc(cue(plain + ",\"windowMs\":\"5\""), V, E), List.of("wrong_type@/cues/0/windowMs")),
                Arguments.of(doc(cue(plain + ",\"colour\":1"), V, E), List.of("unknown_member@/cues/0/colour")),
                Arguments.of(doc(C, "\"visuals\":[\"v\",\"v\"]", E), List.of("duplicate_name@/visuals/1")),
                Arguments.of(doc(C, "\"visuals\":[\"V\"]", E), List.of("invalid_value@/visuals/0")),
                Arguments.of(doc(C, "\"visuals\":[1]", E), List.of("wrong_type@/visuals/0")),
                Arguments.of(doc(C, "\"visuals\":{}", E), List.of("wrong_type@/visuals")),
                Arguments.of(doc(C, V, "\"audioEvents\":[[0,1,0]],\"visualEvents\":[]"), List.of("invalid_reference@/audioEvents/0/1")),
                Arguments.of(doc(C, V, "\"audioEvents\":[[5,0,0],[4,0,0]],\"visualEvents\":[]"), List.of("time_order@/audioEvents/1/0")),
                Arguments.of(doc(directionalCue, V, "\"audioEvents\":[[1,0,0]],\"visualEvents\":[]"), List.of("invalid_value@/audioEvents/0/2")),
                Arguments.of(doc(C, V, "\"audioEvents\":[[1,0,3]],\"visualEvents\":[]"), List.of("invalid_value@/audioEvents/0/2")),
                Arguments.of(doc(C, V, "\"audioEvents\":[[1,0,9]],\"visualEvents\":[]"), List.of("invalid_value@/audioEvents/0/2")),
                Arguments.of(doc(C, V, "\"audioEvents\":[[1,0]],\"visualEvents\":[]"), List.of("invalid_value@/audioEvents/0")),
                Arguments.of(doc(C, V, "\"audioEvents\":[5],\"visualEvents\":[]"), List.of("wrong_type@/audioEvents/0")),
                Arguments.of(
                        doc(C, V, "\"audioEvents\":[[1.5,0,0],[2,-1,0],[3,\"x\",0]],\"visualEvents\":[]"),
                        List.of("invalid_value@/audioEvents/0/0", "invalid_value@/audioEvents/1/1", "wrong_type@/audioEvents/2/1")),
                Arguments.of(doc(C, V, "\"audioEvents\":[],\"visualEvents\":[[1,1,0]]"), List.of("invalid_reference@/visualEvents/0/1")),
                Arguments.of(doc(C, V, "\"audioEvents\":[],\"visualEvents\":[[1,0,9]]"), List.of("invalid_value@/visualEvents/0/2")),
                Arguments.of(doc(C, V, "\"audioEvents\":[],\"visualEvents\":[[2,0,0],[1,0,0]]"), List.of("time_order@/visualEvents/1/0")),
                Arguments.of(doc(C, V, "\"audioEvents\":[],\"visualEvents\":[[1,0]]"), List.of("invalid_value@/visualEvents/0")),
                Arguments.of(doc(C, V, "\"audioEvents\":[],\"visualEvents\":[[1,0,null]]"), List.of("wrong_type@/visualEvents/0/2")),
                Arguments.of(doc(C, V, "\"audioEvents\":[],\"audioEvents\":[],\"visualEvents\":[]"), List.of("duplicate_key@/audioEvents")),
                Arguments.of(doc(C, V, E, "\"log\":{\"name\":\"\"}"), List.of("invalid_value@/log/name")),
                Arguments.of(doc(C, V, E, "\"log\":{\"mood\":\"x\"}"), List.of("unknown_member@/log/mood")),
                Arguments.of(doc(C, V, E, "\"log\":[]"), List.of("wrong_type@/log")),
                Arguments.of(doc(C, V, E, "\"colour\":1"), List.of("unknown_member@/colour")),
                Arguments.of(doc("\"cues\":5", V, E), List.of("wrong_type@/cues")),
                Arguments.of(doc("\"cues\":[5]", V, E), List.of("wrong_type@/cues/0")),
                Arguments.of(doc(C, V, "\"audioEvents\":{},\"visualEvents\":5"), List.of("wrong_type@/audioEvents", "wrong_type@/visualEvents")),
                Arguments.of(doc(C, V, E, "\"x-a\":[[[[[[1]]]]]]"), List.of("too_deep@")));
    }

    @ParameterizedTest
    @MethodSource("documentsThatAreNotValid")
    void givenADocumentOfSection86_whenRead_thenTheFindingsAreTheOnesOfTheTable(String document, List<String> expected) {
        assertEquals(expected, found(document));
    }

    private static String badRows(int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            text.append(i == 0 ? "" : ",").append("[\"a\",0,0]");
        }
        return text.toString();
    }

    @Test
    void givenTwentyFiveBadRows_whenRead_thenTwentyAreReportedAndAMarker() {
        List<String> found = found(doc(C, V, "\"visualEvents\":[]", "\"audioEvents\":[" + badRows(25) + "]"));

        assertEquals(21, found.size());
        assertEquals("wrong_type@/audioEvents/0/0", found.get(0));
        assertEquals("wrong_type@/audioEvents/19/0", found.get(19));
        assertEquals("more_problems@", found.get(20));
    }

    @Test
    void givenBadRowsInBothArrays_whenRead_thenTheAudioOnesComeFirstAndTheCapAppliesToTheWhole() {
        List<String> found = found(doc(C, V, "\"audioEvents\":[" + badRows(15) + "]", "\"visualEvents\":[" + badRows(15) + "]"));

        assertEquals(21, found.size());
        assertEquals("wrong_type@/audioEvents/14/0", found.get(14));
        assertEquals("wrong_type@/visualEvents/0/0", found.get(15));
        assertEquals("wrong_type@/visualEvents/4/0", found.get(19));
        assertEquals("more_problems@", found.get(20));
    }

    @Test
    void givenManyProblemsInTheStructure_whenRead_thenTheCapEndsTheReadWithAMarker() {
        StringBuilder cues = new StringBuilder();
        for (int i = 0; i < 25; i++) {
            cues.append(i == 0 ? "" : ",").append("{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[]}");
        }
        List<String> found = found(doc("\"cues\":[" + cues + "]", V, E));

        assertEquals(21, found.size());
        assertEquals("duplicate_name@/cues/1/id", found.get(0));
        assertEquals("more_problems@", found.get(20));
    }

    private static String rows(int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            text.append(i == 0 ? "" : ",").append("[").append(i).append(",0,0]");
        }
        return text.toString();
    }

    @Test
    void givenOneHundredThousandAndOneAudioEvents_whenRead_thenTheEventsAreRefusedAndNoneIsKept() {
        assertEquals(
                List.of("too_many_items@/audioEvents"),
                found(doc(C, V, "\"visualEvents\":[]", "\"audioEvents\":[" + rows(LogReader.MAX_AUDIO_EVENTS + 1) + "]")));
    }

    @Test
    void givenOneHundredFiftyThousandAndOneVisualEvents_whenRead_thenTheEventsAreRefused() {
        assertEquals(
                List.of("too_many_items@/visualEvents"),
                found(doc(C, V, "\"audioEvents\":[]", "\"visualEvents\":[" + rows(LogReader.MAX_VISUAL_EVENTS + 1) + "]")));
    }

    @Test
    void givenTheEventCaps_whenReadAtTheCaps_thenTheLogIsValid() {
        Result result = read(doc(
                C, V, "\"audioEvents\":[" + rows(LogReader.MAX_AUDIO_EVENTS) + "]", "\"visualEvents\":[" + rows(LogReader.MAX_VISUAL_EVENTS) + "]"));

        assertTrue(result.valid(), found(result).toString());
        assertEquals(LogReader.MAX_AUDIO_EVENTS, result.log().audio().size);
        assertEquals(LogReader.MAX_VISUAL_EVENTS, result.log().visual().size);
    }

    @Test
    void givenAVersionTwoFileWithTooManyAudioEvents_whenRead_thenTheVersionIsTheOnlyFinding() {
        String text = "{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":2,\"audioEvents\":[" + rows(LogReader.MAX_AUDIO_EVENTS + 1) + "]}";

        assertEquals(List.of("unsupported_version@/formatVersion"), found(text));
    }

    @Test
    void givenCuesAndVisualsAtAndOverTheirLimits_whenRead_thenTheLimitsAreExact() {
        StringBuilder cues = new StringBuilder();
        for (int i = 0; i < 65; i++) {
            cues.append(i == 0 ? "" : ",").append("{\"id\":\"c").append(i).append("\",\"role\":\"flavor\",\"alternatives\":[]}");
        }
        String upTo64 = cues.substring(0, cues.lastIndexOf(",{"));
        assertTrue(read(doc("\"cues\":[" + upTo64 + "]", "\"visuals\":[]", E)).valid());
        assertEquals(List.of("too_many_items@/cues"), found(doc("\"cues\":[" + cues + "]", "\"visuals\":[]", E)));

        StringBuilder visuals = new StringBuilder();
        for (int i = 0; i < 65; i++) {
            visuals.append(i == 0 ? "" : ",").append("\"v").append(i).append("\"");
        }
        String visualsUpTo64 = visuals.substring(0, visuals.lastIndexOf(","));
        Result atLimit = read(doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"v63\"]"), "\"visuals\":[" + visualsUpTo64 + "]", E));
        assertTrue(atLimit.valid(), found(atLimit).toString());
        assertEquals(64, atLimit.log().visuals().size());
        assertEquals(63, atLimit.log().cues().get(0).alternatives()[0]);
        assertEquals(
                List.of("too_many_items@/visuals"),
                found(doc(cue("\"id\":\"a\",\"role\":\"flavor\",\"alternatives\":[]"), "\"visuals\":[" + visuals + "]", E)));
    }

    @Test
    void givenAlternativesAtAndOverTheirLimit_whenRead_thenSixteenAreValidAndSeventeenAreNot() {
        StringBuilder visuals = new StringBuilder();
        StringBuilder alternatives = new StringBuilder();
        for (int i = 0; i < 17; i++) {
            visuals.append(i == 0 ? "" : ",").append("\"v").append(i).append("\"");
            alternatives.append(i == 0 ? "" : ",").append("\"v").append(i).append("\"");
        }
        String sixteen = alternatives.substring(0, alternatives.lastIndexOf(","));

        assertTrue(read(doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[" + sixteen + "]"), "\"visuals\":[" + visuals + "]", E)).valid());
        assertEquals(
                List.of("too_many_items@/cues/0/alternatives"),
                found(doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[" + alternatives + ",\"v17\"]"), "\"visuals\":[" + visuals + "]", E)));
    }

    // ---- format first, structure before rows -----------------------------------------------------------

    @Test
    void givenWrongOrMissingFormat_whenRead_thenItIsTheOnlyFinding() {
        assertEquals(List.of("missing_member@/format"), found("{\"formatVersion\":1,\"nonsense\":1,\"audioEvents\":5}"));
        assertEquals(List.of("missing_member@/formatVersion"), found("{\"format\":\"shipcheck.audio-cues\",\"audioEvents\":5}"));
        assertEquals(List.of("wrong_type@/format"), found("{\"format\":1,\"formatVersion\":1}"));
        assertEquals(List.of("wrong_type@/formatVersion"), found("{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":\"1\"}"));
        assertEquals(List.of("invalid_value@/formatVersion"), found("{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":1.0}"));
        assertEquals(List.of("invalid_value@/formatVersion"), found("{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":-1}"));
        assertEquals(List.of("unsupported_version@/formatVersion"), found("{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":0}"));
    }

    @Test
    void givenAProblemInTheEventsBeforeOneInTheStructure_whenRead_thenTheStructureComesFirstThenAudioThenVisual() {
        assertEquals(
                List.of("unknown_member@/nonsense", "invalid_reference@/audioEvents/0/1", "invalid_reference@/visualEvents/0/1"),
                found(doc("\"visualEvents\":[[0,3,0]]", "\"audioEvents\":[[0,5,0]]", C, V, "\"nonsense\":1")));
    }

    // ---- the integer grammar ----------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"-1", "1.0", "1e3", "1E3", "01", "00", "+1", "9007199254740992", "12345678901234567", ".5", "0x10"})
    void givenANumberThatIsNotANonNegativeInteger_whenUsedAsATime_thenItIsInvalidValue(String number) {
        List<String> found = found(doc(C, V, "\"audioEvents\":[[" + number + ",0,0]],\"visualEvents\":[]"));

        assertEquals(1, found.size(), found.toString());
        assertTrue(found.get(0).endsWith("@/audioEvents/0/0") || found.get(0).startsWith("syntax@"), found.toString());
    }

    @Test
    void givenTheEdgesOfEveryRange_whenRead_thenTheLargestIsValidAndOneOverIsNot() {
        assertTrue(read(doc(C, V, "\"audioEvents\":[[9007199254740991,0,0]],\"visualEvents\":[[9007199254740991,0,8]]")).valid());
        assertEquals(
                List.of("invalid_value@/audioEvents/0/0"),
                found(doc(C, V, "\"audioEvents\":[[9007199254740992,0,0]],\"visualEvents\":[]")));
        assertEquals(
                List.of("invalid_reference@/audioEvents/0/1"),
                found(doc(C, V, "\"audioEvents\":[[0,9007199254740991,0]],\"visualEvents\":[]")));
        assertEquals(
                List.of("invalid_value@/visualEvents/0/2"),
                found(doc(C, V, "\"audioEvents\":[],\"visualEvents\":[[0,0,9007199254740991]]")));
        assertTrue(read(doc(C, V, E, "\"x-n\":" + "1".repeat(1000))).valid());
        assertEquals(List.of("too_long@"), found(doc(C, V, E, "\"x-n\":" + "1".repeat(1001))));
        assertTrue(read(doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[],\"windowMs\":1"), V, E)).valid());
        assertTrue(read(doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[],\"windowMs\":10000"), V, E)).valid());
    }

    @Test
    void givenADirectionAndTheCatalogue_whenTheyAgree_thenTheRowIsValidAndWhenTheyDisagreeItIsNot() {
        String both = "\"cues\":[{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[],\"directional\":true},"
                + "{\"id\":\"b\",\"role\":\"gameplay\",\"alternatives\":[],\"directional\":false}]";

        assertTrue(read(doc(both, V, "\"audioEvents\":[[1,0,1],[2,0,8],[3,1,0]],\"visualEvents\":[]")).valid());
        assertEquals(
                List.of("invalid_value@/audioEvents/0/2", "invalid_value@/audioEvents/1/2"),
                found(doc(both, V, "\"audioEvents\":[[1,0,0],[2,1,4]],\"visualEvents\":[]")));
    }

    @Test
    void givenACueWhoseDirectionalMemberIsWrong_whenARowUsesIt_thenOnlyTheMemberIsReported() {
        assertEquals(
                List.of("wrong_type@/cues/0/directional"),
                found(doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[],\"directional\":1"), V, "\"audioEvents\":[[1,0,3]],\"visualEvents\":[]")));
    }

    @Test
    void givenAlternativesAndVisualsThatHaveAProblem_whenRead_thenNoReferenceIsJudged() {
        assertEquals(
                List.of("invalid_value@/visuals/0"),
                found(doc(cue("\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"x\"]"), "\"visuals\":[\"X\"]", E)));
        assertEquals(List.of("missing_member@/visuals"), found(doc(C, "\"audioEvents\":[],\"visualEvents\":[]")));
    }

    @Test
    void givenIdsThatAreNotIds_whenRead_thenTheyAreInvalidValue() {
        for (String id : List.of("", "A", "1a", "a-b", "a b", "a".repeat(41), "é")) {
            assertEquals(
                    List.of("invalid_value@/cues/0/id"),
                    found(doc(cue("\"id\":\"" + id + "\",\"role\":\"flavor\",\"alternatives\":[]"), "\"visuals\":[]", E)),
                    id);
        }
        assertTrue(read(doc(cue("\"id\":\"" + "a".repeat(40) + "\",\"role\":\"flavor\",\"alternatives\":[]"), "\"visuals\":[]", E)).valid());
        assertEquals(List.of("wrong_type@/cues/0/id"), found(doc(cue("\"id\":1,\"role\":\"flavor\",\"alternatives\":[]"), "\"visuals\":[]", E)));
        assertEquals(List.of("wrong_type@/cues/0/role"), found(doc(cue("\"id\":\"a\",\"role\":1,\"alternatives\":[]"), "\"visuals\":[]", E)));
    }

    @Test
    void givenACueAndAVisualWithTheSameSpelling_whenRead_thenTheyAreTwoNamespaces() {
        Result result = read(doc(cue("\"id\":\"v\",\"role\":\"gameplay\",\"alternatives\":[\"v\"]"), V, E));

        assertTrue(result.valid(), found(result).toString());
    }

    @Test
    void givenLabelsAtTheirLimits_whenRead_thenOneToOneHundredTwentyCodePointsWithoutControlCharacters() {
        String max = "🎮".repeat(120);
        assertTrue(read(doc("\"log\":{\"name\":\"" + max + "\"}", C, V, E)).valid());
        assertEquals(List.of("invalid_value@/log/name"), found(doc("\"log\":{\"name\":\"" + max + "a\"}", C, V, E)));
        assertEquals(List.of("invalid_value@/log/engine"), found(doc("\"log\":{\"engine\":\"\"}", C, V, E)));
        assertEquals(List.of("invalid_value@/log/build"), found(doc("\"log\":{\"build\":\"a\\u0001b\"}", C, V, E)));
        assertEquals(List.of("wrong_type@/log/name"), found(doc("\"log\":{\"name\":1}", C, V, E)));
        assertEquals(List.of("too_long@"), found(doc("\"log\":{\"name\":\"" + "a".repeat(1025) + "\"}", C, V, E)));
    }

    // ---- the JSON profile ------------------------------------------------------------------------------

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
        assertEquals("encoding", LogReader.read(utf16).problems().get(0).problem().wire());
        byte[] nul = "{\"format\":\"a\u0000\"}".getBytes(StandardCharsets.UTF_8);
        assertEquals("encoding", LogReader.read(nul).problems().get(0).problem().wire());
        assertEquals("encoding", read(doc("\"x-a\":\"\\ud800\"")).problems().get(0).problem().wire());
        byte[] invalid = {'{', '"', (byte) 0xC3, (byte) 0x28, '"', '}'};
        assertEquals("encoding", LogReader.read(invalid).problems().get(0).problem().wire());
    }

    @Test
    void givenDuplicateNamesAtEveryLevel_whenRead_thenDuplicateKeyEvenInsideAnExtensionMember() {
        assertEquals(List.of("duplicate_key@/log/name"), found(doc("\"log\":{\"name\":\"a\",\"name\":\"b\"}", C, V, E)));
        assertEquals(List.of("duplicate_key@/x-a/b"), found(doc("\"x-a\":{\"b\":1,\"b\":2}", C, V, E)));
        assertEquals(
                List.of("duplicate_key@/cues/0/role"),
                found(doc(cue("\"id\":\"a\",\"role\":\"flavor\",\"role\":\"gameplay\",\"alternatives\":[]"), V, E)));
    }

    @Test
    void givenDocumentsOverTheLimitsOfTheProfile_whenRead_thenTheyAreRefusedAtTheTokenLevel() {
        assertEquals(List.of("too_large@"), found(LogReader.read(new byte[LogReader.MAX_BYTES + 1])));
        assertEquals(List.of("too_long@"), found(doc("\"x-s\":\"" + "a".repeat(1025) + "\"")));
        assertEquals(List.of("too_long@"), found(doc("\"" + "n".repeat(1025) + "\":1")));
        assertEquals(List.of("too_deep@"), found("{" + H + ",\"x-d\":" + "[".repeat(100_000)));
    }

    @Test
    void givenABillionElementHeader_whenRead_thenItIsAnErrorAndNotAnAllocation() {
        // a document that only claims a huge array ends in a syntax error long before anything is allocated for it
        assertEquals(List.of("syntax@"), found(doc(C, V, "\"audioEvents\":[" + "[1,0,0],".repeat(10) + "[1,0,0")));
    }

    @Test
    void givenAnUnknownMemberWithAVeryLongName_whenRead_thenThePointerIsCutAtOneHundredTwentyEightCodePoints() {
        Problem problem = read(doc(C, V, E, "\"" + "u".repeat(500) + "\":1")).problems().get(0);

        assertEquals("unknown_member", problem.problem().wire());
        assertEquals(128, problem.pointer().length());
        assertEquals(128, LogReader.cut("/" + "é".repeat(200)).codePointCount(0, 128));
        String emoji = "/" + "🎮".repeat(200);
        assertEquals(128, LogReader.cut(emoji).codePointCount(0, LogReader.cut(emoji).length()));
    }

    // ---- the stop request ------------------------------------------------------------------------------

    private static byte[] hugeLog(int events) {
        return doc(C, V, "\"visualEvents\":[]", "\"audioEvents\":[" + rows(events) + "]").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void givenAStopRequestInTheMiddleOfAHugeLog_whenRead_thenTheReaderStopsInsideIt() {
        byte[] bytes = hugeLog(50_000);
        AtomicInteger looks = new AtomicInteger();

        assertThrows(InterruptedException.class, () -> LogReader.read(bytes, () -> looks.incrementAndGet() >= 20));

        assertEquals(20, looks.get());
    }

    @Test
    void givenAStopRequestAtTheStartOfTheSecondReading_whenRead_thenTheStopIsNotSwallowed() {
        byte[] bytes = hugeLog(10_000);
        AtomicInteger looks = new AtomicInteger();

        assertThrows(InterruptedException.class, () -> LogReader.read(bytes, () -> looks.incrementAndGet() > 5));
    }

    @Test
    void givenLogProblems_whenListed_thenTheSeventeenValuesAreTheOnesOfTheContract() {
        assertEquals(
                List.of("syntax", "encoding", "too_large", "too_deep", "too_many_items", "too_long", "duplicate_key", "unknown_member",
                        "missing_member", "wrong_type", "invalid_value", "duplicate_name", "invalid_reference", "time_order",
                        "unsupported_version", "unreadable", "more_problems"),
                LogProblem.wireValues());
    }
}
