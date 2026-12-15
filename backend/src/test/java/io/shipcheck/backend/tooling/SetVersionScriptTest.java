package io.shipcheck.backend.tooling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code backend/docker/set-version.sh}, the script behind {@code make version}: run for real with
 * {@code sh}, on a copy of a pom, through the SHIPCHECK_POM seam. The script is mounted at
 * /opt/shipcheck in the build container (SHIPCHECK_SCRIPTS_DIR overrides the place).
 */
@Tag("integration")
class SetVersionScriptTest {

    private static final String MARKER_LINE = "  <version>0.1.0.0</version> <!-- shipcheck:version -->";

    private static final String POM = String.join(
            "\n",
            "<project>",
            "  <modelVersion>4.0.0</modelVersion>",
            "  <artifactId>x</artifactId>",
            MARKER_LINE,
            "  <dependencies>",
            "    <dependency><version>9.9.9</version></dependency>",
            "  </dependencies>",
            "</project>",
            "");

    @TempDir
    Path directory;

    private Path script;
    private Path pom;

    @BeforeEach
    void locate() throws IOException {
        script = Path.of(System.getenv().getOrDefault("SHIPCHECK_SCRIPTS_DIR", "/opt/shipcheck"), "set-version.sh");
        assertTrue(Files.isRegularFile(script), "the build container mounts the script at " + script);
        pom = directory.resolve("pom.xml");
        Files.writeString(pom, POM, StandardCharsets.UTF_8);
    }

    private record Result(int exit, String output) {}

    private Result run(String... arguments) throws Exception {
        List<String> command = new java.util.ArrayList<>(List.of("sh", script.toString()));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("SHIPCHECK_POM", pom.toString());
        Process process = builder.start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the script ends");
        return new Result(process.exitValue(), output);
    }

    private String pomText() throws IOException {
        return Files.readString(pom, StandardCharsets.UTF_8);
    }

    @Test
    void givenAFourPartVersion_whenTheScriptRuns_thenOnlyTheMarkerLineChanges() throws Exception {
        Result result = run("12.34.56.78");

        assertEquals(0, result.exit(), result.output());
        assertEquals(
                POM.replace(MARKER_LINE, "  <version>12.34.56.78</version> <!-- shipcheck:version -->"),
                pomText(),
                "the other version element and every other line stay as they were");
        assertTrue(result.output().contains("12.34.56.78"));
    }

    @Test
    void givenTheVersionThatIsAlreadyThere_whenTheScriptRuns_thenItSucceedsAndChangesNothing() throws Exception {
        Result result = run("0.1.0.0");

        assertEquals(0, result.exit(), result.output());
        assertEquals(POM, pomText());
    }

    @Test
    void givenTheRealPom_whenTheScriptRuns_thenItHasExactlyOneMarkerLineAndOneLineChanges() throws Exception {
        String real = Files.readString(Path.of("pom.xml"), StandardCharsets.UTF_8);
        Files.writeString(pom, real, StandardCharsets.UTF_8);

        Result result = run("9.8.7.6");

        assertEquals(0, result.exit(), result.output());
        List<String> before = real.lines().toList();
        List<String> after = pomText().lines().toList();
        assertEquals(1, before.stream().filter(line -> line.endsWith("<!-- shipcheck:version -->")).count());
        assertEquals(before.size(), after.size());
        long changed = java.util.stream.IntStream.range(0, before.size())
                .filter(i -> !before.get(i).equals(after.get(i)))
                .count();
        assertEquals(1, changed);
        assertTrue(after.contains("  <version>9.8.7.6</version> <!-- shipcheck:version -->"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "1.2.3",
                "1.2.3.4.5",
                "a.b.c.d",
                "1.2.3.x",
                "1.2.3.-4",
                "1..2.3",
                ".1.2.3",
                "1.2.3.",
                "1.2.3.4\n",
                "1.2.3.4\nx",
                "x\n1.2.3.4",
                "1.2.3.4\n1.2.3.4",
                " 1.2.3.4",
                "1.2.3.4 ",
                "1.2.3.4-rc1",
                "1.2.3.4/../x",
                "1.2.3.4;id",
                "$(id).1.2.3",
                "1.2.3.4&",
                "1٣.2.3.4"
            })
    void givenAValueThatIsNotFourNumericParts_whenTheScriptRuns_thenItIsRejectedAndThePomIsUntouched(String value)
            throws Exception {
        Result result = run(value);

        assertEquals(2, result.exit(), result.output());
        assertTrue(result.output().contains("four numeric parts"), result.output());
        assertEquals(POM, pomText());
    }

    @Test
    void givenAnEmptyValue_whenTheScriptRuns_thenItIsRejectedAndThePomIsUntouched() throws Exception {
        Result result = run("");

        assertEquals(2, result.exit(), result.output());
        assertEquals(POM, pomText());
    }

    @Test
    void givenNoValue_whenTheScriptRuns_thenItIsRejectedAndThePomIsUntouched() throws Exception {
        Result result = run();

        assertEquals(2, result.exit(), result.output());
        assertEquals(POM, pomText());
    }

    @Test
    void givenAPomWithoutTheMarkerLine_whenTheScriptRuns_thenItFailsAndThePomIsUntouched() throws Exception {
        String withoutMarker = POM.replace(" <!-- shipcheck:version -->", "");
        Files.writeString(pom, withoutMarker, StandardCharsets.UTF_8);

        Result result = run("1.2.3.4");

        assertEquals(1, result.exit(), result.output());
        assertTrue(result.output().contains("shipcheck:version"), result.output());
        assertEquals(withoutMarker, pomText());
    }

    @Test
    void givenAMarkerThatIsNotOnAVersionLine_whenTheScriptRuns_thenItFailsAndThePomIsUntouched() throws Exception {
        String moved = POM.replace(MARKER_LINE, "  <!-- shipcheck:version -->\n  <version>0.1.0.0</version>");
        Files.writeString(pom, moved, StandardCharsets.UTF_8);

        Result result = run("1.2.3.4");

        assertEquals(1, result.exit(), result.output());
        assertEquals(moved, pomText());
    }
}
