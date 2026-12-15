package io.shipcheck.backend.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The name rules and the body rules of POST /projects (docs/api.md), every violation reported at once. */
@Tag("unit")
class ProjectNameTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ProjectName.Result check(String name) {
        return ProjectName.check(name);
    }

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    @SuppressWarnings("unchecked")
    private static List<Violation> violations(String body) {
        ApiException e = assertThrows(ApiException.class, () -> ProjectResource.parseName(json(body)));
        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        return (List<Violation>) e.body().params().get("violations");
    }

    // ---- the name ------------------------------------------------------------------------------

    @Test
    void givenAName_whenChecked_thenSurroundingUnicodeWhiteSpaceIsRemovedAndTheRestIsKept() {
        assertEquals("My Game", check("My Game").name());
        assertEquals("My Game", check("  \t\n My Game  　 \u0085").name());
        assertEquals("a  b", check("a  b").name(), "inner spaces are kept");
        assertEquals("a", check("       a\u000B\u000C\r").name());
        assertEquals("​name", check("​name").name(), "the zero width space is not White_Space");
        assertNull(check("name").violation());
    }

    @Test
    void givenAnEmptyNameOrOnlyWhiteSpace_whenChecked_thenItIsEmpty() {
        for (String name : List.of("", " ", "\t\n", " 　 ")) {
            assertEquals(Violation.of("/name", ViolationCode.EMPTY), check(name).violation(), name);
            assertNull(check(name).name());
        }
    }

    @Test
    void givenTheLengthLimit_whenChecked_thenItCountsCodePointsAfterTheTrim() {
        assertEquals("a".repeat(120), check("a".repeat(120)).name());
        assertEquals("a".repeat(120), check(" " + "a".repeat(120) + " ").name());
        assertEquals(Violation.tooLong("/name", 120), check("a".repeat(121)).violation());
        assertEquals("🎮".repeat(120), check("🎮".repeat(120)).name(), "120 emoji are 240 chars but 120 code points");
        assertEquals(Violation.tooLong("/name", 120), check("🎮".repeat(121)).violation());
    }

    @Test
    void givenForbiddenCharacters_whenChecked_thenTheyAreInvalidCharacters() {
        List<String> forbidden = List.of(
                "a\u0000b", "a\tb", "a\nb", "a\u007Fb", "a\u0085b", "a b", "a b",
                "ab", "a\uD800b", "a\uDC00b", "􏿽",
                "a؜b", "a‎b", "a‏b", "a‪b", "a‮b", "a⁦b", "a⁩b");
        for (String name : forbidden) {
            assertEquals(Violation.of("/name", ViolationCode.INVALID_CHARACTERS), check(name).violation(), name.codePoints().boxed().toList().toString());
        }
    }

    @Test
    void givenScriptsThatNeedJoiners_whenChecked_thenTheyAreAccepted() {
        for (String name : List.of("می‌خواهم", "क्‍ष", "👨‍👩‍👧", "café", "游戏", "͸", "a⁠b")) {
            assertEquals(name, check(name).name());
        }
    }

    @Test
    void givenWhiteSpaceClassification_whenAsked_thenItIsTheUnicodeProperty() {
        for (int codePoint : new int[] {9, 10, 11, 12, 13, 32, 0x85, 0xA0, 0x1680, 0x2000, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000}) {
            assertTrue(ProjectName.isWhiteSpace(codePoint), Integer.toHexString(codePoint));
        }
        for (int codePoint : new int[] {8, 14, 31, 33, 0x84, 0x86, 0x9F, 0xA1, 0x167F, 0x1681, 0x1FFF, 0x200B, 0x200C, 0x2027, 0x202A, 0x205E, 0x2060, 0x2FFF, 0x3001, 0xFEFF}) {
            assertEquals(false, ProjectName.isWhiteSpace(codePoint), Integer.toHexString(codePoint));
        }
    }

    // ---- the body ------------------------------------------------------------------------------

    @Test
    void givenAValidBody_whenParsed_thenItReturnsTheTrimmedName() {
        assertEquals("My Game", ProjectResource.parseName(json("{\"name\":\"  My Game \"}")));
    }

    @Test
    void givenABodyThatIsNotAnObject_whenParsed_thenTheExpectedTypeIsObjectAtTheRoot() {
        for (String body : List.of("[]", "\"name\"", "5", "true", "null")) {
            assertEquals(List.of(Violation.expected("", "object")), violations(body), body);
        }
        ApiException e = assertThrows(ApiException.class, () -> ProjectResource.parseName(null));
        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
    }

    @Test
    void givenAMissingOrWronglyTypedName_whenParsed_thenItIsRequiredOrInvalidType() {
        assertEquals(List.of(Violation.of("/name", ViolationCode.REQUIRED)), violations("{}"));
        for (String value : List.of("null", "5", "true", "[]", "{}", "1.5")) {
            assertEquals(List.of(Violation.expected("/name", "string")), violations("{\"name\":" + value + "}"), value);
        }
    }

    @Test
    void givenTheNameAndUnknownMembers_whenParsed_thenTheNameViolationComesFirstThenTheUnknownMembersInBodyOrder() {
        assertEquals(
                List.of(
                        Violation.of("/name", ViolationCode.EMPTY),
                        Violation.of("/zeta", ViolationCode.UNKNOWN_FIELD),
                        Violation.of("/alpha", ViolationCode.UNKNOWN_FIELD)),
                violations("{\"zeta\":1,\"name\":\"  \",\"alpha\":null}"));
        assertEquals(List.of(Violation.of("/id", ViolationCode.UNKNOWN_FIELD)), violations("{\"name\":\"ok\",\"id\":\"x\"}"));
    }

    @Test
    void givenAnUnknownMemberWithTrickyCharacters_whenParsed_thenItsNameIsEscapedAndCutWithoutBreakingJson() {
        assertEquals(List.of(Violation.of("/a~1b~0c", ViolationCode.UNKNOWN_FIELD)), violations("{\"name\":\"ok\",\"a/b~c\":1}"));
        assertEquals(List.of(Violation.of("/a�b", ViolationCode.UNKNOWN_FIELD)), violations("{\"name\":\"ok\",\"a\\u0007b\":1}"));
        assertEquals(Violation.of("/a�b", ViolationCode.UNKNOWN_FIELD), Violation.unknownField("", "a\uD800b"), "an unpaired surrogate");
        assertEquals(Violation.of("/a��b", ViolationCode.UNKNOWN_FIELD), Violation.unknownField("", "a\u0000\u007Fb"));
        assertEquals(List.of(Violation.of("/", ViolationCode.UNKNOWN_FIELD)), violations("{\"name\":\"ok\",\"\":1}"));
        Violation cut = Violation.unknownField("", "x".repeat(300));
        assertEquals("/" + "x".repeat(128), cut.field());
        Violation emoji = Violation.unknownField("", "🎮".repeat(200));
        assertEquals("/" + "🎮".repeat(128), emoji.field());
    }

    // ---- Violation helpers ---------------------------------------------------------------------

    @Test
    void givenAViolation_whenBuilt_thenItsParametersAreAnUnmodifiableCopyAndNeverCarryAValue() {
        java.util.HashMap<String, Object> params = new java.util.HashMap<>(Map.of("max", 3));
        Violation violation = new Violation("/name", "validation.too_long", params);
        params.put("leak", "x");

        assertEquals(Map.of("max", 3), violation.params());
        assertThrows(UnsupportedOperationException.class, () -> violation.params().put("a", "b"));
        assertEquals(Map.of("expected", "integer"), Violation.expected("/query/limit", "integer").params());
        assertEquals(Map.of("max", 1024), Violation.tooLong("/query/pathPrefix", 1024).params());
        assertEquals("validation.invalid_type", Violation.expected("/x", "string").code());
        assertEquals("validation.too_long", Violation.tooLong("/x", 1).code());
        assertEquals("a~0b~1c", Violation.escape("a~b/c"));
    }

    @Test
    void givenViolations_whenFailed_thenItIsTheValidationFailedErrorWithAllOfThem() {
        ApiException e = Violation.failed(List.of(Violation.of("/a", ViolationCode.REQUIRED), Violation.of("/b", ViolationCode.EMPTY)));

        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        assertEquals(2, ((List<?>) e.body().params().get("violations")).size());
    }
}
