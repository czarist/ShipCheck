package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.ingest.ZipBytes.Spec;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The extraction of a zip into the run folder and every rule of "Entry names" and "Limits and budgets" of
 * docs/api.md that applies to it. Every archive is built from bytes by {@link ZipBytes}; nothing hostile is kept as a
 * binary fixture.
 */
@Tag("unit")
class ZipIngestTest {

    @TempDir
    Path tmp;

    IngestHarness harness;

    @BeforeEach
    void setUp() {
        harness = new IngestHarness(tmp);
    }

    private IngestResult ingest(ZipBytes zip) throws IOException {
        return ingest(zip, IngestHarness.limits());
    }

    private IngestResult ingest(ZipBytes zip, IngestLimits limits) throws IOException {
        return harness.ingestZip(zip.writeTo(tmp.resolve("input.zip")), limits);
    }

    private static Spec file(String name) {
        return Spec.text(name, "content of " + name);
    }

    private static ZipBytes zip(Spec... specs) {
        ZipBytes zip = new ZipBytes();
        for (Spec spec : specs) {
            zip.add(spec);
        }
        return zip;
    }

    private Set<String> skipped() {
        return new TreeSet<>(harness.store.skipped());
    }

    private List<Path> filesUnder(Path folder) throws IOException {
        try (Stream<Path> all = Files.walk(folder)) {
            return all.filter(Files::isRegularFile).toList();
        }
    }

    // ---- a plain archive -----------------------------------------------------------------------

