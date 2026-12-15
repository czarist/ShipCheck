package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ingest.ZipBytes.Spec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The central directory reader against valid archives and against every length, count and offset that can lie:
 * each lie is a {@link ZipFormatException} with a stable reason, never a crash, an endless loop or an allocation of
 * the size the archive claims.
 */
@Tag("unit")
class ZipArchiveTest {

    @TempDir
    Path tmp;

    private static Spec file(String name) {
        return Spec.text(name, "content of " + name);
    }

    private Path write(byte[] bytes) throws IOException {
        return Files.write(tmp.resolve("a.zip"), bytes);
    }

    private ZipArchive open(byte[] bytes) throws IOException {
        return ZipArchive.open(write(bytes));
    }

    private String openFails(byte[] bytes) throws IOException {
        return assertThrows(ZipFormatException.class, () -> open(bytes).close()).getMessage();
    }

    private String recordsFail(byte[] bytes) throws IOException {
        try (ZipArchive archive = open(bytes)) {
            return assertThrows(ZipFormatException.class, () -> archive.records(record -> true)).getMessage();
        }
    }

    private static byte[] two() {
        return new ZipBytes().add(file("a.txt")).add(file("b.txt")).build();
    }

    private static void put16(byte[] bytes, int at, int value) {
        bytes[at] = (byte) value;
        bytes[at + 1] = (byte) (value >>> 8);
    }

    private static void put32(byte[] bytes, int at, long value) {
        put16(bytes, at, (int) value);
        put16(bytes, at + 2, (int) (value >>> 16));
    }

    private static void put64(byte[] bytes, int at, long value) {
        put32(bytes, at, value);
        put32(bytes, at + 4, value >>> 32);
    }

    private static int endOf(byte[] bytes) {
        return bytes.length - 22;
    }

    // ---- a valid archive -----------------------------------------------------------------------

    @Test
    void givenAValidArchive_whenOpened_thenItsRecordsAreVisitedInDirectoryOrder() throws IOException {
        byte[] bytes = two();

        try (ZipArchive archive = open(bytes)) {
            List<String> names = new ArrayList<>();
            archive.records(record -> names.add(new String(record.name(), StandardCharsets.UTF_8)));

            assertEquals(List.of("a.txt", "b.txt"), names);
            assertEquals(2, archive.entryCount());
            assertEquals(bytes.length, archive.fileSize());
            assertTrue(archive.directoryOffset() > 0);
        }
    }

    @Test
    void givenAVisitorThatStops_whenTheRecordsAreWalked_thenTheRestIsNotRead() throws IOException {
        try (ZipArchive archive = open(two())) {
            List<String> names = new ArrayList<>();
            archive.records(record -> {
                names.add(new String(record.name(), StandardCharsets.UTF_8));
                return false;
            });

            assertEquals(List.of("a.txt"), names);
        }
    }

    @Test
    void givenADigitalSignatureAfterTheDirectory_whenTheRecordsAreWalked_thenItIsTolerated() throws IOException {
        try (ZipArchive archive = open(new ZipBytes().add(file("a.txt")).signed().build())) {
            List<String> names = new ArrayList<>();
            archive.records(record -> names.add(new String(record.name(), StandardCharsets.UTF_8)));

            assertEquals(List.of("a.txt"), names);
        }
    }

    @Test
    void givenAFileOrNot_whenAskedIfItIsReadable_thenOnlyAnArchiveWithADirectoryIs() throws IOException {
        assertTrue(ZipArchive.isReadable(write(two())));
        assertTrue(ZipArchive.isReadable(write(new ZipBytes().build())), "an empty archive has a directory");
        assertFalse(ZipArchive.isReadable(write("not an archive at all, not even close".getBytes(StandardCharsets.US_ASCII))));
        assertFalse(ZipArchive.isReadable(tmp.resolve("missing.zip")));
        assertFalse(ZipArchive.isReadable(write(new ZipBytes().add(file("a")).cutDirectory(10).build())));
    }

