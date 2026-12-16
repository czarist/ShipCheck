package io.shipcheck.backend.modules.input_sequence;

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

/** Rule IS1 of docs/input-sequence.md, section 2: which names are recordings. */
@Tag("unit")
class DiscoveryTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "a.input-sequence.json",
        "dir/a.input-sequence.json",
        "a/b/c/d/e/f/a.input-sequence.json",
        "x.input-sequence.input-sequence.json",
        "a b.input-sequence.json",
        "é.input-sequence.json",
        "a..input-sequence.json",
        ".a.input-sequence.json",
        "_a.input-sequence.json",
        "MACOSX/a.input-sequence.json",
        "__MACOSX_/a.input-sequence.json",
    })
    void givenANameWithTheSuffixAndAStem_whenTested_thenItIsACandidate(String path) {
        assertTrue(Discovery.isCandidate(path), path);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Session.Input-Sequence.JSON",
        "a.INPUT-SEQUENCE.json",
        ".input-sequence.json",
        "dir/.input-sequence.json",
        "a.input-sequence.json.txt",
        "a.input-sequence.jso",
        "a-input-sequence.json",
        "shipcheck.manifest.json",
        "__MACOSX/a.input-sequence.json",
        "x/__MACOSX/y/a.input-sequence.json",
        "Saved/._a.input-sequence.json",
        "._a.input-sequence.json",
        "",
        "dir/",
    })
    void givenANameThatBreaksTheRule_whenTested_thenItIsNotACandidate(String path) {
        assertFalse(Discovery.isCandidate(path), path);
    }

    @Test
    void givenSkippedNames_whenNormalized_thenTheyAreSpeltAsTheInventorySpellsThem() {
        assertEquals("a/b.input-sequence.json", Discovery.normalized("a\\b.input-sequence.json"));
        assertEquals("a/b.input-sequence.json", Discovery.normalized("./a/./b.input-sequence.json"));
        assertEquals("a/b.input-sequence.json", Discovery.normalized(".\\a\\.\\b.input-sequence.json"));
        assertEquals("a.input-sequence.json", Discovery.normalized("a.input-sequence.json"));
        assertNull(Discovery.normalized("dir/"), "a trailing separator leaves an empty segment");
        assertNull(Discovery.normalized("../a.input-sequence.json"));
        assertNull(Discovery.normalized("a/../b.input-sequence.json"));
        assertNull(Discovery.normalized("a\\..\\b.input-sequence.json"));
        assertNull(Discovery.normalized("/a.input-sequence.json"));
        assertNull(Discovery.normalized("\\a.input-sequence.json"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "a//x.input-sequence.json",
        "a\\\\x.input-sequence.json",
        "a/\\x.input-sequence.json",
        "a///x.input-sequence.json",
        "//server/share/x.input-sequence.json",
        "\\\\server\\share\\x.input-sequence.json",
        "x.input-sequence.json/",
        "C:/x.input-sequence.json",
        "c:\\x.input-sequence.json",
        "C:x.input-sequence.json",
        "a/./b//./x.input-sequence.json",
        "",
    })
    void givenASkippedNameThatCouldNotBeTheLocationOfAFinding_whenNormalized_thenItMatchesNothing(String name) {
        assertNull(Discovery.normalized(name), name);
    }

    @Test
    void givenASkippedNameLongerThanThePathLimit_whenNormalized_thenItMatchesNothingAndTheLimitItselfDoes() {
        String suffix = "/x.input-sequence.json";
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
                                new SkippedEntry("a//x.input-sequence.json", "unreadable"),
                                new SkippedEntry("a\\\\y.input-sequence.json", "unreadable"),
                                new SkippedEntry("b/z.input-sequence.json", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("b/z.input-sequence.json"), new ArrayList<>(discovery.candidates().keySet()));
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
        contents.put("a/x.input-sequence.json", new byte[] {1});
        contents.put("b.input-sequence.json", new byte[] {1, 2});
        contents.put("readme.md", new byte[] {1});
        Discovery discovery = Discovery.of(
                ModuleTestKit.files(
                        contents,
                        List.of(
                                new SkippedEntry("a\\x.input-sequence.json", "unreadable"),
                                new SkippedEntry("c.input-sequence.json", "symlink"),
                                new SkippedEntry("./c.input-sequence.json", "special_file"),
                                new SkippedEntry("../d.input-sequence.json", "path_traversal"),
                                new SkippedEntry("notes.txt", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("a/x.input-sequence.json", "b.input-sequence.json", "c.input-sequence.json"), new ArrayList<>(discovery.candidates().keySet()));
        assertEquals(1, discovery.candidates().get("a/x.input-sequence.json").sizeBytes());
        assertEquals(2, discovery.candidates().get("b.input-sequence.json").sizeBytes());
        assertNull(discovery.candidates().get("c.input-sequence.json"), "a skipped candidate has a name and no file");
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
