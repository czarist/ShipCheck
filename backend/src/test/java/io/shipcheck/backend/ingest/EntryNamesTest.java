package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ingest.EntryNames.Verdict;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The rules of "Entry names" as pure functions of text, and the decoding of names from bytes. */
@Tag("unit")
class EntryNamesTest {

    private static Verdict check(String name) {
        return EntryNames.check(name, false);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
                    plain.txt            | plain.txt
                    a/b/c.txt            | a/b/c.txt
                    ./a/./b.txt          | a/b.txt
                    a\\b\\c.txt          | a/b/c.txt
                    .hidden              | .hidden
                    %2e%2e/x             | %2e%2e/x
                    COM10                | COM10
                    COM⁴                 | COM⁴
                    CON-.txt             | CON-.txt
                    CONSOLE.txt          | CONSOLE.txt
                    a b/c d              | a b/c d
                    """)
    void givenAcceptableNames_whenChecked_thenTheNormalizedPathIsReturned(String name, String path) {
        Verdict verdict = check(name.strip());

        assertNull(verdict.skip(), name);
        assertEquals(path.strip(), verdict.path());
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
                    /etc/passwd          | ABSOLUTE_PATH
                    \\\\server\\share    | ABSOLUTE_PATH
                    C:/x                 | ABSOLUTE_PATH
                    c:\\x                | ABSOLUTE_PATH
                    D:x                  | ABSOLUTE_PATH
                    ../x                 | PATH_TRAVERSAL
                    a/../x               | PATH_TRAVERSAL
                    a\\..\\x             | PATH_TRAVERSAL
                    a/..                 | PATH_TRAVERSAL
                    ..                   | PATH_TRAVERSAL
                    a//b                 | INVALID_NAME
                    a/b/                 | INVALID_NAME
                    x.                   | INVALID_NAME
                    x /y                 | INVALID_NAME
                    a:b                  | ABSOLUTE_PATH
                    ab:c                 | INVALID_NAME
                    a<b                  | INVALID_NAME
                    a>b                  | INVALID_NAME
                    a?b                  | INVALID_NAME
                    a*b                  | INVALID_NAME
                    nul.txt              | INVALID_NAME
                    Lpt1                 | INVALID_NAME
                    com0                 | INVALID_NAME
                    LPT0.log             | INVALID_NAME
                    COM¹                 | INVALID_NAME
                    lpt².txt             | INVALID_NAME
                    COM³                 | INVALID_NAME
                    CON .txt             | INVALID_NAME
                    nul   .tar.gz        | INVALID_NAME
                    dir/AUX  .x          | INVALID_NAME
                    """)
    void givenSkippedNames_whenChecked_thenTheFirstMatchingRuleDecides(String name, SkipReason reason) {
        Verdict verdict = check(name.strip());

        assertEquals(reason, verdict.skip(), name);
        assertNull(verdict.path());
    }

    @Test
    void givenNamesWithQuotesPipesAndControls_whenChecked_thenTheyAreInvalid() {
        assertEquals(SkipReason.INVALID_NAME, check("a\"b").skip());
        assertEquals(SkipReason.INVALID_NAME, check("a|b").skip());
        assertEquals(SkipReason.INVALID_NAME, check("a\u0000b").skip());
        assertEquals(SkipReason.INVALID_NAME, check("a\tb").skip());
        assertEquals(SkipReason.INVALID_NAME, check("a\u0085b").skip());
        assertEquals(SkipReason.INVALID_NAME, check("").skip());
        assertEquals(SkipReason.INVALID_NAME, check(".").skip(), "a name that is only a dot has no segment left");
        assertEquals(SkipReason.INVALID_NAME, EntryNames.check("fine.txt", true).skip(), "bytes that could not be decoded");
    }

    @Test
    void givenTheOrderOfTheRules_whenSeveralMatch_thenTheFirstDecides() {
        assertEquals(SkipReason.ABSOLUTE_PATH, check("/../CON").skip());
        assertEquals(SkipReason.PATH_TRAVERSAL, check("../a:b").skip());
        assertEquals(SkipReason.PATH_TRAVERSAL, EntryNames.check("../x", true).skip(), "undecodable is rule 3, after rule 2");
    }

    @Test
    void givenBidiAndFormatCharacters_whenChecked_thenTheyAreNotControls() {
        assertNull(check("a\u202Eb.txt").skip());
        assertNull(check("a\u200Bb.txt").skip());
        assertNull(check("a\uFEFFb.txt").skip());
    }

    @Test
    void givenTrailingSeparators_whenAskedIfADirectory_thenSlashAndBackslashCount() {
        assertTrue(EntryNames.isDirectoryName("a/"));
        assertTrue(EntryNames.isDirectoryName("a\\"));
        assertFalse(EntryNames.isDirectoryName("a"));
    }

