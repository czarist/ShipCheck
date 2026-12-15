package io.shipcheck.backend.ingest;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.ingest.ZipBytes.Spec;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * B4a: the ingestion core (docs/api.md "Ingestion"). It has no endpoint yet (B4b adds the worker and the
 * {@code POST}), so the criteria go through the service of the application on its real database and are read back
 * through the read side of the API: the inventory of a folder and of a hostile zip, what is skipped and why, that the
 * input is never modified or executed, that an extraction stays in the work folder (owner only, gone at the end),
 * and how the limits, the cancellation, the deadline and a missing input end the ingestion. Every rule of the entry
 * names, the hardened reader and the memory bound has its own test (see the traceability table of docs/testing.md).
 */
@QuarkusTest
@Tag("acceptance")
class B4aAcceptanceTest {

    @Inject
    IngestService service;

    @Inject
    IngestLimits configured;

    @Inject
    WorkFolders folders;

    @Inject
    DataSource dataSource;

    @TempDir
    Path tmp;

    private UUID run;

    @BeforeEach
    void aRunThatIsIngesting() {
        Fixtures fixtures = new Fixtures(dataSource);
        fixtures.reset();
        fixtures.module(CoreModule.ID, CoreModule.VERSION);
        UUID project = fixtures.project("Moonlit Courier", "2026-12-15T14:03:22.418Z");
        run = fixtures.run(project, "running", "2026-12-15T14:05:00.000Z");
    }

    private IngestLimits limits() {
        // the limits of the application, except the free-space guard (the machine of the test decides it) and the
        // size at which the ratio check starts (a bomb of a few megabytes is enough to prove it)
        return configured.withMinFreeBytes(0).withRatioThresholdBytes(1024 * 1024);
    }

    private IngestResult ingest(InputKind kind, Path input, IngestLimits limits) {
        return service.ingest(run, kind, input, limits, () -> false, IngestService.deadline(Clock.systemUTC().instant(), limits));
    }

    private JsonNode get(String path, String schema) {
        Response response = authed().get(path);
        Contract.assertConforms(response, schema);
        return Contract.json(response.asString());
    }

    private List<String> artifactPaths() {
        List<String> paths = new ArrayList<>();
        get("/api/v1/runs/" + run + "/artifacts?limit=200", "ArtifactList").get("items").forEach(item -> paths.add(item.get("path").asString()));
        return paths;
    }

    /** {@code skipReason:path} of every {@code core.entry_skipped}, as the API shows them, sorted. */
    private List<String> skipped() {
        List<String> out = new ArrayList<>();
        get("/api/v1/runs/" + run + "/findings?limit=200&code=core.entry_skipped", "FindingList").get("items").forEach(item -> {
            JsonNode path = item.get("location").get("path");
            out.add(item.get("params").get("skipReason").asString() + ":" + (path.isNull() ? "null" : path.asString()));
        });
        return out.stream().sorted().toList();
    }

