package io.shipcheck.backend.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.settings.SettingsChange;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The body rules of {@code PATCH /settings} (docs/api.md): every violation at once, at most one per field, no value echoed. */
@Tag("unit")
class SettingsPatchTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String KEY = "sk-live-0123456789abcdef";

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    @SuppressWarnings("unchecked")
    private static List<Violation> violations(String body) {
        ApiException e = assertThrows(ApiException.class, () -> SettingsPatch.parse(json(body)));
        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        return (List<Violation>) e.body().params().get("violations");
    }

    private static Violation of(String field, ViolationCode code) {
        return new Violation(field, code.wire(), Map.of());
    }

    private static Violation of(String field, ViolationCode code, String name, Object value) {
        return new Violation(field, code.wire(), Map.of(name, value));
    }

    private static Violation only(String body) {
        List<Violation> found = violations(body);
        assertEquals(1, found.size(), found.toString());
        return found.get(0);
    }

    private static String ai(String member) {
        return "{\"ai\":{" + member + "}}";
    }

    // ---- a valid body ----------------------------------------------------------------------------

    @Test
    void givenAFullBody_whenParsed_thenEveryMemberIsPresentWithItsValue() {
        SettingsChange change = SettingsPatch.parse(json(
                "{\"language\":\"pt-BR\",\"ai\":{\"enabled\":true,\"baseUrl\":\"https://api.example.com/v1\","
                        + "\"model\":\"glm-4.6\",\"apiKey\":\"" + KEY + "\"}}"));

        assertEquals("pt-BR", change.language().value());
        assertEquals(true, change.enabled().value());
        assertEquals("https://api.example.com/v1", change.baseUrl().value());
        assertEquals("glm-4.6", change.model().value());
        assertEquals(KEY, change.apiKey().value());
    }

    @Test
    void givenNullsForTheMembersThatCanBeCleared_whenParsed_thenTheyArePresentWithNoValue() {
        SettingsChange change = SettingsPatch.parse(json(ai("\"baseUrl\":null,\"model\":null,\"apiKey\":null")));

        assertTrue(change.baseUrl().present());
        assertNull(change.baseUrl().value());
        assertTrue(change.model().present());
        assertNull(change.model().value());
        assertTrue(change.apiKey().present());
        assertNull(change.apiKey().value());
        assertFalse(change.enabled().present());
        assertFalse(change.language().present());
    }

    @Test
    void givenAnEmptyObjectOrAnEmptyAi_whenParsed_thenNothingIsPresent() {
        for (String body : List.of("{}", "{\"ai\":{}}")) {
            SettingsChange change = SettingsPatch.parse(json(body));

            assertFalse(change.language().present(), body);
            assertFalse(change.enabled().present(), body);
            assertFalse(change.baseUrl().present(), body);
            assertFalse(change.model().present(), body);
            assertFalse(change.apiKey().present(), body);
        }
    }

    // ---- the body itself ---------------------------------------------------------------------------

    @Test
    void givenABodyThatIsNotAnObject_whenParsed_thenTheViolationIsAtTheRootWithExpectedObject() {
        Violation expected = of("", ViolationCode.INVALID_TYPE, "expected", "object");

        for (String body : List.of("[]", "\"x\"", "3", "true", "null")) {
            assertEquals(List.of(expected), violations(body), body);
        }
        assertEquals(ErrorCode.VALIDATION_FAILED, assertThrows(ApiException.class, () -> SettingsPatch.parse(null)).code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "\"x\"", "3", "true"})
    void givenAnAiThatIsNotAnObject_whenParsed_thenTheViolationIsAtAiWithExpectedObject(String ai) {
        assertEquals(of("/ai", ViolationCode.INVALID_TYPE, "expected", "object"), only("{\"ai\":" + ai + "}"));
    }

    @Test
    void givenMembersTheContractDoesNotDefine_whenParsed_thenEachIsAnUnknownFieldNamedInItsPointer() {
        assertEquals(
                List.of(of("/extra", ViolationCode.UNKNOWN_FIELD), of("/ai/a~1b~0c", ViolationCode.UNKNOWN_FIELD)),
                violations("{\"extra\":1,\"ai\":{\"a/b~c\":1}}"));
    }

    private static String membersNamed(String prefix, int count) {
        StringBuilder members = new StringBuilder();
        for (int i = 0; i < count; i++) {
            members.append(i == 0 ? "" : ",").append("\"").append(prefix).append(i).append("\":1");
        }
        return members.toString();
    }

    @Test
    void givenThirtyUnknownMembersAndABadLanguage_whenParsed_thenOnlyTwentyUnknownFieldsAreReportedAndTheOtherViolationIsKept() {
        List<Violation> found = violations("{\"language\":\"pt_BR\"," + membersNamed("extra", 30) + "}");

        assertEquals(
                20,
                found.stream().filter(v -> v.code().equals(ViolationCode.UNKNOWN_FIELD.wire())).count(),
                "a body full of invented members does not make an answer of its own size");
        assertEquals(
                1,
                found.stream().filter(v -> v.code().equals(ViolationCode.INVALID_LANGUAGE.wire())).count());
        assertEquals(21, found.size());
        assertEquals(of("/extra0", ViolationCode.UNKNOWN_FIELD), found.get(1), "the first ones are the ones kept, in order");
        assertEquals(of("/extra19", ViolationCode.UNKNOWN_FIELD), found.get(20));
    }

    @Test
    void givenUnknownMembersAtTheTopAndInsideAi_whenParsed_thenTheCapCountsThemTogether() {
        List<Violation> found = violations("{" + membersNamed("top", 15) + ",\"ai\":{" + membersNamed("inner", 15) + "}}");

        assertEquals(20, found.size());
        assertEquals(of("/top14", ViolationCode.UNKNOWN_FIELD), found.get(14));
        assertEquals(of("/ai/inner0", ViolationCode.UNKNOWN_FIELD), found.get(15));
        assertEquals(of("/ai/inner4", ViolationCode.UNKNOWN_FIELD), found.get(19));
    }

    @Test
    void givenExactlyTwentyUnknownMembers_whenParsed_thenAllAreReported() {
        assertEquals(20, violations("{" + membersNamed("extra", 20) + "}").size());
    }

    // ---- language ----------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"en", "pt-BR", "zh-Hant-TW", "fil", "es-419", "en-abcdefgh-abcdefgh-abcdefgh-abcde"})
    void givenALanguageTag_whenParsed_thenItIsAccepted(String tag) {
        assertEquals(tag, SettingsPatch.parse(json("{\"language\":\"" + tag + "\"}")).language().value());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "e", "EN", "pt_BR", "en-", "-en", "en-B", "en-abcdefghi", "en-x-private", "english", "pt BR", "\\u00e9n"})
    void givenAMalformedLanguage_whenParsed_thenItIsInvalidLanguage(String tag) {
        assertEquals(of("/language", ViolationCode.INVALID_LANGUAGE), only("{\"language\":\"" + tag + "\"}"), tag);
    }

    @Test
    void givenALanguageOver35Characters_whenParsed_thenItIsTooLongBeforeItsFormatIsLookedAt() {
        String longest = "en-abcdefgh-abcdefgh-abcdefgh-abcdef";
        assertEquals(36, longest.length());

        assertEquals(of("/language", ViolationCode.TOO_LONG, "max", 35), only("{\"language\":\"" + longest + "\"}"));
        assertEquals(of("/language", ViolationCode.TOO_LONG, "max", 35), only("{\"language\":\"" + "\\u00e9".repeat(36) + "\"}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "1", "true", "[]", "{}"})
    void givenALanguageThatIsNotAString_whenParsed_thenItIsInvalidTypeAndNullIsNotAClear(String value) {
        assertEquals(of("/language", ViolationCode.INVALID_TYPE, "expected", "string"), only("{\"language\":" + value + "}"));
    }

    // ---- ai.enabled --------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"null", "\"yes\"", "1", "[]"})
    void givenAnEnabledThatIsNotABoolean_whenParsed_thenItIsInvalidType(String value) {
        assertEquals(of("/ai/enabled", ViolationCode.INVALID_TYPE, "expected", "boolean"), only(ai("\"enabled\":" + value)));
    }

    // ---- ai.baseUrl --------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"https://api.example.com/v1", "HTTPS://API.EXAMPLE.COM:8443/v1/", "http://127.0.0.1:8080/v1", "http://localhost:11434/v1", "http://[::1]:1234/v1", "https://10.0.0.5/v1"})
    void givenAGoodBaseUrl_whenParsed_thenItIsKeptAsSent(String url) {
        assertEquals(url, SettingsPatch.parse(json(ai("\"baseUrl\":\"" + url + "\""))).baseUrl().value());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "ftp://example.com/v1", "api.example.com/v1", "/v1", "https://", "https://user:pass@api.example.com/v1",
        "https://api.example.com/v1?key=1", "https://api.example.com/v1#x", "https://api.example.com\\\\v1",
        "https://api_host.example.com/v1", "https://api.example.com:0/v1", "https://api.example.com:65536/v1",
        "https://2130706433/v1", "https://0x7f.1/v1", "https://api.exampl\\u00e9.com/v1", "javascript:alert(1)"})
    void givenABaseUrlThatIsNotAnAcceptableUrl_whenParsed_thenItIsInvalidUrl(String url) {
        assertEquals(of("/ai/baseUrl", ViolationCode.INVALID_URL), only(ai("\"baseUrl\":\"" + url + "\"")), url);
    }

    /** The reason of this test is the 0.2.3 text of the contract: these are refused whatever the scheme. */
    @ParameterizedTest
    @ValueSource(strings = {
        "https://169.254.169.254/latest", "http://169.254.169.254/latest", "https://[fe80::1]/v1", "https://0.0.0.0/v1",
        "https://[::]/v1", "https://224.0.0.1/v1", "https://[ff02::1]/v1", "https://100.100.100.200/v1",
        "https://168.63.129.16/v1", "https://[fd00:ec2::254]/v1", "https://metadata.google.internal/v1",
        "https://metadata/v1", "https://[::ffff:169.254.169.254]/v1", "https://[::169.254.169.254]/v1"})
    void givenALinkLocalUnspecifiedMulticastOrMetadataHost_whenParsed_thenItIsInvalidUrlNotInsecure(String url) {
        assertEquals(of("/ai/baseUrl", ViolationCode.INVALID_URL), only(ai("\"baseUrl\":\"" + url + "\"")), url);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://api.example.com/v1", "http://192.168.1.10:8000/v1", "http://[2001:db8::1]/v1"})
    void givenPlainHttpOnAHostThatIsNotLoopback_whenParsed_thenItIsInsecureUrl(String url) {
        assertEquals(of("/ai/baseUrl", ViolationCode.INSECURE_URL), only(ai("\"baseUrl\":\"" + url + "\"")), url);
    }

    @Test
    void givenAnEmptyOrOversizedBaseUrl_whenParsed_thenItIsEmptyOrTooLongBeforeItsFormatIsLookedAt() {
        assertEquals(of("/ai/baseUrl", ViolationCode.EMPTY), only(ai("\"baseUrl\":\"\"")));
        String justOver = "https://example.com/" + "a".repeat(2049 - "https://example.com/".length());
        assertEquals(2049, justOver.length());
        assertEquals(of("/ai/baseUrl", ViolationCode.TOO_LONG, "max", 2048), only(ai("\"baseUrl\":\"" + justOver + "\"")));
        String exactly = "https://example.com/" + "a".repeat(2048 - "https://example.com/".length());
        assertEquals(exactly, SettingsPatch.parse(json(ai("\"baseUrl\":\"" + exactly + "\""))).baseUrl().value());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "true", "[]", "{}"})
    void givenABaseUrlThatIsNotAString_whenParsed_thenItIsInvalidType(String value) {
        assertEquals(of("/ai/baseUrl", ViolationCode.INVALID_TYPE, "expected", "string"), only(ai("\"baseUrl\":" + value)));
    }

    // ---- ai.model ----------------------------------------------------------------------------------

    @Test
    void givenAModel_whenParsed_thenTheRulesAreNonEmptyAndAtMost200CodePoints() {
        assertEquals(of("/ai/model", ViolationCode.EMPTY), only(ai("\"model\":\"\"")));
        assertEquals(of("/ai/model", ViolationCode.TOO_LONG, "max", 200), only(ai("\"model\":\"" + "m".repeat(201) + "\"")));
        assertEquals(of("/ai/model", ViolationCode.INVALID_TYPE, "expected", "string"), only(ai("\"model\":5")));
        assertEquals("m".repeat(200), SettingsPatch.parse(json(ai("\"model\":\"" + "m".repeat(200) + "\""))).model().value());
        // 200 emoji are 400 chars and 200 code points: the limit counts code points, as the database does
        String emoji = "🎮".repeat(200);
        assertEquals(emoji, SettingsPatch.parse(json(ai("\"model\":\"" + emoji + "\""))).model().value());
    }

    // ---- ai.apiKey ---------------------------------------------------------------------------------

    @Test
    void givenAnApiKey_whenParsed_thenTheRulesAreNonEmptyAtMost4096AndPrintableAscii() {
        assertEquals(of("/ai/apiKey", ViolationCode.EMPTY), only(ai("\"apiKey\":\"\"")));
        assertEquals(of("/ai/apiKey", ViolationCode.TOO_LONG, "max", 4096), only(ai("\"apiKey\":\"" + "k".repeat(4097) + "\"")));
        assertEquals(of("/ai/apiKey", ViolationCode.INVALID_TYPE, "expected", "string"), only(ai("\"apiKey\":5")));
        assertEquals("k".repeat(4096), SettingsPatch.parse(json(ai("\"apiKey\":\"" + "k".repeat(4096) + "\""))).apiKey().value());
    }

    @ParameterizedTest
    @ValueSource(strings = {"sk with space", "sk\\ttab", "sk\\nnewline", "sk\\r\\nX-Evil: 1", "sk-na\\u00efve", "sk-\\ud83d\\udd11", "\\u007fdel", "sk\\u0000nul"})
    void givenAKeyThatCannotBeAHeaderValue_whenParsed_thenItIsInvalidCharactersAndNothingOfItIsEchoed(String key) {
        List<Violation> found = violations(ai("\"apiKey\":\"" + key + "\""));

        assertEquals(List.of(of("/ai/apiKey", ViolationCode.INVALID_CHARACTERS)), found, key);
        assertFalse(found.toString().contains("sk"), "the violation carries no part of the key");
    }

    @Test
    void givenAKeyWithEveryPrintableAsciiCharacter_whenParsed_thenItIsAccepted() {
        StringBuilder every = new StringBuilder();
        for (char c = 0x21; c <= 0x7E; c++) {
            every.append(c);
        }
        JsonNode body = JSON.createObjectNode().set("ai", JSON.createObjectNode().put("apiKey", every.toString()));

        assertEquals(every.toString(), SettingsPatch.parse(body).apiKey().value());
    }

    // ---- everything at once --------------------------------------------------------------------------

    @Test
    void givenTheExampleOfTheContractWithSeveralProblems_whenParsed_thenEveryViolationIsReportedInTheOrderOfTheBody() {
        assertEquals(
                List.of(
                        of("/language", ViolationCode.INVALID_LANGUAGE),
                        of("/ai/enabled", ViolationCode.INVALID_TYPE, "expected", "boolean"),
                        of("/ai/baseUrl", ViolationCode.INSECURE_URL),
                        of("/ai/model", ViolationCode.EMPTY),
                        of("/ai/extra", ViolationCode.UNKNOWN_FIELD)),
                violations("{\"language\":\"pt_BR\",\"ai\":{\"enabled\":\"yes\",\"baseUrl\":\"http://api.example.com/v1\",\"model\":\"\",\"extra\":1}}"));
    }

    @Test
    void givenAKeyAndOtherProblems_whenParsed_thenTheKeyIsInNoViolationAndNoErrorText() {
        ApiException e = assertThrows(ApiException.class, () -> SettingsPatch.parse(json(
                "{\"language\":\"" + KEY + "\",\"ai\":{\"apiKey\":\"" + KEY + " \",\"model\":\"\"}}")));

        assertFalse(e.body().toString().contains(KEY));
        assertFalse(String.valueOf(e.getMessage()).contains(KEY));
    }
}
