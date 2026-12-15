package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.ingest.FolderFileSystem.Kind;
import io.shipcheck.backend.ingest.FolderFileSystem.Stat;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import io.shipcheck.backend.module.InputKind;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The walk of a plain folder (docs/api.md, "Folder"): order, links, special files, races, limits, and the memory the
 * listing of a large directory needs. The real file system is used where the behaviour is the system's; a scripted
 * file system produces the races and the kinds a Linux test container cannot (a vanishing name, a mount point, a
 * junction).
 */
@Tag("unit")
class FolderIngestTest {

    @TempDir
    Path tmp;

    Path input;
    IngestHarness harness;

    @BeforeEach
    void setUp() throws IOException {
        harness = new IngestHarness(tmp);
        input = Files.createDirectory(tmp.resolve("input"));
    }

    private Path put(String relative, String content) throws IOException {
        Path file = input.resolve(relative);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }

    private IngestResult walk() {
        return harness.ingestFolder(input, IngestHarness.limits());
    }

    private Set<String> skipped() {
        return new TreeSet<>(harness.store.skipped());
    }

    private Map<String, String> snapshot() throws IOException {
        Map<String, String> state = new TreeMap<>();
        try (Stream<Path> all = Files.walk(input)) {
            for (Path path : (Iterable<Path>) all::iterator) {
                var attributes = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                state.put(input.relativize(path).toString(), attributes.size() + ":" + attributes.lastModifiedTime());
            }
        }
        return state;
    }

    // ---- a plain folder ------------------------------------------------------------------------

    @Test
    void givenAFolder_whenWalked_thenTheFilesAreArtifactsInTheOrdinalOrderOfTheirPaths() throws IOException {
        put("b.txt", "bb");
        put("a/z.txt", "z");
        put("a.txt", "aaa");
        put("a/b/c.txt", "");
        put("A.txt", "upper");
        put("dir with space/x", "x");
        put(".hidden", "h");
        put("é.txt", "accent");
        Files.createDirectory(input.resolve("empty-dir"));

        try (IngestResult result = walk()) {
            assertEquals(
                    List.of(".hidden", "A.txt", "a.txt", "a/b/c.txt", "a/z.txt", "b.txt", "dir with space/x", "é.txt"),
                    harness.store.paths());
            assertEquals(3, harness.store.sizeOf("a.txt"));
            assertEquals(0, harness.store.sizeOf("a/b/c.txt"));
            assertEquals(8, result.artifacts());
            assertEquals(input, result.root());
            assertEquals(0, result.bytesWritten());
            assertFalse(result.incomplete());
            assertEquals(List.of(), harness.store.codes());
        }
        assertTrue(Files.isDirectory(input), "closing the result of a folder deletes nothing");
        assertTrue(Files.exists(input.resolve("a.txt")));
        assertFalse(Files.exists(harness.folders.folderOf(IngestHarness.RUN)), "a folder is read in place");
    }

    @Test
    void givenAnyListingChunk_whenWalked_thenTheResultIsTheSame() throws IOException {
        for (String name : List.of("a", "a.txt", "a-b", "a0", "b", "B", "z/y", "z/x/w", "a/1", "a/2", "a/10", "é", "😀", "Ａ")) {
            put(name.equals("a") ? "a/0" : name, name);
        }
        List<String> reference = null;
        for (int chunk : new int[] {1, 2, 3, 5, 10_000}) {
            IngestHarness again = new IngestHarness(tmp.resolve("again" + chunk));
            try (IngestResult result = again.ingestFolder(input, IngestHarness.limits().withListingChunk(chunk))) {
                // the chunk of the root, and at most the floor of each directory below it (here a path has 2 of them)
                int bound = chunk + 2 * Math.min(FolderWalker.FLOOR, chunk);
                assertTrue(result.footprint().largestListing() <= bound, "the listing held " + result.footprint().largestListing());
                if (reference == null) {
                    reference = again.store.paths();
                }
                assertEquals(reference, again.store.paths(), "chunk " + chunk);
            }
        }
        List<String> sorted = new ArrayList<>(reference);
        sorted.sort(io.shipcheck.backend.core.Text::compareCodePoints);
        assertEquals(sorted, reference, "ordinal order by code point: the emoji sorts after U+FF21");
    }

