package io.shipcheck.backend.modules.ui_contrast;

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

/** Rule UC1 of docs/ui-contrast.md, 1.1: which names are UI exports. */
@Tag("unit")
class DiscoveryTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "a.ui-contrast.json",
        "dir/a.ui-contrast.json",
        "a/b/c/d/e/f/a.ui-contrast.json",
        "x.ui-contrast.ui-contrast.json",
        "a b.ui-contrast.json",
        "é.ui-contrast.json",
        "a..ui-contrast.json",
        ".a.ui-contrast.json",
        "_a.ui-contrast.json",
        "MACOSX/a.ui-contrast.json",
        "__MACOSX_/a.ui-contrast.json",
    })
    void givenANameWithTheSuffixAndAStem_whenTested_thenItIsACandidate(String path) {
        assertTrue(Discovery.isCandidate(path), path);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Menus.UI-Contrast.JSON",
        "a.UI-CONTRAST.json",
        ".ui-contrast.json",
        "dir/.ui-contrast.json",
        "a.ui-contrast.json.txt",
        "a.ui-contrast.jso",
        "a-ui-contrast.json",
        "shipcheck.manifest.json",
        "__MACOSX/a.ui-contrast.json",
        "x/__MACOSX/y/a.ui-contrast.json",
        "Saved/._a.ui-contrast.json",
        "._a.ui-contrast.json",
        "",
        "dir/",
    })
    void givenANameThatBreaksTheRule_whenTested_thenItIsNotACandidate(String path) {
        assertFalse(Discovery.isCandidate(path), path);
    }

    @Test
    void givenSkippedNames_whenNormalized_thenTheyAreSpeltAsTheInventorySpellsThem() {
        assertEquals("a/b.ui-contrast.json", Discovery.normalized("a\\b.ui-contrast.json"));
        assertEquals("a/b.ui-contrast.json", Discovery.normalized("./a/./b.ui-contrast.json"));
        assertEquals("a/b.ui-contrast.json", Discovery.normalized(".\\a\\.\\b.ui-contrast.json"));
        assertEquals("a.ui-contrast.json", Discovery.normalized("a.ui-contrast.json"));
        assertNull(Discovery.normalized("dir/"), "a trailing separator leaves an empty segment");
        assertNull(Discovery.normalized("../a.ui-contrast.json"));
        assertNull(Discovery.normalized("a/../b.ui-contrast.json"));
        assertNull(Discovery.normalized("a\\..\\b.ui-contrast.json"));
        assertNull(Discovery.normalized("/a.ui-contrast.json"));
        assertNull(Discovery.normalized("\\a.ui-contrast.json"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "a//x.ui-contrast.json",
        "a\\\\x.ui-contrast.json",
        "a/\\x.ui-contrast.json",
        "a///x.ui-contrast.json",
        "//server/share/x.ui-contrast.json",
        "\\\\server\\share\\x.ui-contrast.json",
        "x.ui-contrast.json/",
        "C:/x.ui-contrast.json",
        "c:\\x.ui-contrast.json",
        "C:x.ui-contrast.json",
        "a/./b//./x.ui-contrast.json",
        "",
    })
    void givenASkippedNameThatCouldNotBeTheLocationOfAFinding_whenNormalized_thenItMatchesNothing(String name) {
        assertNull(Discovery.normalized(name), name);
    }

    @Test
    void givenASkippedNameLongerThanThePathLimit_whenNormalized_thenItMatchesNothingAndTheLimitItselfDoes() {
        String suffix = "/x.ui-contrast.json";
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
                                new SkippedEntry("a//x.ui-contrast.json", "unreadable"),
                                new SkippedEntry("a\\\\y.ui-contrast.json", "unreadable"),
                                new SkippedEntry("b/z.ui-contrast.json", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("b/z.ui-contrast.json"), new ArrayList<>(discovery.candidates().keySet()));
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
        contents.put("a/x.ui-contrast.json", new byte[] {1});
        contents.put("b.ui-contrast.json", new byte[] {1, 2});
        contents.put("readme.md", new byte[] {1});
        Discovery discovery = Discovery.of(
                ModuleTestKit.files(
                        contents,
                        List.of(
                                new SkippedEntry("a\\x.ui-contrast.json", "unreadable"),
                                new SkippedEntry("c.ui-contrast.json", "symlink"),
                                new SkippedEntry("./c.ui-contrast.json", "special_file"),
                                new SkippedEntry("../d.ui-contrast.json", "path_traversal"),
                                new SkippedEntry("notes.txt", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("a/x.ui-contrast.json", "b.ui-contrast.json", "c.ui-contrast.json"), new ArrayList<>(discovery.candidates().keySet()));
        assertEquals(1, discovery.candidates().get("a/x.ui-contrast.json").sizeBytes());
        assertEquals(2, discovery.candidates().get("b.ui-contrast.json").sizeBytes());
        assertNull(discovery.candidates().get("c.ui-contrast.json"), "a skipped candidate has a name and no file");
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
