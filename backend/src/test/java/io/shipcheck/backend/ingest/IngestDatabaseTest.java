package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.db.DatabaseException;
import io.shipcheck.backend.db.Transactions;
import io.shipcheck.backend.ingest.ZipBytes.Spec;
import io.shipcheck.backend.model.ArtifactRepository;
import io.shipcheck.backend.model.ArtifactRepository.NewArtifact;
import io.shipcheck.backend.model.FindingRepository;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The ingestion with the real repositories against PostgreSQL: what is stored for a folder and for a zip, that the
 * findings of {@code core} (including names that are not valid inventory paths) fit the schema, and that a database
 * that refuses a batch fails the run as {@code internal} without leaving a folder.
 */
@Tag("integration")
class IngestDatabaseTest {

    private static ThrowawayDatabase db;
    private static Transactions transactions;
    private static Fixtures fixtures;

    @TempDir
    Path tmp;

    UUID run;
    IngestService service;
    WorkFolders folders;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
        transactions = db.transactions();
        fixtures = db.fixtures();
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    @BeforeEach
    void freshRun() {
        fixtures.reset();
        fixtures.module(CoreModule.ID, CoreModule.VERSION);
        UUID project = fixtures.project("Moonlit Courier", "2026-12-15T14:03:22.418Z");
        run = fixtures.run(project, "running", "2026-12-15T14:05:00.000Z");
        folders = new WorkFolders(tmp.resolve("work"));
        service = new IngestService(
                new ArtifactRepository(transactions), new FindingRepository(transactions), folders, new CoreModule());
    }

    private IngestResult ingest(InputKind kind, Path input) {
        IngestLimits limits = IngestLimits.DEFAULTS.withMinFreeBytes(0);
        return service.ingest(run, kind, input, limits, () -> false, IngestService.deadline(Clock.systemUTC().instant(), limits));
    }

    private Path zip(Spec... specs) throws IOException {
        ZipBytes zip = new ZipBytes();
        for (Spec spec : specs) {
            zip.add(spec);
        }
        return zip.writeTo(tmp.resolve("input.zip"));
    }

    // ---- what is stored ------------------------------------------------------------------------

    @Test
    void givenAFolder_whenIngested_thenItsFilesAreArtifactsOfTheRunAndItsLinksAreFindingsOfCore() throws Exception {
        Path input = Files.createDirectory(tmp.resolve("input"));
        Files.createDirectories(input.resolve("sub"));
        Files.writeString(input.resolve("a.txt"), "aaa");
        Files.writeString(input.resolve("sub/b.txt"), "bb");
        Files.createSymbolicLink(input.resolve("link"), Path.of("a.txt"));

        try (IngestResult result = ingest(InputKind.FOLDER, input)) {
            assertEquals(2, result.artifacts());
        }

        assertEquals(List.of("a.txt:3", "sub/b.txt:2"), db.column("SELECT path || ':' || size_bytes FROM artifact WHERE run_id = ? ORDER BY path", run));
        assertEquals(
                List.of("core|core.entry_skipped|low|link|{\"skipReason\": \"symlink\"}"),
                db.column(
                        "SELECT module_id || '|' || code || '|' || severity || '|' || path || '|' || params::text FROM finding WHERE run_id = ?",
                        run));
        assertTrue(Files.exists(input.resolve("a.txt")));
    }