    /** docs/api.md ("Zip"): a zip is "readable" when every record of its central directory is, not only the first. */
    @Test
    @Tag("regression")
    void regression_isReadableLooksAtEveryCentralRecordNotOnlyTheFirst() throws IOException {
        byte[] bytes = new ZipBytes().add(file("a.txt")).add(file("b.txt")).add(file("c.txt")).build();
        int second = nthCentralRecord(bytes, 2);
        byte[] wrongSignature = bytes.clone();
        wrongSignature[second + 2] = 0;
        byte[] runsPastTheDirectory = bytes.clone();
        put16(runsPastTheDirectory, second + 28, 60_000);

        assertTrue(ZipArchive.isReadable(write(bytes)));
        assertFalse(ZipArchive.isReadable(write(wrongSignature)), "the first record is fine, the second is not");
        assertFalse(ZipArchive.isReadable(write(runsPastTheDirectory)));
        assertFalse(
                ZipArchive.isReadable(write(new ZipBytes().add(file("a")).add(file("b")).claim(1).build())),
                "more records than the end record says");
        assertFalse(
                ZipArchive.isReadable(write(new ZipBytes().add(file("a")).add(file("b")).claim(3).build())),
                "fewer records than the end record says");
    }

    /** The position of the {@code n}th (1-based) central directory record: the signature {@code PK 01 02}. */
    private static int nthCentralRecord(byte[] bytes, int n) {
        int seen = 0;
        for (int i = 0; i + 4 <= bytes.length; i++) {
            if (bytes[i] == 0x50 && bytes[i + 1] == 0x4b && bytes[i + 2] == 1 && bytes[i + 3] == 2 && ++seen == n) {
                return i;
            }
        }
        throw new AssertionError("no record number " + n);
    }

    @Test
    void givenZip64Records_whenTheRecordsAreWalked_thenSizesAndOffsetsAreTheRealOnes() throws IOException {
        byte[] bytes = new ZipBytes()
                .add(Spec.stored("big.bin", new byte[700]).zip64())
                .add(file("b.txt").zip64())
                .zip64End()
                .build();

        try (ZipArchive archive = open(bytes)) {
            List<Long> sizes = new ArrayList<>();
            List<Long> offsets = new ArrayList<>();
            archive.records(record -> {
                sizes.add(record.size());
                offsets.add(record.localOffset());
                return true;
            });

            assertEquals(700, sizes.get(0));
            assertEquals(0, offsets.get(0));
            assertTrue(offsets.get(1) > 700);
        }
    }

    // ---- the end of the archive ----------------------------------------------------------------

    @Test
    void givenFilesThatAreTooShortOrHaveNoEndRecord_whenOpened_thenTheyAreRefused() throws IOException {
        assertEquals("the file is too short to be a zip archive", openFails(new byte[21]));
        assertEquals("no end of central directory record", openFails(new byte[22]));
        assertEquals("no end of central directory record", openFails(new byte[200_000]));
    }

    @Test
    void givenAnEndRecordThatIsNotAtTheEndOfTheFile_whenOpened_thenItIsNotTheEndRecord() throws IOException {
        byte[] bytes = two();
        byte[] withTail = java.util.Arrays.copyOf(bytes, bytes.length + 7);

        assertEquals("no end of central directory record", openFails(withTail));
    }

    @Test
    void givenAnArchiveOverSeveralDisks_whenOpened_thenItIsRefused() throws IOException {
        byte[] disk = two();
        put16(disk, endOf(disk) + 4, 1);
        byte[] directoryDisk = two();
        put16(directoryDisk, endOf(directoryDisk) + 6, 1);
        byte[] split = two();
        put16(split, endOf(split) + 8, 1);

        assertEquals("an archive over several disks is not supported", openFails(disk));
        assertEquals("an archive over several disks is not supported", openFails(directoryDisk));
        assertEquals("an archive over several disks is not supported", openFails(split));
    }

    @Test
    void givenAnEndRecordWithNumbersThatDoNotFit_whenOpened_thenItIsRefused() throws IOException {
        byte[] offset = two();
        put32(offset, endOf(offset) + 16, offset.length);
        byte[] size = two();
        put32(size, endOf(size) + 12, 10_000_000);
        byte[] count = two();
        put16(count, endOf(count) + 8, 5000);
        put16(count, endOf(count) + 10, 5000);

        assertEquals("the central directory does not fit in the file", openFails(offset));
        assertEquals("the central directory does not fit in the file", openFails(size));
        assertEquals("the central directory is too small for its entry count", openFails(count));
    }

    // ---- zip64 ---------------------------------------------------------------------------------

    private static byte[] zip64() {
        return new ZipBytes().add(file("a.txt")).zip64End().build();
    }

    private static int locatorOf(byte[] bytes) {
        return bytes.length - 22 - 20;
    }

    private static int recordOf(byte[] bytes) {
        return locatorOf(bytes) - 56;
    }

