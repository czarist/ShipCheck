package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.shipcheck.backend.ingest.InputPath.Platform;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The path grammar of docs/api.md ("Ingestion", {@code validation.invalid_path}), rule by rule, on both platforms: the
 * grammar is text only, so the Windows branch runs in the Linux test container.
 */
@Tag("unit")
class InputPathTest {

    private static Optional<String> linux(String path) {
        return InputPath.normalize(path, Platform.LINUX);
    }

    private static Optional<String> windows(String path) {
        return InputPath.normalize(path, Platform.WINDOWS);
    }

    // ---- Linux: what is accepted and how it is normalized --------------------------------------

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "/|/",
                "/a|/a",
                "/a/b|/a/b",
                "/a/b/|/a/b",
                "/a/b///|/a/b",
                "/a//b|/a/b",
                "/a/./b|/a/b",
                "/./a|/a",
                "/.|/",
                "/./.|/",
                "/a/.|/a",
                "/..a/b..|/..a/b..",
                "/a/...|/a/...",
                "/a b/c d|/a b/c d",
                "/a\\b|/a\\b",
                "/caf\u00e9/\u30b2\u30fc\u30e0|/caf\u00e9/\u30b2\u30fc\u30e0",
            })
    void givenALinuxPath_whenItFollowsTheGrammar_thenItIsNormalizedWithoutResolvingAnythingElse(String path, String expected) {
        assertEquals(Optional.of(expected), linux(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "a", "a/b", "./a", "../a", "..", ".", " /a", "\\a", "C:\\a", "C:/a", "~/a", "file:///a",
        "//", "///a", "//server/share", "/\\server", "\\/server", "\\\\server\\share", "\\\\?\\C:\\a", "\\\\.\\pipe\\x",
        "/..", "/a/..", "/a/../b", "/a/b/../..", "/../a", "/a//..//b", "/a/./..",
        "/a\u0000b", "/a\nb", "/a\rb", "/a\tb", "/\u001b[31m", "/a\u007fb", "/a\u0085b", "/a\u009fb",
        "/\ud800", "/a\ud800b", "/a\udc00", "/\udc00\ud800",
    })
    void givenALinuxPath_whenItBreaksARule_thenItIsRefused(String path) {
        assertEquals(Optional.empty(), linux(path), "should be refused: " + path.replace("\u0000", "<NUL>"));
    }

    @Test
    void givenALinuxPath_whenItHasAnUnpairedSurrogateNextToAPair_thenOnlyTheUnpairedOneIsRefused() {
        assertEquals(Optional.of("/a\ud83d\ude00b"), linux("/a\ud83d\ude00b"));
        assertEquals(Optional.empty(), linux("/a\ud83d\ude00\ud83d"));
    }

    // ---- Windows -------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "C:\\|C:\\",
                "C:/|C:/",
                "c:\\a\\b|c:\\a\\b",
                "Z:/a/b|Z:/a/b",
                "C:\\a\\\\b|C:\\a\\b",
                "C:\\a/b|C:\\a/b",
                "C:\\a//b|C:\\a/b",
                "C:/a\\b|C:/a\\b",
                "C:\\a\\.\\b\\|C:\\a\\b",
                "C:/a/./b|C:/a/b",
                "C:\\.|C:\\",
                "C:\\a\\..b|C:\\a\\..b",
                "C:\\Program Files\\Game|C:\\Program Files\\Game",
                "C:\\a\\b.|C:\\a\\b.",
            })
    void givenAWindowsPath_whenItFollowsTheGrammar_thenItIsNormalizedAndTheSeparatorsStayAsWritten(String path, String expected) {
        assertEquals(Optional.of(expected), windows(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "C:", "C:a", "C:a\\b", "C", ":\\a", "1:\\a", "\u00e9:\\a", "CC:\\a", "C|\\a",
        "\\a", "/a", "a\\b", "a/b", ".\\a", "..\\a", "/a/b",
        "\\\\server\\share", "//server/share", "\\/server", "/\\server", "\\\\?\\C:\\a", "//./pipe/x", "\\\\.\\pipe\\x",
        "C:\\a\\..\\b", "C:/a/..", "C:\\a/..\\b", "C:\\..", "C:/../a", "C:\\a\\b\\..\\..",
        "C:\\a\u0000b", "C:\\a\nb", "C:\\a\u007fb", "C:\\\ud800", "C:\\a\udc00",
    })
    void givenAWindowsPath_whenItBreaksARule_thenItIsRefused(String path) {
        assertEquals(Optional.empty(), windows(path), "should be refused: " + path.replace("\u0000", "<NUL>"));
    }

    @Test
    void givenTheSamePath_whenItIsCheckedOnBothPlatforms_thenTheFormOfThePlatformDecides() {
        assertEquals(Optional.of("/a"), linux("/a"));
        assertEquals(Optional.empty(), windows("/a"));
        assertEquals(Optional.empty(), linux("C:\\a"));
        assertEquals(Optional.of("C:\\a"), windows("C:\\a"));
        // a backslash is a separator only on Windows: ".." between backslashes is a segment there, a name here
        assertEquals(Optional.of("/a\\..\\b"), linux("/a\\..\\b"));
        assertEquals(Optional.empty(), windows("C:\\a\\..\\b"));
    }

    // ---- the platform of the process ------------------------------------------------------------

    @Test
    void givenTheOperatingSystemName_whenThePlatformIsRead_thenOnlyAWindowsNameIsWindows() {
        assertEquals(Platform.WINDOWS, Platform.of("Windows 11"));
        assertEquals(Platform.WINDOWS, Platform.of("WINDOWS SERVER"));
        assertEquals(Platform.LINUX, Platform.of("Linux"));
        assertEquals(Platform.LINUX, Platform.of(""));
        // the process of the tests is a Linux container
        assertEquals(Platform.of(System.getProperty("os.name")), Platform.current());
        assertEquals(Platform.LINUX, Platform.current());
    }
}
