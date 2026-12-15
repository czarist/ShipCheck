package io.shipcheck.backend.modules.build_integrity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.shipcheck.backend.core.RunInputFiles;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.support.ModuleTestKit;
import io.shipcheck.backend.support.ModuleTestKit.Outcome;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/**
 * BI6 on a real folder through the real {@link RunInputFiles}: a file that changes between the walk (the inventory) and
 * the read is never compared. What the reader does for a grown file is the point of these tests: it delivers the
 * recorded size and fails when asked for more (docs/module-interface.md 0.1.5), so the module cannot hash the prefix of
 * a grown file and call the file good or wrong.
 */
@Tag("unit")
class BuildIntegrityRealFilesTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path root;

    private Outcome analyze() throws IOException, InterruptedException {
        List<FileEntry> entries = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                entries.add(new FileEntry(root.relativize(file).toString().replace('\\', '/'), Files.size(file)));
            }
        }
        // the walk is over: what the test changes now is a change after the walk
        analyzeHook.run();
        return ModuleTestKit.run(
                new BuildIntegrityModule(),
                new RunInputFiles(root, entries),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK);
    }

    private Runnable analyzeHook = () -> {};

    private void write(String name, String content) throws IOException {
        Files.writeString(root.resolve(name), content, StandardCharsets.UTF_8);
    }

    private void declare(String... namesAndContents) throws IOException {
        StringBuilder files = new StringBuilder();
        for (int i = 0; i < namesAndContents.length; i += 2) {
            files.append(i == 0 ? "" : ",")
                    .append("{\"path\":\"").append(namesAndContents[i]).append("\",\"sha256\":\"")
                    .append(BuildIntegrityHashingTest.sha(namesAndContents[i + 1])).append("\"}");
            write(namesAndContents[i], namesAndContents[i + 1]);
        }
        write("shipcheck.manifest.json", "{\"format\":\"shipcheck.manifest\",\"formatVersion\":1,\"files\":[" + files + "]}");
    }

    private static List<String> codes(Outcome outcome) {
        return outcome.findings().stream().map(finding -> finding.code().substring("build_integrity.".length())).toList();
    }

    private static List<String> paths(Outcome outcome) {
        return outcome.findings().stream().map(finding -> finding.path()).toList();
    }

    @Test
    void givenAFileThatGrewAfterTheWalk_whenAnalyzed_thenItIsNotCheckedAndItsPrefixIsNeverHashed() throws Exception {
        declare("a", "hello", "b", "world");
        analyzeHook = () -> {
            try {
                // the recorded size is 5: the first five bytes are still the declared content, which is what a module that
                // stopped at the recorded size would take for the whole file
                Files.writeString(root.resolve("a"), "!!", StandardOpenOption.APPEND);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        };

        Outcome outcome = analyze();

        assertEquals(List.of("hash_not_checked"), codes(outcome));
        assertEquals(List.of("a"), paths(outcome));
        assertEquals(io.shipcheck.backend.module.Severity.MEDIUM, outcome.findings().get(0).severity());
        var document = JSON.readTree(outcome.documentJson());
        assertEquals(1, document.get("statuses").get("ok").asLong(), "the untouched file is checked");
        assertEquals(1, document.get("statuses").get("unverified").asLong());
        assertEquals(0, document.get("statuses").get("hash_mismatch").asLong());
        assertEquals(10, document.get("hashedBytes").asLong(), "the five bytes of each file were read");
    }

    @Test
    void givenAFileThatShrankAfterTheWalk_whenAnalyzed_thenItIsNotChecked() throws Exception {
        declare("a", "hello", "b", "world");
        analyzeHook = () -> {
            try {
                Files.writeString(root.resolve("b"), "wor");
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        };

        Outcome outcome = analyze();

        assertEquals(List.of("hash_not_checked"), codes(outcome));
        assertEquals(List.of("b"), paths(outcome));
        var document = JSON.readTree(outcome.documentJson());
        assertEquals(1, document.get("statuses").get("ok").asLong());
        assertEquals(1, document.get("statuses").get("unverified").asLong());
        assertEquals(8, document.get("hashedBytes").asLong(), "five bytes of a and the three that are left of b");
    }

    @Test
    void givenAFileThatChangedButKeptItsSize_whenAnalyzed_thenItIsAHashMismatch() throws Exception {
        declare("a", "hello");
        analyzeHook = () -> {
            try {
                write("a", "HELLO");
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        };

        assertEquals(List.of("file_hash_mismatch"), codes(analyze()));
    }

    @Test
    void givenFilesThatDoNotChange_whenAnalyzed_thenEveryHashIsOk() throws Exception {
        Files.createDirectories(root.resolve("d"));
        declare("a", "hello", "d/b", "world");

        Outcome outcome = analyze();

        assertEquals(List.of(), codes(outcome));
        assertEquals(10, JSON.readTree(outcome.documentJson()).get("hashedBytes").asLong());
    }
}
