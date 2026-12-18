package io.shipcheck.backend.modules.layout_stress;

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

/** Rule LS1 of docs/layout-stress.md, 1.1: which names are layout exports. */
@Tag("unit")
class DiscoveryTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "a.layout-stress.json",
        "dir/a.layout-stress.json",
        "a/b/c/d/e/f/a.layout-stress.json",
        "x.layout-stress.layout-stress.json",
        "a b.layout-stress.json",
        "é.layout-stress.json",
        "a..layout-stress.json",
        ".a.layout-stress.json",
        "_a.layout-stress.json",
        "MACOSX/a.layout-stress.json",
        "__MACOSX_/a.layout-stress.json",
    })
    void givenANameWithTheSuffixAndAStem_whenTested_thenItIsACandidate(String path) {
        assertTrue(Discovery.isCandidate(path), path);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Menus.Layout-Stress.JSON",
        "a.LAYOUT-STRESS.json",
        ".layout-stress.json",
        "dir/.layout-stress.json",
        "a.layout-stress.json.txt",
        "a.layout-stress.jso",
        "a-layout-stress.json",
        "shipcheck.manifest.json",
        "__MACOSX/a.layout-stress.json",
        "x/__MACOSX/y/a.layout-stress.json",
        "Saved/._a.layout-stress.json",
        "._a.layout-stress.json",
        "",
        "dir/",
    })
    void givenANameThatBreaksTheRule_whenTested_thenItIsNotACandidate(String path) {
        assertFalse(Discovery.isCandidate(path), path);
    }

    @Test
    void givenSkippedNames_whenNormalized_thenTheyAreSpeltAsTheInventorySpellsThem() {
        assertEquals("a/b.layout-stress.json", Discovery.normalized("a\\b.layout-stress.json"));
        assertEquals("a/b.layout-stress.json", Discovery.normalized("./a/./b.layout-stress.json"));
        assertEquals("a/b.layout-stress.json", Discovery.normalized(".\\a\\.\\b.layout-stress.json"));
        assertEquals("a.layout-stress.json", Discovery.normalized("a.layout-stress.json"));
        assertNull(Discovery.normalized("dir/"), "a trailing separator leaves an empty segment");
        assertNull(Discovery.normalized("../a.layout-stress.json"));
        assertNull(Discovery.normalized("a/../b.layout-stress.json"));
        assertNull(Discovery.normalized("a\\..\\b.layout-stress.json"));
        assertNull(Discovery.normalized("/a.layout-stress.json"));
        assertNull(Discovery.normalized("\\a.layout-stress.json"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "a//x.layout-stress.json",
        "a\\\\x.layout-stress.json",
        "a/\\x.layout-stress.json",
        "a///x.layout-stress.json",
        "//server/share/x.layout-stress.json",
        "\\\\server\\share\\x.layout-stress.json",
        "x.layout-stress.json/",
        "C:/x.layout-stress.json",
        "c:\\x.layout-stress.json",
        "C:x.layout-stress.json",
        "a/./b//./x.layout-stress.json",
        "",
    })
    void givenASkippedNameThatCouldNotBeTheLocationOfAFinding_whenNormalized_thenItMatchesNothing(String name) {
        assertNull(Discovery.normalized(name), name);
    }

    @Test
    void givenASkippedNameLongerThanThePathLimit_whenNormalized_thenItMatchesNothingAndTheLimitItselfDoes() {
        String suffix = "/x.layout-stress.json";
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
                                new SkippedEntry("a//x.layout-stress.json", "unreadable"),
                                new SkippedEntry("a\\\\y.layout-stress.json", "unreadable"),
                                new SkippedEntry("b/z.layout-stress.json", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("b/z.layout-stress.json"), new ArrayList<>(discovery.candidates().keySet()));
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
        contents.put("a/x.layout-stress.json", new byte[] {1});
        contents.put("b.layout-stress.json", new byte[] {1, 2});
        contents.put("readme.md", new byte[] {1});
        Discovery discovery = Discovery.of(
                ModuleTestKit.files(
                        contents,
                        List.of(
                                new SkippedEntry("a\\x.layout-stress.json", "unreadable"),
                                new SkippedEntry("c.layout-stress.json", "symlink"),
                                new SkippedEntry("./c.layout-stress.json", "special_file"),
                                new SkippedEntry("../d.layout-stress.json", "path_traversal"),
                                new SkippedEntry("notes.txt", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("a/x.layout-stress.json", "b.layout-stress.json", "c.layout-stress.json"), new ArrayList<>(discovery.candidates().keySet()));
        assertEquals(1, discovery.candidates().get("a/x.layout-stress.json").sizeBytes());
        assertEquals(2, discovery.candidates().get("b.layout-stress.json").sizeBytes());
        assertNull(discovery.candidates().get("c.layout-stress.json"), "a skipped candidate has a name and no file");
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
