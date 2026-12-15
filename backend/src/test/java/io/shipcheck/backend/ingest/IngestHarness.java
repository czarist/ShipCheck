package io.shipcheck.backend.ingest;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.model.ArtifactRepository.NewArtifact;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Everything an ingestion test needs without a database: a store that records what the ingestion stored, a work
 * folder under the test's temporary folder, a clock the test moves, a flag that cancels, and the service built on
 * them. The real repositories are tested against PostgreSQL in {@code IngestDatabaseTest}.
 */
final class IngestHarness {

    static final UUID RUN = UUID.fromString("0198f3e6-6a30-7b15-a8d9-0c3e7f1b2d94");
    private static final Pattern SKIP_REASON = Pattern.compile("\"skipReason\":\"([a-z_]+)\"");

    /** The store of a test: what was stored, in order, and the sizes of the batches. */
    static final class RecordingStore implements IngestStore {
        final List<NewArtifact> artifacts = new ArrayList<>();
        final List<Integer> batches = new ArrayList<>();
        final List<NewFinding> findings = new ArrayList<>();
        RuntimeException failArtifacts;
        RuntimeException failFindings;
        /** An Error (a new one at each call) that the store throws instead of storing: out of memory, an assertion. */
        Supplier<Error> errorOnArtifacts;
        Supplier<Error> errorOnFindings;

        @Override
        public void artifacts(UUID runId, List<NewArtifact> batch) {
            if (errorOnArtifacts != null) {
                throw errorOnArtifacts.get();
            }
            if (failArtifacts != null) {
                throw failArtifacts;
            }
            artifacts.addAll(batch);
            batches.add(batch.size());
        }

        @Override
        public void findings(UUID runId, List<NewFinding> list) {
            if (errorOnFindings != null) {
                throw errorOnFindings.get();
            }
            if (failFindings != null) {
                throw failFindings;
            }
            findings.addAll(list);
        }

        List<String> paths() {
            return artifacts.stream().map(NewArtifact::path).toList();
        }

        long sizeOf(String path) {
            return artifacts.stream().filter(a -> a.path().equals(path)).findFirst().orElseThrow().sizeBytes();
        }

        /** {@code reason:path} of every {@code core.entry_skipped}, in the order they were stored. */
        List<String> skipped() {
            List<String> out = new ArrayList<>();
            for (NewFinding finding : findings) {
                if (finding.code().equals(CoreModule.ENTRY_SKIPPED)) {
                    out.add(reason(finding) + ":" + finding.path());
                }
            }
            return out;
        }

        List<String> codes() {
            return findings.stream().map(NewFinding::code).toList();
        }

        NewFinding finding(String code) {
            return findings.stream().filter(f -> f.code().equals(code)).findFirst().orElseThrow();
        }

        static String reason(NewFinding finding) {
            Matcher matcher = SKIP_REASON.matcher(finding.paramsJson());
            if (!matcher.find()) {
                throw new IllegalStateException(finding.paramsJson());
            }
            return matcher.group(1);
        }
    }

    /** A clock the test sets. */
    static final class TestClock extends Clock {
        private final AtomicLong millis = new AtomicLong(Instant.parse("2026-12-15T12:00:00Z").toEpochMilli());

        void advance(Duration duration) {
            millis.addAndGet(duration.toMillis());
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }

    /**
     * The work folders of a test, with a free-space reading the test sets and the disk failures a test container
     * cannot produce: a file that cannot be written (the message of the failure is whatever the test says, because
     * the code must never read it), a folder that cannot be created, a clean-up that fails midway.
     */
    static final class TestFolders extends WorkFolders {
        volatile long usable = Long.MAX_VALUE;
        /** The space reading fails (the store cannot be asked). */
        boolean usableFails;
        /** The space reading fails from this call on (1 is the first call); 0 for never. */
        int usableFailsFromCall;
        private int calls;
        /** Writing a file fails with this message, and the store then reads {@link #usableAfterWriteFails}. */
        String writeFailsWith;
        long usableAfterWriteFails = 0;
        /** Creating a file fails with this message, and the store then reads {@link #usableAfterWriteFails}. */
        String createFileFailsWith;
        /** Creating the run folder fails with this message (it is an IOException). */
        String makeDirectoryFailsWith;
        /** Deleting a tree fails as a listing that dies midway does. */
        boolean removeFails;
        /** Called with the real path of the folder of the run right after it was created (a test plants files). */
        java.util.function.Consumer<Path> afterCreate = path -> {};

