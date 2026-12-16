package io.shipcheck.backend.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.shipcheck.backend.ingest.InputPath.Platform;
import io.shipcheck.backend.module.InputKind;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The body rules of {@code POST /projects/{projectId}/runs} (docs/api.md): every violation at once, in the contract's order. */
@Tag("unit")
class StartRunTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    @SuppressWarnings("unchecked")
    private static List<Violation> violations(String body, Platform platform) {
        ApiException e = assertThrows(ApiException.class, () -> StartRun.parse(json(body), platform));
        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        return (List<Violation>) e.body().params().get("violations");
    }

    private static List<Violation> violations(String body) {
        return violations(body, Platform.LINUX);
    }

    private static Violation of(String field, String code) {
        return new Violation(field, code, Map.of());
    }

    // ---- a valid body ----------------------------------------------------------------------------

    @Test
    void givenAValidBody_whenParsed_thenTheKindAndTheNormalizedPathAreReturned() {
        StartRun.Input folder = StartRun.parse(json("{\"input\":{\"kind\":\"folder\",\"path\":\"/builds//starfall/./\"}}"), Platform.LINUX);
        StartRun.Input zip = StartRun.parse(json("{\"input\":{\"path\":\"C:\\\\builds\\\\a.zip\",\"kind\":\"zip\"}}"), Platform.WINDOWS);

        assertEquals(new StartRun.Input(InputKind.FOLDER, "/builds/starfall"), folder);
        assertEquals(new StartRun.Input(InputKind.ZIP, "C:\\builds\\a.zip"), zip);
    }

    @Test
    void givenAPathOfExactlyTheLimit_whenParsed_thenItIsAccepted() {
        String path = "/" + "a".repeat(StartRun.MAX_PATH_CODE_POINTS - 1);

        assertEquals(path, StartRun.parse(json("{\"input\":{\"kind\":\"folder\",\"path\":\"" + path + "\"}}"), Platform.LINUX).path());
    }

    @Test
    void givenAPathOfTheLimitInCodePointsButMoreInChars_whenParsed_thenItIsAccepted() {
        // an emoji is two chars and one code point: the limit counts code points
        String path = "/" + "\ud83c\udfae".repeat(StartRun.MAX_PATH_CODE_POINTS - 1);

        assertEquals(path, StartRun.parse(json("{\"input\":{\"kind\":\"folder\",\"path\":\"" + path + "\"}}"), Platform.LINUX).path());
    }

    // ---- the body itself ---------------------------------------------------------------------------

    @Test
    void givenABodyThatIsNotAnObject_whenParsed_thenTheViolationIsAtTheRootWithExpectedObject() {
        Violation expected = new Violation("", "validation.invalid_type", Map.of("expected", "object"));

        for (String body : List.of("[]", "\"x\"", "3", "true", "null")) {
            assertEquals(List.of(expected), violations(body), body);
        }
        ApiException none = assertThrows(ApiException.class, () -> StartRun.parse(null, Platform.LINUX));
        assertEquals(ErrorCode.VALIDATION_FAILED, none.code());
    }

    @Test
    void givenAnEmptyObject_whenParsed_thenInputIsRequired() {
        assertEquals(List.of(of("/input", "validation.required")), violations("{}"));
    }

    @Test
    void givenAnInputThatIsNotAnObject_whenParsed_thenItIsInvalidTypeAndNull_isNotAllowed() {
        Violation expected = new Violation("/input", "validation.invalid_type", Map.of("expected", "object"));

        for (String input : List.of("null", "\"x\"", "[]", "7", "false")) {
            assertEquals(List.of(expected), violations("{\"input\":" + input + "}"), input);
        }
    }

    @Test
    void givenAnEmptyInput_whenParsed_thenKindAndPathAreBothRequired() {
        assertEquals(
                List.of(of("/input/kind", "validation.required"), of("/input/path", "validation.required")),
                violations("{\"input\":{}}"));
    }

    // ---- input.kind ----------------------------------------------------------------------------------

    @Test
    void givenAKindThatIsNotAString_whenParsed_thenItIsInvalidTypeWithExpectedString() {
        Violation expected = new Violation("/input/kind", "validation.invalid_type", Map.of("expected", "string"));

        for (String kind : List.of("null", "1", "true", "[]", "{}")) {
            assertEquals(List.of(expected), violations("{\"input\":{\"kind\":" + kind + ",\"path\":\"/a\"}}"), kind);
        }
    }

    @Test
    void givenAKindOutsideTheSet_whenParsed_thenItIsInvalidValueWhateverTheString() {
        for (String kind : List.of("", "file", "Folder", "ZIP", " zip", "zip ", "tar", "folder\\u0000", "dir")) {
            assertEquals(
                    List.of(of("/input/kind", "validation.invalid_value")),
                    violations("{\"input\":{\"kind\":\"" + kind + "\",\"path\":\"/a\"}}"),
                    kind);
        }
    }

    // ---- input.path ----------------------------------------------------------------------------------

    @Test
    void givenAPathThatIsNotAString_whenParsed_thenItIsInvalidTypeWithExpectedString() {
        Violation expected = new Violation("/input/path", "validation.invalid_type", Map.of("expected", "string"));

        for (String path : List.of("null", "1", "false", "[\"/a\"]", "{\"p\":1}")) {
            assertEquals(List.of(expected), violations("{\"input\":{\"kind\":\"folder\",\"path\":" + path + "}}"), path);
        }
    }

    @Test
    void givenAnEmptyPath_whenParsed_thenItIsEmptyNotInvalidPath() {
        assertEquals(List.of(of("/input/path", "validation.empty")), violations("{\"input\":{\"kind\":\"folder\",\"path\":\"\"}}"));
    }

    @Test
    void givenAPathOverTheLimit_whenParsed_thenItIsTooLongNotInvalidPath() {
        // relative and too long: the length check comes before the format check, and a field yields one violation
        String path = "a".repeat(StartRun.MAX_PATH_CODE_POINTS + 1);

        assertEquals(
                List.of(new Violation("/input/path", "validation.too_long", Map.of("max", 4096))),
                violations("{\"input\":{\"kind\":\"folder\",\"path\":\"" + path + "\"}}"));
    }

    @Test
    void givenAPathThatBreaksTheGrammar_whenParsed_thenItIsInvalidPathOnTheCurrentPlatform() {
        for (String path : List.of("relative/path", "/a/../b", "//server/share", "C:\\\\a", "/a\\u0000b", "/a\\nb")) {
            assertEquals(
                    List.of(of("/input/path", "validation.invalid_path")),
                    violations("{\"input\":{\"kind\":\"folder\",\"path\":\"" + path + "\"}}"),
                    path);
        }
        for (String path : List.of("/a", "C:a", "C:\\\\a\\\\..\\\\b", "\\\\\\\\server\\\\share")) {
            assertEquals(
                    List.of(of("/input/path", "validation.invalid_path")),
                    violations("{\"input\":{\"kind\":\"zip\",\"path\":\"" + path + "\"}}", Platform.WINDOWS),
                    path);
        }
    }

    // ---- unknown members and the order ---------------------------------------------------------------

    @Test
    void givenUnknownMembers_whenParsed_thenTheirNamesAreInThePointersAfterTheKnownFields() {
        assertEquals(
                List.of(
                        of("/input/kind", "validation.required"),
                        of("/input/path", "validation.required"),
                        of("/input/extra", "validation.unknown_field"),
                        of("/top", "validation.unknown_field")),
                violations("{\"top\":1,\"input\":{\"extra\":true}}"));
    }

    @Test
    void givenUnknownMembersAndAValidInput_whenParsed_thenOnlyTheUnknownOnesAreReported() {
        assertEquals(
                List.of(of("/input/note", "validation.unknown_field"), of("/path", "validation.unknown_field")),
                violations("{\"input\":{\"kind\":\"zip\",\"path\":\"/a.zip\",\"note\":1},\"path\":\"/x\"}"));
    }

    @Test
    void givenAMemberNameWithSeparatorsOrControls_whenParsed_thenItIsEscapedAndCleaned() {
        assertEquals(
                List.of(of("/input/a~1b~0c", "validation.unknown_field"), of("/x\ufffdy", "validation.unknown_field")),
                violations("{\"input\":{\"kind\":\"folder\",\"path\":\"/a\",\"a/b~c\":1},\"x\\u0001y\":2}"));
    }

    // ---- moduleIds (0.4.0) -----------------------------------------------------------------------------

    private static final String INPUT = "\"input\":{\"kind\":\"folder\",\"path\":\"/a\"}";

    private static StartRun.Input parse(String moduleIds) {
        return StartRun.parse(json("{" + INPUT + ",\"moduleIds\":" + moduleIds + "}"), Platform.LINUX, id -> id.equals("build_integrity") || id.equals("input_sequence"));
    }

    private static List<Violation> moduleViolations(String moduleIds) {
        ApiException e = assertThrows(
                ApiException.class,
                () -> StartRun.parse(
                        json("{" + INPUT + ",\"moduleIds\":" + moduleIds + "}"),
                        Platform.LINUX,
                        id -> id.equals("build_integrity") || id.equals("input_sequence")));
        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        @SuppressWarnings("unchecked")
        List<Violation> violations = (List<Violation>) e.body().params().get("violations");
        return violations;
    }

    @Test
    void givenNoModuleIds_whenParsed_thenEveryModuleRunsAndTheListIsNull() {
        assertEquals(null, StartRun.parse(json("{" + INPUT + "}"), Platform.LINUX).moduleIds());
    }

    @Test
    void givenModuleIdsOfKnownModules_whenParsed_thenTheListIsKeptInTheOrderGiven() {
        assertEquals(List.of("input_sequence"), parse("[\"input_sequence\"]").moduleIds());
        assertEquals(List.of("input_sequence", "build_integrity"), parse("[\"input_sequence\",\"build_integrity\"]").moduleIds());
    }

    @Test
    void givenModuleIdsThatAreNotAnArray_whenParsed_thenTheViolationIsInvalidTypeWithExpectedArray() {
        Violation expected = new Violation("/moduleIds", "validation.invalid_type", Map.of("expected", "array"));

        for (String value : List.of("null", "\"input_sequence\"", "{}", "3", "true")) {
            assertEquals(List.of(expected), moduleViolations(value), value);
        }
    }

    @Test
    void givenAnEmptyList_whenParsed_thenItIsEmptyAndTheMemberHasToBeLeftOut() {
        assertEquals(List.of(of("/moduleIds", "validation.empty")), moduleViolations("[]"));
    }

    @Test
    void givenThirtyTwoAndThirtyThreeItems_whenParsed_thenOnlyTheSecondIsTooLong() {
        StringBuilder thirtyTwo = new StringBuilder("[");
        for (int i = 0; i < 32; i++) {
            thirtyTwo.append(i == 0 ? "" : ",").append("\"input_sequence\"");
        }
        StringBuilder thirtyThree = new StringBuilder(thirtyTwo).append(",\"input_sequence\"]");
        thirtyTwo.append(']');

        // thirty-one repeats are violations of their own, so the size is checked by a list of distinct ids
        assertEquals(31, moduleViolations(thirtyTwo.toString()).size());
        assertEquals(
                List.of(new Violation("/moduleIds", "validation.too_long", Map.of("max", 32))),
                moduleViolations(thirtyThree.toString()));
    }

    @Test
    void givenItemsThatAreNotStrings_whenParsed_thenEachIsInvalidTypeWithExpectedString() {
        Violation at1 = new Violation("/moduleIds/1", "validation.invalid_type", Map.of("expected", "string"));
        Violation at2 = new Violation("/moduleIds/2", "validation.invalid_type", Map.of("expected", "string"));

        assertEquals(List.of(at1, at2), moduleViolations("[\"input_sequence\",1,null]"));
    }

    @Test
    void givenItemsThatAreMalformedCoreUnknownOrRepeated_whenParsed_thenEachIsAnInvalidValueAtItsIndex() {
        assertEquals(
                List.of(
                        of("/moduleIds/0", "validation.invalid_value"),
                        of("/moduleIds/1", "validation.invalid_value"),
                        of("/moduleIds/2", "validation.invalid_value"),
                        of("/moduleIds/3", "validation.invalid_value"),
                        of("/moduleIds/5", "validation.invalid_value")),
                moduleViolations("[\"Input_Sequence\",\"core\",\"nobody\",\"\",\"build_integrity\",\"build_integrity\"]"));
    }

    @Test
    void givenModuleIdsAndOtherProblems_whenParsed_thenTheViolationsFollowTheOrderOfTheMembers() {
        ApiException e = assertThrows(
                ApiException.class,
                () -> StartRun.parse(json("{\"input\":{},\"moduleIds\":[],\"extra\":1}"), Platform.LINUX, id -> true));

        assertEquals(
                List.of(
                        of("/input/kind", "validation.required"),
                        of("/input/path", "validation.required"),
                        of("/moduleIds", "validation.empty"),
                        of("/extra", "validation.unknown_field")),
                e.body().params().get("violations"));
    }

    @Test
    void givenSeveralProblems_whenParsed_thenEveryOneIsReportedOncePerField() {
        assertEquals(
                List.of(
                        new Violation("/input/kind", "validation.invalid_type", Map.of("expected", "string")),
                        of("/input/path", "validation.invalid_path"),
                        of("/input/zzz", "validation.unknown_field"),
                        of("/other", "validation.unknown_field")),
                violations("{\"input\":{\"kind\":3,\"path\":\"rel\",\"zzz\":0},\"other\":0}"));
    }
}
