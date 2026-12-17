package io.shipcheck.backend.modules.performance_budget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.SkippedEntry;
import io.shipcheck.backend.support.ModuleTestKit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Rule PB1 of docs/performance-budget.md, 1.1: which names are captures. */
@Tag("unit")
class DiscoveryTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "a.perf-capture.json",
        "dir/a.perf-capture.json",
        "a/b/c/d/e/f/a.perf-capture.json",
        "x.perf-capture.perf-capture.json",
        "a b.perf-capture.json",
        "é.perf-capture.json",
        "a..perf-capture.json",
        ".a.perf-capture.json",
        "_a.perf-capture.json",
        "MACOSX/a.perf-capture.json",
        "__MACOSX_/a.perf-capture.json",
    })
    void givenANameWithTheSuffixAndAStem_whenTested_thenItIsACandidate(String path) {
        assertTrue(Discovery.isCandidate(path), path);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Playtest.Perf-Capture.JSON",
        "a.PERF-CAPTURE.json",
        ".perf-capture.json",
        "dir/.perf-capture.json",
        "a.perf-capture.json.txt",
        "a.perf-capture.jso",
        "a-perf-capture.json",
        "shipcheck.manifest.json",
        "__MACOSX/a.perf-capture.json",
        "x/__MACOSX/y/a.perf-capture.json",
        "Saved/._a.perf-capture.json",
        "._a.perf-capture.json",
        "",
        "dir/",
    })
    void givenANameThatBreaksTheRule_whenTested_thenItIsNotACandidate(String path) {
        assertFalse(Discovery.isCandidate(path), path);
    }

    @Test
    void givenSkippedNames_whenNormalized_thenTheyAreSpeltAsTheInventorySpellsThem() {
        assertEquals("a/b.perf-capture.json", Discovery.normalized("a\\b.perf-capture.json"));
        assertEquals("a/b.perf-capture.json", Discovery.normalized("./a/./b.perf-capture.json"));
        assertEquals("a/b.perf-capture.json", Discovery.normalized(".\\a\\.\\b.perf-capture.json"));
        assertEquals("a.perf-capture.json", Discovery.normalized("a.perf-capture.json"));
        assertNull(Discovery.normalized("dir/"), "a trailing separator leaves an empty segment");
        assertNull(Discovery.normalized("../a.perf-capture.json"));
        assertNull(Discovery.normalized("a/../b.perf-capture.json"));
        assertNull(Discovery.normalized("a\\..\\b.perf-capture.json"));
        assertNull(Discovery.normalized("/a.perf-capture.json"));
        assertNull(Discovery.normalized("\\a.perf-capture.json"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "a//x.perf-capture.json",
        "a\\\\x.perf-capture.json",
        "a/\\x.perf-capture.json",
        "a///x.perf-capture.json",
        "//server/share/x.perf-capture.json",
        "\\\\server\\share\\x.perf-capture.json",
        "x.perf-capture.json/",
        "C:/x.perf-capture.json",
        "c:\\x.perf-capture.json",
        "C:x.perf-capture.json",
        "a/./b//./x.perf-capture.json",
        "",
    })
    void givenASkippedNameThatCouldNotBeTheLocationOfAFinding_whenNormalized_thenItMatchesNothing(String name) {
        assertNull(Discovery.normalized(name), name);
    }

    @Test
    void givenASkippedNameLongerThanThePathLimit_whenNormalized_thenItMatchesNothingAndTheLimitItselfDoes() {
        String suffix = "/x.perf-capture.json";
        String atLimit = "a".repeat(Discovery.MAX_PATH_CODE_POINTS - suffix.length()) + suffix;

        assertEquals(Discovery.MAX_PATH_CODE_POINTS, atLimit.length());
        assertEquals(atLimit, Discovery.normalized(atLimit));
        assertNull(Discovery.normalized("a" + atLimit));
        // the limit counts code points, not UTF-16 units: 1022 code points are 2022 chars
        String supplementary = "🎮".repeat(1000) + suffix;
        assertEquals(supplementary, Discovery.normalized(supplementary));
    }

    @Test
    void givenSkippedNamesWithEmptySegments_whenDiscovered_thenTheyAreNotCandidatesAndTheOthersAre() throws Exception {
        Discovery discovery = Discovery.of(
                ModuleTestKit.files(
                        Map.of(),
                        List.of(
                                new SkippedEntry("a//x.perf-capture.json", "unreadable"),
                                new SkippedEntry("a\\\\y.perf-capture.json", "unreadable"),
                                new SkippedEntry("b/z.perf-capture.json", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("b/z.perf-capture.json"), new ArrayList<>(discovery.candidates().keySet()));
    }

    @Test
    void givenTheCodePointOrder_whenComparedWithSupplementaryCharacters_thenItIsNotTheOrderOfUtf16Units() {
        String bmpHigh = "～";
        String supplementary = "🎮";

        assertTrue(bmpHigh.compareTo(supplementary) > 0, "the UTF-16 order puts the surrogate first");
        assertTrue(Discovery.compare(bmpHigh, supplementary) < 0, "the order of code points puts the BMP character first");
        assertEquals(0, Discovery.compare("a", "a"));
        assertTrue(Discovery.compare("a", "ab") < 0);
        assertTrue(Discovery.compare("ab", "a") > 0);
    }

    @Test
    void givenInventoryAndSkippedEntries_whenDiscovered_thenTwoSpellingsOfOnePathCountOnceAndTheInventoryEntryWins() throws Exception {
        Map<String, byte[]> contents = new LinkedHashMap<>();
        contents.put("a/x.perf-capture.json", new byte[] {1});
        contents.put("b.perf-capture.json", new byte[] {1, 2});
        contents.put("readme.md", new byte[] {1});
        Discovery discovery = Discovery.of(
                ModuleTestKit.files(
                        contents,
                        List.of(
                                new SkippedEntry("a\\x.perf-capture.json", "unreadable"),
                                new SkippedEntry("c.perf-capture.json", "symlink"),
                                new SkippedEntry("./c.perf-capture.json", "special_file"),
                                new SkippedEntry("../d.perf-capture.json", "path_traversal"),
                                new SkippedEntry("notes.txt", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("a/x.perf-capture.json", "b.perf-capture.json", "c.perf-capture.json"), new ArrayList<>(discovery.candidates().keySet()));
        assertEquals(1, discovery.candidates().get("a/x.perf-capture.json").sizeBytes());
        assertEquals(2, discovery.candidates().get("b.perf-capture.json").sizeBytes());
        assertNull(discovery.candidates().get("c.perf-capture.json"), "a skipped candidate has a name and no file");
    }

    @Test
    void givenAnInventoryOfManyEntries_whenTheRunIsCancelled_thenTheDiscoveryStops() {
        Map<String, byte[]> contents = new LinkedHashMap<>();
        for (int i = 0; i < 2500; i++) {
            contents.put("f" + i + ".bin", new byte[0]);
        }

        assertThrows(InterruptedException.class, () -> Discovery.of(ModuleTestKit.files(contents), () -> true));
    }
}
