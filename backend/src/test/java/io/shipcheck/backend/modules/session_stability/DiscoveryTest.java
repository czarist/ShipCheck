package io.shipcheck.backend.modules.session_stability;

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

/** Rule LS1 of docs/session-stability.md, 1.1: which names are resource series files. */
@Tag("unit")
class DiscoveryTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "a.session-stability.json",
        "dir/a.session-stability.json",
        "a/b/c/d/e/f/a.session-stability.json",
        "x.session-stability.session-stability.json",
        "a b.session-stability.json",
        "é.session-stability.json",
        "a..session-stability.json",
        ".a.session-stability.json",
        "_a.session-stability.json",
        "MACOSX/a.session-stability.json",
        "__MACOSX_/a.session-stability.json",
    })
    void givenANameWithTheSuffixAndAStem_whenTested_thenItIsACandidate(String path) {
        assertTrue(Discovery.isCandidate(path), path);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Menus.Session-Stability.JSON",
        "a.SESSION-STABILITY.json",
        ".session-stability.json",
        "dir/.session-stability.json",
        "a.session-stability.json.txt",
        "a.session-stability.jso",
        "a-session-stability.json",
        "shipcheck.manifest.json",
        "__MACOSX/a.session-stability.json",
        "x/__MACOSX/y/a.session-stability.json",
        "Saved/._a.session-stability.json",
        "._a.session-stability.json",
        "",
        "dir/",
    })
    void givenANameThatBreaksTheRule_whenTested_thenItIsNotACandidate(String path) {
        assertFalse(Discovery.isCandidate(path), path);
    }

    @Test
    void givenSkippedNames_whenNormalized_thenTheyAreSpeltAsTheInventorySpellsThem() {
        assertEquals("a/b.session-stability.json", Discovery.normalized("a\\b.session-stability.json"));
        assertEquals("a/b.session-stability.json", Discovery.normalized("./a/./b.session-stability.json"));
        assertEquals("a/b.session-stability.json", Discovery.normalized(".\\a\\.\\b.session-stability.json"));
        assertEquals("a.session-stability.json", Discovery.normalized("a.session-stability.json"));
        assertNull(Discovery.normalized("dir/"), "a trailing separator leaves an empty segment");
        assertNull(Discovery.normalized("../a.session-stability.json"));
        assertNull(Discovery.normalized("a/../b.session-stability.json"));
        assertNull(Discovery.normalized("a\\..\\b.session-stability.json"));
        assertNull(Discovery.normalized("/a.session-stability.json"));
        assertNull(Discovery.normalized("\\a.session-stability.json"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "a//x.session-stability.json",
        "a\\\\x.session-stability.json",
        "a/\\x.session-stability.json",
        "a///x.session-stability.json",
        "//server/share/x.session-stability.json",
        "\\\\server\\share\\x.session-stability.json",
        "x.session-stability.json/",
        "C:/x.session-stability.json",
        "c:\\x.session-stability.json",
        "C:x.session-stability.json",
        "a/./b//./x.session-stability.json",
        "",
    })
    void givenASkippedNameThatCouldNotBeTheLocationOfAFinding_whenNormalized_thenItMatchesNothing(String name) {
        assertNull(Discovery.normalized(name), name);
    }

    @Test
    void givenASkippedNameLongerThanThePathLimit_whenNormalized_thenItMatchesNothingAndTheLimitItselfDoes() {
        String suffix = "/x.session-stability.json";
        String atLimit = "a".repeat(Discovery.MAX_PATH_CODE_POINTS - suffix.length()) + suffix;

        assertEquals(Discovery.MAX_PATH_CODE_POINTS, atLimit.length());
        assertEquals(atLimit, Discovery.normalized(atLimit));
        assertNull(Discovery.normalized("a" + atLimit));
        // the limit counts code points, not UTF-16 units: 1015 code points are 2005 chars
        String supplementary = "🎮".repeat(990) + suffix;
        assertEquals(supplementary, Discovery.normalized(supplementary));
    }

    @Test
    void givenSkippedNamesWithEmptySegments_whenDiscovered_thenTheyAreNotCandidatesAndTheOthersAre() throws Exception {
        Discovery discovery = Discovery.of(
                ModuleTestKit.files(
                        Map.of(),
                        List.of(
                                new SkippedEntry("a//x.session-stability.json", "unreadable"),
                                new SkippedEntry("a\\\\y.session-stability.json", "unreadable"),
                                new SkippedEntry("b/z.session-stability.json", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("b/z.session-stability.json"), new ArrayList<>(discovery.candidates().keySet()));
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
        contents.put("a/x.session-stability.json", new byte[] {1});
        contents.put("b.session-stability.json", new byte[] {1, 2});
        contents.put("readme.md", new byte[] {1});
        Discovery discovery = Discovery.of(
                ModuleTestKit.files(
                        contents,
                        List.of(
                                new SkippedEntry("a\\x.session-stability.json", "unreadable"),
                                new SkippedEntry("c.session-stability.json", "symlink"),
                                new SkippedEntry("./c.session-stability.json", "special_file"),
                                new SkippedEntry("../d.session-stability.json", "path_traversal"),
                                new SkippedEntry("notes.txt", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("a/x.session-stability.json", "b.session-stability.json", "c.session-stability.json"), new ArrayList<>(discovery.candidates().keySet()));
        assertEquals(1, discovery.candidates().get("a/x.session-stability.json").sizeBytes());
        assertEquals(2, discovery.candidates().get("b.session-stability.json").sizeBytes());
        assertNull(discovery.candidates().get("c.session-stability.json"), "a skipped candidate has a name and no file");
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