    @Test
    void givenAnArchiveWithFilesAndFolders_whenIngested_thenEveryFileIsAnArtifactAndIsExtractedOwnerOnly() throws IOException {
        ZipBytes archive = zip(
                file("a.txt"),
                Spec.directory("dir/"),
                Spec.deflated("dir/b.txt", "world!".getBytes(StandardCharsets.UTF_8)),
                Spec.stored("empty.txt", new byte[0]),
                Spec.deflated("zero-deflated.txt", new byte[0]),
                Spec.text("日本語/ファイル.txt", "unicode").utf8());

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("a.txt", "dir/b.txt", "empty.txt", "zero-deflated.txt", "日本語/ファイル.txt"), harness.store.paths());
            assertEquals(6, harness.store.sizeOf("dir/b.txt"));
            assertEquals(0, harness.store.sizeOf("empty.txt"));
            assertEquals(0, harness.store.sizeOf("zero-deflated.txt"));
            assertEquals(5, result.artifacts());
            assertEquals(0, result.skippedEntries());
            assertFalse(result.incomplete());
            assertEquals("world!", Files.readString(result.root().resolve("dir/b.txt")));
            assertEquals(
                    "rw-------",
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(result.root().resolve("a.txt"))));
            assertEquals(
                    "rwx------",
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(result.root().resolve("dir"))));
            assertEquals(harness.folders.folderOf(IngestHarness.RUN).toRealPath(), result.root());
            assertEquals(List.of(), harness.store.codes());
        }
        assertFalse(Files.exists(harness.folders.folderOf(IngestHarness.RUN)), "closing the result deletes the folder");
    }

    @Test
    void givenAResult_whenClosedTwice_thenTheSecondCloseDoesNothing() throws IOException {
        IngestResult result = ingest(zip(file("a.txt")));

        result.close();
        result.close();

        assertFalse(Files.exists(result.root()));
    }

    @Test
    void givenABigStoredFile_whenIngested_thenItIsCopiedInChunksAndItsCrcIsChecked() throws IOException {
        byte[] big = new byte[5 * 1024 * 1024 + 17];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i * 31 + (i >>> 8));
        }

        try (IngestResult result = ingest(zip(Spec.stored("big.bin", big)))) {
            assertEquals(List.of("big.bin"), harness.store.paths());
            assertEquals(big.length, harness.store.sizeOf("big.bin"));
            assertTrue(Arrays.equals(big, Files.readAllBytes(result.root().resolve("big.bin"))));
            assertEquals(big.length, result.bytesWritten());
        }
    }

    @Test
    void givenSevenFiles_whenIngested_thenTheArtifactsAreStoredInBatches() throws IOException {
        Spec[] specs = new Spec[7];
        for (int i = 0; i < specs.length; i++) {
            specs[i] = file("f" + i + ".txt");
        }

        try (IngestResult result = ingest(zip(specs))) {
            assertEquals(List.of(3, 3, 1), harness.store.batches);
            assertEquals(3, result.footprint().largestBatch());
            assertEquals(7, result.footprint().namesRemembered());
        }
    }

    @Test
    void givenTheSameArchive_whenIngestedTwice_thenTheArtifactsAndFindingsAreTheSame() throws IOException {
        ZipBytes archive = zip(file("b.txt"), file("a.txt"), file("../x"), file("A.TXT"), file("c:d"), file("e.txt").unixMode(0120777));
        ingest(archive).close();
        List<String> artifacts = new ArrayList<>(harness.store.paths());
        List<NewFinding> findings = new ArrayList<>(harness.store.findings);
        IngestHarness second = new IngestHarness(tmp.resolve("second"));

        second.ingestZip(tmp.resolve("input.zip"), IngestHarness.limits()).close();

        assertEquals(artifacts, second.store.paths());
        assertEquals(findings, second.store.findings);
        assertEquals(List.of("b.txt", "a.txt"), artifacts, "directory order, not sorted");
    }

    // ---- names: absolute, traversal ------------------------------------------------------------

    @Test
    void givenZipSlipForms_whenIngested_thenNoFileIsWrittenOutsideAndEachIsSkippedWithoutItsName() throws IOException {
        ZipBytes archive = zip(
                file("../evil.txt"),
                file("a/../../evil2.txt"),
                file("..\\evil3.txt"),
                file("a/..\\..\\evil4.txt"),
                file("/tmp/evil5.txt"),
                file("\\\\server\\share\\evil6.txt"),
                file("C:/evil7.txt"),
                file("c:\\evil8.txt"),
                file("D:evil9.txt"),
                file("ok/../evil10.txt"),
                file("fine.txt"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("fine.txt"), harness.store.paths());
            assertEquals(
                    new TreeSet<>(List.of(
                            "path_traversal:null",
                            "absolute_path:null")),
                    skipped());
            assertEquals(5, countOf("path_traversal"));
            assertEquals(5, countOf("absolute_path"));
            assertEquals("high", severityOf("path_traversal"));
            assertEquals("high", severityOf("absolute_path"));
            for (NewFinding finding : harness.store.findings) {
                assertEquals(null, finding.path(), "an absolute or .. name is never stored");
            }
            assertEquals(List.of(result.root().resolve("fine.txt")), filesUnder(tmp.resolve("work")));
            try (Stream<Path> all = Files.walk(tmp)) {
                assertTrue(all.noneMatch(path -> path.getFileName().toString().startsWith("evil")));
            }
        }
    }

    private long countOf(String reason) {
        return harness.store.findings.stream()
                .filter(f -> f.code().equals(CoreModule.ENTRY_SKIPPED))
                .filter(f -> IngestHarness.RecordingStore.reason(f).equals(reason))
                .count();
    }

    @Test
    void givenDotAndPercentSegments_whenIngested_thenDotsAreDroppedAndPercentIsALiteralName() throws IOException {
        ZipBytes archive = zip(file("./a/./b.txt"), file("%2e%2e/x.txt"), file("a/b%2fc.txt"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("a/b.txt", "%2e%2e/x.txt", "a/b%2fc.txt"), harness.store.paths());
            assertTrue(Files.exists(result.root().resolve("%2e%2e/x.txt")));
            assertEquals(Set.of(), skipped());
        }
    }

    // ---- names: invalid ------------------------------------------------------------------------

    @Test
    void givenInvalidNames_whenIngested_thenEachIsSkippedAsInvalidName() throws IOException {
        List<String> invalid = List.of(
                "a//b.txt",
                "dir./x.txt",
                "dir /x.txt",
                "trailingdot.",
                "ab:c.txt",
                "a<b.txt",
                "a>b.txt",
                "a\"b.txt",
                "a|b.txt",
                "a?b.txt",
                "a*b.txt",
                "CON",
                "con.txt",
                "Aux.tar.gz",
                "COM1",
                "lpt9.log",
                "nul",
                "a/PRN/b.txt",
                "com0",
                "LPT0.txt",
                "COM¹",
                "lpt².txt",
                "COM³.log",
                "CON .txt",
                "nul   .tar.gz",
                "dir/AUX  .x");
        Spec[] specs = invalid.stream().map(ZipIngestTest::file).toArray(Spec[]::new);

        try (IngestResult result = ingest(zip(specs))) {
            assertEquals(List.of(), harness.store.paths());
            assertEquals(invalid.size(), result.skippedEntries());
            Set<String> expected = new TreeSet<>();
            invalid.forEach(name -> expected.add("invalid_name:" + name));
            assertEquals(expected, skipped());
            assertTrue(harness.store.findings.stream().allMatch(f -> f.severity().equals("medium")));
        }
    }

    @Test
    void givenNamesThatLookReservedButAreNot_whenIngested_thenTheyAreAccepted() throws IOException {
        ZipBytes archive = zip(
                file(".gitignore"),
                file("COM10.txt"),
                file("CONSOLE"),
                file("NULL.txt"),
                file("COM⁴"),
                file("CON-.txt"),
                file("a b/c d.txt"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(7, result.artifacts());
            assertEquals(Set.of(), skipped());
        }
    }

    @Test
    void givenControlCharactersInNames_whenIngested_thenTheyAreInvalidAndTheFindingPathLosesThem() throws IOException {
        ZipBytes archive = zip(file("a\u0001b.txt"), file("a\u007fb.txt"), file("nul\0byte.txt"), file("line\nbreak.txt"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of(), harness.store.paths());
            assertEquals(
                    new TreeSet<>(List.of(
                            "invalid_name:a\uFFFDb.txt",
                            "invalid_name:nul\uFFFDbyte.txt",
                            "invalid_name:line\uFFFDbreak.txt")),
                    skipped());
            assertEquals(4, result.skippedEntries());
        }
    }

    @Test
    void givenAVeryLongInvalidName_whenIngested_thenTheFindingPathIsCutAt1024CodePoints() throws IOException {
        String name = "x".repeat(1100) + "\u0001" + "😀".repeat(5);

        try (IngestResult result = ingest(zip(file(name)))) {
            NewFinding finding = harness.store.finding(CoreModule.ENTRY_SKIPPED);
            assertEquals(1024, finding.path().codePointCount(0, finding.path().length()));
            assertTrue(finding.path().startsWith("xxxx"));
        }
    }

    @Test
    void givenBidiControlsInAName_whenIngested_thenTheNameIsKeptAsItIs() throws IOException {
        String name = "evil\u202Egnp.exe";

        try (IngestResult result = ingest(zip(file(name)))) {
            assertEquals(List.of(name), harness.store.paths());
        }
    }

    // ---- names: encodings ----------------------------------------------------------------------

    @Test
    void givenAnUnflaggedNameThatIsNotUtf8_whenIngested_thenItIsDecodedAsCodePage437() throws IOException {
        byte[] name = {'c', 'a', 'f', (byte) 0x82, '.', 't', 'x', 't'};

        try (IngestResult result = ingest(zip(file("x").name(name)))) {
            assertEquals(List.of("café.txt"), harness.store.paths());
            assertTrue(Files.exists(result.root().resolve("café.txt")));
        }
    }

    @Test
    void givenAnUnflaggedNameThatIsValidUtf8_whenIngested_thenItIsDecodedAsUtf8() throws IOException {
        try (IngestResult result = ingest(zip(file("café-ü.txt")))) {
            assertEquals(List.of("café-ü.txt"), harness.store.paths());
        }
    }

    @Test
    void givenFlaggedUtf8NamesWithBadBytes_whenIngested_thenEachIsInvalidNameAndNothingFailsTheArchive() throws IOException {
        ZipBytes archive = zip(
                file("x").name(new byte[] {'a', (byte) 0xE9, '.', 't', 'x', 't'}).utf8(),
                file("x").name(new byte[] {'a', (byte) 0xC3, '.', 't', 'x', 't'}).utf8(),
                file("x").name(new byte[] {'a', (byte) 0xED, (byte) 0xA0, (byte) 0x80, '.', 't', 'x', 't'}).utf8(),
                file("good.txt"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("good.txt"), harness.store.paths());
            assertEquals(Set.of("invalid_name:a\uFFFD.txt"), skipped(), "the JDK shows each bad sequence as one U+FFFD");
            assertEquals(3, countOf("invalid_name"));
        }
    }

    // ---- duplicates ----------------------------------------------------------------------------

    @Test
    void givenNamesThatAreTheSameAfterFolding_whenIngested_thenOnlyTheFirstIsKept() throws IOException {
        ZipBytes archive = zip(
                Spec.text("a.txt", "first"),
                Spec.text("A.TXT", "second"),
                Spec.text("b.txt", "third"),
                Spec.text("B.txt", "fourth"),
                Spec.text("\u00e9.txt", "composed"),
                Spec.text("e\u0301.txt", "decomposed"),
                Spec.text("c.txt", "fifth"),
                Spec.text("c.txt", "sixth"),
                Spec.text("I.txt", "upper i"),
                Spec.text("i.txt", "lower i"),
                Spec.text("x/./y.txt", "dotted"),
                Spec.text("x/y.txt", "plain"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("a.txt", "b.txt", "\u00e9.txt", "c.txt", "I.txt", "x/y.txt"), harness.store.paths());
            assertEquals("first", Files.readString(result.root().resolve("a.txt")));
            assertEquals("fifth", Files.readString(result.root().resolve("c.txt")));
            assertEquals("dotted", Files.readString(result.root().resolve("x/y.txt")));
            assertEquals(
                    new TreeSet<>(List.of(
                            "duplicate_name:A.TXT",
                            "duplicate_name:B.txt",
                            "duplicate_name:e\u0301.txt",
                            "duplicate_name:c.txt",
                            "duplicate_name:i.txt",
                            "duplicate_name:x/y.txt")),
                    skipped());
        }
    }

    // ---- kinds and methods ---------------------------------------------------------------------

    @Test
    void givenLinksAndSpecialModes_whenIngested_thenTheyAreSkippedAndNothingIsCreated() throws IOException {
        ZipBytes archive = zip(
                file("link").unixMode(0120777),
                file("fifo").unixMode(0010644),
                file("chardev").unixMode(0020644),
                file("blockdev").unixMode(0060644),
                file("socket").unixMode(0140755),
                file("script.sh").unixMode(0100755),
                file("windows-made").madeBy(0x0014).attributes(((long) 0120777) << 16),
                file("plain"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("script.sh", "windows-made", "plain"), harness.store.paths());
            assertEquals(
                    new TreeSet<>(List.of(
                            "symlink:link",
                            "special_file:fifo",
                            "special_file:chardev",
                            "special_file:blockdev",
                            "special_file:socket")),
                    skipped());
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(result.root().resolve("script.sh"))));
            assertFalse(Files.exists(result.root().resolve("link"), java.nio.file.LinkOption.NOFOLLOW_LINKS));
            assertEquals("low", severityOf("symlink"));
            assertEquals("low", severityOf("special_file"));
        }
    }

    private String severityOf(String reason) {
        return harness.store.findings.stream()
                .filter(f -> f.code().equals(CoreModule.ENTRY_SKIPPED))
                .filter(f -> IngestHarness.RecordingStore.reason(f).equals(reason))
                .map(NewFinding::severity)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void givenEncryptedAndUnsupportedEntries_whenIngested_thenTheyAreSkippedWithTheirReasons() throws IOException {
        ZipBytes archive = zip(
                file("secret.txt").encrypted(),
                file("aes.txt").method(99),
                file("deflate64.txt").method(9),
                file("bzip2.txt").method(12),
                file("both.txt").encrypted().method(99),
                file("ok.txt"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("ok.txt"), harness.store.paths());
            assertEquals(
                    new TreeSet<>(List.of(
                            "encrypted:secret.txt",
                            "unsupported_compression:aes.txt",
                            "unsupported_compression:deflate64.txt",
                            "unsupported_compression:bzip2.txt",
                            "encrypted:both.txt")),
                    skipped());
            assertEquals("medium", severityOf("encrypted"));
            assertEquals("medium", severityOf("unsupported_compression"));
        }
    }

    @Test
    void givenArchivesInsideTheArchive_whenIngested_thenTheyAreOrdinaryFilesAndNeverOpened() throws IOException {
        byte[] inner = zip(file("../../escape.txt"), file("CON")).build();
        ZipBytes archive = zip(
                Spec.stored("inner.zip", inner),
                Spec.stored("bundle.jar", new byte[] {'P', 'K', 3, 4, 0, 0}),
                Spec.stored("data.tar.gz", new byte[] {0x1f, (byte) 0x8b, 8, 0}),
                Spec.stored("garbage.7z", new byte[] {'7', 'z', (byte) 0xBC, (byte) 0xAF}));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("inner.zip", "bundle.jar", "data.tar.gz", "garbage.7z"), harness.store.paths());
            assertEquals(inner.length, harness.store.sizeOf("inner.zip"));
            assertEquals(Set.of(), skipped());
            assertEquals(4, filesUnder(result.root()).size());
        }
    }

    @Test
    void givenOnlyDirectoryEntries_whenIngested_thenTheInputIsEmpty() throws IOException {
        ZipBytes archive = zip(
                Spec.directory("a/"),
                Spec.stored("b\\", new byte[0]),
                Spec.stored("c", new byte[0]).unixMode(0040755),
                Spec.stored("d", new byte[0]).madeBy(0x0014).attributes(0x10));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of(), harness.store.paths());
            assertEquals(List.of(CoreModule.INPUT_EMPTY), harness.store.codes());
            assertEquals("medium", harness.store.finding(CoreModule.INPUT_EMPTY).severity());
            assertEquals(0, result.skippedEntries());
        }
    }

    @Test
    void givenAnArchiveWithNoEntries_whenIngested_thenTheInputIsEmpty() throws IOException {
        try (IngestResult result = ingest(new ZipBytes())) {
            assertEquals(List.of(CoreModule.INPUT_EMPTY), harness.store.codes());
            assertFalse(result.incomplete());
        }
    }

    // ---- per-entry limits ----------------------------------------------------------------------

    @Test
    void givenAPathAtTheLimit_whenIngested_thenItIsKeptAndOneCodePointMoreIsSkipped() throws IOException {
        String atLimit = "d/" + "x".repeat(18);
        String over = "d/" + "x".repeat(19);
        String emoji = "😀".repeat(10) + ".txt";
        IngestLimits limits = IngestHarness.limits().withMaxPathLength(20);

        try (IngestResult result = ingest(zip(file(atLimit), file(over), file(emoji)), limits)) {
            assertEquals(List.of(atLimit, emoji), harness.store.paths(), "the limit counts code points, not UTF-16 units");
            assertEquals(Set.of("path_too_long:" + over), skipped());
        }
    }

    @Test
    void givenADepthAtTheLimit_whenIngested_thenItIsKeptAndOneLevelMoreIsSkipped() throws IOException {
        IngestLimits limits = IngestHarness.limits().withMaxDepth(2);

        try (IngestResult result = ingest(zip(file("a/b/c.txt"), file("a/b/c/d.txt"), file("top.txt")), limits)) {
            assertEquals(List.of("a/b/c.txt", "top.txt"), harness.store.paths());
            assertEquals(Set.of("too_deep:a/b/c/d.txt"), skipped());
        }
    }

    @Test
    void givenAnEntryLargerThanTheFileLimit_whenIngested_thenItIsTooLargeBeforeAnythingIsRead() throws IOException {
        IngestLimits limits = IngestHarness.limits().withMaxFileBytes(100);
        ZipBytes archive = zip(Spec.stored("big.bin", new byte[200]), Spec.stored("edge.bin", new byte[100]));

        try (IngestResult result = ingest(archive, limits)) {
            assertEquals(List.of("edge.bin"), harness.store.paths());
            assertEquals(Set.of("too_large:big.bin"), skipped());
            assertEquals(100, result.bytesWritten());
        }
    }

    @Test
    void givenAHeaderThatUnderstatesTheSize_whenTheBytesPassTheFileLimit_thenTheEntryIsTooLargeAndTheBytesWrittenCount() throws IOException {
        IngestLimits limits = IngestHarness.limits().withMaxFileBytes(100 * 1024);
        byte[] zeros = new byte[200 * 1024];
        ZipBytes archive = zip(Spec.deflated("liar.bin", zeros).size(100 * 1024), file("after.txt"));

        try (IngestResult result = ingest(archive, limits)) {
            assertEquals(List.of("after.txt"), harness.store.paths());
            assertEquals(Set.of("too_large:liar.bin"), skipped());
            assertEquals(65536 + ("content of after.txt").length(), result.bytesWritten(), "the first chunk reached the disk");
            assertFalse(Files.exists(result.root().resolve("liar.bin")), "the partial file is deleted");
        }
    }

    @Test
    void givenAHighlyCompressedEntry_whenItPassesTheThreshold_thenItIsARatioBomb() throws IOException {
        byte[] zeros = new byte[4 * 1024 * 1024];
        ZipBytes archive = zip(Spec.deflated("bomb.bin", zeros), file("after.txt"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("after.txt"), harness.store.paths());
            assertEquals(Set.of("ratio_exceeded:bomb.bin"), skipped());
            assertEquals("high", severityOf("ratio_exceeded"));
            assertFalse(Files.exists(result.root().resolve("bomb.bin")));
            assertTrue(result.bytesWritten() < 2 * 1024 * 1024, "stopped soon after the threshold, not after 4 MiB");
        }
    }

    @Test
    void givenAHighRatioUnderTheThreshold_whenIngested_thenItIsKept() throws IOException {
        byte[] zeros = new byte[100 * 1024];

        try (IngestResult result = ingest(zip(Spec.deflated("zeros.bin", zeros)))) {
            assertEquals(List.of("zeros.bin"), harness.store.paths());
            assertEquals(Set.of(), skipped());
        }
    }

    @Test
    void givenARatioLimitAboveTheRatio_whenTheEntryPassesTheThreshold_thenItIsKept() throws IOException {
        IngestLimits limits = IngestHarness.limits().withMaxCompressionRatio(100_000);

        try (IngestResult result = ingest(zip(Spec.deflated("zeros.bin", new byte[3 * 1024 * 1024])), limits)) {
            assertEquals(List.of("zeros.bin"), harness.store.paths());
        }
    }

    @Test
    void regression_b17_givenAnEntryOfSpacesJustOver8MiBDeflatedAboutOneThousandToOne_whenIngestedWithTheDefaults_thenItIsKept() throws IOException {
        byte[] spaces = new byte[8 * 1024 * 1024 + 1];
        java.util.Arrays.fill(spaces, (byte) ' ');
        IngestLimits limits = IngestLimits.DEFAULTS.withMinFreeBytes(0);

        try (IngestResult result = ingest(zip(Spec.deflated("x.perf-capture.json", spaces)), limits)) {
            assertEquals(Set.of(), skipped());
            assertEquals(List.of("x.perf-capture.json"), harness.store.paths());
        }
    }

    @Test
    void regression_b17_givenHighlyCompressedEntriesOfEveryTailLength_whenIngested_thenAllAreKept() throws IOException {
        IngestLimits limits = IngestLimits.DEFAULTS.withMinFreeBytes(0);
        for (int size : new int[] {8 * 1024 * 1024, 8 * 1024 * 1024 - 1, 9 * 1024 * 1024, 65_536, 65_537, 131_072}) {
            byte[] spaces = new byte[size];
            java.util.Arrays.fill(spaces, (byte) ' ');
            try (IngestResult result = ingest(zip(Spec.deflated("m" + size + ".json", spaces)), limits)) {
                assertEquals(Set.of(), skipped(), "size " + size);
                assertEquals(size, harness.store.sizeOf("m" + size + ".json"), "size " + size);
            }
        }
    }

    // ---- lying headers -------------------------------------------------------------------------

    @Test
    void givenHeadersThatLie_whenIngested_thenTheEntryIsUnreadableAndTheOthersAreRead() throws IOException {
        byte[] content = "five hundred bytes, give or take".repeat(16).getBytes(StandardCharsets.UTF_8);
        Spec truncated = Spec.deflated("truncated.bin", content);
        int half = truncated.data.length / 2;
        truncated.data(Arrays.copyOf(truncated.data, half)).compressedSize(half);
        ZipBytes archive = zip(
                Spec.deflated("understated.bin", content).size(10),
                Spec.deflated("overstated.bin", content).size(content.length + 1000),
                Spec.deflated("wrong-crc.bin", content).crc(1),
                Spec.stored("stored-sizes.bin", content).size(5),
                Spec.stored("stored-crc.bin", content).crc(7),
                truncated,
                Spec.deflated("garbage.bin", content).data(new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF}).compressedSize(4),
                Spec.stored("empty-crc.bin", new byte[0]).crc(5),
                file("good.txt"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("good.txt"), harness.store.paths());
            assertEquals(
                    new TreeSet<>(List.of(
                            "unreadable:understated.bin",
                            "unreadable:overstated.bin",
                            "unreadable:wrong-crc.bin",
                            "unreadable:stored-sizes.bin",
                            "unreadable:stored-crc.bin",
                            "unreadable:truncated.bin",
                            "unreadable:garbage.bin",
                            "unreadable:empty-crc.bin")),
                    skipped());
            assertEquals("medium", severityOf("unreadable"));
            assertEquals(List.of(result.root().resolve("good.txt")), filesUnder(result.root()), "no partial file stays");
        }
    }

    @Test
    void givenEntriesWhoseDataOverlap_whenIngested_thenTheyAreUnreadable() throws IOException {
        Spec first = Spec.text("first.txt", "the first entry");
        Spec shared = Spec.text("shared.txt", "points at the first entry").centralOffset(0);
        Spec runsInto = Spec.text("runs-into.txt", "claims too many bytes");
        runsInto.compressedSize(runsInto.compressed + 200);

        try (IngestResult result = ingest(zip(first, shared, runsInto, file("after.txt"), file("last.txt")))) {
            assertEquals(List.of("after.txt", "last.txt"), harness.store.paths());
            assertEquals(
                    new TreeSet<>(List.of("unreadable:first.txt", "unreadable:shared.txt", "unreadable:runs-into.txt")),
                    skipped());
        }
    }

    @Test
    void givenLocalHeadersThatPointNowhere_whenIngested_thenOnlyThoseEntriesAreUnreadable() throws IOException {
        ZipBytes archive = zip(
                file("one.txt").centralOffset(3),
                file("two.txt").centralOffset(900_000_000L),
                file("three.txt").compressedSize(900_000_000L),
                file("four.txt"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("four.txt"), harness.store.paths());
            assertEquals(
                    new TreeSet<>(List.of("unreadable:one.txt", "unreadable:two.txt", "unreadable:three.txt")),
                    skipped());
        }
    }

    // ---- names the file system refuses ---------------------------------------------------------

    @Test
    void givenANameTheFileSystemRefuses_whenIngested_thenTheEntryIsUnreadable() throws IOException {
        String component = "y".repeat(300);
        ZipBytes archive = zip(file(component + ".txt"), file(component + "/inner.txt"), file("ok.txt"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("ok.txt"), harness.store.paths());
            assertEquals(
                    new TreeSet<>(List.of("unreadable:" + component + ".txt", "unreadable:" + component + "/inner.txt")),
                    skipped());
        }
    }

    @Test
    void givenAFileAndAFolderWithTheSameName_whenIngested_thenTheSecondEntryIsUnreadable() throws IOException {
        ZipBytes archive = zip(file("a"), file("a/b.txt"), file("c/d.txt"), file("c"));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("a", "c/d.txt"), harness.store.paths());
            assertEquals(new TreeSet<>(List.of("unreadable:a/b.txt", "unreadable:c")), skipped());
        }
    }

    // ---- aggregate limits ----------------------------------------------------------------------

    @Test
    void givenTheByteLimitIsReached_whenIngesting_thenTheIngestionStopsWithTheFindingAndAnIncompleteInput() throws IOException {
        IngestLimits limits = IngestHarness.limits().withMaxTotalBytes(1000);
        ZipBytes archive = zip(
                Spec.stored("a.bin", new byte[600]), Spec.stored("b.bin", new byte[600]), Spec.stored("c.bin", new byte[10]));

        try (IngestResult result = ingest(archive, limits)) {
            assertEquals(List.of("a.bin"), harness.store.paths());
            assertTrue(result.incomplete());
            assertEquals(List.of(CoreModule.BYTES_LIMIT_EXCEEDED), harness.store.codes());
            NewFinding finding = harness.store.finding(CoreModule.BYTES_LIMIT_EXCEEDED);
            assertEquals("high", finding.severity());
            assertEquals("{\"maxBytes\":1000}", finding.paramsJson());
            assertEquals(600, result.bytesWritten());
            assertFalse(Files.exists(result.root().resolve("b.bin")), "the entry being written is deleted");
        }
    }

    @Test
    void givenExactlyTheByteLimit_whenIngested_thenEverythingIsKept() throws IOException {
        IngestLimits limits = IngestHarness.limits().withMaxTotalBytes(1000);

        try (IngestResult result = ingest(zip(Spec.stored("a.bin", new byte[500]), Spec.stored("b.bin", new byte[500])), limits)) {
            assertEquals(List.of("a.bin", "b.bin"), harness.store.paths());
            assertFalse(result.incomplete());
        }
    }

    @Test
    void givenBytesWrittenForASkippedEntry_whenCounted_thenTheyCountTowardTheTotal() throws IOException {
        IngestLimits limits = IngestHarness.limits().withMaxTotalBytes(70_000).withMaxFileBytes(100 * 1024);
        ZipBytes archive = zip(
                Spec.deflated("liar.bin", new byte[200 * 1024]).size(100 * 1024), Spec.stored("b.bin", new byte[10_000]));

        try (IngestResult result = ingest(archive, limits)) {
            assertEquals(Set.of("too_large:liar.bin"), skipped());
            assertTrue(result.incomplete(), "65536 bytes of the skipped entry plus 10000 are over the 70000 limit");
            assertEquals(65536, result.bytesWritten());
            assertEquals(List.of(), harness.store.paths());
            assertTrue(harness.store.codes().contains(CoreModule.BYTES_LIMIT_EXCEEDED));
            assertFalse(harness.store.codes().contains(CoreModule.INPUT_EMPTY), "an aggregate limit explains the empty inventory");
        }
    }

    @Test
    void givenTheEntryLimitIsReached_whenIngesting_thenTheIngestionStopsWithTheFindingOnce() throws IOException {
        IngestLimits limits = IngestHarness.limits().withMaxFiles(3);
        ZipBytes archive = zip(
                Spec.directory("dir/"),
                file("a.txt"),
                file("b.txt").unixMode(0120777),
                file("c.txt"),
                file("d.txt"),
                file("e.txt"));

        try (IngestResult result = ingest(archive, limits)) {
            assertEquals(List.of("a.txt", "c.txt"), harness.store.paths());
            assertTrue(result.incomplete());
            assertTrue(harness.store.codes().contains(CoreModule.ENTRY_SKIPPED));
            assertEquals("{\"maxFiles\":3}", harness.store.finding(CoreModule.FILES_LIMIT_EXCEEDED).paramsJson());
            assertEquals(1, harness.store.codes().stream().filter(CoreModule.FILES_LIMIT_EXCEEDED::equals).count());
            assertEquals(3, result.artifacts() + result.skippedEntries());
        }
    }

    @Test
    void givenDirectoriesOnly_whenTheEntryLimitIsOne_thenTheyDoNotCount() throws IOException {
        IngestLimits limits = IngestHarness.limits().withMaxFiles(1);

        try (IngestResult result = ingest(zip(Spec.directory("a/"), Spec.directory("b/"), file("a/x.txt")), limits)) {
            assertEquals(List.of("a/x.txt"), harness.store.paths());
            assertFalse(result.incomplete());
        }
    }

    @Test
    void givenMoreSkippedEntriesThanTheCap_whenIngested_thenOnlyTheCapIsStoredWithATruncationFinding() throws IOException {
        Spec[] specs = new Spec[1200];
        for (int i = 0; i < specs.length; i++) {
            specs[i] = Spec.stored(String.format("e%04d.bin", i), new byte[0]).encrypted();
        }

        try (IngestResult result = ingest(zip(specs))) {
            assertEquals(1200, result.skippedEntries());
            assertEquals(1000, harness.store.codes().stream().filter(CoreModule.ENTRY_SKIPPED::equals).count());
            NewFinding truncated = harness.store.finding(CoreModule.FINDINGS_TRUNCATED);
            assertEquals("low", truncated.severity());
            assertEquals("{\"dropped\":200,\"findingCode\":\"core.entry_skipped\",\"keptPerCode\":1000}", truncated.paramsJson());
            assertNotNull(truncated);
            assertEquals(List.of(), harness.store.paths());
            assertTrue(harness.store.codes().contains(CoreModule.INPUT_EMPTY), "no readable file and no aggregate limit");
        }
    }

    // ---- zip64 ---------------------------------------------------------------------------------

    @Test
    void givenZip64Records_whenIngested_thenSizesAndOffsetsComeFromTheExtraField() throws IOException {
        ZipBytes archive = zip(file("a.txt").zip64(), file("b.txt").zip64(), Spec.stored("c.bin", new byte[300]).zip64()).zip64End();

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("a.txt", "b.txt", "c.bin"), harness.store.paths());
            assertEquals(300, harness.store.sizeOf("c.bin"));
        }
    }

    @Test
    void givenAnArchiveWithAComment_whenIngested_thenTheEndRecordIsFound() throws IOException {
        ZipBytes archive = zip(file("a.txt")).comment("a comment with PK and 'PK\u0005\u0006' in it".getBytes(StandardCharsets.ISO_8859_1));

        try (IngestResult result = ingest(archive)) {
            assertEquals(List.of("a.txt"), harness.store.paths());
        }
    }

    // ---- names that already exist in the run folder --------------------------------------------

    /**
     * A file is created with {@code CREATE_NEW}: it fails when the name exists, whatever the name is, a regular file
     * of another entry or a link (which is not followed), so an extraction never writes over a file or through a link,
     * even one that appeared in the run folder after it was created.
     */
    @Test
    void givenARegularFileAndLinksPlantedInTheRunFolder_whenEntriesOfThoseNamesAreExtracted_thenTheyAreSkippedAndNothingIsWrittenThroughALink()
            throws IOException {
        Path outside = Files.writeString(tmp.resolve("outside.txt"), "precious");
        Path missing = tmp.resolve("does-not-exist.txt");
        harness.folders.afterCreate = root -> {
            try {
                Files.writeString(root.resolve("planted.txt"), "planted");
                Files.createSymbolicLink(root.resolve("link.txt"), outside);
                Files.createSymbolicLink(root.resolve("dangling.txt"), missing);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };

        try (IngestResult result = ingest(zip(file("planted.txt"), file("link.txt"), file("dangling.txt"), file("fine.txt")))) {
            assertEquals(List.of("fine.txt"), harness.store.paths());
            assertEquals(Set.of("unreadable:planted.txt", "unreadable:link.txt", "unreadable:dangling.txt"), skipped());
            assertEquals("planted", Files.readString(result.root().resolve("planted.txt")), "the file that was there is untouched");
        }

        assertEquals("precious", Files.readString(outside), "nothing was written through the link");
        assertFalse(Files.exists(missing, java.nio.file.LinkOption.NOFOLLOW_LINKS), "a dangling link was not made to create its target");
    }

    // ---- a local header that disagrees with the central record ---------------------------------

    private static int nthLocalHeader(byte[] bytes, int n) {
        int seen = 0;
        for (int i = 0; i + 4 <= bytes.length; i++) {
            if (bytes[i] == 0x50 && bytes[i + 1] == 0x4b && bytes[i + 2] == 3 && bytes[i + 3] == 4 && ++seen == n) {
                return i;
            }
        }
        throw new AssertionError("no local header number " + n);
    }

    private static void put16(byte[] bytes, int at, int value) {
        bytes[at] = (byte) value;
        bytes[at + 1] = (byte) (value >>> 8);
    }

    private static int get16(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) | ((bytes[at + 1] & 0xFF) << 8);
    }

    /**
     * The data of an entry starts after its local header, whose name and extra lengths are the local header's own and
     * may differ from the central record's. Where they disagree the data is not where the central record says: the
     * entry is read from the place the local header gives, which is either outside the entry area (refused) or other
     * bytes (their CRC-32 does not match), so the entry is {@code unreadable} and the rest of the archive is read.
     */
    @Test
    void givenLocalHeadersWhoseLengthsDisagreeWithTheCentralRecord_whenIngested_thenThoseEntriesAreUnreadableAndTheRestIsRead() throws IOException {
        byte[] content = "twenty-four bytes of data".getBytes(StandardCharsets.US_ASCII);
        byte[] bytes = zip(
                        Spec.stored("longer-name.bin", content),
                        Spec.stored("shorter-name.bin", content),
                        Spec.deflated("extra.txt", "some text that deflates into something short".getBytes(StandardCharsets.US_ASCII)),
                        Spec.stored("far-away.bin", content),
                        Spec.stored("intact.bin", content))
                .build();
        int first = nthLocalHeader(bytes, 1);
        int second = nthLocalHeader(bytes, 2);
        int third = nthLocalHeader(bytes, 3);
        int fourth = nthLocalHeader(bytes, 4);
        put16(bytes, first + 26, get16(bytes, first + 26) + 2);
        put16(bytes, second + 26, get16(bytes, second + 26) - 1);
        put16(bytes, third + 28, 5);
        put16(bytes, fourth + 26, 60_000);
        Path input = Files.write(tmp.resolve("disagree.zip"), bytes);

        try (IngestResult result = harness.ingestZip(input, IngestHarness.limits())) {
            assertEquals(List.of("intact.bin"), harness.store.paths());
            assertEquals(
                    Set.of(
                            "unreadable:longer-name.bin",
                            "unreadable:shorter-name.bin",
                            "unreadable:extra.txt",
                            "unreadable:far-away.bin"),
                    skipped());
            assertFalse(result.incomplete());
            assertEquals(1, filesUnder(result.root()).size(), "no file of an unreadable entry is left");
        }
    }
}