    @Test
    void givenAZipWithHostileNames_whenIngested_thenTheFindingsFitTheSchemaAndTheOtherEntriesAreStored() throws Exception {
        Path input = zip(
                Spec.text("good/file.txt", "g"),
                Spec.text("../slip.txt", "x"),
                Spec.text("a\0b\u0001c.txt", "x"),
                Spec.text("CON", "x"),
                Spec.text("a/B.txt", "x"),
                Spec.text("A/b.TXT", "x"),
                Spec.text("x".repeat(1100), "x").name(("x".repeat(1100) + "\u0001").getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                Spec.text("日本語.txt", "unicode").utf8(),
                Spec.text("secret.bin", "x").encrypted());

        try (IngestResult result = ingest(InputKind.ZIP, input)) {
            assertEquals(3, result.artifacts());
            assertEquals(6, result.skippedEntries());
        }

        assertEquals(List.of("a/B.txt", "good/file.txt", "日本語.txt"), db.column("SELECT path FROM artifact WHERE run_id = ? ORDER BY path", run));
        assertEquals(
                List.of(
                        "duplicate_name|A/b.TXT",
                        "encrypted|secret.bin",
                        "invalid_name|CON",
                        "invalid_name|a�" + "b�c.txt",
                        "invalid_name|" + "x".repeat(1024),
                        "path_traversal|null"),
                db.column(
                        "SELECT params->>'skipReason' || '|' || coalesce(path, 'null') FROM finding WHERE run_id = ? AND code = 'core.entry_skipped' ORDER BY params->>'skipReason', path",
                        run));
        assertEquals(0, db.count("SELECT count(*) FROM finding WHERE run_id = ? AND module_id <> 'core'", run));
        assertTrue(Files.notExists(folders.folderOf(run)), "closing the result deleted the extracted files");
    }

    @Test
    void givenMoreSkippedEntriesThanTheCap_whenIngested_thenTheTruncationFindingIsStored() throws Exception {
        Spec[] specs = new Spec[1005];
        for (int i = 0; i < specs.length; i++) {
            specs[i] = Spec.stored(String.format("e%04d.bin", i), new byte[0]).encrypted();
        }

        try (IngestResult result = ingest(InputKind.ZIP, zip(specs))) {
            assertEquals(1005, result.skippedEntries());
        }

        assertEquals(1000, db.count("SELECT count(*) FROM finding WHERE run_id = ? AND code = 'core.entry_skipped'", run));
        assertEquals(
                "{\"dropped\": 5, \"findingCode\": \"core.entry_skipped\", \"keptPerCode\": 1000}",
                db.scalar("SELECT params::text FROM finding WHERE run_id = ? AND code = 'core.findings_truncated'", run));
        assertEquals(1, db.count("SELECT count(*) FROM finding WHERE run_id = ? AND code = 'core.input_empty'", run));
    }

    @Test
    void givenAFolderOfManyFiles_whenIngested_thenEveryArtifactIsStoredInBatches() throws Exception {
        Path input = Files.createDirectory(tmp.resolve("many"));
        for (int d = 0; d < 20; d++) {
            Path dir = Files.createDirectory(input.resolve("d" + d));
            for (int f = 0; f < 600; f++) {
                Files.createFile(dir.resolve("f" + f + ".bin"));
            }
        }

        try (IngestResult result = ingest(InputKind.FOLDER, input)) {
            assertEquals(12_000, result.artifacts());
            assertEquals(500, result.footprint().largestBatch());
        }

        assertEquals(12_000, db.count("SELECT count(*) FROM artifact WHERE run_id = ?", run));
        assertEquals("d0/f0.bin", db.scalar("SELECT min(path) FROM artifact WHERE run_id = ?", run));
    }

    @Test
    void givenAnEmptyInput_whenIngested_thenOnlyTheInputEmptyFindingIsStored() throws Exception {
        try (IngestResult result = ingest(InputKind.FOLDER, Files.createDirectory(tmp.resolve("empty")))) {
            assertEquals(0, result.artifacts());
        }

        assertEquals(List.of("core.input_empty|medium|{}"), db.column("SELECT code || '|' || severity || '|' || params::text FROM finding WHERE run_id = ?", run));
    }

    // ---- the repositories ----------------------------------------------------------------------

    @Test
    void givenABatchWithARepeatedPath_whenStored_thenNothingOfTheBatchIsStored() throws SQLException {
        ArtifactRepository artifacts = new ArtifactRepository(transactions);

        assertThrows(
                DatabaseException.class,
                () -> artifacts.insertAll(run, List.of(new NewArtifact("a", 1), new NewArtifact("b", 2), new NewArtifact("a", 3))));

        assertEquals(0, db.count("SELECT count(*) FROM artifact WHERE run_id = ?", run));
    }

    @Test
    void givenEmptyBatches_whenStored_thenNothingHappens() throws SQLException {
        new ArtifactRepository(transactions).insertAll(run, List.of());
        new FindingRepository(transactions).insertAll(run, CoreModule.ID, List.of());

        assertEquals(0, db.count("SELECT count(*) FROM artifact WHERE run_id = ?", run));
        assertEquals(0, db.count("SELECT count(*) FROM finding WHERE run_id = ?", run));
    }

    @Test
    void givenFindingsWithAndWithoutLinesAndExcerpts_whenStored_thenTheyComeBackAsGiven() throws SQLException {
        new FindingRepository(transactions)
                .insertAll(
                        run,
                        CoreModule.ID,
                        List.of(
                                new NewFinding("core.input_empty", "medium", "{}", null, null, null),
                                new NewFinding("core.entry_skipped", "low", "{\"skipReason\":\"symlink\"}", "a/b", 7, "ex")));

        assertEquals(
                List.of("core.entry_skipped|a/b|7|ex", "core.input_empty|null|null|null"),
                db.column(
                        "SELECT code || '|' || coalesce(path, 'null') || '|' || coalesce(line::text, 'null') || '|' || coalesce(excerpt, 'null') FROM finding WHERE run_id = ? ORDER BY code",
                        run));
    }

    // ---- a database that refuses ---------------------------------------------------------------

    @Test
    void givenARunThatDoesNotExist_whenIngested_thenTheCauseIsInternalAndNoFolderIsLeft() throws Exception {
        UUID missing = UUID.randomUUID();
        Path input = zip(Spec.text("a.txt", "a"));
        IngestLimits limits = IngestLimits.DEFAULTS.withMinFreeBytes(0);

        IngestFailure failure = assertThrows(
                IngestFailure.class,
                () -> service.ingest(missing, InputKind.ZIP, input, limits, () -> false, IngestService.deadline(Clock.systemUTC().instant(), limits)));

        assertEquals(IngestFailure.Cause.INTERNAL, failure.reason());
        assertTrue(Files.notExists(folders.folderOf(missing)));
        assertEquals(0, db.count("SELECT count(*) FROM artifact"));
    }

    @Test
    void givenTheCoreModuleRowIsMissing_whenIngested_thenTheCauseIsInternal() throws Exception {
        db.execute("DELETE FROM module");
        Path input = Files.createDirectory(tmp.resolve("one"));
        Files.createSymbolicLink(input.resolve("link"), Path.of("nowhere"));

        IngestFailure failure = assertThrows(IngestFailure.class, () -> ingest(InputKind.FOLDER, input));

        assertEquals(IngestFailure.Cause.INTERNAL, failure.reason());
    }
}
