package io.shipcheck.backend.embedded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.embedded.ToolRunner.ToolResult;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The runner of the tools: the environment they get, the output and the exit code they give back, the time limit. */
@Tag("unit")
class ProcessToolRunnerTest {

    @TempDir
    Path root;

    private ProcessToolRunner runner() {
        return new ProcessToolRunner(root.resolve("tool.out"));
    }

    @Test
    void givenACommand_whenRun_thenTheExitCodeAndTheOutputOfBothStreamsComeBack() throws IOException {
        ToolResult result = runner().run(List.of("sh", "-c", "echo to-out; echo to-err 1>&2; exit 3"), Duration.ofSeconds(10));

        assertEquals(3, result.exitCode());
        assertFalse(result.ok());
        assertFalse(result.timedOut());
        assertEquals(Set.of("to-out", "to-err"), result.output().lines().collect(Collectors.toSet()));
    }

    @Test
    void givenACommandThatSucceeds_whenRun_thenItIsOk() throws IOException {
        ToolResult result = runner().run(List.of("true"), Duration.ofSeconds(10));

        assertTrue(result.ok());
        assertEquals("", result.output());
    }

    @Test
    void givenTheEnvironmentOfTheBackend_whenAToolRuns_thenItSeesNoVariableOfTheUsersShellOnlyWhatItNeeds() throws IOException {
        ToolResult result = runner().run(List.of("env"), Duration.ofSeconds(10));

        Set<String> names = result.output().lines().map(line -> line.substring(0, line.indexOf('='))).collect(Collectors.toSet());
        assertTrue(Set.of("PATH", "LC_ALL", "TMPDIR", "TEMP", "TMP", "PWD", "SHLVL", "_", "OLDPWD").containsAll(names), names.toString());
        assertTrue(names.contains("LC_ALL"));
        assertTrue(result.output().lines().anyMatch("LC_ALL=C"::equals));
        assertFalse(names.contains("JAVA_HOME"), "the environment of the JVM is not passed on");
        assertFalse(names.contains("MAVEN_OPTS"));
    }

    @Test
    void givenACommandThatNeverEnds_whenRun_thenItIsKilledAtTheLimitAndTheResultSaysSo() throws IOException {
        long begin = System.nanoTime();

        ToolResult result = runner().run(List.of("sh", "-c", "echo started; sleep 60"), Duration.ofMillis(500));

        assertTrue(result.timedOut());
        assertFalse(result.ok());
        assertEquals(-1, result.exitCode());
        assertTrue(Duration.ofNanos(System.nanoTime() - begin).compareTo(Duration.ofSeconds(20)) < 0);
        assertTrue(result.output().contains("started"));
    }

    @Test
    void givenACommandThatDoesNotExist_whenRun_thenItIsAnIoFailure() {
        assertThrows(IOException.class, () -> runner().run(List.of("/nonexistent/initdb"), Duration.ofSeconds(1)));
    }

    @Test
    void givenABigOutput_whenRun_thenOnlyTheTailComesBack() throws IOException {
        ToolResult result = runner().run(
                List.of("sh", "-c", "i=0; while [ $i -lt 2000 ]; do echo line-$i-xxxxxxxxxxxxxxxx; i=$((i+1)); done"), Duration.ofSeconds(20));

        assertTrue(result.output().length() <= 4096);
        assertTrue(result.output().endsWith("line-1999-xxxxxxxxxxxxxxxx"));
    }

    // ---- a stop request ends the tool that runs and what it started ------------------------------------------------

    private static java.util.Optional<ProcessHandle> childWith(String text) {
        return ProcessHandle.current().descendants().filter(handle -> handle.info().commandLine().map(line -> line.contains(text)).orElse(false)).findFirst();
    }

    @Test
    void givenAToolThatRuns_whenCancelled_thenItAndWhatItStartedAreKilledAtOnceAndNoChildIsLeft() throws Exception {
        ProcessToolRunner runner = runner();
        java.util.concurrent.CompletableFuture<ToolResult> running = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                // a shell that starts a grandchild, as pg_ctl starts postgres and initdb starts a backend
                return runner.run(List.of("sh", "-c", "sleep 118 & sleep 119; wait"), Duration.ofSeconds(60));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while ((childWith("sleep 118").isEmpty() || childWith("sleep 119").isEmpty()) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(childWith("sleep 118").isPresent(), "the tool runs and has started something");

        long begin = System.nanoTime();
        runner.cancel();
        ToolResult result = running.get(10, java.util.concurrent.TimeUnit.SECONDS);

        assertTrue(Duration.ofNanos(System.nanoTime() - begin).compareTo(Duration.ofSeconds(3)) < 0, "cancel did not wait for anything");
        assertTrue(result.cancelled());
        assertFalse(result.ok());
        assertFalse(result.timedOut(), "a stop request is not a time out");
        Thread.sleep(200);
        assertTrue(childWith("sleep 118").isEmpty() && childWith("sleep 119").isEmpty(), "no child is left");
    }

    @Test
    void givenACancelledRunner_whenRunAgain_thenNothingIsStarted() throws Exception {
        ProcessToolRunner runner = runner();
        runner.cancel();

        ToolResult result = runner.run(List.of("sh", "-c", "touch " + root.resolve("started")), Duration.ofSeconds(5));

        assertTrue(result.cancelled());
        assertEquals(-1, result.exitCode());
        assertFalse(java.nio.file.Files.exists(root.resolve("started")), "the tool never ran");
    }

    @Test
    void givenACancelledRunner_whenACleanupRuns_thenItRunsToTheEnd() throws Exception {
        ProcessToolRunner runner = runner();
        runner.cancel();

        ToolResult result = runner.runCleanup(List.of("sh", "-c", "echo stopped"), Duration.ofSeconds(5));

        assertTrue(result.ok());
        assertEquals("stopped", result.output());
    }

    @Test
    void givenNothingRunning_whenCancelled_thenItDoesNotFail() {
        runner().cancel();
    }

    @Test
    void givenAnOutputFileThatCannotBeRead_whenRun_thenTheResultHasNoOutput() throws IOException {
        // a folder where the file goes: the process cannot write there either, so the run itself fails
        ProcessToolRunner broken = new ProcessToolRunner(root);

        assertThrows(IOException.class, () -> broken.run(List.of("true"), Duration.ofSeconds(5)));
    }
}