    @Test
    void givenAZip64LocatorThatIsWrong_whenOpened_thenItIsRefused() throws IOException {
        byte[] missing = zip64();
        missing[locatorOf(missing)] = 0;
        byte[] disks = zip64();
        put32(disks, locatorOf(disks) + 16, 2);
        byte[] recordDisk = zip64();
        put32(recordDisk, locatorOf(recordDisk) + 4, 1);
        byte[] position = zip64();
        put64(position, locatorOf(position) + 8, 1L << 40);
        byte[] negative = zip64();
        put64(negative, locatorOf(negative) + 8, -1L);
        byte[] noRoom = new ZipBytes().zip64End().build();
        byte[] short64 = java.util.Arrays.copyOfRange(noRoom, noRoom.length - 22, noRoom.length);

        // without a locator the markers are plain values (see the test below), and these values do not fit the file
        assertEquals("the central directory does not fit in the file", openFails(missing));
        assertEquals("the zip64 locator is not valid", openFails(disks));
        assertEquals("the zip64 locator is not valid", openFails(recordDisk));
        assertEquals("the zip64 locator is not valid", openFails(position));
        assertEquals("the zip64 locator is not valid", openFails(negative));
        assertEquals("the central directory does not fit in the file", openFails(short64));
    }

    /**
     * 0xFFFF as the count of an end record, and 0xFFFFFFFF as a size or an offset, say "look in the zip64 record" only
     * when a zip64 locator is there; without one they are the values themselves. An archive can hold 65535 entries
     * with no zip64 at all, and the reader must not ask for a locator it has no reason to expect.
     */
    @Test
    @Tag("regression")
    void regression_aCountOf0xFFFFWithoutAZip64LocatorIsTheCountItself() throws IOException {
        ZipBytes archive = new ZipBytes();
        for (int i = 0; i < 0xFFFF; i++) {
            archive.add(Spec.stored(String.format("e%05d", i), new byte[0]));
        }
        byte[] bytes = archive.build();

        assertEquals(0xFFFF, le16(bytes, endOf(bytes) + 10), "the end record holds the literal 0xFFFF");
        try (ZipArchive opened = open(bytes)) {
            long[] visited = {0};
            opened.records(record -> {
                visited[0]++;
                return true;
            });

            assertEquals(0xFFFF, opened.entryCount());
            assertEquals(0xFFFF, visited[0]);
        }
        assertTrue(ZipArchive.isReadable(write(bytes)));
    }

    @Test
    void givenAMarkerWithoutALocatorAndValuesThatDoNotFit_whenOpened_thenItIsRefusedAsAnOrdinaryEndRecord() throws IOException {
        byte[] bytes = two();
        put32(bytes, endOf(bytes) + 12, 0xFFFFFFFFL);

        assertEquals("the central directory does not fit in the file", openFails(bytes));
    }