    private static String digestOf(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    /** Everything an analysis must leave alone: names, kinds, link targets, contents, modes and times. */
    private static TreeMap<String, String> snapshot(Path root) throws Exception {
        TreeMap<String, String> state = new TreeMap<>();
        try (Stream<Path> all = Files.walk(root)) {
            for (Path path : (Iterable<Path>) all::iterator) {
                String relative = root.relativize(path).toString();
                if (Files.isSymbolicLink(path)) {
                    state.put(relative, "link->" + Files.readSymbolicLink(path));
                } else if (Files.isDirectory(path)) {
                    state.put(relative, "dir " + PosixFilePermissions.toString(Files.getPosixFilePermissions(path)));
                } else {
                    state.put(relative, "file " + digestOf(path) + " " + PosixFilePermissions.toString(Files.getPosixFilePermissions(path))
                            + " " + Files.getLastModifiedTime(path).toMillis());
                }
            }
        }
        return state;
    }

    private static Set<String> listing(Path directory) throws IOException {
        try (Stream<Path> children = Files.list(directory)) {
            Set<String> names = new TreeSet<>();
            children.forEach(path -> names.add(path.getFileName().toString()));
            return names;
        }
    }

    @Test
    void givenAFolderWithLinksAndAScript_whenIngested_thenItIsTheInventoryOfItsRegularFilesAndNothingIsModifiedOrRun() throws Exception {
        Path input = Files.createDirectories(tmp.resolve("input"));
        Files.createDirectories(input.resolve("Data"));
        Files.writeString(input.resolve("Data/level1.bin"), "one");
        Files.writeString(input.resolve("Data/Level1.BIN"), "ONE-DIFFERENT-CASE");
        Path marker = tmp.resolve("executed.marker");
        Path script = Files.writeString(input.resolve("run.sh"), "#!/bin/sh\ntouch " + marker + "\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.createSymbolicLink(input.resolve("link"), Path.of("Data/level1.bin"));
        Path outside = Files.writeString(tmp.resolve("outside.txt"), "not part of the build");
        Files.createSymbolicLink(input.resolve("escape"), outside);
        TreeMap<String, String> before = snapshot(input);

        try (IngestResult result = ingest(InputKind.FOLDER, input, limits())) {
            assertEquals(3, result.artifacts());
            assertEquals(2, result.skippedEntries());
            assertFalse(result.incomplete());
        }

        assertEquals(List.of("Data/Level1.BIN", "Data/level1.bin", "run.sh"), artifactPaths());
        assertEquals(List.of("symlink:escape", "symlink:link"), skipped());
        JsonNode artifacts = get("/api/v1/runs/" + run + "/artifacts?limit=200", "ArtifactList");
        assertEquals(18, artifacts.get("items").get(0).get("sizeBytes").asInt());
        assertEquals(before, snapshot(input), "the input is exactly as it was: no file written, changed or removed");
        assertFalse(Files.exists(marker), "a file of the build was run");
        assertEquals("not part of the build", Files.readString(outside));
    }

    @Test
    void givenAHostileZip_whenIngested_thenOnlyTheSafeEntriesAreExtractedInTheOwnerOnlyWorkFolderAndTheZipIsUntouched() throws Exception {
        Path zip = new ZipBytes()
                .add(Spec.text("good/file.txt", "good"))
                .add(Spec.text("a/B.txt", "first"))
                .add(Spec.text("A/b.txt", "the same name once case is ignored"))
                .add(Spec.text("../../escape.txt", "outside"))
                .add(Spec.text("/etc/cron.d/evil", "absolute"))
                .add(Spec.text("run.sh", "#!/bin/sh\nexit 1\n").unixMode(0100755))
                .add(Spec.text("tool", "/usr/bin/env").unixMode(0120777))
                .add(Spec.text("secret.bin", "x").encrypted())
                .add(Spec.deflated("bomb.bin", new byte[8 * 1024 * 1024]))
                .writeTo(tmp.resolve("hostile.zip"));
        String before = digestOf(zip);
        Set<String> beside = listing(tmp);

        try (IngestResult result = ingest(InputKind.ZIP, zip, limits())) {
            Path root = result.root();
            assertTrue(root.startsWith(folders.folderOf(run)), "an extraction lives under <work>/runs/<run id>");
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(root)), "owner only");
            Set<String> extracted = new TreeSet<>();
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(Files::isRegularFile).forEach(file -> extracted.add(root.relativize(file).toString()));
            }
            assertEquals(Set.of("a/B.txt", "good/file.txt", "run.sh"), extracted);
            assertFalse(Files.exists(root.resolve("../escape.txt").normalize()), "nothing climbed out of the folder");
            assertFalse(Files.exists(Path.of("/etc/cron.d/evil")), "nothing was written to an absolute name");
            assertFalse(Files.isExecutable(root.resolve("run.sh")), "the mode of the archive is not applied: nothing becomes runnable");
            assertEquals(3, result.artifacts());
            assertEquals(6, result.skippedEntries());
        }