    @Test
    void givenAFolderThatIsWalkedTwice_whenCompared_thenTheResultsAreEqualAndNothingChanged() throws IOException {
        put("one.txt", "1");
        put("sub/two.txt", "22");
        Files.createSymbolicLink(input.resolve("link"), Path.of("one.txt"));
        Map<String, String> before = snapshot();

        walk().close();
        List<String> paths = new ArrayList<>(harness.store.paths());
        List<NewFinding> findings = new ArrayList<>(harness.store.findings);
        IngestHarness second = new IngestHarness(tmp.resolve("second"));
        second.ingestFolder(input, IngestHarness.limits()).close();

        assertEquals(paths, second.store.paths());
        assertEquals(findings, second.store.findings);
        assertEquals(before, snapshot(), "nothing of the folder was created, changed or deleted");
    }

    @Test
    void givenAnEmptyFolder_whenWalked_thenTheInputIsEmpty() throws IOException {
        Files.createDirectory(input.resolve("only-a-folder"));

        try (IngestResult result = walk()) {
            assertEquals(List.of(CoreModule.INPUT_EMPTY), harness.store.codes());
            assertEquals(0, result.artifacts());
        }
    }

    // ---- links ---------------------------------------------------------------------------------

    @Test
    void givenLinksOfEveryKind_whenWalked_thenNoneIsFollowedAndEachIsSkipped() throws IOException {
        put("a.txt", "a");
        put("real/inside.txt", "inside");
        Files.createSymbolicLink(input.resolve("file-link"), Path.of("a.txt"));
        Files.createSymbolicLink(input.resolve("dir-link"), Path.of("real"));
        Files.createSymbolicLink(input.resolve("real/up"), Path.of(".."));
        Files.createSymbolicLink(input.resolve("dangling"), Path.of("nowhere"));
        Files.createSymbolicLink(input.resolve("absolute"), tmp);
        Files.createSymbolicLink(input.resolve("self"), Path.of("self"));

        try (IngestResult result = walk()) {
            assertEquals(List.of("a.txt", "real/inside.txt"), harness.store.paths());
            assertEquals(
                    new TreeSet<>(List.of(
                            "symlink:file-link",
                            "symlink:dir-link",
                            "symlink:real/up",
                            "symlink:dangling",
                            "symlink:absolute",
                            "symlink:self")),
                    skipped());
            assertEquals("low", harness.store.findings.get(0).severity());
            assertEquals(6, result.skippedEntries());
        }
    }

    @Test
    void givenARootThatIsALink_whenWalked_thenTheUsersOwnLinkIsFollowed() throws IOException {
        put("a.txt", "a");
        Path link = Files.createSymbolicLink(tmp.resolve("shortcut"), input);

        try (IngestResult result = harness.ingestFolder(link, IngestHarness.limits())) {
            assertEquals(List.of("a.txt"), harness.store.paths());
            assertEquals(link, result.root());
        }
    }

    @Test
    void givenADirectoryThatIsItsOwnAncestorByKey_whenWalked_thenTheLoopIsBroken() throws IOException {
        put("a/file.txt", "f");
        ScriptedFileSystem scripted = new ScriptedFileSystem();
        Object rootKey = scripted.real.statRoot(input).key();
        scripted.keyOf.put("a", rootKey);
        harness.fileSystem = scripted;

        try (IngestResult result = walk()) {
            assertEquals(List.of(), harness.store.paths());
            assertEquals(Set.of("symlink:a"), skipped());
        }
    }

    // ---- special files -------------------------------------------------------------------------

