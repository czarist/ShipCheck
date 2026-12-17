package io.shipcheck.backend.modules.audio_cues;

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

/** Rule AC1 of docs/audio-cues.md, 1.1: which names are audio cue logs. */
@Tag("unit")
class DiscoveryTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "a.audio-cues.json",
        "dir/a.audio-cues.json",
        "a/b/c/d/e/f/a.audio-cues.json",
        "x.audio-cues.audio-cues.json",
        "a b.audio-cues.json",
        "é.audio-cues.json",
        "a..audio-cues.json",
        ".a.audio-cues.json",
        "_a.audio-cues.json",
        "MACOSX/a.audio-cues.json",
        "__MACOSX_/a.audio-cues.json",
    })
    void givenANameWithTheSuffixAndAStem_whenTested_thenItIsACandidate(String path) {
        assertTrue(Discovery.isCandidate(path), path);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Session.Audio-Cues.JSON",
        "a.AUDIO-CUES.json",
        ".audio-cues.json",
        "dir/.audio-cues.json",
        "a.audio-cues.json.txt",
        "a.audio-cues.jso",
        "a-audio-cues.json",
        "shipcheck.manifest.json",
        "__MACOSX/a.audio-cues.json",
        "x/__MACOSX/y/a.audio-cues.json",
        "Saved/._a.audio-cues.json",
        "._a.audio-cues.json",
        "",
        "dir/",
    })
    void givenANameThatBreaksTheRule_whenTested_thenItIsNotACandidate(String path) {
        assertFalse(Discovery.isCandidate(path), path);
    }

    @Test
    void givenSkippedNames_whenNormalized_thenTheyAreSpeltAsTheInventorySpellsThem() {
        assertEquals("a/b.audio-cues.json", Discovery.normalized("a\\b.audio-cues.json"));
        assertEquals("a/b.audio-cues.json", Discovery.normalized("./a/./b.audio-cues.json"));
        assertEquals("a/b.audio-cues.json", Discovery.normalized(".\\a\\.\\b.audio-cues.json"));
        assertEquals("a.audio-cues.json", Discovery.normalized("a.audio-cues.json"));
        assertNull(Discovery.normalized("dir/"), "a trailing separator leaves an empty segment");
        assertNull(Discovery.normalized("../a.audio-cues.json"));
        assertNull(Discovery.normalized("a/../b.audio-cues.json"));
        assertNull(Discovery.normalized("a\\..\\b.audio-cues.json"));
        assertNull(Discovery.normalized("/a.audio-cues.json"));
        assertNull(Discovery.normalized("\\a.audio-cues.json"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "a//x.audio-cues.json",
        "a\\\\x.audio-cues.json",
        "a/\\x.audio-cues.json",
        "a///x.audio-cues.json",
        "//server/share/x.audio-cues.json",
        "\\\\server\\share\\x.audio-cues.json",
        "x.audio-cues.json/",
        "C:/x.audio-cues.json",
        "c:\\x.audio-cues.json",
        "C:x.audio-cues.json",
        "a/./b//./x.audio-cues.json",
        "",
    })
    void givenASkippedNameThatCouldNotBeTheLocationOfAFinding_whenNormalized_thenItMatchesNothing(String name) {
        assertNull(Discovery.normalized(name), name);
    }

    @Test
    void givenASkippedNameLongerThanThePathLimit_whenNormalized_thenItMatchesNothingAndTheLimitItselfDoes() {
        String suffix = "/x.audio-cues.json";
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
                                new SkippedEntry("a//x.audio-cues.json", "unreadable"),
                                new SkippedEntry("a\\\\y.audio-cues.json", "unreadable"),
                                new SkippedEntry("b/z.audio-cues.json", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("b/z.audio-cues.json"), new ArrayList<>(discovery.candidates().keySet()));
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
        contents.put("a/x.audio-cues.json", new byte[] {1});
        contents.put("b.audio-cues.json", new byte[] {1, 2});
        contents.put("readme.md", new byte[] {1});
        Discovery discovery = Discovery.of(
                ModuleTestKit.files(
                        contents,
                        List.of(
                                new SkippedEntry("a\\x.audio-cues.json", "unreadable"),
                                new SkippedEntry("c.audio-cues.json", "symlink"),
                                new SkippedEntry("./c.audio-cues.json", "special_file"),
                                new SkippedEntry("../d.audio-cues.json", "path_traversal"),
                                new SkippedEntry("notes.txt", "symlink")),
                        true),
                () -> false);

        assertEquals(List.of("a/x.audio-cues.json", "b.audio-cues.json", "c.audio-cues.json"), new ArrayList<>(discovery.candidates().keySet()));
        assertEquals(1, discovery.candidates().get("a/x.audio-cues.json").sizeBytes());
        assertEquals(2, discovery.candidates().get("b.audio-cues.json").sizeBytes());
        assertNull(discovery.candidates().get("c.audio-cues.json"), "a skipped candidate has a name and no file");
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