        assertEquals(List.of("a/B.txt", "good/file.txt", "run.sh"), artifactPaths());
        assertEquals(
                List.of(
                        "absolute_path:null",
                        "duplicate_name:A/b.txt",
                        "encrypted:secret.bin",
                        "path_traversal:null",
                        "ratio_exceeded:bomb.bin",
                        "symlink:tool"),
                skipped());
        assertEquals(before, digestOf(zip), "the zip file is as it was");
        assertTrue(Files.notExists(folders.folderOf(run)), "the extracted files are deleted when the result is closed");
        assertEquals(beside, listing(tmp), "nothing else appeared next to the input");
    }

    @Test
    void givenMoreFilesThanTheLimit_whenIngested_thenItStopsWithTheLimitFindingAndTheInventoryIsTheFilesThatFit() throws Exception {
        Path input = Files.createDirectories(tmp.resolve("many"));
        for (int i = 0; i < 12; i++) {
            Files.writeString(input.resolve(String.format("f%02d.bin", i)), "x");
        }

        try (IngestResult result = ingest(InputKind.FOLDER, input, limits().withMaxFiles(5))) {
            assertTrue(result.incomplete(), "the input is incomplete: the other modules will be skipped");
            assertEquals(5, result.artifacts());
        }

        assertEquals(List.of("f00.bin", "f01.bin", "f02.bin", "f03.bin", "f04.bin"), artifactPaths());
        JsonNode findings = get("/api/v1/runs/" + run + "/findings?limit=200&code=core.files_limit_exceeded", "FindingList");
        assertEquals(1, findings.get("items").size());
        assertEquals(5, findings.get("items").get(0).get("params").get("maxFiles").asInt());
    }

    @Test
    void givenAnEmptyFolder_whenIngested_thenTheOnlyFindingSaysThatTheInputIsEmpty() throws Exception {
        Path input = Files.createDirectories(tmp.resolve("empty"));

        try (IngestResult result = ingest(InputKind.FOLDER, input, limits())) {
            assertEquals(0, result.artifacts());
        }

        assertEquals(List.of(), artifactPaths());
        JsonNode findings = get("/api/v1/runs/" + run + "/findings?limit=200", "FindingList");
        assertEquals(1, findings.get("items").size());
        assertEquals("core.input_empty", findings.get("items").get(0).get("code").asString());
    }

    @Test
    void givenACancellationAnExpiredDeadlineOrAnInputThatIsNotThere_whenIngested_thenItFailsWithTheCauseAndLeavesNoFolder() throws Exception {
        Path zip = new ZipBytes().add(Spec.text("a.txt", "a")).writeTo(tmp.resolve("ok.zip"));
        Path text = Files.writeString(tmp.resolve("not.zip"), "this is not an archive");
        IngestLimits limits = limits();
        AtomicBoolean cancel = new AtomicBoolean(true);

        IngestFailure cancelled = assertThrows(IngestFailure.class,
                () -> service.ingest(run, InputKind.ZIP, zip, limits, cancel::get, IngestService.deadline(Clock.systemUTC().instant(), limits)));
        IngestFailure late = assertThrows(IngestFailure.class,
                () -> service.ingest(run, InputKind.ZIP, zip, limits, () -> false, Clock.systemUTC().instant().minus(Duration.ofSeconds(1))));
        IngestFailure missing = assertThrows(IngestFailure.class, () -> ingest(InputKind.ZIP, tmp.resolve("gone.zip"), limits));
        IngestFailure notAZip = assertThrows(IngestFailure.class, () -> ingest(InputKind.ZIP, text, limits));

        assertEquals("interrupted", cancelled.reason().wire());
        assertEquals("timeout", late.reason().wire());
        assertEquals("input_unavailable", missing.reason().wire());
        assertEquals("input_unavailable", notAZip.reason().wire());
        assertTrue(Files.notExists(folders.folderOf(run)), "a failed ingestion leaves no extracted file");
        assertEquals(List.of(), artifactPaths());
    }
}