    @Test
    void givenAPipeAndASocket_whenWalked_thenTheyAreSkippedWithoutBeingOpened() throws Exception {
        put("a.txt", "a");
        boolean made;
        try {
            Process mkfifo = new ProcessBuilder("mkfifo", input.resolve("pipe").toString()).redirectErrorStream(true).start();
            made = mkfifo.waitFor(10, TimeUnit.SECONDS) && mkfifo.exitValue() == 0;
        } catch (IOException notInstalled) {
            made = false;
        }
        assertTrue(made, "mkfifo must be in the image of the tests (coreutils): the test proves a pipe is never opened");
        try (ServerSocketChannel socket = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            socket.bind(UnixDomainSocketAddress.of(input.resolve("socket")));

            assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
                try (IngestResult result = walk()) {
                    assertEquals(List.of("a.txt"), harness.store.paths());
                    assertEquals(new TreeSet<>(List.of("special_file:pipe", "special_file:socket")), skipped());
                }
            });
        }
    }

    // ---- names ---------------------------------------------------------------------------------

    @Test
    void givenNamesThatAreLegalOnLinux_whenWalked_thenTheyAreNeverSkipped() throws IOException {
        put("a:b.txt", "colon");
        put("Foo.png", "upper");
        put("foo.png", "lower");
        put("trailing.", "dot");
        put("CON", "reserved");
        put("what?.txt", "question");

        try (IngestResult result = walk()) {
            assertEquals(6, result.artifacts());
            assertEquals(Set.of(), skipped());
        }
    }

    @Test
    void givenANameWithTheReplacementCharacter_whenWalked_thenItIsSkippedAsInvalid() throws IOException {
        put("good.txt", "g");
        put("bad�name.txt", "b");

        try (IngestResult result = walk()) {
            assertEquals(List.of("good.txt"), harness.store.paths());
            assertEquals(Set.of("invalid_name:bad�name.txt"), skipped());
        }
    }

    @Test
    void givenNamesThatCannotBeStoredAsText_whenChecked_thenTheyAreUnusable() {
        assertTrue(FolderWalker.unusableName("a\uD800b"));
        assertTrue(FolderWalker.unusableName("\uDC00"));
        assertTrue(FolderWalker.unusableName("x�"));
        assertFalse(FolderWalker.unusableName("fine"));
        assertFalse(FolderWalker.unusableName("😀"));
        assertFalse(FolderWalker.unusableName("a\u0001b"), "a control character is a legal name; the sink cleans the findings");
    }

    // ---- limits --------------------------------------------------------------------------------

    @Test
    void givenLongPathsAndDeepFolders_whenWalked_thenThePerEntryLimitsSkipThem() throws IOException {
        put("short.txt", "s");
        put("a/b.txt", "ab");
        put("a/b/c.txt", "abc");
        put("long/" + "x".repeat(30), "l");
        put("long/" + "y".repeat(24), "l");
        IngestLimits limits = IngestHarness.limits().withMaxPathLength(30).withMaxDepth(1);

        try (IngestResult result = harness.ingestFolder(input, limits)) {
            assertEquals(List.of("a/b.txt", "long/" + "y".repeat(24), "short.txt"), harness.store.paths());
            assertEquals(
                    new TreeSet<>(List.of("too_deep:a/b", "path_too_long:long/" + "x".repeat(30))),
                    skipped());
            assertEquals(2, result.skippedEntries());
        }
    }

    @Test
    void givenAFolderNestedToTheDepthLimit_whenWalked_thenTheFileAtTheLimitIsKeptAndTheNextFolderIsSkipped() throws IOException {
        put("l1/l2/at-limit.txt", "x");
        put("l1/l2/l3/over.txt", "x");
        IngestLimits limits = IngestHarness.limits().withMaxDepth(2);

        try (IngestResult result = harness.ingestFolder(input, limits)) {
            assertEquals(List.of("l1/l2/at-limit.txt"), harness.store.paths());
            assertEquals(Set.of("too_deep:l1/l2/l3"), skipped());
        }
    }

    @Test
    void givenMoreEntriesThanTheLimit_whenWalked_thenTheWalkStopsAndTheInputIsIncomplete() throws IOException {
        for (int i = 0; i < 6; i++) {
            put("f" + i + ".txt", "x");
        }
        Files.createDirectory(input.resolve("a-dir"));
        IngestLimits limits = IngestHarness.limits().withMaxFiles(4);

        try (IngestResult result = harness.ingestFolder(input, limits)) {
            assertEquals(List.of("f0.txt", "f1.txt", "f2.txt", "f3.txt"), harness.store.paths());
            assertTrue(result.incomplete());
            assertEquals(List.of(CoreModule.FILES_LIMIT_EXCEEDED), harness.store.codes());
            assertEquals("{\"maxFiles\":4}", harness.store.finding(CoreModule.FILES_LIMIT_EXCEEDED).paramsJson());
        }
    }

    @Test
    void givenSkippedEntriesAmongTheFiles_whenTheLimitIsCounted_thenTheyCountToo() throws IOException {
        put("a.txt", "a");
        Files.createSymbolicLink(input.resolve("b-link"), Path.of("a.txt"));
        put("c.txt", "c");
        put("d.txt", "d");
        IngestLimits limits = IngestHarness.limits().withMaxFiles(3);

        try (IngestResult result = harness.ingestFolder(input, limits)) {
            assertEquals(List.of("a.txt", "c.txt"), harness.store.paths());
            assertTrue(result.incomplete());
        }
    }

    // ---- stopping ------------------------------------------------------------------------------

    @Test
    void givenACancellationDuringTheWalk_whenWalking_thenTheCauseIsInterrupted() throws IOException {
        for (int i = 0; i < 30; i++) {
            put("d" + (i % 3) + "/f" + i + ".txt", "x");
        }
        AtomicInteger calls = new AtomicInteger();
        IngestLimits limits = IngestHarness.limits();

        IngestFailure failure = assertThrows(
                IngestFailure.class,
                () -> harness.service()
                        .ingest(IngestHarness.RUN, InputKind.FOLDER, input, limits, () -> calls.incrementAndGet() > 25, harness.deadline(limits)));

        assertEquals(IngestFailure.Cause.INTERRUPTED, failure.reason());
        assertTrue(Files.exists(input.resolve("d0/f0.txt")));
    }

    @Test
    void givenTheTimeBudgetEndsDuringTheWalk_whenWalking_thenTheCauseIsTimeout() throws IOException {
        for (int i = 0; i < 20; i++) {
            put("f" + i + ".txt", "x");
        }
        AtomicInteger calls = new AtomicInteger();
        IngestLimits limits = IngestHarness.limits();

        IngestFailure failure = assertThrows(
                IngestFailure.class,
                () -> harness.service()
                        .ingest(
                                IngestHarness.RUN,
                                InputKind.FOLDER,
                                input,
                                limits,
                                () -> {
                                    if (calls.incrementAndGet() == 27) {
                                        harness.clock.advance(Duration.ofHours(1));
                                    }
                                    return false;
                                },
                                harness.deadline(limits)));

        assertEquals(IngestFailure.Cause.TIMEOUT, failure.reason());
        List<String> all = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            all.add("f" + i + ".txt");
        }
        all.sort(io.shipcheck.backend.core.Text::compareCodePoints);
        int found = harness.store.artifacts.size();
        assertTrue(found > 0 && found < 20, "the entries read before the time ran out stay: " + found);
        assertEquals(all.subList(0, found), harness.store.paths(), "the batch being filled is stored too");
    }

    // ---- races and unreadable parts ------------------------------------------------------------

    @Test
    void givenANameThatVanishesAndAFolderThatCannotBeListed_whenWalked_thenEachIsSkippedAsUnreadableAndTheWalkGoesOn() throws IOException {
        put("a.txt", "a");
        put("gone.txt", "g");
        put("locked/inside.txt", "i");
        put("z.txt", "z");
        ScriptedFileSystem scripted = new ScriptedFileSystem();
        scripted.vanishing.add("gone.txt");
        scripted.unlistable.add("locked");
        harness.fileSystem = scripted;

        try (IngestResult result = walk()) {
            assertEquals(List.of("a.txt", "z.txt"), harness.store.paths());
            assertEquals(new TreeSet<>(List.of("unreadable:gone.txt", "unreadable:locked")), skipped());
            assertEquals("medium", harness.store.findings.get(0).severity());
        }
    }

    @Test
    void givenARootThatCannotBeListed_whenWalked_thenTheRunFailsAsInputUnavailable() throws IOException {
        put("a.txt", "a");
        ScriptedFileSystem scripted = new ScriptedFileSystem();
        scripted.unlistable.add(input.getFileName().toString());
        harness.fileSystem = scripted;

        IngestFailure failure = assertThrows(IngestFailure.class, this::walk);

        assertEquals(IngestFailure.Cause.INPUT_UNAVAILABLE, failure.reason());
    }

    @Test
    void givenARootThatCannotBeStatted_whenWalked_thenTheRunFailsAsInputUnavailable() {
        ScriptedFileSystem scripted = new ScriptedFileSystem();
        scripted.rootFails = true;
        harness.fileSystem = scripted;

        assertEquals(IngestFailure.Cause.INPUT_UNAVAILABLE, assertThrows(IngestFailure.class, this::walk).reason());
    }

    @Test
    void givenAFolderThatTurnsUnreadableLater_whenListedInChunks_thenTheRestOfThatFolderIsReportedUnreadable() throws IOException {
        for (int i = 0; i < 5; i++) {
            put("sub/f" + i + ".txt", "x");
        }
        ScriptedFileSystem scripted = new ScriptedFileSystem();
        scripted.failListingFromPass = 2;
        harness.fileSystem = scripted;

        try (IngestResult result = harness.ingestFolder(input, IngestHarness.limits().withListingChunk(2))) {
            assertEquals(List.of("sub/f0.txt", "sub/f1.txt"), harness.store.paths());
            assertEquals(Set.of("unreadable:sub"), skipped());
        }
    }

    /**
     * docs/api.md ("Folder") skips links, reparse points and special files; a mount point is none of them, and walking
     * what the user has mounted inside the folder is the user's choice. Only a directory that is its own ancestor
     * (a loop) is refused, which {@code givenADirectoryThatIsItsOwnAncestorByKey_whenWalked_thenTheLoopIsBroken}
     * shows.
     */
    @Test
    void givenADirectoryThatIsAMountPointOfAnotherFileSystem_whenWalked_thenItIsAnOrdinaryDirectory() throws IOException {
        put("same/a.txt", "a");
        put("mounted/b.txt", "b");
        ScriptedFileSystem scripted = new ScriptedFileSystem();
        scripted.keyOf.put("mounted", "another-file-system:2");
        harness.fileSystem = scripted;

        try (IngestResult result = walk()) {
            assertEquals(List.of("mounted/b.txt", "same/a.txt"), harness.store.paths());
            assertEquals(Set.of(), skipped());
        }
    }

    @Test
    void givenADeviceOrOtherKind_whenWalked_thenItIsASpecialFile() throws IOException {
        put("a.txt", "a");
        put("dev", "device");
        ScriptedFileSystem scripted = new ScriptedFileSystem();
        scripted.kindOf.put("dev", Kind.OTHER);
        harness.fileSystem = scripted;

        try (IngestResult result = walk()) {
            assertEquals(List.of("a.txt"), harness.store.paths());
            assertEquals(Set.of("special_file:dev"), skipped());
        }
    }

    @Test
    void givenAFileStatNeverOpensIt_whenTheFileSystemInterfaceIsUsed_thenItHasNoWayToOpenOne() {
        assertEquals(
                Set.of("children", "stat", "statRoot"),
                java.util.Arrays.stream(FolderFileSystem.class.getDeclaredMethods())
                        .filter(method -> !method.isSynthetic())
                        .filter(method -> java.lang.reflect.Modifier.isAbstract(method.getModifiers()))
                        .map(java.lang.reflect.Method::getName)
                        .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void givenTheKindsTheSystemReports_whenClassified_thenAWindowsReparsePointIsALink() {
        assertEquals(Kind.LINK, FolderFileSystem.kindOf(true, false, false, false, false));
        assertEquals(Kind.LINK, FolderFileSystem.kindOf(false, true, false, true, true), "a junction is a directory and other");
        assertEquals(Kind.DIRECTORY, FolderFileSystem.kindOf(false, true, false, false, true));
        assertEquals(Kind.DIRECTORY, FolderFileSystem.kindOf(false, true, false, true, false), "on Linux other is not a link");
        assertEquals(Kind.FILE, FolderFileSystem.kindOf(false, false, true, false, false));
        assertEquals(Kind.OTHER, FolderFileSystem.kindOf(false, false, false, true, false));
        assertEquals(Kind.LINK, FolderFileSystem.kindOf(false, false, false, true, true));
    }

    @Test
    void givenAFolderTheUserCannotRead_whenWalked_thenItIsUnreadableNotAFailure() throws IOException {
        assertNotEquals(
                "root",
                System.getProperty("user.name"),
                "permissions do not apply to root: the tests run as the unprivileged user of the image");
        put("a.txt", "a");
        put("locked/inside.txt", "i");
        Path locked = input.resolve("locked");
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));
        try {
            try (IngestResult result = walk()) {
                assertEquals(List.of("a.txt"), harness.store.paths());
                assertEquals(Set.of("unreadable:locked"), skipped());
            }
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"));
        }
    }

    // ---- memory --------------------------------------------------------------------------------

    @Test
    void givenADirectoryOfThousandsOfNames_whenWalked_thenTheListingHoldsOneChunkAndTheOrderIsExact() {
        int count = 120_000;
        harness.fileSystem = new SyntheticFileSystem(count);
        IngestLimits limits = IngestHarness.limits().withMaxFiles(count).withListingChunk(10_000).withBatchSize(500);

        try (IngestResult result = harness.ingestFolder(input, limits)) {
            assertEquals(count, result.artifacts());
            assertEquals(10_000, result.footprint().largestListing());
            assertEquals(500, result.footprint().largestBatch());
            List<String> paths = harness.store.paths();
            for (int i = 0; i < count; i += 997) {
                assertEquals(String.format("f%07d", i), paths.get(i));
            }
            assertEquals(String.format("f%07d", count - 1), paths.get(count - 1));
        }
    }

    /**
     * The chunks of the directories being walked are alive together: a path 6 directories deep, every directory with
     * 500 entries and a chunk of 300, holds the chunk of the root and the floor of each directory below it, not 7
     * chunks. The same walk where every directory takes a whole chunk is the control.
     */
    @Test
    void givenSixLevelsOfFiveHundredEntries_whenWalked_thenTheNamesHeldAreOneChunkPlusTheFloorOfEveryLevel() {
        IngestLimits limits = IngestHarness.limits().withMaxFiles(3_000).withListingChunk(300);

        assertEquals(300 + 6 * FolderWalker.FLOOR, largestListingOfNested(6, 500, limits, FolderWalker.FLOOR));
        assertEquals(7 * 300, largestListingOfNested(6, 500, limits, 300), "the control: a whole chunk for each directory");
    }

    private int largestListingOfNested(int levels, int width, IngestLimits limits, int floor) {
        IngestSession session = new IngestSession(
                IngestHarness.RUN,
                limits,
                harness.cancelled::get,
                harness.deadline(limits),
                harness.clock,
                harness.store,
                io.shipcheck.backend.core.RunFindingSink.forIngestion(new CoreModule().descriptor()));
        new FolderWalker(new NestedFileSystem(levels, width), session, floor).walk(input);
        session.finish();
        assertEquals(3_000, session.artifacts(), "the walk went on to the entry limit");
        return session.footprint().largestListing();
    }

    /**
     * A root that holds little leaves most of the budget to the directories below it: 10 entries in the root and a
     * chunk of 1,000 let a directory below take 990, and the ones under that the floor.
     */
    @Test
    void givenARootThatHoldsLittle_whenADirectoryBelowIsWalked_thenItTakesWhatTheAncestorsLeft() {
        IngestLimits limits = IngestHarness.limits().withMaxFiles(2_000).withListingChunk(1_000);

        // 10 entries in the root, 990 for the directory below it (it has 1,000), the floor for the files below that
        int largest = largestListingOfTwoLevels(limits, 10, 1_000);

        assertEquals(10 + 990, largest);
    }

    private int largestListingOfTwoLevels(IngestLimits limits, int rootWidth, int width) {
        FolderFileSystem fileSystem = new FolderFileSystem() {
            private int rootComponents;

            @Override
            public void children(Path directory, Consumer<Path> each) {
                int depth = directory.getNameCount() - rootComponents;
                int count = depth == 0 ? rootWidth : width;
                String kind = depth == 0 ? "d" : "f";
                for (int i = 0; i < count; i++) {
                    each.accept(directory.resolve(NestedFileSystem.name(kind.charAt(0), i)));
                }
            }

            @Override
            public Stat stat(Path path) {
                return path.getFileName().toString().startsWith("d")
                        ? new Stat(Kind.DIRECTORY, 0, null)
                        : new Stat(Kind.FILE, 1, null);
            }

            @Override
            public Stat statRoot(Path path) {
                rootComponents = path.getNameCount();
                return new Stat(Kind.DIRECTORY, 0, null);
            }
        };
        IngestSession session = new IngestSession(
                IngestHarness.RUN,
                limits,
                harness.cancelled::get,
                harness.deadline(limits),
                harness.clock,
                harness.store,
                io.shipcheck.backend.core.RunFindingSink.forIngestion(new CoreModule().descriptor()));
        new FolderWalker(fileSystem, session).walk(input);
        session.finish();
        return session.footprint().largestListing();
    }

    // ---- names that read the same --------------------------------------------------------------

    /**
     * Names that are not text (bytes no encoding decodes) all read U+FFFD, so two different entries of one directory
     * can have the same name as text; the order of their paths tells them apart. Without it the pass that ended with
     * the first of them took the second for "already handled" and lost it.
     */
    @Test
    @Tag("regression")
    void regression_twoEntriesWithTheSameNameAsTextAreBothKeptWhateverTheChunkBoundary() {
        for (int chunk : new int[] {1, 2, 3, 4, 10}) {
            IngestHarness again = new IngestHarness(tmp.resolve("tie" + chunk));
            TiedFileSystem tied = new TiedFileSystem(input);
            again.fileSystem = tied;

            try (IngestResult result = again.ingestFolder(input, IngestHarness.limits().withListingChunk(chunk))) {
                assertEquals(List.of("a", "tied", "tied", "z"), again.store.paths(), "chunk " + chunk);
                assertEquals(
                        List.of(1L, 11L, 22L, 1L),
                        again.store.artifacts.stream().map(a -> a.sizeBytes()).toList(),
                        "the two tied entries are different entries, in the order of their paths (chunk " + chunk + ")");
            }
        }
    }

    /** A directory of {@code a}, two entries both named {@code tied} (two different paths), and {@code z}. */
    private static final class TiedFileSystem implements FolderFileSystem {
        private final Path first;
        private final Path second;
        private final Path a;
        private final Path z;

        TiedFileSystem(Path root) {
            this.a = root.resolve("a");
            this.first = root.resolve("tied");
            this.second = root.resolve("tied");
            this.z = root.resolve("z");
        }

        @Override
        public void children(Path directory, Consumer<Path> each) {
            each.accept(z);
            each.accept(second);
            each.accept(a);
            each.accept(first);
        }

        @Override
        public Stat stat(Path path) {
            long size = path == first ? 11 : path == second ? 22 : 1;
            return new Stat(Kind.FILE, size, null);
        }

        @Override
        public Stat statRoot(Path path) {
            return new Stat(Kind.DIRECTORY, 0, null);
        }

        @Override
        public int tieBreak(Path x, Path y) {
            return Integer.compare(rank(x), rank(y));
        }

        private int rank(Path path) {
            return path == first ? 0 : path == second ? 1 : 2;
        }
    }

    // ---- fakes ---------------------------------------------------------------------------------

    /** The real file system with the races and kinds a test container cannot produce, set by file name. */
    private static final class ScriptedFileSystem implements FolderFileSystem {
        final FolderFileSystem real = FolderFileSystem.real(false);
        final Set<String> vanishing = new HashSet<>();
        final Set<String> unlistable = new HashSet<>();
        final Map<String, Object> keyOf = new HashMap<>();
        final Map<String, Kind> kindOf = new HashMap<>();
        boolean rootFails;
        int failListingFromPass;
        private int passes;

        @Override
        public void children(Path directory, Consumer<Path> each) throws IOException {
            if (unlistable.contains(directory.getFileName().toString())) {
                throw new AccessDeniedException(directory.toString());
            }
            if (failListingFromPass > 0 && directory.getFileName().toString().equals("sub") && ++passes >= failListingFromPass) {
                throw new AccessDeniedException(directory.toString());
            }
            real.children(directory, each);
        }

        @Override
        public Stat stat(Path path) throws IOException {
            String name = path.getFileName().toString();
            if (vanishing.contains(name)) {
                throw new NoSuchFileException(path.toString());
            }
            Stat stat = real.stat(path);
            return new Stat(
                    kindOf.getOrDefault(name, stat.kind()),
                    stat.size(),
                    keyOf.getOrDefault(name, stat.key()));
        }

        @Override
        public Stat statRoot(Path path) throws IOException {
            if (rootFails) {
                throw new IllegalStateException("scripted failure");
            }
            return real.statRoot(path);
        }
    }
}