        TestFolders(Path work) {
            super(work);
        }

        @Override
        long usableSpace(Path inside) throws IOException {
            calls++;
            if (usableFails || (usableFailsFromCall > 0 && calls >= usableFailsFromCall)) {
                throw new IOException("the file store cannot be asked");
            }
            return usable;
        }

        @Override
        void makeDirectory(Path folder) throws IOException {
            if (makeDirectoryFailsWith != null) {
                throw new IOException(makeDirectoryFailsWith);
            }
            super.makeDirectory(folder);
        }

        @Override
        Path create(java.util.UUID runId) throws IOException {
            Path folder = super.create(runId);
            afterCreate.accept(folder);
            return folder;
        }

        @Override
        java.nio.channels.SeekableByteChannel createFile(Path file) throws IOException {
            if (createFileFailsWith != null) {
                usable = usableAfterWriteFails;
                throw new IOException(createFileFailsWith);
            }
            java.nio.channels.SeekableByteChannel real = super.createFile(file);
            if (writeFailsWith == null) {
                return real;
            }
            return new java.nio.channels.SeekableByteChannel() {
                @Override
                public int read(java.nio.ByteBuffer destination) throws IOException {
                    return real.read(destination);
                }

                @Override
                public int write(java.nio.ByteBuffer source) throws IOException {
                    usable = usableAfterWriteFails;
                    throw new IOException(writeFailsWith);
                }

                @Override
                public long position() throws IOException {
                    return real.position();
                }

                @Override
                public java.nio.channels.SeekableByteChannel position(long newPosition) throws IOException {
                    real.position(newPosition);
                    return this;
                }

                @Override
                public long size() throws IOException {
                    return real.size();
                }

                @Override
                public java.nio.channels.SeekableByteChannel truncate(long size) throws IOException {
                    real.truncate(size);
                    return this;
                }

                @Override
                public boolean isOpen() {
                    return real.isOpen();
                }

                @Override
                public void close() throws IOException {
                    real.close();
                }
            };
        }

        @Override
        void removeTree(Path path) throws IOException {
            if (removeFails) {
                throw new java.nio.file.DirectoryIteratorException(new IOException("the listing died midway"));
            }
            super.removeTree(path);
        }
    }

    final RecordingStore store = new RecordingStore();
    final TestClock clock = new TestClock();
    final AtomicBoolean cancelled = new AtomicBoolean();
    final TestFolders folders;
    final Path work;
    FolderFileSystem fileSystem = FolderFileSystem.real(false);

    IngestHarness(Path temporary) {
        this.work = temporary.resolve("work");
        this.folders = new TestFolders(work);
    }

    IngestService service() {
        return new IngestService(store, folders, new CoreModule(), clock, fileSystem);
    }

    Instant deadline(IngestLimits limits) {
        return IngestService.deadline(clock.instant(), limits);
    }

    IngestResult ingestFolder(Path folder, IngestLimits limits) {
        return service().ingest(RUN, io.shipcheck.backend.module.InputKind.FOLDER, folder, limits, cancelled::get, deadline(limits));
    }

    IngestResult ingestZip(Path zip, IngestLimits limits) {
        return service().ingest(RUN, io.shipcheck.backend.module.InputKind.ZIP, zip, limits, cancelled::get, deadline(limits));
    }

    /** Small limits so a test needs a few bytes, not gigabytes. */
    static IngestLimits limits() {
        return IngestLimits.DEFAULTS
                .withMinFreeBytes(0)
                .withRatioThresholdBytes(1024 * 1024)
                .withBatchSize(3);
    }
}