    private static int le16(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) | ((bytes[at + 1] & 0xFF) << 8);
    }

    @Test
    void givenAZip64RecordThatIsWrong_whenOpened_thenItIsRefused() throws IOException {
        byte[] signature = zip64();
        signature[recordOf(signature)] = 0;
        byte[] disk = zip64();
        put32(disk, recordOf(disk) + 16, 1);
        byte[] negativeCount = zip64();
        put64(negativeCount, recordOf(negativeCount) + 32, -1L);
        byte[] offset = zip64();
        put64(offset, recordOf(offset) + 48, 1L << 50);

        assertEquals("the zip64 end of central directory record is missing", openFails(signature));
        assertEquals("an archive over several disks is not supported", openFails(disk));
        assertEquals("an archive over several disks is not supported", openFails(negativeCount));
        assertEquals("the central directory does not fit in the file", openFails(offset));
    }

    // ---- the records ---------------------------------------------------------------------------

    @Test
    void givenCentralRecordsThatLie_whenWalked_thenEachIsRefusedWithItsReason() throws IOException {
        byte[] bytes = two();
        int directory = (int) (new ZipArchive_Offsets(bytes).directory());
        byte[] signature = bytes.clone();
        signature[directory + 1] = 0;
        byte[] nameLength = bytes.clone();
        put16(nameLength, directory + 28, 60_000);

        assertEquals("a central directory record has a wrong signature", recordsFail(signature));
        assertEquals("a central directory record runs past the directory", recordsFail(nameLength));
        assertEquals(
                "the central directory holds more records than the archive says",
                recordsFail(new ZipBytes().add(file("a")).add(file("b")).claim(1).build()));
    }

    @Test
    void givenZip64Fields_whenTheyAreIncomplete_thenTheRecordIsRefused() throws IOException {
        byte[] noField = new ZipBytes().add(file("a").size(0xFFFFFFFFL)).build();
        byte[] overrun = new ZipBytes().add(file("a").size(0xFFFFFFFFL).extra(new byte[] {1, 0, (byte) 0xFF, 0, 1})).build();
        byte[] tooShort = new ZipBytes().add(file("a").size(0xFFFFFFFFL).extra(new byte[] {1, 0, 4, 0, 0, 0, 0, 0})).build();
        byte[] negative = new ZipBytes()
                .add(file("a")
                        .size(0xFFFFFFFFL)
                        .extra(new byte[] {1, 0, 8, 0, -1, -1, -1, -1, -1, -1, -1, -1}))
                .build();
        byte[] otherTag = new ZipBytes().add(file("a").size(0xFFFFFFFFL).extra(new byte[] {0x75, 0x70, 1, 0, 1})).build();
        byte[] diskTooShort = new ZipBytes().add(file("a").diskStart(0xFFFF).extra(new byte[] {1, 0, 0, 0})).build();
        byte[] diskNumber = new ZipBytes().add(file("a").diskStart(1)).build();

        assertEquals("the zip64 extra field is missing", recordsFail(noField));
        assertEquals("an extra field runs past the extra data", recordsFail(overrun));
        assertEquals("the zip64 extra field is too short", recordsFail(tooShort));
        assertEquals("a zip64 value is out of range", recordsFail(negative));
        assertEquals("the zip64 extra field is missing", recordsFail(otherTag));
        assertEquals("the zip64 extra field is too short", recordsFail(diskTooShort));
        assertEquals("an archive over several disks is not supported", recordsFail(diskNumber));
    }

    @Test
    void givenAZip64DiskField_whenItSaysZero_thenTheRecordIsRead() throws IOException {
        byte[] bytes = new ZipBytes().add(file("a").diskStart(0xFFFF).extra(new byte[] {1, 0, 4, 0, 0, 0, 0, 0})).build();

        try (ZipArchive archive = open(bytes)) {
            List<String> names = new ArrayList<>();
            archive.records(record -> names.add(new String(record.name(), StandardCharsets.UTF_8)));
            assertEquals(List.of("a"), names);
        }
    }

    // ---- the data ------------------------------------------------------------------------------

    @Test
    void givenLocalHeaders_whenTheDataStartIsAsked_thenOnlyAHeaderInsideTheEntryAreaIsAccepted() throws IOException {
        byte[] bytes = new ZipBytes()
                .add(file("good.txt"))
                .add(file("wrong-signature.txt").centralOffset(2))
                .add(file("past-the-area.txt").centralOffset(500_000))
                .add(file("too-long.txt").compressedSize(500_000))
                .build();

        try (ZipArchive archive = open(bytes)) {
            List<String> failures = new ArrayList<>();
            List<Long> starts = new ArrayList<>();
            archive.records(record -> {
                try {
                    starts.add(archive.dataStart(record));
                } catch (ZipFormatException e) {
                    failures.add(e.getMessage());
                }
                return true;
            });

            assertEquals(1, starts.size());
            assertEquals(30 + "good.txt".length(), starts.get(0));
            assertEquals(
                    List.of(
                            "a local header has a wrong signature",
                            "a local header lies outside the entry area",
                            "the data of an entry runs into the central directory"),
                    failures);
        }
    }

    @Test
    void givenAReadPastTheEndOfTheFile_whenRead_thenTheArchiveIsTruncated() throws IOException {
        try (ZipArchive archive = open(two())) {
            byte[] buffer = new byte[10];

            assertThrows(ZipFormatException.class, () -> archive.read(archive.fileSize() - 4, buffer, 0, 10));
            archive.read(0, buffer, 0, 10);
            assertEquals('P', buffer[0]);
        }
    }

    /** The place of the central directory, from the end record, for tests that patch it. */
    private record ZipArchive_Offsets(byte[] bytes) {
        long directory() {
            int at = bytes.length - 22 + 16;
            return (bytes[at] & 0xFFL) | ((bytes[at + 1] & 0xFFL) << 8) | ((bytes[at + 2] & 0xFFL) << 16) | ((bytes[at + 3] & 0xFFL) << 24);
        }
    }
}
