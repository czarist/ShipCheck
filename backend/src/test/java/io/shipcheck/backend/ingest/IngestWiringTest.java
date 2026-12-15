package io.shipcheck.backend.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.model.ArtifactRepository;
import io.shipcheck.backend.model.ListQuery;
import io.shipcheck.backend.model.Views.ArtifactView;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The ingestion as the application wires it: configuration properties, the limits bean, the service and the folders. */
@QuarkusTest
@Tag("functional")
class IngestWiringTest {

    @Inject
    IngestConfig config;

    @Inject
    IngestLimits limits;

    @Inject
    IngestService service;

    @Inject
    WorkFolders folders;

    @Inject
    WorkFolderCleaner cleaner;

    @Inject
    ArtifactRepository artifacts;

    @Inject
    DataSource dataSource;

    @TempDir
    Path tmp;

    @Test
    void givenNoConfiguration_whenTheApplicationStarts_thenTheLimitsAreTheDefaultsOfTheContract() {
        assertEquals(IngestLimits.DEFAULTS, limits);
        assertEquals(200_000, config.maxFiles());
        assertEquals(Duration.ofMinutes(30), config.timeout());
        assertEquals(10_000, config.listingChunk());
        assertEquals(500, config.batchSize());
    }

    @Test
    void givenTheTestProfile_whenTheWorkFolderIsAsked_thenItIsUnderTheTemporaryFolderOfTheTests() {
        Path expected = Path.of(
                System.getProperty("java.io.tmpdir"), "shipcheck-test-" + System.getProperty("user.name"), "runs");

        assertTrue(folders.folderOf(UUID.randomUUID()).startsWith(expected.toAbsolutePath().normalize()));
        assertNotNull(cleaner);
    }

    @Test
    void givenTheRealRepositories_whenAFolderIsIngested_thenItsArtifactsAreInTheDatabaseOfTheApplication() throws Exception {
        Fixtures fixtures = new Fixtures(dataSource);
        fixtures.reset();
        fixtures.module(CoreModule.ID, CoreModule.VERSION);
        UUID project = fixtures.project("Moonlit Courier", "2026-12-15T14:03:22.418Z");
        UUID run = fixtures.run(project, "running", "2026-12-15T14:05:00.000Z");
        Path input = Files.createDirectories(tmp.resolve("input/sub"));
        Files.writeString(input.resolve("b.txt"), "bb");
        Files.writeString(tmp.resolve("input/a.txt"), "a");

        try (IngestResult result = service.ingest(
                run,
                InputKind.FOLDER,
                tmp.resolve("input"),
                limits,
                () -> false,
                IngestService.deadline(Clock.systemUTC().instant(), limits))) {
            assertEquals(2, result.artifacts());
        }

        List<String> paths = artifacts
                .list(run, new ListQuery(200, 0, "path", List.of(), List.of(), List.of(), null))
                .orElseThrow()
                .items()
                .stream()
                .map(ArtifactView::path)
                .toList();
        assertEquals(List.of("a.txt", "sub/b.txt"), paths);
    }
}
