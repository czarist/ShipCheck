package io.shipcheck.backend.startup;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("unit")
class BootstrapTest {

    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8);
    private final AtomicInteger started = new AtomicInteger();
    private final AtomicInteger exitCode = new AtomicInteger(-1);

    private void launch(Map<String, String> env, List<String> profiles) {
        Bootstrap.launch(env::get, profiles, err, exitCode::set, started::incrementAndGet);
    }

    private String output() {
        return stderr.toString(StandardCharsets.UTF_8);
    }

    private static Map<String, String> valid() {
        Map<String, String> env = new HashMap<>();
        env.put("SHIPCHECK_SESSION_TOKEN", EnvironmentValidatorTest.TOKEN);
        env.put("SHIPCHECK_PORT", "49152");
        env.put("SHIPCHECK_ALLOWED_ORIGINS", "app://shipcheck");
        return env;
    }

    @Test
    void givenAValidEnvironment_whenLaunched_thenTheApplicationStartsAndNothingIsPrinted() {
        launch(valid(), List.of("desktop"));

        assertEquals(1, started.get());
        assertEquals(-1, exitCode.get());
        assertEquals("", output());
    }

    @Test
    void givenNoToken_whenLaunched_thenItExits78AndTheApplicationNeverStarts() {
        Map<String, String> env = valid();
        env.remove("SHIPCHECK_SESSION_TOKEN");

        launch(env, List.of("desktop"));

        assertEquals(0, started.get());
        assertEquals(78, exitCode.get());
        assertTrue(output().contains("ERROR SHIPCHECK_SESSION_TOKEN: is required"));
    }

    /**
     * The in-process half of "nothing is served before the configuration is validated" (the process
     * half is {@code it/B2AcceptanceIT}): for every invalid value the application start is never called.
     */
    static Stream<Arguments> invalidEnvironments() {
        return Stream.of(
                invalid("token missing", env -> env.remove("SHIPCHECK_SESSION_TOKEN")),
                invalid("token empty", env -> env.put("SHIPCHECK_SESSION_TOKEN", "")),
                invalid("token too short", env -> env.put("SHIPCHECK_SESSION_TOKEN", "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCd")),
                invalid("token with a space", env -> env.put("SHIPCHECK_SESSION_TOKEN", "has space AbCdEfGhIjKlMnOpQrStUvWxYz012345")),
                invalid("port missing", env -> env.remove("SHIPCHECK_PORT")),
                invalid("port empty", env -> env.put("SHIPCHECK_PORT", "")),
                invalid("port not a number", env -> env.put("SHIPCHECK_PORT", "abc")),
                invalid("port zero", env -> env.put("SHIPCHECK_PORT", "0")),
                invalid("port below the range", env -> env.put("SHIPCHECK_PORT", "1023")),
                invalid("port above the range", env -> env.put("SHIPCHECK_PORT", "65536")),
                invalid("port with a leading zero", env -> env.put("SHIPCHECK_PORT", "08080")),
                invalid("origins missing", env -> env.remove("SHIPCHECK_ALLOWED_ORIGINS")),
                invalid("origins empty", env -> env.put("SHIPCHECK_ALLOWED_ORIGINS", "")),
                invalid("origins wildcard", env -> env.put("SHIPCHECK_ALLOWED_ORIGINS", "*")),
                invalid("origins null", env -> env.put("SHIPCHECK_ALLOWED_ORIGINS", "null")),
                invalid("origins with a path", env -> env.put("SHIPCHECK_ALLOWED_ORIGINS", "http://localhost:4200/app")));
    }

    private static Arguments invalid(String label, Consumer<Map<String, String>> mutation) {
        return Arguments.of(label, mutation);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidEnvironments")
    void givenAnInvalidValue_whenLaunched_thenItExits78AndTheApplicationIsNeverStarted(
            String label, Consumer<Map<String, String>> mutation) {
        Map<String, String> env = valid();
        mutation.accept(env);

        launch(env, List.of("desktop"));

        assertEquals(0, started.get(), "start must not run, so nothing can be served");
        assertEquals(78, exitCode.get());
        assertTrue(output().startsWith("ERROR invalid configuration"));
    }

    @Test
    void givenSeveralProblems_whenLaunched_thenEveryProblemIsPrintedOnItsOwnLine() {
        Map<String, String> env = valid();
        env.put("SHIPCHECK_PORT", "nope");
        env.put("SHIPCHECK_ALLOWED_ORIGINS", "*");

        launch(env, List.of("desktop"));

        assertEquals(78, exitCode.get());
        List<String> lines = output().lines().toList();
        assertEquals(3, lines.size());
        assertTrue(lines.stream().allMatch(line -> line.startsWith("ERROR ")));
    }

    @Test
    void givenAnInvalidToken_whenLaunched_thenThePrintedMessagesNeverContainIt() {
        Map<String, String> env = valid();
        env.put("SHIPCHECK_SESSION_TOKEN", "not-a-valid-token-but-secret");

        launch(env, List.of("desktop"));

        assertEquals(78, exitCode.get());
        assertFalse(output().contains("not-a-valid-token-but-secret"));
    }

    @Test
    void givenAWarning_whenLaunched_thenItIsPrintedAndTheApplicationStillStarts() {
        Map<String, String> env = valid();
        env.put("SHIPCHECK_ALLOWED_HOSTS", "backend");

        launch(env, List.of("desktop"));

        assertEquals(1, started.get());
        assertEquals("WARN SHIPCHECK_ALLOWED_HOSTS is ignored outside the dev profile", output().trim());
    }

    @Test
    void givenProfileSources_whenResolved_thenThePropertyWinsOverTheEnvironmentAndProdIsTheDefault() {
        assertEquals(List.of("dev"), Bootstrap.activeProfiles(name -> "dev", name -> "desktop"));
        assertEquals(List.of("desktop"), Bootstrap.activeProfiles(name -> null, name -> "desktop"));
        assertEquals(List.of("desktop"), Bootstrap.activeProfiles(name -> " ", name -> "desktop"));
        assertEquals(List.of("prod"), Bootstrap.activeProfiles(name -> null, name -> null));
        assertEquals(List.of("prod"), Bootstrap.activeProfiles(name -> "", name -> ""));
        assertEquals(List.of("dev", "extra"), Bootstrap.activeProfiles(name -> " dev, extra ,", name -> null));
    }

    @Test
    void givenAnyLocale_whenTheLogIsPrepared_thenTheConsoleEncodingIsUtf8() {
        String stdout = System.getProperty("stdout.encoding");
        String stderr = System.getProperty("stderr.encoding");
        try {
            System.setProperty("stdout.encoding", "ANSI_X3.4-1968");
            System.setProperty("stderr.encoding", "ANSI_X3.4-1968");

            Bootstrap.useUtf8ForTheLog();

            assertEquals("UTF-8", System.getProperty("stdout.encoding"));
            assertEquals("UTF-8", System.getProperty("stderr.encoding"));
        } finally {
            restore("stdout.encoding", stdout);
            restore("stderr.encoding", stderr);
        }
    }

    private static void restore(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }

    @Test
    void givenNonAsciiText_whenPrintedThroughTheUtf8Stream_thenTheBytesAreUtf8() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        Bootstrap.utf8(bytes).println("ação ✓");

        assertArrayEquals("ação ✓\n".getBytes(StandardCharsets.UTF_8), bytes.toByteArray());
    }
}
