package io.shipcheck.backend.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.SkippedEntry;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The only door of a module to the input (docs/module-interface.md, "What a module receives"): the inventory is
 * searched by ordinal order, a file is opened again under the same rules every time, and nothing outside the inventory
 * or the root, no link, no pipe and no more than the recorded size can be read.
 */
@Tag("unit")
class RunInputFilesTest {

    @TempDir
    Path tmp;

    Path root;
    FileEntry a;
    FileEntry b;
    FileEntry big;
    RunInputFiles files;

    @BeforeEach
    void inventoryOfThree() throws IOException {
        root = Files.createDirectories(tmp.resolve("input"));
        Files.createDirectories(root.resolve("sub"));
        Files.writeString(root.resolve("a.txt"), "alpha");
        Files.writeString(root.resolve("sub/b.txt"), "beta");
        Files.writeString(root.resolve("sub/big.txt"), "0123456789");
        a = new FileEntry("a.txt", 5);
        b = new FileEntry("sub/b.txt", 4);
        big = new FileEntry("sub/big.txt", 10);
        files = new RunInputFiles(root, List.of(a, b, big));
    }

    private static String text(InputStream in) throws IOException {
        try (in) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ---- the inventory ---------------------------------------------------------------------------

    @Test
    void givenTheInventory_whenItIsRead_thenItIsTheOneGivenAndItCannotBeChanged() {
        assertEquals(List.of(a, b, big), files.entries());
        assertThrows(UnsupportedOperationException.class, () -> files.entries().add(new FileEntry("x", 1)));
    }

    @Test
    void givenAPath_whenFound_thenTheSearchFollowsTheOrdinalOrderOfCodePoints() throws IOException {
        // "Z" (U+005A) sorts before "a" (U+0061), and a supplementary character after a BMP one above U+E000
        List<FileEntry> ordered = List.of(
                new FileEntry("Z.txt", 1), new FileEntry("a.txt", 1), new FileEntry("～.txt", 1), new FileEntry("🎮.txt", 1));
        RunInputFiles search = new RunInputFiles(root, ordered);

        for (FileEntry entry : ordered) {
            assertEquals(Optional.of(entry), search.find(entry.path()));
        }
        assertEquals(Optional.empty(), search.find("missing"));
        assertEquals(Optional.empty(), search.find("A.txt"));
        assertEquals(Optional.empty(), search.find(""));
        assertEquals(Optional.empty(), new RunInputFiles(root, List.of()).find("a.txt"));
    }

    // ---- opening --------------------------------------------------------------------------------

    @Test
    void givenAnEntryOfTheInventory_whenOpened_thenItsBytesAreRead() throws IOException {
        assertEquals("alpha", text(files.open(a)));
        assertEquals("beta", text(files.open(b)));
        assertArrayEquals("alp".getBytes(StandardCharsets.UTF_8), files.readUpTo(a, 3));
        assertArrayEquals("alpha".getBytes(StandardCharsets.UTF_8), files.readUpTo(a, 1000));
        assertArrayEquals(new byte[0], files.readUpTo(a, 0));
    }

    @Test
    void givenANegativeLimit_whenReadUpTo_thenItIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> files.readUpTo(a, -1));
    }

    @Test
    void givenAnEntryThatIsNotInTheInventory_whenOpened_thenItIsRefusedEvenIfTheFileExists() throws IOException {
        Files.writeString(root.resolve("planted.txt"), "x");

        assertThrows(IOException.class, () -> files.open(new FileEntry("planted.txt", 1)));
        assertThrows(IOException.class, () -> files.open(new FileEntry("a.txt", 999)), "the size is part of the entry");
        assertThrows(IOException.class, () -> files.open(null));
        assertThrows(IOException.class, () -> files.open(new FileEntry("../input/a.txt", 5)));
    }

    @Test
    void givenAFileThatGrewAfterTheWalk_whenRead_thenNoMoreThanTheRecordedSizeIsReturnedAndAskingForMoreFails() throws IOException {
        Files.writeString(root.resolve("a.txt"), "alpha and a lot more than the inventory recorded");

        // a reader that stops at the recorded size gets the recorded bytes and sees nothing wrong
        assertArrayEquals("alpha".getBytes(StandardCharsets.UTF_8), files.readUpTo(a, 5));
        assertArrayEquals("alp".getBytes(StandardCharsets.UTF_8), files.readUpTo(a, 3));
        // a reader that asks for more than the recorded size is told that there is more
        assertThrows(IOException.class, () -> text(files.open(a)));
        assertThrows(IOException.class, () -> files.readUpTo(a, 1000));
        try (InputStream in = files.open(a)) {
            assertEquals('a', in.read());
            assertEquals(2, in.skip(2));
            byte[] buffer = new byte[10];
            assertEquals(2, in.read(buffer, 0, 10));
            assertEquals(0, in.available());
            assertThrows(IOException.class, () -> in.read(buffer, 0, 10));
            assertFalse(in.markSupported());
        }
    }

    @Test
    void givenAFileThatShrankAfterTheWalk_whenRead_thenTheEndComesEarlyAndNothingIsInvented() throws IOException {
        Files.writeString(root.resolve("a.txt"), "al");

        assertEquals("al", text(files.open(a)));
        assertArrayEquals("al".getBytes(StandardCharsets.UTF_8), files.readUpTo(a, 1000));
    }

    @Test
    void givenAFileOfTheRecordedSize_whenReadPastItsEnd_thenItEndsWithoutAFailureEvenTwice() throws IOException {
        try (InputStream in = files.open(a)) {
            assertEquals("alpha", new String(in.readNBytes(5), StandardCharsets.UTF_8));
            assertEquals(-1, in.read());
            assertEquals(-1, in.read(new byte[3], 0, 3));
        }
    }

    @Test
    void givenAnInputStreamOfAFile_whenItIsReadByteByByteAndAvailableIsAsked_thenTheBoundHolds() throws IOException {
        try (InputStream in = files.open(big)) {
            assertEquals(10, in.available());
            for (int i = 0; i < 10; i++) {
                assertEquals('0' + i, in.read());
            }
            assertEquals(-1, in.read());
        }
        Files.writeString(root.resolve("sub/big.txt"), "0123456789ABCDEF");
        try (InputStream in = files.open(big)) {
            assertEquals(10, in.available());
            assertEquals(0, in.skip(-5));
            assertEquals(10, in.skip(100));
            // the recorded size is delivered and the file has more: that is said, not hidden
            assertThrows(IOException.class, in::read);
            assertThrows(IOException.class, in::read, "the failure is not forgotten after it was raised once");
            assertEquals(0, in.read(new byte[4], 0, 0));
        }
    }

    // ---- what changed after the walk ---------------------------------------------------------------

    @Test
    void givenAFileThatIsGone_whenOpened_thenItIsAnIoFailure() throws IOException {
        Files.delete(root.resolve("a.txt"));

        assertThrows(IOException.class, () -> files.open(a));
    }

    @Test
    void givenALinkThatTookTheFilesPlace_whenOpened_thenItIsRefusedAndTheTargetIsNotRead() throws IOException {
        Path secret = Files.writeString(tmp.resolve("secret.txt"), "top secret");
        Files.delete(root.resolve("a.txt"));
        Files.createSymbolicLink(root.resolve("a.txt"), secret);

        assertThrows(IOException.class, () -> files.open(a));
        assertThrows(IOException.class, () -> files.readUpTo(a, 100));
    }

    @Test
    void givenALinkToAFileInsideTheRoot_whenOpened_thenItIsStillRefusedBecauseItIsNotARegularFile() throws IOException {
        Files.delete(root.resolve("a.txt"));
        Files.createSymbolicLink(root.resolve("a.txt"), root.resolve("sub/b.txt"));

        assertThrows(IOException.class, () -> files.open(a));
    }

    @Test
    void givenAFolderThatBecameALinkOutsideTheRoot_whenAFileBelowItIsOpened_thenItIsRefused() throws IOException {
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        Files.writeString(outside.resolve("b.txt"), "beta");
        Files.delete(root.resolve("sub/b.txt"));
        Files.delete(root.resolve("sub/big.txt"));
        Files.delete(root.resolve("sub"));
        Files.createSymbolicLink(root.resolve("sub"), outside);

        assertThrows(IOException.class, () -> files.open(b));
    }

    @Test
    void givenAFolderThatBecameALinkInsideTheRoot_whenAFileBelowItIsOpened_thenItIsReadBecauseItIsStillInsideTheInput() throws IOException {
        Path elsewhere = Files.createDirectories(root.resolve("elsewhere"));
        Files.writeString(elsewhere.resolve("b.txt"), "beta");
        Files.delete(root.resolve("sub/b.txt"));
        Files.delete(root.resolve("sub/big.txt"));
        Files.delete(root.resolve("sub"));
        Files.createSymbolicLink(root.resolve("sub"), elsewhere);

        assertEquals("beta", text(files.open(b)));
    }

    @Test
    void givenAFolderInPlaceOfAFile_whenOpened_thenItIsRefused() throws IOException {
        Files.delete(root.resolve("a.txt"));
        Files.createDirectory(root.resolve("a.txt"));

        assertThrows(IOException.class, () -> files.open(a));
    }

    @Test
    void givenANamedPipeInPlaceOfAFile_whenOpened_thenItIsRefusedWithoutBlocking() throws Exception {
        Files.delete(root.resolve("a.txt"));
        Path pipe = root.resolve("a.txt");
        boolean made;
        try {
            made = new ProcessBuilder("mkfifo", pipe.toString()).redirectErrorStream(true).start().waitFor() == 0;
        } catch (IOException noMkfifo) {
            made = false;
        }
        assumeTrue(made, "mkfifo is not available");

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(IOException.class, () -> files.open(a)));
    }

    // ---- the root --------------------------------------------------------------------------------

    @Test
    void givenARootThatIsGone_whenTheFilesAreBuilt_thenItIsAnIoFailureForThePipelineToReport() {
        assertThrows(IOException.class, () -> new RunInputFiles(tmp.resolve("vanished"), List.of()));
    }

    // ---- the skipped entries -----------------------------------------------------------------------

    @Test
    void givenNoSkippedEntriesGiven_whenAsked_thenTheListIsEmptyAndComplete() {
        assertEquals(List.of(), files.skippedEntries());
        assertTrue(files.skippedEntriesComplete());
    }

    @Test
    void givenSkippedEntries_whenAsked_thenTheyAreGivenInOrderAndAreACopyThatCannotBeChanged() throws IOException {
        List<SkippedEntry> given = new java.util.ArrayList<>(List.of(new SkippedEntry("a", "symlink"), new SkippedEntry("b", "encrypted")));
        RunInputFiles withSkipped = new RunInputFiles(root, List.of(a), given, false);
        given.clear();

        assertEquals(List.of(new SkippedEntry("a", "symlink"), new SkippedEntry("b", "encrypted")), withSkipped.skippedEntries());
        assertFalse(withSkipped.skippedEntriesComplete());
        assertThrows(UnsupportedOperationException.class, () -> withSkipped.skippedEntries().clear());
    }

    @Test
    void givenARootThatIsALink_whenFilesAreOpened_thenTheRealRootIsTheBoundary() throws IOException {
        Path link = Files.createSymbolicLink(tmp.resolve("link-to-input"), root);
        RunInputFiles viaLink = new RunInputFiles(link, List.of(a));

        assertEquals("alpha", text(viaLink.open(a)));
    }
}
