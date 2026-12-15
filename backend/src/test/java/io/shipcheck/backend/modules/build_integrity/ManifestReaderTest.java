package io.shipcheck.backend.modules.build_integrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.modules.build_integrity.ManifestReader.Problem;
import io.shipcheck.backend.modules.build_integrity.ManifestReader.Result;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The format of docs/manifest.md section 3 as the reader sees it: a valid manifest becomes a model, and every rule that a
 * manifest can break gives its own {@code manifestProblem} and pointer. A hostile document ends in problems, never in a
 * failure of the reader.
 */
@Tag("unit")
class ManifestReaderTest {

    private static final String HASH = "2469bb32f0449b38429805909e7273b2399e07f27c398118b0f48098b3fae55a";

    private static Result read(String json) {
        return ManifestReader.read(json.getBytes(StandardCharsets.UTF_8), "");
    }

    private static Result read(String json, String prefix) {
        return ManifestReader.read(json.getBytes(StandardCharsets.UTF_8), prefix);
    }

    /** A manifest with the given members after format and formatVersion. */
    private static String manifest(String members) {
        return "{\"format\":\"shipcheck.manifest\",\"formatVersion\":1" + (members.isEmpty() ? "" : "," + members) + "}";
    }

    private static List<String> problems(Result result) {
        assertFalse(result.valid(), "expected problems");
        List<String> list = new ArrayList<>();
        for (Problem problem : result.problems()) {
            list.add(problem.problem().wire() + "@" + problem.pointer());
        }
        return list;
    }

    // ---- a valid manifest ---------------------------------------------------------------------------

    @Test
    void givenTheManifestOfTheSpecification_whenRead_thenTheModelIsComplete() {
        Result result = read("""
                {
                  "format": "shipcheck.manifest",
                  "formatVersion": 1,
                  "build": { "name": "Starfall", "version": "0.3.1", "platform": "windows-x64" },
                  "unexpected": { "report": true, "ignore": ["Starfall_Data/Logs"] },
                  "files": [
                    { "path": "Starfall.exe", "size": 23, "sha256": "%s", "group": "executable", "critical": true },
                    { "path": "Starfall_Data/level0", "size": 85, "references": ["Starfall_Data/textures/hero.png"] },
                    { "path": "Starfall_Data/credits.txt", "required": false, "x-note": {"a": [1, 2.5e9, "z"]} }
                  ],
                  "x-producer": "build.sh"
                }
                """.formatted(HASH), "Starfall-0.3.1/");

        assertTrue(result.valid(), result.problems().toString());
        Manifest manifest = result.manifest();
        assertEquals("Starfall-0.3.1/", manifest.prefix());
        assertEquals(new Manifest.Build("Starfall", "0.3.1", "windows-x64"), manifest.build());
        assertTrue(manifest.report());
        assertEquals(List.of("Starfall_Data/Logs"), manifest.ignore());
        assertEquals(3, manifest.files().size());
        assertEquals(
                new Manifest.ExpectedFile("Starfall.exe", 23L, HASH, true, true, "executable", List.of()),
                manifest.files().get(0));
        assertEquals(
                new Manifest.ExpectedFile("Starfall_Data/level0", 85L, null, true, false, "default", List.of("Starfall_Data/textures/hero.png")),
                manifest.files().get(1));
        assertFalse(manifest.files().get(2).required());
        assertEquals(java.util.Set.of("default", "executable"), manifest.groups());
    }

    @Test
    void givenTheSmallestManifest_whenRead_thenTheDefaultsApply() {
        Result result = read(manifest("\"files\":[]"));

        assertTrue(result.valid());
        assertEquals(new Manifest.Build(null, null, null), result.manifest().build());
        assertFalse(result.manifest().report(), "unexpected.report is off unless the manifest says so");
        assertEquals(List.of(), result.manifest().ignore());
        assertEquals(List.of(), result.manifest().files());
    }

    @Test
    void givenAnEmptyUnexpectedObjectAndExtensions_whenRead_thenTheyAreIgnoredAtEveryLevel() {
        Result result = read(manifest("\"files\":[{\"path\":\"a\",\"x-k\":null}],\"unexpected\":{\"x-k\":[]},\"build\":{\"x-k\":{}},\"x-top\":1"));

        assertTrue(result.valid(), result.problems().toString());
    }

