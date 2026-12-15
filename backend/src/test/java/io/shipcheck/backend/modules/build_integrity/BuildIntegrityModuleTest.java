package io.shipcheck.backend.modules.build_integrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.RunFindingSink;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.SkippedEntry;
import io.shipcheck.backend.support.ModuleTestKit;
import io.shipcheck.backend.support.ModuleTestKit.Outcome;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Build Integrity as the core runs it (docs/manifest.md): the sample builds of section 8, one test per rule and the
 * limits of the hostile fixtures of section 7, all on in-memory inputs.
 */
@Tag("unit")
class BuildIntegrityModuleTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final BuildIntegrityModule MODULE = new BuildIntegrityModule();

    private static Map<String, byte[]> files(String... pathAndContent) {
        return ModuleTestKit.text(pathAndContent);
    }

    private static String manifest(String members) {
        return "{\"format\":\"shipcheck.manifest\",\"formatVersion\":1," + members + "}";
    }

    private static Outcome run(Map<String, byte[]> contents) throws InterruptedException {
        return ModuleTestKit.run(MODULE, contents);
    }

    private static JsonNode document(Outcome outcome) {
        return JSON.readTree(outcome.documentJson());
    }

    private static List<RunFindingSink.Stored> of(Outcome outcome, String code) {
        return outcome.findings().stream().filter(finding -> finding.code().equals(code)).toList();
    }

    private static List<String> codes(Outcome outcome) {
        return outcome.findings().stream().map(RunFindingSink.Stored::code).toList();
    }

    private static List<String> paths(Outcome outcome) {
        return outcome.findings().stream().map(RunFindingSink.Stored::path).toList();
    }

    private static void assertDocument(String golden, Outcome outcome) throws IOException {
        try (InputStream in = BuildIntegrityModuleTest.class.getResourceAsStream("/golden/" + golden)) {
            assertTrue(in != null, "golden file " + golden);
            assertEquals(JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8)), document(outcome), outcome.documentJson());
        }
    }

    // ---- the sample builds ------------------------------------------------------------------------------

    @Test
    void givenTheCompleteBuild_whenAnalyzed_thenThereIsNoFindingAndSevenFilesAreOk() throws Exception {
        Outcome outcome = run(SampleBuilds.complete());

        assertTrue(outcome.applied());
        ModuleTestKit.assertGolden("build-integrity-complete.json", outcome);
        assertDocument("build-integrity-complete.summary.json", outcome);
    }

    @Test
    void givenTheBrokenBuild_whenAnalyzed_thenTheFindingsAreTheSevenOfTheDocument() throws Exception {
        Outcome outcome = run(SampleBuilds.broken());

        ModuleTestKit.assertGolden("build-integrity-broken.json", outcome);
        assertDocument("build-integrity-broken.summary.json", outcome);
    }

    @Test
    void givenTheBrokenBuildInAZipWithAWrapperFolder_whenAnalyzed_thenEveryPathCarriesThePrefix() throws Exception {
        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(SampleBuilds.wrapped()),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.ZIP);

        assertEquals(
                List.of(
                        "Starfall-0.3.1/Starfall_Data/audio/sfx_jump.ogg",
                        "Starfall-0.3.1/Starfall_Data/audio/theme.ogg",
                        "Starfall-0.3.1/Starfall_Data/level0",
                        "Starfall-0.3.1/Starfall_Data/level0",
                        "Starfall-0.3.1/Starfall_Data/shaders/lit.shader",
                        "Starfall-0.3.1/Starfall_Data/textures/hero.png",
                        "Starfall-0.3.1/Thumbs.db"),
                paths(outcome));
        assertEquals(
                List.of(
                        "Starfall-0.3.1/Starfall_Data/audio/sfx_jump.ogg",
                        "Starfall-0.3.1/Starfall_Data/audio/theme.ogg"),
                of(outcome, BuildIntegrityModule.BROKEN_REFERENCE).stream().map(f -> f.params().get("referenceTarget")).toList(),
                "a reference carries the wrapper folder too");
        assertEquals(
                "Starfall-0.3.1/Starfall_Data/audio/Sfx_Jump.ogg",
                of(outcome, BuildIntegrityModule.FILE_CASE_MISMATCH).get(0).params().get("foundPath"));
        JsonNode summary = document(outcome);
        assertEquals("Starfall-0.3.1/shipcheck.manifest.json", summary.at("/manifest/path").asString());
        assertEquals(1, summary.get("unexpected").asLong(), "__MACOSX next to the wrapper is outside the build");
    }

    @Test
    void givenTheSampleBuilds_whenAnalyzedAgain_thenTheResultIsIdenticalInAnyEnvironment() throws Exception {
        ModuleTestKit.assertDeterministic(MODULE, SampleBuilds.broken());
        ModuleTestKit.assertDeterministic(MODULE, SampleBuilds.complete());
    }

    // ---- BI1: finding the manifest --------------------------------------------------------------------

    @Test
    void givenNoManifest_whenAnalyzed_thenTheOneFindingIsManifestMissingWithoutPath() throws Exception {
        Map<String, byte[]> input = SampleBuilds.broken();
        input.remove(SampleBuilds.MANIFEST_PATH);

        Outcome outcome = run(input);

        assertEquals(List.of(BuildIntegrityModule.MANIFEST_MISSING), codes(outcome));
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals(Severity.HIGH, finding.severity());
        assertNull(finding.path());
        assertEquals(Map.of(), finding.params());
        JsonNode summary = document(outcome);
        assertEquals("missing", summary.get("manifestState").asString());
        assertTrue(summary.get("manifest").isNull());
        assertEquals(0, summary.get("expected").asLong());
        assertEquals(0, summary.get("groups").size());
    }

    @Test
    void givenAManifestDeeperThanOneFolder_whenAnalyzed_thenItIsAnOrdinaryFileAndNoManifestIsFound() throws Exception {
        Outcome outcome = run(files("a/b/shipcheck.manifest.json", manifest("\"files\":[]"), "x", "1"));

        assertEquals(List.of(BuildIntegrityModule.MANIFEST_MISSING), codes(outcome));
    }

    @Test
    void givenANameLikeTheManifestButNotTheManifest_whenAnalyzed_thenNoManifestIsFound() throws Exception {
        Outcome outcome = run(files("Shipcheck.manifest.json", "{}", "x.shipcheck.manifest.json", "{}", "./../shipcheck.manifest.json", "{}"));

        assertEquals(List.of(BuildIntegrityModule.MANIFEST_MISSING), codes(outcome));
    }

    @Test
    void givenNoManifestAndAnIncompleteSkipList_whenAnalyzed_thenSkipListTruncatedIsAdded() throws Exception {
        Outcome complete = ModuleTestKit.run(
                MODULE, ModuleTestKit.files(files("a", "1"), List.of(), true), ModuleTestKit.genericEngine(), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);
        Outcome truncated = ModuleTestKit.run(
                MODULE, ModuleTestKit.files(files("a", "1"), List.of(), false), ModuleTestKit.genericEngine(), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);

        assertEquals(List.of(BuildIntegrityModule.MANIFEST_MISSING), codes(complete));
        assertEquals(
                List.of(BuildIntegrityModule.MANIFEST_MISSING, BuildIntegrityModule.SKIP_LIST_TRUNCATED), codes(truncated));
        assertEquals(Severity.MEDIUM, of(truncated, BuildIntegrityModule.SKIP_LIST_TRUNCATED).get(0).severity());
    }

    @Test
    void givenAManifestAtTheRootAndInAFolder_whenAnalyzed_thenTheFindingIsAmbiguousWithBothCandidates() throws Exception {
        Outcome outcome = run(files(
                "shipcheck.manifest.json", manifest("\"files\":[]"),
                "w/shipcheck.manifest.json", manifest("\"files\":[]"),
                "w/a", "1"));

        assertEquals(List.of(BuildIntegrityModule.MANIFEST_AMBIGUOUS), codes(outcome));
        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals(List.of("shipcheck.manifest.json", "w/shipcheck.manifest.json"), finding.params().get("candidates"));
        assertEquals(2L, ((Number) finding.params().get("candidatesTotal")).longValue());
        assertEquals("ambiguous", document(outcome).get("manifestState").asString());
    }

    @Test
    void givenTwoWrapperFolders_whenAnalyzed_thenNoManifestIsPickedAndNoFileRuleRuns() throws Exception {
        Outcome outcome = run(files(
                "one/shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"missing\"}]"),
                "two/shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"missing\"}]")));

        assertEquals(List.of(BuildIntegrityModule.MANIFEST_AMBIGUOUS), codes(outcome));
    }

    @Test
    void givenTwoHundredWrapperFolders_whenAnalyzed_thenTheCandidatesAreCutAtOneHundredAndTheTotalIsTrue() throws Exception {
        Map<String, byte[]> input = new LinkedHashMap<>();
        for (int i = 0; i < 200; i++) {
            input.put(String.format("w%03d/shipcheck.manifest.json", i), manifest("\"files\":[]").getBytes(StandardCharsets.UTF_8));
        }

        Outcome outcome = run(input);

        RunFindingSink.Stored finding = of(outcome, BuildIntegrityModule.MANIFEST_AMBIGUOUS).get(0);
        List<?> candidates = (List<?>) finding.params().get("candidates");
        assertEquals(100, candidates.size());
        assertEquals("w000/shipcheck.manifest.json", candidates.get(0));
        assertEquals(200L, ((Number) finding.params().get("candidatesTotal")).longValue());
    }

    @Test
    void givenWrapperFoldersWithLongNames_whenAnalyzed_thenTheCandidatesFitSixThousandBytesAndTheSink() throws Exception {
        Map<String, byte[]> input = new LinkedHashMap<>();
        for (int i = 0; i < 200; i++) {
            input.put(String.format("%03d%s/shipcheck.manifest.json", i, "x".repeat(300)), new byte[0]);
        }

        Outcome outcome = run(input);

        RunFindingSink.Stored finding = of(outcome, BuildIntegrityModule.MANIFEST_AMBIGUOUS).get(0);
        List<?> candidates = (List<?>) finding.params().get("candidates");
        // 6000 bytes in all: each item is 327 characters and 3 bytes of overhead
        assertEquals(18, candidates.size());
        assertEquals(200L, ((Number) finding.params().get("candidatesTotal")).longValue());
    }

    @Test
    void givenWrapperFoldersWithQuotesAndControlCharacters_whenAnalyzed_thenTheCandidatesAreWhatTheSinkKeeps() throws Exception {
        Outcome outcome = run(files(
                "a\"b/shipcheck.manifest.json", "{}",
                "c\u0001d/shipcheck.manifest.json", "{}"));

        List<?> candidates = (List<?>) of(outcome, BuildIntegrityModule.MANIFEST_AMBIGUOUS).get(0).params().get("candidates");
        assertEquals(List.of("a\"b/shipcheck.manifest.json", "c�d/shipcheck.manifest.json"), candidates);
    }

    @Test
    void givenTheBoundedList_whenAnItemWouldNotFit_thenTheListEndsBeforeItAndKeepsTheOrder() {
        List<String> paths = new ArrayList<>();
        paths.add("a".repeat(5990));
        paths.add("b".repeat(10));
        paths.add("c");

        assertEquals(List.of("a".repeat(5990)), Discovery.bounded(paths));
        assertEquals(List.of(), Discovery.bounded(List.of()));
    }

    // ---- BI2: reading the manifest ----------------------------------------------------------------------

    @Test
    void givenAnInvalidManifest_whenAnalyzed_thenEveryProblemIsOneFindingOnTheManifestAndNoFileRuleRuns() throws Exception {
        Outcome outcome = run(files(
                "shipcheck.manifest.json",
                "{ \"format\": \"shipcheck.manifest\", \"formatVersion\": 1,\n"
                        + "  \"files\": [ { \"path\": \"Starfall.exe\", \"size\": \"23\" }, { \"path\": \"../etc/passwd\" }, { \"path\": \"a.txt\", \"sise\": 1 } ] }",
                "Starfall.exe", "x"));

        assertEquals(3, outcome.findings().size());
        List<String> seen = new ArrayList<>();
        for (RunFindingSink.Stored finding : outcome.findings()) {
            assertEquals(BuildIntegrityModule.MANIFEST_INVALID, finding.code());
            assertEquals(Severity.HIGH, finding.severity());
            assertEquals("shipcheck.manifest.json", finding.path());
            assertNull(finding.line());
            seen.add(finding.params().get("manifestPointer") + " " + finding.params().get("manifestProblem"));
        }
        assertEquals(List.of("/files/0/size wrong_type", "/files/1/path invalid_path", "/files/2/sise unknown_member"), seen);
        JsonNode summary = document(outcome);
        assertEquals("invalid", summary.get("manifestState").asString());
        assertEquals("shipcheck.manifest.json", summary.at("/manifest/path").asString());
        assertTrue(summary.at("/manifest/formatVersion").isNull());
        assertTrue(summary.at("/manifest/build").isNull());
        assertEquals(0, summary.get("expected").asLong());
    }

    @Test
    void givenASyntaxError_whenAnalyzed_thenTheFindingCarriesTheLine() throws Exception {
        Outcome outcome = run(files("shipcheck.manifest.json", "{\r\n\"format\":\r\n\r\n"));

        RunFindingSink.Stored finding = outcome.findings().get(0);
        assertEquals("syntax", finding.params().get("manifestProblem"));
        assertEquals(3, finding.line());
    }

    @Test
    void givenTwentyFiveWrongSizes_whenAnalyzed_thenTwentyAreReportedAndOneMarkerAndTheCanonicalOrderIsByPointer() throws Exception {
        StringBuilder list = new StringBuilder("\"files\":[");
        for (int i = 0; i < 25; i++) {
            list.append(i == 0 ? "" : ",").append("{\"path\":\"f").append(i).append("\",\"size\":\"x\"}");
        }
        list.append("]");

        Outcome outcome = run(files("shipcheck.manifest.json", manifest(list.toString())));

        assertEquals(21, outcome.findings().size());
        List<Object> pointers = outcome.findings().stream().map(finding -> finding.params().get("manifestPointer")).toList();
        assertEquals("", pointers.get(0), "the more_problems marker has the empty pointer, which sorts first");
        assertEquals("more_problems", outcome.findings().get(0).params().get("manifestProblem"));
        assertEquals("/files/0/size", pointers.get(1));
        assertEquals("/files/1/size", pointers.get(2));
        assertEquals("/files/10/size", pointers.get(3), "/files/10 sorts before /files/2");
    }

    @Test
    void givenAManifestInTheSkippedList_whenAnalyzed_thenItIsUnreadable() throws Exception {
        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(files("a", "1"), List.of(new SkippedEntry("shipcheck.manifest.json", "too_large")), true),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);

        assertEquals(List.of(BuildIntegrityModule.MANIFEST_INVALID), codes(outcome));
        assertEquals("unreadable", outcome.findings().get(0).params().get("manifestProblem"));
        assertEquals("shipcheck.manifest.json", outcome.findings().get(0).path());
        assertEquals("invalid", document(outcome).get("manifestState").asString());
    }

    @Test
    void givenAManifestAboveEightMebibytes_whenAnalyzed_thenItIsTooLargeWithoutBeingRead() throws Exception {
        byte[] big = new byte[8 * 1024 * 1024 + 1];
        java.util.Arrays.fill(big, (byte) ' ');
        Map<String, byte[]> input = new LinkedHashMap<>();
        input.put("shipcheck.manifest.json", big);

        Outcome outcome = run(input);

        assertEquals("too_large", outcome.findings().get(0).params().get("manifestProblem"));
    }

    @Test
    void givenAManifestOfExactlyEightMebibytes_whenAnalyzed_thenItIsRead() throws Exception {
        byte[] exact = new byte[8 * 1024 * 1024];
        java.util.Arrays.fill(exact, (byte) ' ');
        byte[] json = manifest("\"files\":[]").getBytes(StandardCharsets.UTF_8);
        System.arraycopy(json, 0, exact, 0, json.length);
        Map<String, byte[]> input = new LinkedHashMap<>();
        input.put("shipcheck.manifest.json", exact);

        assertEquals(List.of(), codes(run(input)));
    }

    @Test
    void givenAManifestThatCannotBeRead_whenAnalyzed_thenItIsUnreadableAndTheRunDoesNotFail() throws Exception {
        InputFiles failing = new Delegating(ModuleTestKit.files(files("shipcheck.manifest.json", manifest("\"files\":[]")))) {
            @Override
            public byte[] readUpTo(FileEntry entry, int maxBytes) throws IOException {
                throw new IOException("disk gone");
            }
        };

        Outcome outcome = ModuleTestKit.run(
                MODULE, failing, ModuleTestKit.genericEngine(), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);

        assertEquals("unreadable", outcome.findings().get(0).params().get("manifestProblem"));
    }

    @Test
    void givenAHostileWrapperFolderOf1000CharactersAndALongPath_whenAnalyzed_thenTheManifestIsInvalidNotTheRunFailed() throws Exception {
        String wrapper = "w".repeat(1000);
        Map<String, byte[]> input = new LinkedHashMap<>();
        input.put(wrapper + "/shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"" + "p".repeat(100) + "\"}]").getBytes(StandardCharsets.UTF_8));

        Outcome outcome = run(input);

        assertEquals(List.of(BuildIntegrityModule.MANIFEST_INVALID), codes(outcome));
        assertEquals("invalid_path", outcome.findings().get(0).params().get("manifestProblem"));
        assertEquals("/files/0/path", outcome.findings().get(0).params().get("manifestPointer"));
    }

    @Test
    void givenAManifestWithAThousandCharacterWrapperAndNoLongPath_whenAnalyzed_thenTheFilesAreChecked() throws Exception {
        String wrapper = "w".repeat(1000);
        Map<String, byte[]> input = new LinkedHashMap<>();
        input.put(wrapper + "/shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"p\"}]").getBytes(StandardCharsets.UTF_8));

        Outcome outcome = run(input);

        assertEquals(List.of(BuildIntegrityModule.FILE_MISSING), codes(outcome));
        assertEquals(wrapper + "/p", outcome.findings().get(0).path());
    }

    // ---- BI4: the status of an expected file -------------------------------------------------------------

    @Test
    void givenAFileOfAnotherSize_whenItIsCritical_thenTheSeverityIsCriticalElseTheRequiredAndOptionalDefaults() throws Exception {
        Outcome outcome = run(files(
                "shipcheck.manifest.json",
                manifest("\"files\":[{\"path\":\"a\",\"size\":1,\"critical\":true},{\"path\":\"b\",\"size\":1},{\"path\":\"c\",\"size\":1,\"required\":false}]"),
                "a", "22", "b", "22", "c", "22"));

        assertEquals(
                List.of(Severity.CRITICAL, Severity.HIGH, Severity.MEDIUM),
                outcome.findings().stream().map(RunFindingSink.Stored::severity).toList());
        assertEquals(
                Map.of("fileGroup", "default", "expectedBytes", 1L, "actualBytes", 2L),
                outcome.findings().get(0).params());
    }

    @Test
    void givenAFileWithTheRightSizeAndNoHashOrTheRightHash_whenAnalyzed_thenItIsOk() throws Exception {
        Outcome outcome = run(files(
                "shipcheck.manifest.json",
                manifest("\"files\":[{\"path\":\"a\",\"size\":1},{\"path\":\"b\"},{\"path\":\"c\",\"size\":1,\"sha256\":\"" + ONE + "\"}]"),
                "a", "1", "b", "anything", "c", "1"));

        assertEquals(List.of(), codes(outcome));
        JsonNode summary = document(outcome);
        assertEquals(3, summary.get("statuses").get("ok").asLong());
        assertEquals(0, summary.get("statuses").get("unverified").asLong());
        assertEquals(1, summary.get("hashedBytes").asLong(), "only the file that declares a hash is read");
    }

    /** The SHA-256 of the one byte "1". */
    static final String ONE = "6b86b273ff34fce19d6b804eff5a3f5747ada4eaa22f1d49c01e52ddb7875b4b";

    @Test
    void givenACriticalMissingFile_whenAnalyzed_thenTheFindingIsCriticalAndAnOptionalOneHasNoFinding() throws Exception {
        Outcome outcome = run(files(
                "shipcheck.manifest.json",
                manifest("\"files\":[{\"path\":\"a\",\"critical\":true,\"group\":\"core_bin\"},{\"path\":\"b\",\"required\":false,\"critical\":true},{\"path\":\"c\"}]"),
                "x", "1"));

        assertEquals(List.of(BuildIntegrityModule.FILE_MISSING, BuildIntegrityModule.FILE_MISSING), codes(outcome));
        assertEquals(Severity.CRITICAL, outcome.findings().get(0).severity());
        assertEquals(Map.of("fileGroup", "core_bin"), outcome.findings().get(0).params());
        assertEquals(Severity.HIGH, outcome.findings().get(1).severity());
        JsonNode statuses = document(outcome).get("statuses");
        assertEquals(1, statuses.get("optional_missing").asLong());
        assertEquals(2, statuses.get("missing").asLong());
    }

    @Test
    void givenAnOptionalFileOfAnotherSizeOrCase_whenAnalyzed_thenTheFindingIsMedium() throws Exception {
        Outcome outcome = run(files(
                "shipcheck.manifest.json",
                manifest("\"files\":[{\"path\":\"a.png\",\"required\":false},{\"path\":\"b.png\",\"size\":9,\"required\":false}]"),
                "A.png", "1", "b.png", "1"));

        assertEquals(
                List.of(BuildIntegrityModule.FILE_CASE_MISMATCH, BuildIntegrityModule.FILE_SIZE_MISMATCH), codes(outcome));
        assertTrue(outcome.findings().stream().allMatch(finding -> finding.severity() == Severity.MEDIUM));
    }

    @Test
    void givenSizeAndCaseBothWrong_whenAnalyzed_thenTheSizeStatusComesFromTheFileWithTheExactName() throws Exception {
        Outcome outcome = run(files(
                "shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"a.png\",\"size\":9}]"),
                "a.png", "1", "A.png", "1"));

        assertEquals(List.of(BuildIntegrityModule.FILE_SIZE_MISMATCH), codes(outcome));
    }

    @Test
    void givenAlternativeSpellingsOfTheCase_whenTheyAreAmbiguousOrListed_thenTheFileIsMissingNotAMismatch() throws Exception {
        Outcome two = run(files(
                "shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"a.png\"}]"),
                "A.png", "1", "a.PNG", "1"));
        Outcome listed = run(files(
                "shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"a.png\"},{\"path\":\"A.png\"}]"),
                "A.png", "1"));

        assertEquals(List.of(BuildIntegrityModule.FILE_MISSING), codes(two));
        assertEquals("a.png", two.findings().get(0).path());
        assertEquals(List.of(BuildIntegrityModule.FILE_MISSING), codes(listed));
        assertEquals("a.png", listed.findings().get(0).path());
    }

    @Test
    void givenADecomposedNameAgainstAComposedPath_whenAnalyzed_thenItIsACaseMismatch() throws Exception {
        String composed = "café.png";
        String decomposed = Normalizer.normalize(composed, Normalizer.Form.NFD);
        assertFalse(composed.equals(decomposed));

        Outcome outcome = run(files(
                "shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"" + composed + "\"}]"),
                decomposed, "1"));

        assertEquals(List.of(BuildIntegrityModule.FILE_CASE_MISMATCH), codes(outcome));
        assertEquals(decomposed, outcome.findings().get(0).params().get("foundPath"));
    }

    @Test
    void givenTurkishLettersInTheNames_whenAnalyzedUnderATurkishLocale_thenTheFoldIsStillTheRootLocaleOne() throws Exception {
        java.util.Locale before = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"));
            Outcome outcome = run(files(
                    "shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"TITLE.txt\"}]"),
                    "title.txt", "1"));

            assertEquals(List.of(BuildIntegrityModule.FILE_CASE_MISMATCH), codes(outcome));
        } finally {
            java.util.Locale.setDefault(before);
        }
    }

    @Test
    void givenSkippedEntries_whenAFileIsNotInTheInventory_thenTheStatusIsSkippedWithTheReason() throws Exception {
        List<SkippedEntry> skipped = List.of(
                new SkippedEntry("big.bin", "too_large"),
                new SkippedEntry("Data", "symlink"),
                new SkippedEntry("Data/sub/deep", "path_too_long"),
                new SkippedEntry("Data/sub/exact.bin", "special_file"));
        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(
                        files(
                                "shipcheck.manifest.json",
                                manifest("\"files\":[{\"path\":\"big.bin\",\"critical\":true},{\"path\":\"Data/a.bin\",\"group\":\"data\"},"
                                        + "{\"path\":\"Data/sub/exact.bin\"},{\"path\":\"Data/sub/deep/x\"},{\"path\":\"Data2/b.bin\"},{\"path\":\"Dat/c.bin\"}]")),
                        skipped,
                        true),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);

        Map<String, String> reasonByPath = new LinkedHashMap<>();
        for (RunFindingSink.Stored finding : outcome.findings()) {
            reasonByPath.put(finding.path(), finding.code().substring("build_integrity.".length()) + ":" + finding.params().get("skipReason"));
        }
        assertEquals(
                Map.of(
                        "Data/a.bin", "file_skipped:symlink",
                        "Data/sub/deep/x", "file_skipped:path_too_long",
                        "Data/sub/exact.bin", "file_skipped:special_file",
                        "big.bin", "file_skipped:too_large",
                        "Data2/b.bin", "file_missing:null",
                        "Dat/c.bin", "file_missing:null"),
                reasonByPath);
        assertEquals(Severity.CRITICAL, of(outcome, BuildIntegrityModule.FILE_SKIPPED).stream()
                .filter(finding -> finding.path().equals("big.bin")).findFirst().orElseThrow().severity());
        assertEquals(4, document(outcome).at("/statuses/skipped").asLong());
    }

    @Test
    void givenTheWrapperFolderItselfSkipped_whenAFileIsLookedFor_thenItIsMissingNotSkippedByTheWrapper() throws Exception {
        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(
                        files("W/shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"a\"}]")),
                        List.of(new SkippedEntry("W", "symlink")),
                        true),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);

        assertEquals(List.of(BuildIntegrityModule.FILE_MISSING), codes(outcome));
    }

    @Test
    void givenTheSameEntrySkippedForTwoReasons_whenAnalyzed_thenTheSmallestReasonWins() throws Exception {
        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(
                        files("shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"a\"}]")),
                        List.of(new SkippedEntry("a", "unreadable"), new SkippedEntry("a", "encrypted")),
                        true),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);

        assertEquals("encrypted", outcome.findings().get(0).params().get("skipReason"));
    }

    @Test
    void givenAnIncompleteSkipList_whenAFileIsMissing_thenOneSkipListTruncatedAndOnlyThen() throws Exception {
        String missing = manifest("\"files\":[{\"path\":\"a\"},{\"path\":\"b\"}]");
        String optional = manifest("\"files\":[{\"path\":\"a\",\"required\":false}]");
        String present = manifest("\"files\":[{\"path\":\"a\"}]");

        Outcome withMissing = incomplete(missing, files("x", "1"));
        Outcome withOptional = incomplete(optional, files("x", "1"));
        Outcome withPresent = incomplete(present, files("a", "1"));

        assertEquals(
                List.of(BuildIntegrityModule.SKIP_LIST_TRUNCATED, BuildIntegrityModule.FILE_MISSING, BuildIntegrityModule.FILE_MISSING),
                codes(withMissing));
        assertEquals(List.of(), codes(withOptional));
        assertEquals(List.of(), codes(withPresent));
    }

    private static Outcome incomplete(String manifest, Map<String, byte[]> others) throws InterruptedException {
        Map<String, byte[]> input = new LinkedHashMap<>(others);
        input.put("shipcheck.manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
        return ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(input, List.of(), false),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);
    }

    // ---- BI5: files that nothing explains -----------------------------------------------------------------

    @Test
    void givenNoUnexpectedMember_whenTheInputHasExtraFiles_thenNothingIsReported() throws Exception {
        Outcome outcome = run(files(
                "shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"a\"}]"),
                "a", "1", "extra", "1", "dir/extra", "1"));

        assertEquals(List.of(), codes(outcome));
        JsonNode summary = document(outcome);
        assertFalse(summary.get("unexpectedChecked").asBoolean());
        assertEquals(0, summary.get("unexpected").asLong());
    }

    @Test
    void givenReportOnAndAnIgnoreList_whenAnalyzed_thenOnlyFilesOutsideTheListAreReported() throws Exception {
        Outcome outcome = run(files(
                "shipcheck.manifest.json",
                manifest("\"unexpected\":{\"report\":true,\"ignore\":[\"Logs\",\"tmp/keep.txt\"]},\"files\":[{\"path\":\"a\"}]"),
                "a", "1",
                "Logs/player.log", "1",
                "Logs/old/deep.log", "1",
                "Logs2/other.log", "1",
                "Logs", "a file with the name of the ignored folder",
                "tmp/keep.txt", "1",
                "tmp/other.txt", "1",
                "Zed", "1"));

        assertEquals(List.of("Logs2/other.log", "Zed", "tmp/other.txt"), paths(outcome));
        assertTrue(outcome.findings().stream().allMatch(finding -> finding.severity() == Severity.LOW));
        assertEquals(3, document(outcome).get("unexpected").asLong());
        assertTrue(document(outcome).get("unexpectedChecked").asBoolean());
    }

    @Test
    void givenReportOnWithAWrapperFolder_whenAnalyzed_thenTheIgnoreListIsRelativeToTheBuildRoot() throws Exception {
        Outcome outcome = run(files(
                "W/shipcheck.manifest.json",
                manifest("\"unexpected\":{\"report\":true,\"ignore\":[\"Logs\"]},\"files\":[]"),
                "W/Logs/a.log", "1",
                "W/b", "1",
                "Logs/c.log", "1"));

        assertEquals(List.of("W/b"), paths(outcome));
    }

    @Test
    void givenReportOnAndASkippedAndACaseMismatchFile_whenAnalyzed_thenNeitherIsAlsoUnexpected() throws Exception {
        Outcome outcome = run(files(
                "shipcheck.manifest.json", manifest("\"unexpected\":{\"report\":true},\"files\":[{\"path\":\"a.png\"}]"),
                "A.png", "1"));

        assertEquals(List.of(BuildIntegrityModule.FILE_CASE_MISMATCH), codes(outcome));
    }

    // ---- BI-12: descriptor, applicability, self-check -----------------------------------------------------------

    @Test
    void givenTheDescriptor_whenRead_thenItIsTheOneOfTheDocument() {
        var descriptor = MODULE.descriptor();

        assertEquals("build_integrity", descriptor.id());
        assertEquals("0.1.0", descriptor.version());
        assertEquals("0.1", descriptor.moduleApi());
        assertEquals(Set.of(InputKind.FOLDER, InputKind.ZIP), descriptor.inputKinds());
        assertEquals(
                Set.of(
                        "build_integrity.manifest_missing",
                        "build_integrity.manifest_ambiguous",
                        "build_integrity.manifest_invalid",
                        "build_integrity.file_missing",
                        "build_integrity.file_size_mismatch",
                        "build_integrity.file_case_mismatch",
                        "build_integrity.file_skipped",
                        "build_integrity.unexpected_file",
                        "build_integrity.file_hash_mismatch",
                        "build_integrity.broken_reference",
                        "build_integrity.hash_not_checked",
                        "build_integrity.hashing_limited",
                        "build_integrity.skip_list_truncated"),
                descriptor.findingCodes().stream().map(code -> code.code()).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void givenTheSelfCheck_whenRun_thenTheModuleIsReady() {
        assertEquals(ModuleHealth.READY, MODULE.selfCheck());
        assertTrue(MODULE.selfCheck().ready());
    }

    @Test
    void givenAnEmptyInput_whenTheModuleIsAsked_thenItDoesNotApplyAndEmitsNothing() throws Exception {
        Outcome outcome = run(Map.of());

        assertFalse(outcome.applied());
        assertEquals(List.of(), outcome.findings());
        assertTrue(outcome.document().isEmpty());
    }

    @Test
    void givenAFolderOrAZip_whenTheModuleIsAsked_thenItApplies() throws Exception {
        for (InputKind kind : InputKind.values()) {
            Outcome outcome = ModuleTestKit.run(
                    MODULE, ModuleTestKit.files(files("a", "1")), ModuleTestKit.genericEngine(), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK, kind);

            assertTrue(outcome.applied(), kind.name());
        }
    }

    @Test
    void givenACancelledRun_whenAnalyzed_thenTheModuleStopsWithInterruptedException() {
        Map<String, byte[]> input = SampleBuilds.complete();

        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE, ModuleTestKit.files(input), ModuleTestKit.genericEngine(), () -> true, ModuleTestKit.CLOCK));
    }

    @Test
    void givenAManyThousandFileInput_whenCancelled_thenTheDiscoveryAndTheChecksStop() {
        Map<String, byte[]> input = new LinkedHashMap<>();
        StringBuilder list = new StringBuilder("\"files\":[");
        for (int i = 0; i < 2500; i++) {
            input.put("f" + i, new byte[0]);
            list.append(i == 0 ? "" : ",").append("{\"path\":\"g").append(i).append("\"}");
        }
        list.append("]");
        Map<String, byte[]> noManifest = new LinkedHashMap<>(input);
        Map<String, byte[]> withManifest = new LinkedHashMap<>(input);
        withManifest.put("shipcheck.manifest.json", manifest(list.toString()).getBytes(StandardCharsets.UTF_8));

        // cancelled from the second check on: the discovery visits more than 1000 entries and stops at the 2000th
        int[] calls = {0};
        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE, ModuleTestKit.files(withManifest), ModuleTestKit.genericEngine(), () -> ++calls[0] > 1, ModuleTestKit.CLOCK));
        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE, ModuleTestKit.files(noManifest), ModuleTestKit.genericEngine(), () -> true, ModuleTestKit.CLOCK));
    }

    @Test
    void givenTheOutcomesOfTheTests_whenTheyAreAdded_thenEveryDeclaredCodeIsProduced() throws Exception {
        Outcome skipped = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(files("shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"a\"}]")), List.of(new SkippedEntry("a", "symlink")), true),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);
        Map<String, byte[]> noManifest = SampleBuilds.broken();
        noManifest.remove(SampleBuilds.MANIFEST_PATH);
        Outcome ambiguous = run(files("shipcheck.manifest.json", "{}", "w/shipcheck.manifest.json", "{}"));
        Outcome invalid = run(files("shipcheck.manifest.json", "[]"));
        Outcome truncated = ModuleTestKit.run(
                MODULE, ModuleTestKit.files(files("a", "1"), List.of(), false), ModuleTestKit.genericEngine(), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);

        List<Outcome> outcomes = new ArrayList<>(
                List.of(run(SampleBuilds.broken()), skipped, run(noManifest), ambiguous, invalid, truncated));
        outcomes.addAll(BuildIntegrityHashingTest.outcomesOfBothHashingLimitsAndTheReadFailure());

        ModuleTestKit.assertEveryDeclaredCodeIsProduced(MODULE.descriptor(), outcomes);
    }

    @Test
    void givenTheSkipReasonsOfTheModule_whenComparedWithTheCore_thenTheyAreTheSameList() {
        // the list that core.entry_skipped declares (IngestFailureTest ties that list to the SkipReason enum of the ingestion)
        List<String> core = new CoreModule()
                .descriptor().findingCodes().stream()
                        .filter(spec -> spec.code().equals(CoreModule.ENTRY_SKIPPED))
                        .flatMap(spec -> spec.params().stream())
                        .filter(param -> param.name().equals("skipReason"))
                        .flatMap(param -> param.values().stream())
                        .toList();

        assertFalse(core.isEmpty());
        assertEquals(core, List.of(BuildIntegrityModule.SKIP_REASONS));
        assertEquals(
                core,
                MODULE.descriptor().findingCodes().stream()
                        .filter(spec -> spec.code().equals(BuildIntegrityModule.FILE_SKIPPED))
                        .flatMap(spec -> spec.params().stream())
                        .filter(param -> param.name().equals("skipReason"))
                        .flatMap(param -> param.values().stream())
                        .toList());
    }

    // ---- the self check, in every way it can fail ------------------------------------------------------------

    private static ManifestReader.Result readAs(String path, Long size, boolean required, boolean critical, int count) {
        List<Manifest.ExpectedFile> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new Manifest.ExpectedFile(path, size, null, required, critical, "default", List.of()));
        }
        return new ManifestReader.Result(
                new Manifest("", new Manifest.Build(null, null, null), false, List.of(), list, Set.of("default")), List.of());
    }

    private static ModuleHealth checkWith(ManifestReader.Result result, String algorithm, String knownHex) {
        return BuildIntegrityModule.check((bytes, prefix) -> result, algorithm, knownHex);
    }

    private static final String ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Test
    void givenTheExpectedReading_whenTheSelfCheckRunsWithTheSeam_thenTheModuleIsReady() {
        assertEquals(ModuleHealth.READY, checkWith(readAs("a/b.bin", 3L, true, true, 1), "SHA-256", ABC));
        assertEquals(ModuleHealth.READY, BuildIntegrityModule.check(ManifestReader::read, "SHA-256", ABC));
    }

    @Test
    void givenAReaderThatReadsTheConstantManifestWrongly_whenTheSelfCheckRuns_thenTheModuleIsUnavailable() {
        List<ManifestReader.Result> wrong = new ArrayList<>();
        wrong.add(null);
        wrong.add(new ManifestReader.Result(null, List.of()));
        wrong.add(readAs("a/b.bin", 3L, true, true, 0));
        wrong.add(readAs("a/b.bin", 3L, true, true, 2));
        wrong.add(readAs("a/c.bin", 3L, true, true, 1));
        wrong.add(readAs("a/b.bin", null, true, true, 1));
        wrong.add(readAs("a/b.bin", 4L, true, true, 1));
        wrong.add(readAs("a/b.bin", 3L, true, false, 1));
        wrong.add(readAs("a/b.bin", 3L, false, true, 1));

        for (int i = 0; i < wrong.size(); i++) {
            ModuleHealth health = checkWith(wrong.get(i), "SHA-256", ABC);

            assertFalse(health.ready(), "reading " + i);
        }
    }

    @Test
    void givenAHashThatIsNotTheKnownOneOrNotAvailable_whenTheSelfCheckRuns_thenTheModuleIsUnavailable() {
        ManifestReader.Result good = readAs("a/b.bin", 3L, true, true, 1);

        ModuleHealth different = checkWith(good, "SHA-256", "00".repeat(32));
        ModuleHealth shorter = checkWith(good, "SHA-256", ABC.substring(0, 62));
        ModuleHealth other = checkWith(good, "SHA-512", ABC);
        ModuleHealth unknown = checkWith(good, "NoSuchDigest-1", ABC);

        for (ModuleHealth health : List.of(different, shorter, other, unknown)) {
            assertFalse(health.ready());
        }
        assertTrue(unknown.reason().contains("not available"));
        assertTrue(different.reason().contains("not the known value"));
    }

    // ---- BI1 and BI4: the names that a zip made on Windows has --------------------------------------------------

    @Test
    void givenNamesTheWayAZipFromWindowsSpellsThem_whenNormalized_thenTheyAreTheNamesOfTheInventory() {
        assertEquals("Data/level0", Discovery.normalized("Data\\level0"));
        assertEquals("Data/level0", Discovery.normalized("./Data/./level0"));
        assertEquals("Data/level0", Discovery.normalized(".\\Data\\.\\level0\\."));
        assertEquals("Wrapper/shipcheck.manifest.json", Discovery.normalized("Wrapper\\shipcheck.manifest.json"));
        assertEquals("a./b", Discovery.normalized("a./b"), "a segment that ends in a dot is not a dot segment");
        assertEquals("a/.b/..c", Discovery.normalized("a/.b/..c"));
        assertEquals("", Discovery.normalized("."));
        assertEquals("plain/name", Discovery.normalized("plain/name"));
        assertEquals("/abs", Discovery.normalized("\\abs"), "the join of the core keeps an empty first segment");
    }

    @Test
    void givenASkippedFolderSpeltWithBackslashes_whenAFileBelowIsExpected_thenItIsSkippedNotMissing() throws Exception {
        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(
                        files(
                                "shipcheck.manifest.json",
                                manifest("\"files\":[{\"path\":\"Data/level0\",\"critical\":true},{\"path\":\"Data/sub/x.bin\"},"
                                        + "{\"path\":\"Gone/x.bin\"}]")),
                        List.of(new SkippedEntry("Data\\level0", "symlink"), new SkippedEntry(".\\Data\\sub", "too_deep")),
                        true),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);

        Map<String, String> byPath = new LinkedHashMap<>();
        for (RunFindingSink.Stored finding : outcome.findings()) {
            byPath.put(finding.path(), finding.code() + ":" + finding.params().get("skipReason"));
        }
        assertEquals(
                Map.of(
                        "Data/level0", "build_integrity.file_skipped:symlink",
                        "Data/sub/x.bin", "build_integrity.file_skipped:too_deep",
                        "Gone/x.bin", "build_integrity.file_missing:null"),
                byPath);
        assertEquals(Severity.CRITICAL, of(outcome, BuildIntegrityModule.FILE_SKIPPED).stream()
                .filter(finding -> finding.path().equals("Data/level0")).findFirst().orElseThrow().severity());
    }

    @Test
    void givenTheSameEntrySkippedUnderTwoSpellings_whenAnalyzed_thenTheSmallestReasonOfBothWins() throws Exception {
        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(
                        files("shipcheck.manifest.json", manifest("\"files\":[{\"path\":\"a/b\"}]")),
                        List.of(new SkippedEntry("a\\b", "unreadable"), new SkippedEntry("a/b", "encrypted")),
                        true),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);

        assertEquals("encrypted", outcome.findings().get(0).params().get("skipReason"));
    }

    @Test
    void givenASkippedManifestSpeltWithABackslash_whenAnalyzed_thenItIsUnreadable() throws Exception {
        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(files("a", "1"), List.of(new SkippedEntry("Wrapper\\shipcheck.manifest.json", "too_large")), true),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);

        assertEquals(List.of(BuildIntegrityModule.MANIFEST_INVALID), codes(outcome));
        assertEquals("unreadable", outcome.findings().get(0).params().get("manifestProblem"));
        assertEquals("Wrapper/shipcheck.manifest.json", outcome.findings().get(0).path());
    }

    @Test
    void givenASkippedManifestAndAnotherInTheInventory_whenOneIsSpeltWithADotSegment_thenTheyAreTwoCandidates() throws Exception {
        Outcome outcome = ModuleTestKit.run(
                MODULE,
                ModuleTestKit.files(
                        files("shipcheck.manifest.json", manifest("\"files\":[]")),
                        List.of(new SkippedEntry("./W/shipcheck.manifest.json", "too_large"), new SkippedEntry("a\\b\\shipcheck.manifest.json", "too_large")),
                        true),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);

        assertEquals(List.of(BuildIntegrityModule.MANIFEST_AMBIGUOUS), codes(outcome));
        assertEquals(List.of("W/shipcheck.manifest.json", "shipcheck.manifest.json"), outcome.findings().get(0).params().get("candidates"));
        assertEquals(2L, ((Number) outcome.findings().get(0).params().get("candidatesTotal")).longValue(), "a/b/ is deeper than one folder");
    }

    // ---- BI5: the ignore list, in time linear in the path and cancellable ------------------------------------

    @Test
    void givenIgnoredPaths_whenAskedAboutPaths_thenAPathIsCoveredByItselfOrAFolderAbove() {
        BuildCheck.IgnoreTrie trie = new BuildCheck.IgnoreTrie(List.of("Logs", "tmp/keep.txt", "a/b/c"));

        assertTrue(trie.covers("W/Logs", 2));
        assertTrue(trie.covers("W/Logs/old/deep.log", 2));
        assertTrue(trie.covers("tmp/keep.txt", 0));
        assertTrue(trie.covers("a/b/c/d/e", 0));
        assertFalse(trie.covers("Logs2/x", 0), "a name that only starts like an ignored one");
        assertFalse(trie.covers("tmp/other.txt", 0));
        assertFalse(trie.covers("tmp", 0), "a folder above an ignored path is not ignored");
        assertFalse(trie.covers("a/b", 0));
        assertFalse(trie.covers("x/Logs/y", 0), "an ignored path is relative to the build root");
        assertFalse(new BuildCheck.IgnoreTrie(List.of()).covers("anything", 0));
    }

    @Test
    void givenAThousandIgnoredPathsAndTwoHundredThousandFiles_whenAnalyzed_thenItIsLinearAndTheCountIsRight() {
        StringBuilder ignore = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            ignore.append(i == 0 ? "" : ",").append("\"d").append(i).append('"');
        }
        Map<String, byte[]> input = new LinkedHashMap<>();
        input.put(
                "shipcheck.manifest.json",
                manifest("\"unexpected\":{\"report\":true,\"ignore\":[" + ignore + "]},\"files\":[]").getBytes(StandardCharsets.UTF_8));
        int unexpected = 0;
        for (int i = 0; i < 200_000; i++) {
            int folder = i % 1100;
            // d0..d999 are ignored: the 100 folders d1000..d1099 are not
            input.put("d" + folder + "/a/b/c/d/e/f/g/f" + i, new byte[0]);
            if (folder >= 1000) {
                unexpected++;
            }
        }
        int expected = unexpected;

        Outcome outcome = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(60), () -> run(input));

        assertEquals(expected, document(outcome).get("unexpected").asLong());
        assertFalse(of(outcome, BuildIntegrityModule.UNEXPECTED_FILE).isEmpty());
    }

    @Test
    void givenAThousandIgnoredPathsAndManyFiles_whenCancelledInTheUnexpectedLoop_thenTheModuleStops() throws Exception {
        StringBuilder ignore = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            ignore.append(i == 0 ? "" : ",").append("\"d").append(i).append('"');
        }
        Map<String, byte[]> input = new LinkedHashMap<>();
        input.put(
                "shipcheck.manifest.json",
                manifest("\"unexpected\":{\"report\":true,\"ignore\":[" + ignore + "]},\"files\":[]").getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 5000; i++) {
            input.put("d" + (i % 1100) + "/f" + i, new byte[0]);
        }

        // count the questions of a whole run, then cancel at the last one: the last question is the 5000th entry of the
        // unexpected loop (nothing asks after it), so the loop must ask and stop
        int[] total = {0};
        ModuleTestKit.run(MODULE, ModuleTestKit.files(input), ModuleTestKit.genericEngine(), () -> {
            total[0]++;
            return false;
        }, ModuleTestKit.CLOCK);
        assertTrue(total[0] >= 10, "discovery 5 questions, loop 5: " + total[0]);

        int[] calls = {0};
        assertThrows(
                InterruptedException.class,
                () -> ModuleTestKit.run(
                        MODULE,
                        ModuleTestKit.files(input),
                        ModuleTestKit.genericEngine(),
                        () -> ++calls[0] >= total[0],
                        ModuleTestKit.CLOCK));
        assertEquals(total[0], calls[0]);
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    /** An {@link InputFiles} that forwards to another one. */
    private abstract static class Delegating implements InputFiles {

        private final InputFiles inner;

        Delegating(InputFiles inner) {
            this.inner = inner;
        }

        @Override
        public List<FileEntry> entries() {
            return inner.entries();
        }

        @Override
        public List<SkippedEntry> skippedEntries() {
            return inner.skippedEntries();
        }

        @Override
        public boolean skippedEntriesComplete() {
            return inner.skippedEntriesComplete();
        }

        @Override
        public Optional<FileEntry> find(String path) {
            return inner.find(path);
        }

        @Override
        public InputStream open(FileEntry entry) throws IOException {
            return inner.open(entry);
        }
    }
}
