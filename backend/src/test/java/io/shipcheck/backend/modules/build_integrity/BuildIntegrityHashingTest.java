package io.shipcheck.backend.modules.build_integrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunFindingSink;
import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.SkippedEntry;
import io.shipcheck.backend.support.ModuleTestKit;
import io.shipcheck.backend.support.ModuleTestKit.Outcome;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Rules BI6 and BI7 of docs/manifest.md (4.4 and 4.5): the hashes of the files that declare one, with the budget of bytes
 * and the time bound, and the references of the files that are present. Huge files are simulated through the
 * {@link InputFiles} seam (an inventory entry of any size and a stream that produces its bytes on demand), the time
 * bound with a clock that the reader advances, and a failing disk with a reader that throws.
 */
@Tag("unit")
class BuildIntegrityHashingTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String EMPTY = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final long GIB = 1024L * 1024 * 1024;

    // ---- helpers ------------------------------------------------------------------------------------

    static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static String sha(String text) {
        return sha(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String manifest(String members) {
        return "{\"format\":\"shipcheck.manifest\",\"formatVersion\":1," + members + "}";
    }

    /** An entry of {@code files} that declares the hash of {@code text}. */
    private static String hashed(String path, String text, String more) {
        return "{\"path\":\"" + path + "\",\"sha256\":\"" + sha(text) + "\"" + more + "}";
    }

    private static Map<String, byte[]> with(String manifest, String... pathAndContent) {
        Map<String, byte[]> contents = ModuleTestKit.text(pathAndContent);
        contents.put("shipcheck.manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
        return contents;
    }

    private static JsonNode document(Outcome outcome) {
        return JSON.readTree(outcome.documentJson());
    }

    private static List<String> codes(Outcome outcome) {
        return outcome.findings().stream().map(finding -> finding.code().substring("build_integrity.".length())).toList();
    }

    private static List<RunFindingSink.Stored> of(Outcome outcome, String code) {
        return outcome.findings().stream().filter(finding -> finding.code().equals(code)).toList();
    }

    /** A clock that only moves when the test or the reader moves it. */
    static class FakeClock extends Clock {
        long now;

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
            return Instant.ofEpochMilli(now);
        }
    }

    /** What the reader does when a file is opened. */
    interface Opener {
        InputStream open(FileEntry entry, InputFiles inner, List<String> opened) throws IOException;
    }

    /** The in-memory input with an inventory whose sizes can be changed and a reader that can be replaced. */
    static final class Input implements InputFiles {
        final InputFiles inner;
        final Map<String, Long> sizes = new LinkedHashMap<>();
        final List<String> opened = new ArrayList<>();
        Opener opener = (entry, in, log) -> in.open(entry);
        List<SkippedEntry> skipped = List.of();
        boolean skippedComplete = true;

        Input(Map<String, byte[]> contents) {
            this.inner = ModuleTestKit.files(contents);
        }

        @Override
        public List<FileEntry> entries() {
            return inner.entries().stream()
                    .map(entry -> new FileEntry(entry.path(), sizes.getOrDefault(entry.path(), entry.sizeBytes())))
                    .toList();
        }

        @Override
        public java.util.Optional<FileEntry> find(String path) {
            return entries().stream().filter(entry -> entry.path().equals(path)).findFirst();
        }

        @Override
        public InputStream open(FileEntry entry) throws IOException {
            opened.add(entry.path());
            return opener.open(entry, inner, opened);
        }

        @Override
        public byte[] readUpTo(FileEntry entry, int maxBytes) throws IOException {
            return inner.readUpTo(entry, maxBytes);
        }

        @Override
        public List<SkippedEntry> skippedEntries() {
            return skipped;
        }

        @Override
        public boolean skippedEntriesComplete() {
            return skippedComplete;
        }
    }

    private static Outcome run(BuildIntegrityModule module, InputFiles files, Cancellation cancellation, Clock clock)
            throws InterruptedException {
        return ModuleTestKit.run(module, files, ModuleTestKit.genericEngine(), cancellation, clock);
    }

    private static Outcome run(Input input) throws InterruptedException {
        return run(new BuildIntegrityModule(), input, ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);
    }

    private static Outcome run(Map<String, byte[]> contents) throws InterruptedException {
        return ModuleTestKit.run(new BuildIntegrityModule(), contents);
    }

    /** A stream of {@code size} zero bytes, made on demand; it records the largest read that was asked of it. */
    static final class Zeros extends InputStream {
        final long size;
        long delivered;
        int largestRequest;
        Runnable afterRead = () -> {};

        Zeros(long size) {
            this.size = size;
        }

        @Override
        public int read() {
            if (delivered >= size) {
                return -1;
            }
            delivered++;
            return 0;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            largestRequest = Math.max(largestRequest, len);
            if (delivered >= size) {
                return -1;
            }
            int n = (int) Math.min(len, size - delivered);
            java.util.Arrays.fill(b, off, off + n, (byte) 0);
            delivered += n;
            afterRead.run();
            return n;
        }
    }

    // ---- BI6: the comparison -----------------------------------------------------------------------------

    @Test
    void givenAnEmptyFileThatDeclaresItsHash_whenAnalyzed_thenItIsOkAndNothingIsCounted() throws Exception {
        Outcome outcome = run(with(
                manifest("\"files\":[{\"path\":\"empty.bin\",\"size\":0,\"sha256\":\"" + EMPTY + "\"}]"), "empty.bin", ""));

        assertEquals(List.of(), codes(outcome));
        assertEquals(1, document(outcome).at("/statuses/ok").asLong());
        assertEquals(0, document(outcome).get("hashedBytes").asLong());
    }

    @Test
    void givenFilesWithAnotherContent_whenAnalyzed_thenEachMismatchCarriesBothHashesAndTheSeverityOfItsFlags() throws Exception {
        Outcome outcome = run(with(
                manifest("\"files\":["
                        + hashed("crit", "x", ",\"critical\":true,\"group\":\"core_bin\"") + ","
                        + hashed("opt", "y", ",\"required\":false") + ","
                        + hashed("req", "z", "") + "]"),
                "crit", "X", "opt", "Y", "req", "Z"));

        assertEquals(List.of("file_hash_mismatch", "file_hash_mismatch", "file_hash_mismatch"), codes(outcome));
        Map<String, RunFindingSink.Stored> byPath = new LinkedHashMap<>();
        outcome.findings().forEach(finding -> byPath.put(finding.path(), finding));
        assertEquals(Severity.CRITICAL, byPath.get("crit").severity());
        assertEquals(Severity.MEDIUM, byPath.get("opt").severity());
        assertEquals(Severity.HIGH, byPath.get("req").severity());
        assertEquals(
                Map.of("fileGroup", "core_bin", "expectedSha256", sha("x"), "actualSha256", sha("X")), byPath.get("crit").params());
        assertEquals("default", byPath.get("req").params().get("fileGroup"));
        JsonNode summary = document(outcome);
        assertEquals(3, summary.at("/statuses/hash_mismatch").asLong());
        assertEquals(0, summary.at("/statuses/unverified").asLong());
        assertEquals(3, summary.get("hashedBytes").asLong());
        Map<String, Long> mismatchesByGroup = new LinkedHashMap<>();
        summary.get("groups").forEach(group -> mismatchesByGroup.put(group.get("id").asString(), group.at("/statuses/hash_mismatch").asLong()));
        assertEquals(Map.of("core_bin", 1L, "default", 2L), mismatchesByGroup);
    }

    @Test
    void givenAFileOfTheWrongSizeThatDeclaresAHash_whenAnalyzed_thenItIsNotReadAndOnlyTheSizeIsReported() throws Exception {
        Input input = new Input(with(
                manifest("\"files\":[{\"path\":\"a\",\"size\":1,\"sha256\":\"" + sha("a") + "\"},{\"path\":\"b\",\"size\":1,\"sha256\":\"" + sha("b") + "\"}]"),
                "a", "aa", "b", "b"));

        Outcome outcome = run(input);

        assertEquals(List.of("file_size_mismatch"), codes(outcome));
        assertEquals(List.of("b"), input.opened, "the file of the wrong size was not opened");
        assertEquals(1, document(outcome).get("hashedBytes").asLong());
    }

    @Test
    void givenSeveralFilesToHash_whenAnalyzed_thenCriticalOnesComeFirstThenThePathOrderAndEachIsOpenedOnce() throws Exception {
        Input input = new Input(with(
                manifest("\"files\":[" + hashed("b", "b", "") + "," + hashed("a", "a", "") + "," + hashed("d", "d", ",\"critical\":true") + ","
                        + hashed("c", "c", ",\"critical\":true") + "]"),
                "a", "a", "b", "b", "c", "c", "d", "d"));

        Outcome outcome = run(input);

        assertEquals(List.of(), codes(outcome));
        assertEquals(List.of("c", "d", "a", "b"), input.opened);
    }

    @Test
    void givenAFileReadInBlocks_whenHashed_thenTheReaderIsAskedForAtMostSixtyFourKibiBytesAtATime() throws Exception {
        long size = 3L * 1024 * 1024 + 5;
        Zeros zeros = new Zeros(size);
        String hash = sha(new byte[(int) size]);
        Input input = new Input(with(manifest("\"files\":[{\"path\":\"big.bin\",\"sha256\":\"" + hash + "\"}]"), "big.bin", "x"));
        input.sizes.put("big.bin", size);
        input.opener = (entry, inner, log) -> zeros;

        // the manifest does not declare the size, so the inventory's is the one that is read
        Outcome outcome = run(input);

        assertEquals(List.of(), codes(outcome));
        assertEquals(65536, zeros.largestRequest);
        assertEquals(size, document(outcome).get("hashedBytes").asLong());
        assertEquals(size, zeros.delivered);
    }

    // ---- BI6: the limits --------------------------------------------------------------------------------

    private static Map<String, byte[]> sixAndSixAndOne() {
        return with(
                manifest("\"files\":[" + hashed("a", "aaaaaa", "") + "," + hashed("b", "bbbbbb", "") + "," + hashed("c", "c", "") + "]"),
                "a", "aaaaaa", "b", "bbbbbb", "c", "c");
    }

    @Test
    void givenABudgetOfTenBytes_whenAnalyzed_thenTheFileThatWouldGoPastItAndEveryLaterOneStayUnverified() throws Exception {
        Input input = new Input(sixAndSixAndOne());

        Outcome outcome = run(new BuildIntegrityModule(10, Duration.ofSeconds(200)), input, ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);

        assertEquals(List.of("hashing_limited"), codes(outcome));
        RunFindingSink.Stored limited = outcome.findings().get(0);
        assertEquals(Severity.MEDIUM, limited.severity());
        assertEquals(null, limited.path());
        assertEquals(Map.of("limitedBy", "bytes", "maxHashedBytes", 10L, "notChecked", 2L), limited.params());
        assertEquals(List.of("a"), input.opened, "c would have fitted, but it comes after the file that did not");
        JsonNode summary = document(outcome);
        assertEquals(1, summary.at("/statuses/ok").asLong());
        assertEquals(2, summary.at("/statuses/unverified").asLong());
        assertEquals(6, summary.get("hashedBytes").asLong());
    }

    @Test
    void givenABudgetThatTheFilesFillExactly_whenAnalyzed_thenNothingIsLimited() throws Exception {
        Outcome outcome = run(new BuildIntegrityModule(13, Duration.ofSeconds(200)), new Input(sixAndSixAndOne()), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);

        assertEquals(List.of(), codes(outcome));
        assertEquals(13, document(outcome).get("hashedBytes").asLong());
        assertEquals(3, document(outcome).at("/statuses/ok").asLong());
    }

    @Test
    void givenFilesThatAreHugeBySizeInTheInventory_whenAnalyzedWithTheDefaultBudget_thenNoneIsReadAndTheBudgetIsInTheFinding() throws Exception {
        Input input = new Input(with(
                manifest("\"files\":[" + hashed("a-big", "x", ",\"size\":" + (8 * GIB + 1)) + "," + hashed("b-small", "y", "") + "]"),
                "a-big", "x", "b-small", "y"));
        input.sizes.put("a-big", 8 * GIB + 1);

        Outcome outcome = run(input);

        assertEquals(List.of("hashing_limited"), codes(outcome));
        assertEquals(
                Map.of("limitedBy", "bytes", "maxHashedBytes", 8L * GIB, "notChecked", 2L), outcome.findings().get(0).params());
        assertEquals(List.of(), input.opened, "nothing was read");
        assertEquals(2, document(outcome).at("/statuses/unverified").asLong());
        assertEquals(0, document(outcome).get("hashedBytes").asLong());
    }

    @Test
    void givenAReaderThatIsSlow_whenTheTimeBoundIsReached_thenTheFileBeingReadIsFinishedAndTheRestStayUnverified() throws Exception {
        FakeClock clock = new FakeClock();
        Input input = new Input(with(
                manifest("\"files\":[" + hashed("a", "a", "") + "," + hashed("b", "b", "") + "," + hashed("c", "c", "") + "," + hashed("d", "d", "") + "]"),
                "a", "a", "b", "b", "c", "c", "d", "d"));
        // every open takes 100 seconds on this disk
        input.opener = (entry, inner, log) -> {
            clock.now += 100_000;
            return inner.open(entry);
        };

        Outcome outcome = run(new BuildIntegrityModule(1024, Duration.ofSeconds(150)), input, ModuleTestKit.neverCancelled(), clock);

        // a starts at 0 s, b at 100 s, c would start at 200 s >= 150 s
        assertEquals(List.of("a", "b"), input.opened);
        assertEquals(List.of("hashing_limited"), codes(outcome));
        assertEquals(Map.of("limitedBy", "time", "maxHashedBytes", 1024L, "notChecked", 2L), outcome.findings().get(0).params());
        assertEquals(2, document(outcome).at("/statuses/ok").asLong());
        assertEquals(2, document(outcome).at("/statuses/unverified").asLong());
    }

    @Test
    void givenATimeBoundOfZeroOrAnUnboundedOne_whenAnalyzed_thenNothingIsReadOrEverythingIs() throws Exception {
        Outcome none = run(new BuildIntegrityModule(1024, Duration.ZERO), new Input(sixAndSixAndOne()), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);
        Outcome all = run(new BuildIntegrityModule(1024, Duration.ofSeconds(Long.MAX_VALUE)), new Input(sixAndSixAndOne()), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);

        assertEquals(Map.of("limitedBy", "time", "maxHashedBytes", 1024L, "notChecked", 3L), none.findings().get(0).params());
        assertEquals(0, document(none).get("hashedBytes").asLong());
        assertEquals(List.of(), codes(all));
        assertEquals(13, document(all).get("hashedBytes").asLong());
    }

    @Test
    void givenTheBudgetAndTheTimeBoundBothReached_whenAnalyzed_thenTheTimeIsSaidAndThereIsOneFinding() throws Exception {
        // a clock that moves 6 s at each question: the module starts at 5 s and the first file is asked about at 11 s
        FakeClock clock = new FakeClock() {
            @Override
            public Instant instant() {
                long value = now;
                now += 6_000;
                return Instant.ofEpochMilli(value);
            }
        };
        clock.now = 5_000;

        // the first file (6 bytes) is over the budget of 1 byte, and the time bound of 1 s is over as well
        Outcome outcome = run(new BuildIntegrityModule(1, Duration.ofSeconds(1)), new Input(sixAndSixAndOne()), ModuleTestKit.neverCancelled(), clock);

        assertEquals(1, of(outcome, BuildIntegrityModule.HASHING_LIMITED).size());
        assertEquals("time", outcome.findings().get(0).params().get("limitedBy"));
        assertEquals(3L, outcome.findings().get(0).params().get("notChecked"));
    }

    /** A clock that answers the given readings in turn, and the last one for ever. */
    private static Clock readings(long... values) {
        return new Clock() {
            int next;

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
                return Instant.ofEpochMilli(values[Math.min(next++, values.length - 1)]);
            }
        };
    }

    @Test
    void givenTheTimeBoundOfOneSecond_whenTheElapsedTimeIsOneMillisecondBelowAndThenExactlyTheLimit_thenOnlyTheExactLimitStops()
            throws Exception {
        // readings: the start, then one per file: 999 ms after the start is still inside, 1000 ms is the limit reached
        Outcome below = run(new BuildIntegrityModule(1024, Duration.ofSeconds(1)), new Input(sixAndSixAndOne()), ModuleTestKit.neverCancelled(), readings(5_000, 5_999, 5_999, 5_999));
        Outcome exact = run(new BuildIntegrityModule(1024, Duration.ofSeconds(1)), new Input(sixAndSixAndOne()), ModuleTestKit.neverCancelled(), readings(5_000, 5_999, 6_000, 6_000));

        assertEquals(List.of(), codes(below));
        assertEquals(13, document(below).get("hashedBytes").asLong());
        assertEquals(Map.of("limitedBy", "time", "maxHashedBytes", 1024L, "notChecked", 2L), exact.findings().get(0).params());
        assertEquals(6, document(exact).get("hashedBytes").asLong(), "the first file was inside the limit, the second was not started");
    }

    @Test
    void givenAClockThatIsSetBackDuringTheHashing_whenAnalyzed_thenTheLimitIsTakenAsReachedAndNoFileIsStartedAfterIt() throws Exception {
        // the start at 5 s, the first file at 5.5 s, the second file asked about at 4 s: earlier than the reading before it
        Outcome outcome = run(new BuildIntegrityModule(1024, Duration.ofSeconds(200)), new Input(sixAndSixAndOne()), ModuleTestKit.neverCancelled(), readings(5_000, 5_500, 4_000, 4_000));

        assertEquals(Map.of("limitedBy", "time", "maxHashedBytes", 1024L, "notChecked", 2L), outcome.findings().get(0).params());
        assertEquals(1, of(outcome, BuildIntegrityModule.HASHING_LIMITED).size());
        assertEquals(6, document(outcome).get("hashedBytes").asLong());
    }

    @Test
    void givenAClockThatIsSetBackBeforeTheStart_whenTheFirstFileIsAskedAbout_thenNothingIsRead() throws Exception {
        Outcome outcome = run(new BuildIntegrityModule(1024, Duration.ofSeconds(200)), new Input(sixAndSixAndOne()), ModuleTestKit.neverCancelled(), readings(5_000, 1_000));

        assertEquals(Map.of("limitedBy", "time", "maxHashedBytes", 1024L, "notChecked", 3L), outcome.findings().get(0).params());
        assertEquals(0, document(outcome).get("hashedBytes").asLong());
    }

    @Test
    void givenReferencesAndUnexpectedFilesAndAHashingThatIsStopped_whenAnalyzed_thenTheyAreAllReportedAndOnlyDeclaredFilesAreOpened() throws Exception {
        // (that the cheap findings are emitted before the hashing begins is the order of BuildCheck.run: the sink keeps
        // a canonical order, so the order of the work cannot be seen in the result)
        List<String> trace = new ArrayList<>();
        Input input = new Input(with(
                manifest("\"unexpected\":{\"report\":true},\"files\":[" + hashed("a", "aa", ",\"references\":[\"gone\"]") + "]"),
                "a", "aa", "stray", "x"));
        input.opener = (entry, inner, log) -> {
            trace.add("open " + entry.path());
            return inner.open(entry);
        };

        Outcome outcome = ModuleTestKit.run(
                new BuildIntegrityModule(), input, ModuleTestKit.genericEngine(), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK);

        assertEquals(List.of("broken_reference", "unexpected_file"), codes(outcome));
        assertEquals(List.of("open a"), trace);
    }

    // ---- BI6: a read that fails ------------------------------------------------------------------------------

    @Test
    void givenFilesThatCannotBeRead_whenAnalyzed_thenEachIsHashNotCheckedAndTheRestGoOn() throws Exception {
        Input input = new Input(with(
                manifest("\"files\":[" + hashed("a-gone", "g", ",\"group\":\"audio\"") + "," + hashed("b-link", "l", "") + ","
                        + hashed("c-bad", "b", "") + "," + hashed("d-fine", "f", "") + "," + hashed("e-odd", "o", "") + "]"),
                "a-gone", "g", "b-link", "l", "c-bad", "b", "d-fine", "f", "e-odd", "o"));
        input.opener = (entry, inner, log) -> switch (entry.path()) {
            case "a-gone" -> throw new IOException("gone");
            // not an I/O failure: a reader that throws something else (an invalid path of the platform) is the same case
            case "e-odd" -> throw new java.nio.file.InvalidPathException("secret/path", "text that must not be used");
            case "b-link" -> throw new UncheckedIOException(new IOException("a link is refused"));
            case "c-bad" -> new InputStream() {
                int n;

                @Override
                public int read() throws IOException {
                    throw new IOException("disk");
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    throw new IOException("disk");
                }
            };
            default -> inner.open(entry);
        };

        Outcome outcome = run(input);

        assertEquals(List.of("hash_not_checked", "hash_not_checked", "hash_not_checked", "hash_not_checked"), codes(outcome));
        assertTrue(outcome.findings().stream().allMatch(finding -> finding.severity() == Severity.MEDIUM));
        assertEquals(Map.of("fileGroup", "audio"), outcome.findings().get(0).params());
        assertEquals("a-gone", outcome.findings().get(0).path());
        assertEquals("e-odd", outcome.findings().get(3).path());
        assertFalse(outcome.findings().toString().contains("secret"), "nothing of the exception reaches a finding");
        JsonNode summary = document(outcome);
        assertEquals(1, summary.at("/statuses/ok").asLong());
        assertEquals(4, summary.at("/statuses/unverified").asLong());
        assertEquals(1, summary.get("hashedBytes").asLong(), "only the file that was read");
    }

    @Test
    void givenAFileThatChangesSizeBetweenTheInventoryAndTheRead_whenAnalyzed_thenItIsNotCheckedNotMismatched() throws Exception {
        Input input = new Input(with(
                manifest("\"files\":[" + hashed("grew", "1", "") + "," + hashed("shrank", "12345", "") + "]"),
                "grew", "1", "shrank", "12345"));
        input.opener = (entry, inner, log) -> entry.path().equals("grew")
                ? new ByteArrayInputStream("1234567".getBytes(StandardCharsets.UTF_8))
                : new ByteArrayInputStream("12".getBytes(StandardCharsets.UTF_8));

        Outcome outcome = run(input);

        assertEquals(List.of("hash_not_checked", "hash_not_checked"), codes(outcome));
        assertEquals(List.of("grew", "shrank"), outcome.findings().stream().map(RunFindingSink.Stored::path).toList());
        assertEquals(2, document(outcome).at("/statuses/unverified").asLong());
        assertEquals(1 + 2, document(outcome).get("hashedBytes").asLong(), "never more than the inventory's size of a file that grew");
    }

    // ---- BI6: cancellation ------------------------------------------------------------------------------------

    @Test
    void givenACancellationInTheMiddleOfAFile_whenHashed_thenTheReadStopsWithinAMebibyte() throws Exception {
        long size = 8L * 1024 * 1024;
        Zeros zeros = new Zeros(size);
        AtomicBoolean cancelled = new AtomicBoolean();
        zeros.afterRead = () -> {
            if (zeros.delivered >= 1_500_000) {
                cancelled.set(true);
            }
        };
        Input input = new Input(with(manifest("\"files\":[{\"path\":\"big.bin\",\"sha256\":\"" + "0".repeat(64) + "\"}]"), "big.bin", "x"));
        input.sizes.put("big.bin", size);
        input.opener = (entry, inner, log) -> zeros;

        assertThrows(
                InterruptedException.class,
                () -> run(new BuildIntegrityModule(), input, cancelled::get, ModuleTestKit.CLOCK));

        assertTrue(zeros.delivered >= 1_500_000, "it was reading when it was cancelled");
        assertTrue(zeros.delivered <= 1_500_000 + 1024 * 1024 + 65536, "and stopped at the next check, " + zeros.delivered);
    }

    @Test
    void givenACancellationBetweenFiles_whenHashed_thenTheNextFileIsNotOpened() throws Exception {
        Input input = new Input(sixAndSixAndOne());
        AtomicBoolean cancelled = new AtomicBoolean();
        input.opener = (entry, inner, log) -> {
            cancelled.set(true);
            return inner.open(entry);
        };

        assertThrows(InterruptedException.class, () -> run(new BuildIntegrityModule(), input, cancelled::get, ModuleTestKit.CLOCK));

        assertEquals(List.of("a"), input.opened);
    }

    // ---- BI6: the properties ----------------------------------------------------------------------------------

    @Test
    void givenValuesNoRunCouldUse_whenTheModuleIsMade_thenItRefusesThem() {
        assertThrows(IllegalArgumentException.class, () -> new BuildIntegrityModule(0, Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> new BuildIntegrityModule(-5, Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> new BuildIntegrityModule(1, Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class, () -> new BuildIntegrityModule(1, null));
        assertEquals("build_integrity", new BuildIntegrityModule(1, Duration.ZERO).descriptor().id());
    }

    @Test
    void givenPropertiesNoRunCouldUse_whenTheModuleIsMadeFromTheConfiguration_thenTheErrorNamesTheProperty() {
        for (String[] bad : new String[][] {
            {"shipcheck.build-integrity.max-hashed-bytes", "0"},
            {"shipcheck.build-integrity.max-hashed-bytes", "-5"},
            {"shipcheck.build-integrity.hash-time-limit", "PT-1S"},
        }) {
            io.smallrye.config.SmallRyeConfig config = new io.smallrye.config.SmallRyeConfigBuilder()
                    .withConverter(Duration.class, 100, new io.quarkus.runtime.configuration.DurationConverter())
                    .withMapping(BuildIntegrityConfig.class)
                    .withDefaultValue(bad[0], bad[1])
                    .build();

            IllegalArgumentException refused = assertThrows(
                    IllegalArgumentException.class,
                    () -> new BuildIntegrityModule(config.getConfigMapping(BuildIntegrityConfig.class)));

            assertTrue(refused.getMessage().contains(bad[0]), refused.getMessage());
        }
    }

    @Test
    void givenTheConfiguration_whenReadWithoutAndWithProperties_thenTheDefaultsAreTheDocumentedOnesAndTheNamesAreTheDocumentedOnes() {
        // the converter is the one Quarkus registers for java.time.Duration ("200s", "30m")
        io.smallrye.config.SmallRyeConfig defaults = new io.smallrye.config.SmallRyeConfigBuilder()
                .withConverter(Duration.class, 100, new io.quarkus.runtime.configuration.DurationConverter())
                .withMapping(BuildIntegrityConfig.class)
                .build();
        io.smallrye.config.SmallRyeConfig set = new io.smallrye.config.SmallRyeConfigBuilder()
                .withConverter(Duration.class, 100, new io.quarkus.runtime.configuration.DurationConverter())
                .withMapping(BuildIntegrityConfig.class)
                .withDefaultValue("shipcheck.build-integrity.max-hashed-bytes", "1048576")
                .withDefaultValue("shipcheck.build-integrity.hash-time-limit", "30s")
                .build();

        BuildIntegrityConfig byDefault = defaults.getConfigMapping(BuildIntegrityConfig.class);
        BuildIntegrityConfig overridden = set.getConfigMapping(BuildIntegrityConfig.class);

        assertEquals(8L * GIB, byDefault.maxHashedBytes());
        assertEquals(Duration.ofSeconds(200), byDefault.hashTimeLimit());
        assertEquals(BuildIntegrityModule.DEFAULT_MAX_HASHED_BYTES, byDefault.maxHashedBytes());
        assertEquals(BuildIntegrityModule.DEFAULT_HASH_TIME_LIMIT, byDefault.hashTimeLimit());
        assertEquals(1_048_576L, overridden.maxHashedBytes());
        assertEquals(Duration.ofSeconds(30), overridden.hashTimeLimit());
        assertEquals("build_integrity", new BuildIntegrityModule(overridden).descriptor().id());
    }

    // ---- BI7: references --------------------------------------------------------------------------------------

    private static List<String> targets(Outcome outcome) {
        return of(outcome, BuildIntegrityModule.BROKEN_REFERENCE).stream()
                .map(finding -> finding.path() + " -> " + finding.params().get("referenceTarget") + " " + finding.severity().wire())
                .toList();
    }

    @Test
    void givenReferencesToAbsentFiles_whenAnalyzed_thenTheSeverityComesFromTheTargetAndACriticalReferrerRaisesHighToCritical() throws Exception {
        Outcome outcome = run(with(
                manifest("\"files\":["
                        + "{\"path\":\"scene\",\"references\":[\"req\",\"opt\",\"unlisted\"]},"
                        + "{\"path\":\"boss\",\"critical\":true,\"references\":[\"req\",\"opt\",\"unlisted\"]},"
                        + "{\"path\":\"req\"},{\"path\":\"opt\",\"required\":false}]"),
                "scene", "s", "boss", "b"));

        assertEquals(
                List.of(
                        "boss -> opt medium",
                        "boss -> req critical",
                        "boss -> unlisted critical",
                        "scene -> opt medium",
                        "scene -> req high",
                        "scene -> unlisted high"),
                targets(outcome).stream().sorted().toList());
        assertEquals(6, document(outcome).get("brokenReferences").asLong());
        assertEquals(List.of("file_missing"), codes(outcome).stream().filter(code -> !code.equals("broken_reference")).toList());
    }

    @Test
    void givenAReferrerThatIsAbsent_whenAnalyzed_thenItsReferencesAreNotCheckedAndTheMissingFileIsTheOnlyFinding() throws Exception {
        Outcome outcome = run(with(
                manifest("\"files\":[{\"path\":\"gone\",\"references\":[\"x\",\"y\"]},{\"path\":\"opt\",\"required\":false,\"references\":[\"z\"]}]"),
                "other", "1"));

        assertEquals(List.of("file_missing"), codes(outcome));
        assertEquals(0, document(outcome).get("brokenReferences").asLong());
    }

    @Test
    void givenAReferrerOfTheWrongSizeOrHash_whenAnalyzed_thenItIsStillAReferrer() throws Exception {
        Outcome outcome = run(with(
                manifest("\"files\":[{\"path\":\"size\",\"size\":9,\"references\":[\"t1\"]},"
                        + hashed("hash", "a", ",\"references\":[\"t2\"]") + "]"),
                "size", "1", "hash", "b"));

        assertEquals(
                List.of("hash -> t2 high", "size -> t1 high"), targets(outcome).stream().sorted().toList());
        assertEquals(2, document(outcome).get("brokenReferences").asLong());
    }

    @Test
    void givenAReferenceToTheManifestOrToAPresentFile_whenAnalyzed_thenItIsNotBroken() throws Exception {
        Outcome outcome = run(with(
                manifest("\"files\":[{\"path\":\"a\",\"references\":[\"shipcheck.manifest.json\",\"b\",\"dir/c\",\"a\"]}]"),
                "a", "1", "b", "2", "dir/c", "3"));

        assertEquals(List.of(), codes(outcome));
    }

    @Test
    void givenAReferenceToAFileThatIsOnlyThereInAnotherCase_whenAnalyzed_thenItIsBrokenAndTheTargetsOwnFindingSaysWhy() throws Exception {
        Input input = new Input(with(
                manifest("\"files\":[{\"path\":\"a\",\"references\":[\"Tex/Hero.PNG\"]},"
                        + "{\"path\":\"Tex/Hero.PNG\"},{\"path\":\"cache/x\"}]"),
                "a", "1", "tex/hero.png", "2"));
        input.skipped = List.of(new SkippedEntry("cache", "symlink"));

        Outcome outcome = run(input);

        assertEquals(List.of("a -> Tex/Hero.PNG high"), targets(outcome).stream().sorted().toList());
        // the findings of the targets themselves: a case mismatch and a skipped file
        assertTrue(codes(outcome).contains("file_case_mismatch"));
        assertTrue(codes(outcome).contains("file_skipped"));
    }

    @Test
    void givenAReferenceToASkippedFileOrToAFileUnderASkippedFolder_whenAnalyzed_thenItIsNotBrokenAndNothingIsSaidAboutIt() throws Exception {
        Input input = new Input(with(
                manifest("\"files\":[{\"path\":\"a\",\"references\":[\"cache\",\"cache/x\",\"cache/deep/y\",\"one.bin\",\"cacheX/z\"]},"
                        + "{\"path\":\"cache/x\"}]"),
                "a", "1"));
        input.skipped = List.of(new SkippedEntry("cache", "symlink"), new SkippedEntry("one.bin", "unreadable"));

        Outcome outcome = run(input);

        // only "cacheX/z" is outside the skipped entries (a folder of another name, not a longer spelling of the same one);
        // the skipped target that the manifest lists has its own finding, and no skip_list_truncated: the list is complete
        assertEquals(List.of("a -> cacheX/z high"), targets(outcome).stream().sorted().toList());
        assertEquals(List.of("broken_reference", "file_skipped"), codes(outcome).stream().sorted().toList());
        assertEquals(1, document(outcome).get("brokenReferences").asLong());
    }

    @Test
    void givenOnlyReferencesToSkippedFilesAndAnIncompleteSkipList_whenAnalyzed_thenThereIsNoSkipListTruncated() throws Exception {
        Input input = new Input(with(manifest("\"files\":[{\"path\":\"a\",\"references\":[\"cache/x\"]}]"), "a", "1"));
        input.skipped = List.of(new SkippedEntry("cache", "symlink"));
        input.skippedComplete = false;

        assertEquals(List.of(), codes(run(input)));
    }

    @Test
    void givenAZipWithAWrapperFolder_whenAReferenceIsBroken_thenBothPathsCarryTheWrapper() throws Exception {
        Map<String, byte[]> contents = ModuleTestKit.text("W/a", "1");
        contents.put(
                "W/shipcheck.manifest.json",
                manifest("\"files\":[{\"path\":\"a\",\"references\":[\"missing\"]}]").getBytes(StandardCharsets.UTF_8));

        Outcome outcome = ModuleTestKit.run(
                new BuildIntegrityModule(),
                ModuleTestKit.files(contents),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.ZIP);

        assertEquals(List.of("broken_reference"), codes(outcome));
        assertEquals("W/a", outcome.findings().get(0).path());
        assertEquals("W/missing", outcome.findings().get(0).params().get("referenceTarget"));
    }

    @Test
    void givenAnIncompleteSkipList_whenAReferenceIsBroken_thenOneSkipListTruncatedIsAdded() throws Exception {
        Map<String, byte[]> contents = with(manifest("\"files\":[{\"path\":\"a\",\"references\":[\"missing\"]}]"), "a", "1");
        Input incomplete = new Input(contents);
        incomplete.skippedComplete = false;
        Input complete = new Input(contents);
        Input unbroken = new Input(with(manifest("\"files\":[{\"path\":\"a\",\"references\":[\"b\"]}]"), "a", "1", "b", "2"));
        unbroken.skippedComplete = false;

        assertEquals(List.of("broken_reference", "skip_list_truncated"), codes(run(incomplete)).stream().sorted().toList());
        assertEquals(List.of("broken_reference"), codes(run(complete)));
        assertEquals(List.of(), codes(run(unbroken)));
    }

    @Test
    void givenAHundredThousandBrokenReferences_whenAnalyzed_thenTheCountIsTrueAndTheFindingsAreCapped() throws Exception {
        StringBuilder files = new StringBuilder("\"files\":[");
        Map<String, byte[]> contents = new LinkedHashMap<>();
        for (int f = 0; f < 100; f++) {
            files.append(f == 0 ? "" : ",").append("{\"path\":\"f").append(f).append("\",\"references\":[");
            for (int r = 0; r < 1000; r++) {
                files.append(r == 0 ? "" : ",").append("\"t").append(r).append('"');
            }
            files.append("]}");
            contents.put("f" + f, new byte[0]);
        }
        files.append(']');
        contents.put("shipcheck.manifest.json", manifest(files.toString()).getBytes(StandardCharsets.UTF_8));

        Outcome outcome = run(contents);

        assertEquals(100_000, document(outcome).get("brokenReferences").asLong());
        assertEquals(1000, of(outcome, BuildIntegrityModule.BROKEN_REFERENCE).size());
    }

    // ---- every code of the module is produced by the tests ---------------------------------------------------------

    static List<Outcome> outcomesOfBothHashingLimitsAndTheReadFailure() throws Exception {
        Input unreadable = new Input(with(manifest("\"files\":[" + hashed("a", "a", "") + "]"), "a", "a"));
        unreadable.opener = (entry, inner, log) -> {
            throw new IOException("gone");
        };
        return List.of(
                run(unreadable),
                run(new BuildIntegrityModule(10, Duration.ofSeconds(200)), new Input(sixAndSixAndOne()), ModuleTestKit.neverCancelled(), ModuleTestKit.CLOCK));
    }

    @Test
    void givenTheSelfCheckOfTheModule_whenThePropertiesAreSet_thenItIsStillReadyAndFailsClosedForAWrongReader() {
        assertEquals(io.shipcheck.backend.module.ModuleHealth.READY, new BuildIntegrityModule(1, Duration.ZERO).selfCheck());
        assertFalse(BuildIntegrityModule.check((bytes, prefix) -> null, "SHA-256", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad").ready());
    }
}