    @Test
    void givenAByteOrderMark_whenTheManifestIsRead_thenItIsSkipped() {
        byte[] json = manifest("\"files\":[]").getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[json.length + 3];
        bytes[0] = (byte) 0xEF;
        bytes[1] = (byte) 0xBB;
        bytes[2] = (byte) 0xBF;
        System.arraycopy(json, 0, bytes, 3, json.length);

        assertTrue(ManifestReader.read(bytes, "").valid());
    }

    // ---- format and formatVersion come first --------------------------------------------------------

    static Stream<Arguments> formatProblems() {
        return Stream.of(
                Arguments.of("[]", "wrong_type@"),
                Arguments.of("\"x\"", "wrong_type@"),
                Arguments.of("1", "wrong_type@"),
                Arguments.of("null", "wrong_type@"),
                Arguments.of("{}", "missing_member@/format"),
                Arguments.of("{\"formatVersion\":1}", "missing_member@/format"),
                Arguments.of("{\"format\":3,\"formatVersion\":1}", "wrong_type@/format"),
                Arguments.of("{\"format\":\"other\",\"formatVersion\":1}", "invalid_value@/format"),
                Arguments.of("{\"format\":\"shipcheck.manifest\"}", "missing_member@/formatVersion"),
                Arguments.of("{\"format\":\"shipcheck.manifest\",\"formatVersion\":\"1\"}", "wrong_type@/formatVersion"),
                Arguments.of("{\"format\":\"shipcheck.manifest\",\"formatVersion\":1.0}", "invalid_value@/formatVersion"),
                Arguments.of("{\"format\":\"shipcheck.manifest\",\"formatVersion\":-1}", "invalid_value@/formatVersion"),
                Arguments.of("{\"format\":\"shipcheck.manifest\",\"formatVersion\":01}", "invalid_value@/formatVersion"),
                Arguments.of("{\"format\":\"shipcheck.manifest\",\"formatVersion\":1e0}", "invalid_value@/formatVersion"),
                Arguments.of("{\"format\":\"shipcheck.manifest\",\"formatVersion\":0}", "unsupported_version@/formatVersion"),
                Arguments.of("{\"format\":\"shipcheck.manifest\",\"formatVersion\":2}", "unsupported_version@/formatVersion"),
                Arguments.of("{\"format\":\"shipcheck.manifest\",\"formatVersion\":9007199254740991}", "unsupported_version@/formatVersion"),
                Arguments.of("{\"format\":\"shipcheck.manifest\",\"formatVersion\":9007199254740992}", "invalid_value@/formatVersion"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("formatProblems")
    void givenAWrongFormatOrVersion_whenRead_thenItIsTheOneProblem(String json, String expected) {
        assertEquals(List.of(expected), problems(read(json)));
    }

    @Test
    void givenAFutureVersionWithNewMembers_whenRead_thenItIsOneUnsupportedVersionAndNotTwentyUnknownMembers() {
        String json = "{\"format\":\"shipcheck.manifest\",\"formatVersion\":2,\"a\":1,\"b\":2,\"files\":7,\"c\":3}";

        assertEquals(List.of("unsupported_version@/formatVersion"), problems(read(json)));
    }

    @Test
    void givenFormatAtTheEndOfTheDocument_whenRead_thenItIsFoundAnyway() {
        assertTrue(read("{\"files\":[],\"formatVersion\":1,\"format\":\"shipcheck.manifest\"}").valid());
    }

    // ---- token level: one problem, and it comes before the content ----------------------------------

    @Test
    void givenSyntaxThatBreaksAfterContentProblems_whenRead_thenOnlyTheSyntaxProblemIsReportedWithItsLine() {
        String json = "{\"format\":\"shipcheck.manifest\",\n \"formatVersion\":1,\n \"sise\":1,\n \"files\":[,]}";

        Result result = read(json);

        assertEquals(List.of("syntax@"), problems(result));
        assertEquals(4, result.problems().get(0).line());
    }

    @Test
    void givenADuplicateName_whenRead_thenTheProblemIsDuplicateKeyAtTheSecondOccurrence() {
        String json = manifest("\"files\":[{\"path\":\"a\",\"size\":1,\"size\":2}]");

        assertEquals(List.of("duplicate_key@/files/0/size"), problems(read(json)));
    }

    @Test
    void givenADuplicateInsideAnExtension_whenRead_thenItIsStillADuplicateKey() {
        assertEquals(List.of("duplicate_key@/x-a/k"), problems(read(manifest("\"files\":[],\"x-a\":{\"k\":1,\"k\":2}"))));
    }

    @Test
    void givenALongNumberInAnExtension_whenRead_thenItIsTooLongAndAnythingElseIsNotReported() {
        String json = manifest("\"sise\":1,\"files\":[],\"x-n\":" + "9".repeat(1001));

        assertEquals(List.of("too_long@"), problems(read(json)));
        assertTrue(read(manifest("\"files\":[],\"x-n\":" + "9".repeat(1000))).valid(), "1000 characters are skipped unread");
        assertEquals(List.of("too_long@"), problems(read(manifest("\"files\":[],\"x-n\":[1,{\"k\":" + "9".repeat(1001) + "}]"))));
    }

    @Test
    void givenANestingDeeperThanSix_whenRead_thenItIsTooDeepEvenInsideAnExtension() {
        assertEquals(List.of("too_deep@"), problems(read(manifest("\"files\":[],\"x-n\":[[[[[[1]]]]]]"))));
        assertTrue(read(manifest("\"files\":[],\"x-n\":[[[[[1]]]]]")).valid(), "six levels, the root included, are allowed");
        assertEquals(List.of("too_deep@"), problems(read("[".repeat(100_000))));
    }

    @Test
    void givenAStringOrNameOf1025CodePoints_whenRead_thenItIsTooLong() {
        String longName = "x".repeat(1025);

        assertEquals(List.of("too_long@"), problems(read(manifest("\"files\":[{\"path\":\"" + longName + "\"}]"))));
        assertEquals(List.of("too_long@"), problems(read(manifest("\"files\":[],\"" + longName + "\":1"))));
    }

    @Test
    void givenADocumentOf9MiB_whenRead_thenItIsTooLarge() {
        byte[] bytes = new byte[9 * 1024 * 1024];
        java.util.Arrays.fill(bytes, (byte) ' ');

        assertEquals(List.of("too_large@"), problems(ManifestReader.read(bytes, "")));
    }

    @Test
    void givenBadEncodings_whenRead_thenTheProblemIsEncoding() {
        byte[] utf16 = "{\"format\":\"shipcheck.manifest\"}".getBytes(StandardCharsets.UTF_16);
        byte[] nul = "{\"format\":\"shipcheck.manifest\",\"formatVersion\":1,\"files\":[],\"x-a\":\"a\u0000b\"}".getBytes(StandardCharsets.UTF_8);
        byte[] invalid = {'{', '"', (byte) 0xC3, '"', ':', '1', '}'};

        assertEquals(List.of("encoding@"), problems(ManifestReader.read(utf16, "")));
        assertEquals(List.of("encoding@"), problems(ManifestReader.read(nul, "")));
        assertEquals(List.of("encoding@"), problems(ManifestReader.read(invalid, "")));
        assertEquals(List.of("encoding@"), problems(read(manifest("\"files\":[{\"path\":\"\\ud800\"}]"))));
    }

    @Test
    void givenANumberOf5000Digits_whenAFileSizeIsRead_thenItIsAnInvalidValueNotAFailure() {
        String json = manifest("\"files\":[{\"path\":\"a\",\"size\":" + "9".repeat(5000) + "}]");

        assertEquals(List.of("invalid_value@/files/0/size"), problems(read(json)));
    }

    // ---- content level -------------------------------------------------------------------------------

    static Stream<Arguments> contentProblems() {
        return Stream.of(
                Arguments.of("a misspelt member", "\"files\":[{\"path\":\"a\",\"sise\":1}]", "unknown_member@/files/0/sise"),
                Arguments.of("allow is not part of 0.1", "\"files\":[],\"unexpected\":{\"allow\":[\"*.log\"]}", "unknown_member@/unexpected/allow"),
                Arguments.of("an unknown top-level member", "\"files\":[],\"extra\":1", "unknown_member@/extra"),
                Arguments.of("an unknown member of build", "\"files\":[],\"build\":{\"id\":\"x\"}", "unknown_member@/build/id"),
                Arguments.of("no files member", "\"build\":{}", "missing_member@/files"),
                Arguments.of("a file without a path", "\"files\":[{\"size\":1}]", "missing_member@/files/0/path"),
                Arguments.of("files is an object", "\"files\":{}", "wrong_type@/files"),
                Arguments.of("a file is a string", "\"files\":[\"a\"]", "wrong_type@/files/0"),
                Arguments.of("build is a string", "\"files\":[],\"build\":\"x\"", "wrong_type@/build"),
                Arguments.of("unexpected is an array", "\"files\":[],\"unexpected\":[]", "wrong_type@/unexpected"),
                Arguments.of("the path is a number", "\"files\":[{\"path\":1}]", "wrong_type@/files/0/path"),
                Arguments.of("the size is a string", "\"files\":[{\"path\":\"a\",\"size\":\"1\"}]", "wrong_type@/files/0/size"),
                Arguments.of("required is a string", "\"files\":[{\"path\":\"a\",\"required\":\"yes\"}]", "wrong_type@/files/0/required"),
                Arguments.of("critical is a number", "\"files\":[{\"path\":\"a\",\"critical\":1}]", "wrong_type@/files/0/critical"),
                Arguments.of("report is a string", "\"files\":[],\"unexpected\":{\"report\":\"true\"}", "wrong_type@/unexpected/report"),
                Arguments.of("references is a string", "\"files\":[{\"path\":\"a\",\"references\":\"b\"}]", "wrong_type@/files/0/references"),
                Arguments.of("a reference is a number", "\"files\":[{\"path\":\"a\",\"references\":[1]}]", "wrong_type@/files/0/references/0"),
                Arguments.of("ignore is an object", "\"files\":[],\"unexpected\":{\"ignore\":{}}", "wrong_type@/unexpected/ignore"),
                Arguments.of("the build name is a number", "\"files\":[],\"build\":{\"name\":1}", "wrong_type@/build/name"),
                Arguments.of("a negative size", "\"files\":[{\"path\":\"a\",\"size\":-1}]", "invalid_value@/files/0/size"),
                Arguments.of("a fractional size", "\"files\":[{\"path\":\"a\",\"size\":1.5}]", "invalid_value@/files/0/size"),
                Arguments.of("an exponent size", "\"files\":[{\"path\":\"a\",\"size\":1e3}]", "invalid_value@/files/0/size"),
                Arguments.of("a size with a leading zero", "\"files\":[{\"path\":\"a\",\"size\":007}]", "invalid_value@/files/0/size"),
                Arguments.of("a size above 2^53 - 1", "\"files\":[{\"path\":\"a\",\"size\":9007199254740992}]", "invalid_value@/files/0/size"),
                Arguments.of("a size of 17 digits", "\"files\":[{\"path\":\"a\",\"size\":00000000000000001}]", "invalid_value@/files/0/size"),
                Arguments.of("an upper case hash", "\"files\":[{\"path\":\"a\",\"sha256\":\"" + HASH.toUpperCase() + "\"}]", "invalid_value@/files/0/sha256"),
                Arguments.of("a short hash", "\"files\":[{\"path\":\"a\",\"sha256\":\"abc\"}]", "invalid_value@/files/0/sha256"),
                Arguments.of("a bad group", "\"files\":[{\"path\":\"a\",\"group\":\"Audio\"}]", "invalid_value@/files/0/group"),
                Arguments.of("an empty group", "\"files\":[{\"path\":\"a\",\"group\":\"\"}]", "invalid_value@/files/0/group"),
                Arguments.of("a bad platform", "\"files\":[],\"build\":{\"platform\":\"Windows X64\"}", "invalid_value@/build/platform"),
                Arguments.of("an empty build name", "\"files\":[],\"build\":{\"name\":\"\"}", "invalid_value@/build/name"),
                Arguments.of("a build name of 121 characters", "\"files\":[],\"build\":{\"name\":\"" + "n".repeat(121) + "\"}", "invalid_value@/build/name"),
                Arguments.of("a build version of 65 characters", "\"files\":[],\"build\":{\"version\":\"" + "1".repeat(65) + "\"}", "invalid_value@/build/version"),
                Arguments.of("a control character in the build name", "\"files\":[],\"build\":{\"name\":\"a\\u0007b\"}", "invalid_value@/build/name"),
                Arguments.of("a DEL in the build name", "\"files\":[],\"build\":{\"name\":\"a\\u007fb\"}", "invalid_value@/build/name"),
                Arguments.of("the manifest listing itself", "\"files\":[{\"path\":\"shipcheck.manifest.json\"}]", "invalid_value@/files/0/path"),
                Arguments.of("a path with a dot segment", "\"files\":[{\"path\":\"a/./b\"}]", "invalid_path@/files/0/path"),
                Arguments.of("a path that climbs", "\"files\":[{\"path\":\"../a\"}]", "invalid_path@/files/0/path"),
                Arguments.of("a path with .. in the middle", "\"files\":[{\"path\":\"a/../b\"}]", "invalid_path@/files/0/path"),
                Arguments.of("an absolute path", "\"files\":[{\"path\":\"/etc/passwd\"}]", "invalid_path@/files/0/path"),
                Arguments.of("a drive path with a backslash", "\"files\":[{\"path\":\"C:\\\\Windows\\\\a\"}]", "invalid_path@/files/0/path"),
                Arguments.of("a backslash", "\"files\":[{\"path\":\"a\\\\b\"}]", "invalid_path@/files/0/path"),
                Arguments.of("an empty path", "\"files\":[{\"path\":\"\"}]", "invalid_path@/files/0/path"),
                Arguments.of("an empty segment", "\"files\":[{\"path\":\"a//b\"}]", "invalid_path@/files/0/path"),
                Arguments.of("a trailing slash", "\"files\":[{\"path\":\"a/\"}]", "invalid_path@/files/0/path"),
                Arguments.of("a control character in a path", "\"files\":[{\"path\":\"a\\nb\"}]", "invalid_path@/files/0/path"),
                Arguments.of("a bad reference", "\"files\":[{\"path\":\"a\",\"references\":[\"../x\"]}]", "invalid_path@/files/0/references/0"),
                Arguments.of("a bad ignore entry", "\"files\":[],\"unexpected\":{\"ignore\":[\"/x\"]}", "invalid_path@/unexpected/ignore/0"),
                Arguments.of("the same path twice", "\"files\":[{\"path\":\"a\"},{\"path\":\"a\"}]", "duplicate_path@/files/1/path"),
                Arguments.of("the same reference twice", "\"files\":[{\"path\":\"a\",\"references\":[\"b\",\"b\"]}]", "duplicate_path@/files/0/references/1"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("contentProblems")
    void givenAContentProblem_whenRead_thenItIsReportedWithTheProblemAndThePointer(String what, String members, String expected) {
        assertEquals(List.of(expected), problems(read(manifest(members))), what);
    }

    @Test
    void givenTwoPathsThatDifferOnlyInCase_whenRead_thenTheyAreTwoFiles() {
        assertTrue(read(manifest("\"files\":[{\"path\":\"a.png\"},{\"path\":\"A.png\"}]")).valid());
    }

    @Test
    void givenTheCaseSensitiveFileName_whenAnotherSpellingIsListed_thenItIsAnOrdinaryFile() {
        assertTrue(read(manifest("\"files\":[{\"path\":\"Shipcheck.Manifest.json\"}]")).valid());
    }

    @Test
    void givenAManifestInAWrapperFolder_whenAPathMakesPrefixAndPathLongerThan1024_thenItIsInvalidPath() {
        String wrapper = "w".repeat(1000) + "/";
        String ok = "p".repeat(23);
        String tooLong = "p".repeat(24);

        assertTrue(read(manifest("\"files\":[{\"path\":\"" + ok + "\"}]"), wrapper).valid());
        assertEquals(List.of("invalid_path@/files/0/path"), problems(read(manifest("\"files\":[{\"path\":\"" + tooLong + "\"}]"), wrapper)));
        assertEquals(
                List.of("invalid_path@/files/0/references/0"),
                problems(read(manifest("\"files\":[{\"path\":\"a\",\"references\":[\"" + tooLong + "\"]}]"), wrapper)));
        assertEquals(
                List.of("invalid_path@/unexpected/ignore/0"),
                problems(read(manifest("\"files\":[],\"unexpected\":{\"ignore\":[\"" + tooLong + "\"]}"), wrapper)));
        assertTrue(read(manifest("\"files\":[{\"path\":\"" + tooLong + "\"}]"), "").valid(), "without a wrapper the same path is fine");
    }

    @Test
    void givenAPathOf5000Segments_whenRead_thenItIsTooLongOrAnInvalidPathAndNeverAFailure() {
        String path = "a/".repeat(5000) + "a";

        assertEquals(List.of("too_long@"), problems(read(manifest("\"files\":[{\"path\":\"" + path + "\"}]"))));
        String climbing = "../".repeat(300) + "a";
        assertEquals(List.of("invalid_path@/files/0/path"), problems(read(manifest("\"files\":[{\"path\":\"" + climbing + "\"}]"))));
        String deep = "a/".repeat(500) + "a";
        assertTrue(read(manifest("\"files\":[{\"path\":\"" + deep + "\"}]")).valid(), "1001 characters in 501 segments are a path");
    }

    // ---- counting limits ------------------------------------------------------------------------------

    @Test
    void givenMoreThan100000Files_whenRead_thenTheProblemIsTooManyItemsAndTheRestIsNotValidated() {
        StringBuilder files = new StringBuilder("\"files\":[");
        for (int i = 0; i < 100_001; i++) {
            files.append(i == 0 ? "" : ",").append("{\"path\":\"f").append(i).append("\"}");
        }
        files.append("]");

        assertEquals(List.of("too_many_items@/files"), problems(read(manifest(files.toString()))));
    }

    @Test
    void givenExactly100000Files_whenRead_thenTheManifestIsValid() {
        StringBuilder files = new StringBuilder("\"files\":[");
        for (int i = 0; i < 100_000; i++) {
            files.append(i == 0 ? "" : ",").append("{\"path\":\"f").append(i).append("\"}");
        }
        files.append("]");

        Result result = read(manifest(files.toString()));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(100_000, result.manifest().files().size());
    }

    @Test
    void givenMoreThan64Groups_whenRead_thenTheProblemIsTooManyItemsOnceAtTheFirstOneOver() {
        StringBuilder files = new StringBuilder("\"files\":[");
        for (int i = 0; i < 70; i++) {
            files.append(i == 0 ? "" : ",").append("{\"path\":\"f").append(i).append("\",\"group\":\"g").append(i).append("\"}");
        }
        files.append("]");

        assertEquals(List.of("too_many_items@/files/64/group"), problems(read(manifest(files.toString()))));
    }

    @Test
    void givenTheDefaultGroupAndSixtyThreeOthers_whenRead_thenThatIsExactlyTheLimit() {
        StringBuilder files = new StringBuilder("\"files\":[{\"path\":\"d\"}");
        for (int i = 0; i < 63; i++) {
            files.append(",{\"path\":\"f").append(i).append("\",\"group\":\"g").append(i).append("\"}");
        }
        files.append("]");

        Result result = read(manifest(files.toString()));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(64, result.manifest().groups().size());
    }

    @Test
    void givenMoreThan1000ReferencesInOneFile_whenRead_thenTheProblemIsTooManyItems() {
        StringBuilder refs = new StringBuilder("[");
        for (int i = 0; i < 1001; i++) {
            refs.append(i == 0 ? "" : ",").append("\"r").append(i).append("\"");
        }
        refs.append("]");

        assertEquals(
                List.of("too_many_items@/files/0/references"),
                problems(read(manifest("\"files\":[{\"path\":\"a\",\"references\":" + refs + "}]"))));
    }

    @Test
    void givenMoreThan500000ReferencesInAll_whenRead_thenTheProblemIsTooManyItemsOnce() {
        StringBuilder refs = new StringBuilder("[");
        for (int i = 0; i < 1000; i++) {
            refs.append(i == 0 ? "" : ",").append("\"r").append(i).append("\"");
        }
        refs.append("]");
        StringBuilder files = new StringBuilder("\"files\":[");
        // 501 files of 1000 references: 501000 in all; the document stays under 8 MiB
        for (int i = 0; i < 501; i++) {
            files.append(i == 0 ? "" : ",").append("{\"path\":\"f").append(i).append("\",\"references\":").append(refs).append("}");
        }
        files.append("]");

        List<String> problems = problems(read(manifest(files.toString())));

        assertEquals(List.of("too_many_items@/files/500/references"), problems);
    }

    @Test
    void givenMoreThan1000IgnoreEntries_whenRead_thenTheProblemIsTooManyItems() {
        StringBuilder ignore = new StringBuilder("[");
        for (int i = 0; i < 1001; i++) {
            ignore.append(i == 0 ? "" : ",").append("\"i").append(i).append("\"");
        }
        ignore.append("]");

        assertEquals(
                List.of("too_many_items@/unexpected/ignore"),
                problems(read(manifest("\"files\":[],\"unexpected\":{\"ignore\":" + ignore + "}"))));
    }

    // ---- many problems ---------------------------------------------------------------------------------

    @Test
    void givenTwentyFiveProblems_whenRead_thenTheFirstTwentyAreReportedInDocumentOrderAndOneMoreProblemsMarker() {
        StringBuilder files = new StringBuilder("\"files\":[");
        for (int i = 0; i < 25; i++) {
            files.append(i == 0 ? "" : ",").append("{\"path\":\"f").append(i).append("\",\"size\":-1}");
        }
        files.append("]");

        List<String> problems = problems(read(manifest(files.toString())));

        assertEquals(21, problems.size());
        assertEquals("invalid_value@/files/0/size", problems.get(0));
        assertEquals("invalid_value@/files/19/size", problems.get(19));
        assertEquals("more_problems@", problems.get(20));
    }

    @Test
    void givenExactlyTwentyProblems_whenRead_thenThereIsNoMoreProblemsMarker() {
        StringBuilder files = new StringBuilder("\"files\":[");
        for (int i = 0; i < 20; i++) {
            files.append(i == 0 ? "" : ",").append("{\"path\":\"f").append(i).append("\",\"size\":-1}");
        }
        files.append("]");

        List<String> problems = problems(read(manifest(files.toString())));

        assertEquals(20, problems.size());
        assertFalse(problems.contains("more_problems@"));
    }

    // ---- pointers ----------------------------------------------------------------------------------------

    @Test
    void givenAMemberNameWithSlashAndTilde_whenItIsUnknown_thenThePointerIsEscaped() {
        assertEquals(List.of("unknown_member@/a~1b~0c"), problems(read(manifest("\"files\":[],\"a/b~c\":1"))));
    }

    @Test
    void givenAnUnknownMemberWithAVeryLongName_whenRead_thenThePointerIsCutAt128CodePoints() {
        String name = "n".repeat(1000);

        Result result = read(manifest("\"files\":[],\"" + name + "\":1"));

        String pointer = result.problems().get(0).pointer();
        assertEquals(128, pointer.codePointCount(0, pointer.length()));
        assertTrue(pointer.startsWith("/nnn"));
    }

    @Test
    void givenAPointerThatWouldEndInAnEmojiPair_whenItIsCut_thenNoSurrogateIsSplit() {
        String name = "n".repeat(126) + "\uD83D\uDE00\uD83D\uDE00";

        String pointer = ManifestReader.cut("/" + name);

        assertEquals(128, pointer.codePointCount(0, pointer.length()));
        assertTrue(Character.isLowSurrogate(pointer.charAt(pointer.length() - 1)), "ends on a whole emoji");
        assertNotNull(pointer);
        assertNull(null);
    }

    @Test
    void givenIntegersAsText_whenParsed_thenOnlyNonNegativeDigitsWithinTheSafeRangeAreNumbers() {
        assertEquals(0L, ManifestReader.integer("0"));
        assertEquals(9007199254740991L, ManifestReader.integer("9007199254740991"));
        assertNull(ManifestReader.integer("9007199254740992"));
        assertNull(ManifestReader.integer("00"));
        assertNull(ManifestReader.integer("-0"));
        assertNull(ManifestReader.integer("1.0"));
        assertNull(ManifestReader.integer("1e2"));
        assertNull(ManifestReader.integer(""));
        assertNull(ManifestReader.integer("12345678901234567"));
    }
}