    @Test
    void givenPathsAndLimits_whenMeasured_thenLengthIsInCodePointsAndDepthInLevelsAboveTheEntry() {
        IngestLimits limits = IngestLimits.DEFAULTS.withMaxPathLength(5).withMaxDepth(1);

        assertNull(EntryNames.tooLong("a/b.tx", limits.withMaxPathLength(6)));
        assertEquals(SkipReason.PATH_TOO_LONG, EntryNames.tooLong("a/b.txt", limits));
        assertNull(EntryNames.tooLong("😀😀😀😀😀", limits), "five code points");
        assertEquals(SkipReason.TOO_DEEP, EntryNames.tooLong("a/b/c", limits.withMaxPathLength(100)));
        assertNull(EntryNames.tooLong("a/b", limits.withMaxPathLength(100)));
        assertEquals(0, EntryNames.levels("file"));
        assertEquals(2, EntryNames.levels("a/b/c"));
    }

    @Test
    void givenNamesThatFoldToTheSameKey_whenCompared_thenNormalizationAndCaseDecide() {
        assertEquals(EntryNames.foldedKey("\u00e9.txt"), EntryNames.foldedKey("e\u0301.TXT"));
        assertEquals(EntryNames.foldedKey("Readme"), EntryNames.foldedKey("README"));
        assertEquals(EntryNames.foldedKey("I"), EntryNames.foldedKey("i"), "root locale, not Turkish");
        assertFalse(EntryNames.foldedKey("a/b").equals(EntryNames.foldedKey("a_b")));
    }

    // ---- bytes to text -------------------------------------------------------------------------

    @Test
    void givenEveryByte_whenDecodedAsCodePage437_thenTheTableIsTheOneOfTheJdk() {
        Charset ibm437;
        try {
            ibm437 = Charset.forName("IBM437");
        } catch (RuntimeException unavailable) {
            throw new AssertionError("the JDK of the tests must have IBM437 (module jdk.charsets): the table is checked against it", unavailable);
        }
        byte[] all = new byte[256];
        for (int i = 0; i < 256; i++) {
            all[i] = (byte) i;
        }

        String ours = ZipNames.cp437(all);

        assertEquals(256, ours.length());
        assertEquals('é', ours.charAt(0x82));
        assertEquals('░', ours.charAt(0xB0));
        assertEquals('\u00A0', ours.charAt(0xFF));
        assertEquals('A', ours.charAt(0x41));
        assertEquals(new String(all, ibm437), ours);
    }

    @Test
    void givenNameBytes_whenDecoded_thenUtf8IsPreferredAndCodePage437IsTheFallback() {
        ZipNames names = new ZipNames();
        byte[] utf8 = "café".getBytes(StandardCharsets.UTF_8);
        byte[] latin = {'c', 'a', 'f', (byte) 0x82};
        byte[] broken = {'a', (byte) 0xFF};

        assertEquals("café", names.decode(utf8, false).text());
        assertEquals("café", names.decode(utf8, true).text());
        assertEquals("café", names.decode(latin, false).text(), "0x82 is e-acute in code page 437");
        assertFalse(names.decode(latin, false).undecodable());
        assertTrue(names.decode(latin, true).undecodable(), "flagged as UTF-8 but not UTF-8");
        assertEquals("a\uFFFD", names.decode(broken, true).text());
        assertFalse(names.decode(broken, false).undecodable(), "code page 437 gives every byte a character");
        assertEquals("", names.decode(new byte[0], false).text());
    }

    @Test
    void givenTheSameDecoderTwice_whenItMeetsABadNameInTheMiddle_thenItKeepsWorking() {
        ZipNames names = new ZipNames();

        assertEquals("ok", names.decode("ok".getBytes(StandardCharsets.UTF_8), false).text());
        assertTrue(names.decode(new byte[] {(byte) 0xC3}, true).undecodable());
        assertEquals("fine", names.decode("fine".getBytes(StandardCharsets.UTF_8), true).text());
    }

    @Test
    void givenSkipReasons_whenListed_thenSeveritiesAndHiddenNamesFollowTheCatalogue() {
        List<SkipReason> hidden = Arrays.stream(SkipReason.values()).filter(SkipReason::hidesTheName).toList();

        assertEquals(List.of(SkipReason.ABSOLUTE_PATH, SkipReason.PATH_TRAVERSAL), hidden);
        assertEquals("high", SkipReason.RATIO_EXCEEDED.severity().wire());
        assertEquals("low", SkipReason.SYMLINK.severity().wire());
        assertEquals("medium", SkipReason.UNREADABLE.severity().wire());
        assertEquals("unsupported_compression", SkipReason.UNSUPPORTED_COMPRESSION.wire());
    }
}
