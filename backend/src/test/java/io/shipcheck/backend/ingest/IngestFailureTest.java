package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.ingest.IngestFailure.Cause;
import io.shipcheck.backend.ingest.ZipBytes.Spec;
import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.support.LogCapture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Every way an ingestion fails to reach its end, and what each leaves behind: the cause that the pipeline records
 * as {@code core.run_failed}, no folder of the run, the findings found until then, and nothing about the input in
 * the log.
 */
@Tag("unit")
class IngestFailureTest {

    @TempDir
    Path tmp;

    IngestHarness harness;

    @BeforeEach
    void setUp() {
        harness = new IngestHarness(tmp);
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

    private Path write(byte[] bytes) throws IOException {
        Path file = tmp.resolve("input.zip");
        Files.write(file, bytes);
        return file;
    }

    private Cause zipFails(Path input) {
        return assertThrows(IngestFailure.class, () -> harness.ingestZip(input, IngestHarness.limits())).reason();
    }

    private Cause zipFails(byte[] bytes) throws IOException {
        return zipFails(write(bytes));
    }

    private void assertNothingLeft() {
        assertFalse(Files.exists(harness.folders.folderOf(IngestHarness.RUN)), "the folder of the run is deleted");
    }

    // ---- the input is not what the request said ------------------------------------------------

    @Test
    void givenInputsThatAreMissingOrOfAnotherKind_whenIngested_thenTheCauseIsInputUnavailable() throws IOException {
        Path folder = Files.createDirectory(tmp.resolve("folder"));
        Path regular = Files.writeString(tmp.resolve("regular.txt"), "text");

        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(tmp.resolve("missing.zip")));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(folder));
        assertEquals(
                Cause.INPUT_UNAVAILABLE,
                assertThrows(IngestFailure.class, () -> harness.ingestFolder(tmp.resolve("missing"), IngestHarness.limits())).reason());
        assertEquals(
                Cause.INPUT_UNAVAILABLE,
                assertThrows(IngestFailure.class, () -> harness.ingestFolder(regular, IngestHarness.limits())).reason());
        assertNothingLeft();
    }

    @Test
    void givenFilesThatAreNotZipArchives_whenIngested_thenTheCauseIsInputUnavailable() throws IOException {
        byte[] noise = new byte[100_000];
        new Random(7).nextBytes(noise);

        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(new byte[0]));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails("PK".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(noise));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(new byte[70_000]));
        assertNothingLeft();
    }

    @Test
    void givenACorruptOrTruncatedCentralDirectory_whenIngested_thenTheCauseIsInputUnavailableAndNothingHangs() throws IOException {
        ZipBytes two = zip(file("a.txt"), file("b.txt"));
        byte[] whole = two.build();
        byte[] withoutEnd = Arrays.copyOf(whole, whole.length - 30);
        byte[] trailing = Arrays.copyOf(whole, whole.length + 1);
        byte[] wrongSignature = whole.clone();
        int directory = (int) le32(whole, whole.length - 22 + 16);
        wrongSignature[directory] = 0;

        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(withoutEnd));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(trailing));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(wrongSignature));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(zip(file("a.txt"), file("b.txt")).cutDirectory(20).build()));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(zip(file("a.txt"), file("b.txt")).claim(1).build()));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(zip(file("a.txt"), file("b.txt")).claim(3).build()));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(zip(file("a.txt")).claim(60_000).build()));
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(zip(file("a.txt")).claim(0xFFFF).build()), "zip64 marker without a locator");
        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(zip(file("a.txt")).zip64End().claim(2_000_000).build()));
        assertNothingLeft();
    }

    @Test
    void givenAnEndRecordInsideTheComment_whenIngested_thenTheRealEndRecordIsTheOneThatEndsTheFile() throws IOException {
        byte[] fake = zip().build();
        byte[] comment = Arrays.copyOf(fake, fake.length + 4);
        System.arraycopy("tail".getBytes(StandardCharsets.US_ASCII), 0, comment, fake.length, 4);
        ZipBytes archive = zip(file("real.txt")).comment(comment);

        try (IngestResult result = harness.ingestZip(write(archive.build()), IngestHarness.limits())) {
            assertEquals(List.of("real.txt"), harness.store.paths());
        }
    }

    // ---- stopping ------------------------------------------------------------------------------

    @Test
    void givenARunCancelledBeforeItStarts_whenIngested_thenTheCauseIsInterrupted() throws IOException {
        harness.cancelled.set(true);

        assertEquals(Cause.INTERRUPTED, zipFails(zip(file("a.txt")).build()));
        assertEquals(
                Cause.INTERRUPTED,
                assertThrows(IngestFailure.class, () -> harness.ingestFolder(tmp, IngestHarness.limits())).reason());
        assertNothingLeft();
    }

    @Test
    void givenAnInterruptedThread_whenIngested_thenTheCauseIsInterruptedAndTheFlagStays() throws IOException {
        Path input = write(zip(file("a.txt")).build());
        Thread.currentThread().interrupt();
        try {
            assertEquals(Cause.INTERRUPTED, zipFails(input));
            assertTrue(Thread.currentThread().isInterrupted(), "the ingestion does not swallow the interrupt");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void givenACancellationDuringALargeCopy_whenIngesting_thenTheCopyStopsAndTheFolderIsDeleted() throws IOException {
        Path input = write(zip(Spec.stored("big.bin", new byte[4 * 1024 * 1024])).build());
        AtomicInteger calls = new AtomicInteger();
        Cancellation cancelAfter = () -> calls.incrementAndGet() > 20;
        IngestLimits limits = IngestHarness.limits();

        IngestFailure failure = assertThrows(
                IngestFailure.class,
                () -> harness.service().ingest(IngestHarness.RUN, InputKind.ZIP, input, limits, cancelAfter, harness.deadline(limits)));

        assertEquals(Cause.INTERRUPTED, failure.reason());
        assertTrue(calls.get() < 100, "it stopped within a few chunks, not after 64 of them: " + calls.get());
        assertNothingLeft();
        assertEquals(List.of(), harness.store.paths());
    }

    @Test
    void givenACancellationDuringTheInflationOfALargeEntry_whenIngesting_thenTheLoopStopsAndTheFolderIsDeleted() throws IOException {
        // 16 MiB of zeros are 16 KiB deflated: the loop inflates 64 KiB a round, 256 rounds if nobody stops it
        Path input = write(zip(Spec.deflated("big.bin", new byte[16 * 1024 * 1024])).build());
        AtomicInteger calls = new AtomicInteger();
        Cancellation cancelAfter = () -> calls.incrementAndGet() > 20;
        IngestLimits limits = IngestHarness.limits().withRatioThresholdBytes(1L << 40);

        IngestFailure failure = assertThrows(
                IngestFailure.class,
                () -> harness.service().ingest(IngestHarness.RUN, InputKind.ZIP, input, limits, cancelAfter, harness.deadline(limits)));

        assertEquals(Cause.INTERRUPTED, failure.reason());
        assertTrue(calls.get() < 60, "it stopped within a few rounds of the inflater, not after 256 of them: " + calls.get());
        assertTrue(calls.get() > 20, "the cancellation was asked inside the loop: " + calls.get());
        assertNothingLeft();
        assertEquals(List.of(), harness.store.paths());
    }

    @Test
    void givenTheTimeBudgetEndsMidway_whenIngesting_thenTheCauseIsTimeoutAndWhatWasFoundIsKept() throws IOException {
        Path input = write(zip(
                        file("a.txt").encrypted(),
                        file("b.txt").encrypted(),
                        file("c.txt"),
                        file("d.txt"),
                        file("e.txt"))
                .build());
        IngestLimits limits = IngestHarness.limits().withTimeout(Duration.ofMinutes(30));
        AtomicInteger calls = new AtomicInteger();
        Cancellation clockJumps = () -> {
            if (calls.incrementAndGet() == 9) {
                harness.clock.advance(Duration.ofMinutes(31));
            }
            return false;
        };

        IngestFailure failure = assertThrows(
                IngestFailure.class,
                () -> harness.service().ingest(IngestHarness.RUN, InputKind.ZIP, input, limits, clockJumps, harness.deadline(limits)));

        assertEquals(Cause.TIMEOUT, failure.reason());
        assertNothingLeft();
        assertEquals(
                Set.of("encrypted:a.txt", "encrypted:b.txt"),
                new TreeSet<>(harness.store.skipped()),
                "the findings of the entries read before the time ran out are stored");
        assertTrue(harness.store.paths().size() < 3);
    }

    @Test
    void givenADeadlineThatHasPassed_whenIngested_thenTheCauseIsTimeoutBeforeAnythingIsRead() throws IOException {
        Path input = write(zip(file("a.txt")).build());
        IngestLimits limits = IngestHarness.limits();

        IngestFailure failure = assertThrows(
                IngestFailure.class,
                () -> harness.service()
                        .ingest(IngestHarness.RUN, InputKind.ZIP, input, limits, () -> false, harness.clock.instant()));

        assertEquals(Cause.TIMEOUT, failure.reason());
    }

    // ---- disk ----------------------------------------------------------------------------------

    @Test
    void givenLessFreeSpaceThanTheDeclaredSizesPlusTheReserve_whenIngested_thenNothingIsExtractedAndTheCauseIsNoSpace() throws IOException {
        Path input = write(zip(Spec.stored("a.bin", new byte[1000]), Spec.stored("b.bin", new byte[1000])).build());
        harness.folders.usable = 1999;

        assertEquals(Cause.NO_SPACE, zipFails(input));

        assertNothingLeft();
        assertEquals(List.of(), harness.store.paths());
    }

    @Test
    void givenJustEnoughFreeSpace_whenIngested_thenTheExtractionRuns() throws IOException {
        Path input = write(zip(Spec.stored("a.bin", new byte[1000]), Spec.stored("b.bin", new byte[1000])).build());
        harness.folders.usable = 2000 + 500;
        IngestLimits limits = IngestHarness.limits().withMinFreeBytes(500);

        try (IngestResult result = harness.ingestZip(input, limits)) {
            assertEquals(2, result.artifacts());
        }
    }

    @Test
    void givenDeclaredSizesOfEntriesThatWillNotBeExtracted_whenTheSpaceIsChecked_thenTheyDoNotCount() throws IOException {
        Path input = write(zip(
                        file("ok.txt"),
                        Spec.stored("secret.bin", new byte[5000]).encrypted(),
                        Spec.stored("../escape.bin", new byte[5000]),
                        Spec.stored("link", new byte[5000]).unixMode(0120777))
                .build());
        harness.folders.usable = 100;

        try (IngestResult result = harness.ingestZip(input, IngestHarness.limits())) {
            assertEquals(List.of("ok.txt"), harness.store.paths());
        }
    }

    @Test
    void givenDeclaredSizesLargerThanTheByteLimit_whenTheSpaceIsChecked_thenTheLimitIsWhatIsNeeded() throws IOException {
        Path input = write(zip(Spec.stored("a.bin", new byte[4000]), Spec.stored("b.bin", new byte[4000])).build());
        IngestLimits limits = IngestHarness.limits().withMaxTotalBytes(1000).withMinFreeBytes(100);

        harness.folders.usable = 1099;
        assertEquals(Cause.NO_SPACE, assertThrows(IngestFailure.class, () -> harness.ingestZip(input, limits)).reason());

        harness.folders.usable = 1100;
        try (IngestResult result = harness.ingestZip(input, limits)) {
            assertTrue(result.incomplete());
        }
    }

    /**
     * The text of an exception is the system's, in its language, and it carries the name of the entry, which the
     * archive chooses: an entry named {@code disk full} must not end the run as {@code no_space}.
     */
    @Test
    @Tag("regression")
    void regression_anEntryNamedDiskFullIsOneSkippedEntryNotNoSpace() throws IOException {
        Path first = write(zip(file("disk full"), file("disk full/x.txt"), file("after.txt")).build());

        try (IngestResult result = harness.ingestZip(first, IngestHarness.limits())) {
            assertEquals(List.of("disk full", "after.txt"), harness.store.paths());
            assertEquals(List.of("unreadable:disk full/x.txt"), harness.store.skipped());
            assertEquals(1, result.skippedEntries());
        }
    }

    @Test
    @Tag("regression")
    void regression_aFolderNamedDiskFullAndThenAFileOfThatNameIsOneSkippedEntryNotNoSpace() throws IOException {
        Path input = write(zip(file("disk full/x.txt"), file("disk full"), file("after.txt")).build());

        try (IngestResult result = harness.ingestZip(input, IngestHarness.limits())) {
            assertEquals(List.of("disk full/x.txt", "after.txt"), harness.store.paths());
            assertEquals(List.of("unreadable:disk full"), harness.store.skipped());
        }
    }

    @Test
    @Tag("regression")
    void regression_theWordsOfAFullDiskInAnEntryNameNeverDecideTheCause() throws IOException {
        for (String name : List.of("No space left on device", "Disk quota exceeded", "There is not enough space", "Não há espaço")) {
            harness = new IngestHarness(tmp.resolve(Integer.toHexString(name.hashCode())));
            Path input = write(zip(file(name), file(name + "/x.txt")).build());

            try (IngestResult result = harness.ingestZip(input, IngestHarness.limits())) {
                assertEquals(List.of(name), harness.store.paths(), name);
                assertEquals(List.of("unreadable:" + name + "/x.txt"), harness.store.skipped(), name);
            }
        }
    }

    @Test
    void givenTheFileStoreHasNoRoomLeftWhenAWriteFails_whenIngested_thenTheCauseIsNoSpaceWhateverTheMessageSays() throws IOException {
        for (String message : List.of("whatever the system says", "Não há espaço disponível no dispositivo", "")) {
            harness = new IngestHarness(tmp.resolve("m" + message.length()));
            harness.folders.writeFailsWith = message;
            harness.folders.usableAfterWriteFails = 0;
            Path input = write(zip(file("a.txt"), file("b.txt")).build());

            assertEquals(Cause.NO_SPACE, zipFails(input), "message: " + message);

            assertNothingLeft();
        }
    }

    @Test
    void givenTheFileStoreHasRoomWhenAWriteFails_whenIngested_thenItIsTheEntryThatFailsNotTheDisk() throws IOException {
        harness.folders.writeFailsWith = "No space left on device";
        harness.folders.usableAfterWriteFails = 10_000_000;
        Path input = write(zip(file("a.txt"), file("b.txt")).build());

        try (IngestResult result = harness.ingestZip(input, IngestHarness.limits())) {
            assertEquals(List.of(), harness.store.paths());
            assertEquals(List.of("unreadable:a.txt", "unreadable:b.txt"), harness.store.skipped());
        }
    }

    @Test
    void givenLessThanTheBytesOfTheFailedWriteLeft_whenIngested_thenTheCauseIsNoSpaceEvenWithBytesToSpare() throws IOException {
        // a few KiB are left, more than one block, but the write that failed carried a chunk of 64 KiB
        harness.folders.writeFailsWith = "x";
        harness.folders.usableAfterWriteFails = ZipExtractor.MIN_NEEDED + 1;
        Path input = write(zip(Spec.stored("big.bin", new byte[70_000])).build());

        assertEquals(Cause.NO_SPACE, zipFails(input));
    }

    @Test
    void givenTheFileStoreHasNoRoomWhenAFileCannotBeCreated_whenIngested_thenTheCauseIsNoSpace() throws IOException {
        harness.folders.createFileFailsWith = "whatever";
        harness.folders.usableAfterWriteFails = 0;

        assertEquals(Cause.NO_SPACE, zipFails(write(zip(file("a.txt")).build())));
        assertNothingLeft();
    }

    @Test
    void givenTheFileStoreHasRoomWhenAFileCannotBeCreated_whenIngested_thenTheEntryIsSkipped() throws IOException {
        harness.folders.createFileFailsWith = "No space left on device";
        harness.folders.usableAfterWriteFails = Long.MAX_VALUE;

        try (IngestResult result = harness.ingestZip(write(zip(file("a.txt")).build()), IngestHarness.limits())) {
            assertEquals(List.of("unreadable:a.txt"), harness.store.skipped());
        }
    }

    @Test
    void givenTheFileStoreCannotBeAskedAfterAFailedWrite_whenIngested_thenItIsTheEntryThatFailsNotTheDisk() throws IOException {
        harness.folders.writeFailsWith = "No space left on device";
        // the first reading (the check before anything is written) works; the one after the failed write cannot be made
        harness.folders.usableFailsFromCall = 2;
        Path input = write(zip(file("a.txt")).build());

        try (IngestResult result = harness.ingestZip(input, IngestHarness.limits())) {
            assertEquals(List.of("unreadable:a.txt"), harness.store.skipped());
        }
    }

    @Test
    void givenTheFileStoreCannotBeAskedBeforeTheExtraction_whenIngested_thenTheCauseIsInternal() throws IOException {
        harness.folders.usableFails = true;

        assertEquals(Cause.INTERNAL, zipFails(write(zip(file("a.txt")).build())));
        assertNothingLeft();
    }

    @Test
    void givenTheRunFolderCannotBeCreatedAndTheFileStoreIsFull_whenIngested_thenTheCauseIsNoSpace() throws IOException {
        harness.folders.makeDirectoryFailsWith = "whatever";
        harness.folders.usable = 100;

        assertEquals(Cause.NO_SPACE, zipFails(write(zip(file("a.txt")).build())));
    }

    @Test
    void givenTheRunFolderCannotBeCreatedAndTheFileStoreHasRoom_whenIngested_thenTheCauseIsInternal() throws IOException {
        harness.folders.makeDirectoryFailsWith = "No space left on device";

        assertEquals(Cause.INTERNAL, zipFails(write(zip(file("a.txt")).build())));
    }

    // ---- everything else -----------------------------------------------------------------------

    @Test
    void givenAStoreThatFails_whenIngested_thenTheCauseIsInternalAndTheFolderIsDeleted() throws IOException {
        harness.store.failArtifacts = new IllegalStateException("the database is gone: /secret/path");
        Path input = write(zip(file("a.txt"), file("b.txt"), file("c.txt"), file("d.txt")).build());

        assertEquals(Cause.INTERNAL, zipFails(input));

        assertNothingLeft();
    }

    @Test
    void givenAStoreThatFailsOnFindings_whenIngested_thenTheCauseIsInternal() throws IOException {
        harness.store.failFindings = new IllegalStateException("no");
        Path input = write(zip(file("a.txt")).build());

        assertEquals(Cause.INTERNAL, zipFails(input));
        assertNothingLeft();
    }

    /**
     * An Error of the JVM (out of memory, a stack overflow, a failed assertion) is not a {@code RuntimeException}: it
     * used to leave the run folder on the disk and drop the findings. It is the same Error that comes out, after the
     * clean-up.
     */
    @Test
    @Tag("regression")
    void regression_anErrorOfTheJvmStillDeletesTheFolderKeepsTheFindingsAndGoesOn() throws IOException {
        for (Supplier<Error> error : List.<Supplier<Error>>of(
                () -> new OutOfMemoryError("the heap"),
                () -> new StackOverflowError(),
                () -> new AssertionError("an assertion"))) {
            harness = new IngestHarness(tmp.resolve("e" + error.get().getClass().getSimpleName()));
            harness.store.errorOnArtifacts = error;
            Path input = write(zip(file("../escape.txt"), file("a.txt"), file("b.txt"), file("c.txt"), file("d.txt")).build());

            Error thrown = assertThrows(Error.class, () -> harness.ingestZip(input, IngestHarness.limits()));

            assertEquals(error.get().getClass(), thrown.getClass());
            assertNothingLeft();
            // a name that climbs out of the root is hidden: the finding has no path
            assertEquals(List.of("path_traversal:null"), harness.store.skipped(), "the finding found so far is kept");
        }
    }

    @Test
    @Tag("regression")
    void regression_anErrorOfTheJvmDuringAFolderWalkIsRethrownAfterTheFindingsAreKept() throws IOException {
        Path folder = Files.createDirectories(tmp.resolve("folder"));
        for (String name : List.of("a.txt", "b.txt", "c.txt", "d.txt")) {
            Files.writeString(folder.resolve(name), "x");
        }
        Files.createSymbolicLink(folder.resolve("0link"), folder.resolve("a.txt"));
        harness.store.errorOnArtifacts = () -> new OutOfMemoryError("the heap");

        assertThrows(OutOfMemoryError.class, () -> harness.ingestFolder(folder, IngestHarness.limits()));

        assertEquals(List.of("symlink:0link"), harness.store.skipped());
    }

    @Test
    void givenAnErrorAndAnotherErrorWhileCleaningUp_whenIngested_thenTheFirstOneGoesOnWithTheSecondSuppressed() throws IOException {
        harness.store.errorOnArtifacts = () -> new OutOfMemoryError("the first");
        harness.store.errorOnFindings = () -> new AssertionError("the second");
        Path input = write(zip(file("a.txt"), file("b.txt"), file("c.txt"), file("d.txt")).build());

        OutOfMemoryError thrown = assertThrows(OutOfMemoryError.class, () -> harness.ingestZip(input, IngestHarness.limits()));

        assertEquals("the first", thrown.getMessage());
        assertEquals(1, thrown.getSuppressed().length);
        assertEquals("the second", thrown.getSuppressed()[0].getMessage());
        assertNothingLeft();
    }

    @Test
    void givenAnErrorThatTheCleanUpThrowsAgainAsTheSameObject_whenIngested_thenItIsNotSuppressedIntoItself() throws IOException {
        OutOfMemoryError same = new OutOfMemoryError("the one error");
        harness.store.errorOnArtifacts = () -> same;
        harness.store.errorOnFindings = () -> same;
        Path input = write(zip(file("a.txt"), file("b.txt"), file("c.txt"), file("d.txt")).build());

        OutOfMemoryError thrown = assertThrows(OutOfMemoryError.class, () -> harness.ingestZip(input, IngestHarness.limits()));

        assertSame(same, thrown);
        assertEquals(0, thrown.getSuppressed().length);
    }

    /**
     * The listing of a tree that dies midway is a {@code DirectoryIteratorException}, which is a RuntimeException:
     * deleting the folder of a failed run must not replace the failure that ended it, nor skip the findings.
     */
    @Test
    @Tag("regression")
    void regression_aDeleteThatFailsMidwayDoesNotReplaceTheFailureOfTheRunNorSkipTheFindings() throws IOException {
        harness.folders.removeFails = true;
        harness.store.failArtifacts = new IllegalStateException("the database is gone");
        Path input = write(zip(file("../escape.txt"), file("a.txt"), file("b.txt"), file("c.txt"), file("d.txt")).build());

        assertEquals(Cause.INTERNAL, zipFails(input));

        assertEquals(List.of("path_traversal:null"), harness.store.skipped(), "the findings were still stored");
    }

    @Test
    void givenADeleteThatFailsMidwayAfterAFailedRun_whenTheRunFailsOnTheInput_thenTheCauseIsTheInputsNotTheDeletes() throws IOException {
        harness.folders.removeFails = true;

        assertEquals(Cause.INPUT_UNAVAILABLE, zipFails(write("not a zip".getBytes(StandardCharsets.US_ASCII))));
    }

    @Test
    void givenAnEndRecordThatIsTheLast22BytesOfTheComment_whenIngested_thenItIsChosenAsJavaUtilZipChoosesIt() throws IOException {
        byte[] fake = zip().build();
        ZipBytes archive = zip(file("real.txt")).comment(fake);

        try (IngestResult result = harness.ingestZip(write(archive.build()), IngestHarness.limits())) {
            assertEquals(List.of(), harness.store.paths(), "the end record that ends the file with a consistent comment is the one read");
            assertEquals(0, result.artifacts());
            assertTrue(harness.store.codes().contains(CoreModule.INPUT_EMPTY));
        }
    }

    @Test
    void givenAWorkFolderThatOthersCanWrite_whenIngested_thenTheArchiveIsNotExtractedThere() throws IOException {
        Files.createDirectories(harness.work);
        Files.setPosixFilePermissions(harness.work, PosixFilePermissions.fromString("rwxrwxrwx"));

        assertEquals(Cause.INTERNAL, zipFails(zip(file("a.txt")).build()));

        assertEquals(List.of(), harness.store.paths());
    }

    @Test
    void givenAWorkFolderThatIsALink_whenIngested_thenTheArchiveIsNotExtractedThere() throws IOException {
        Path elsewhere = Files.createDirectory(tmp.resolve("elsewhere"));
        Files.createSymbolicLink(harness.work, elsewhere);

        assertEquals(Cause.INTERNAL, zipFails(zip(file("a.txt")).build()));

        try (var children = Files.list(elsewhere)) {
            assertEquals(0, children.count(), "nothing was written through the link");
        }
    }

    @Test
    void givenACauseOfTheRunFailure_whenWritten_thenItIsTheValueOfTheContract() {
        assertEquals(
                List.of("interrupted", "input_unavailable", "internal", "timeout", "no_space"),
                Arrays.stream(Cause.values()).map(Cause::wire).toList());
        assertEquals("The ingestion failed: timeout", new IngestFailure(Cause.TIMEOUT).getMessage());
    }

    // ---- the log -------------------------------------------------------------------------------

    @Test
    void givenSuccessAndFailure_whenIngested_thenTheLogNeverHoldsThePathOfTheInputOrAnEntryName() throws IOException {
        Logger logger = Logger.getLogger("io.shipcheck.backend.ingest");
        Level before = logger.getLevel();
        logger.setLevel(Level.ALL);
        Logger.getLogger("").setLevel(Level.ALL);
        Path secretFolder = Files.createDirectories(tmp.resolve("secret-folder-4711"));
        Files.writeString(secretFolder.resolve("secret-entry-4711.txt"), "x");
        Path secretZip = tmp.resolve("secret-archive-4711.zip");
        Files.write(secretZip, zip(file("secret-name-4711.txt"), file("../secret-slip-4711.txt")).build());
        try (LogCapture log = new LogCapture()) {
            harness.ingestFolder(secretFolder, IngestHarness.limits()).close();
            harness.ingestZip(secretZip, IngestHarness.limits()).close();
            assertThrows(IngestFailure.class, () -> harness.ingestZip(tmp.resolve("secret-missing-4711.zip"), IngestHarness.limits()));
            harness.store.failArtifacts = new IllegalStateException("/secret-4711/leak");
            assertThrows(IngestFailure.class, () -> harness.ingestZip(secretZip, IngestHarness.limits()));

            assertFalse(log.contains("4711"), "the log holds: " + log.lines());
            assertFalse(log.lines().isEmpty(), "the failures are logged by run id and cause");
            assertTrue(log.contains(IngestHarness.RUN.toString()));
        } finally {
            logger.setLevel(before);
            Logger.getLogger("").setLevel(Level.INFO);
        }
    }

    @Test
    void givenTheCoreModule_whenItsSkipReasonsAreCompared_thenTheEnumIsTheListOfTheContract() {
        List<String> declared = new CoreModule()
                .descriptor().findingCodes().stream()
                        .filter(spec -> spec.code().equals(CoreModule.ENTRY_SKIPPED))
                        .flatMap(spec -> spec.params().stream())
                        .filter(param -> param.name().equals("skipReason"))
                        .flatMap(param -> param.values().stream())
                        .sorted()
                        .toList();

        assertEquals(declared, Arrays.stream(SkipReason.values()).map(SkipReason::wire).sorted().toList());
    }

    private static long le32(byte[] bytes, int at) {
        return (bytes[at] & 0xFFL) | ((bytes[at + 1] & 0xFFL) << 8) | ((bytes[at + 2] & 0xFFL) << 16) | ((bytes[at + 3] & 0xFFL) << 24);
    }
}
