package io.shipcheck.backend.startup;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import java.util.function.IntConsumer;

/**
 * Pre-start gate of the process (docs/desktop.md section 2.8, CP2 and CP3): the configuration is
 * validated before Quarkus starts, so an invalid one exits with {@link ExitCodes#CONFIG} and the
 * HTTP port is never opened.
 *
 * <p>Seam for B12: the stdin lifeline and the embedded database start after this check and before
 * (or beside) {@code Quarkus.run}; they add their own exit code {@link ExitCodes#DATABASE}.
 */
public final class Bootstrap {

    private Bootstrap() {}

    /**
     * Validates the environment and either exits or starts the application.
     *
     * @param env environment lookup (the four settings are read from the environment only)
     * @param profiles active Quarkus profiles
     * @param err where single-line messages go (never a value, never the token)
     * @param exit receives the exit code when the configuration is invalid
     * @param start starts the application
     */
    public static void launch(
            Function<String, String> env,
            Collection<String> profiles,
            PrintStream err,
            IntConsumer exit,
            Runnable start) {
        EnvironmentValidator.Result result = EnvironmentValidator.validate(env, profiles);
        result.warnings().forEach(warning -> err.println("WARN " + warning));
        if (!result.valid()) {
            err.println("ERROR invalid configuration, the backend did not start (exit " + ExitCodes.CONFIG + ")");
            result.issues().forEach(issue -> err.println("ERROR " + issue.describe()));
            err.flush();
            exit.accept(ExitCodes.CONFIG);
            return;
        }
        start.run();
    }

    /** Active profiles: system property, then environment, else {@code prod} (a plain jar run). */
    public static List<String> activeProfiles(Function<String, String> property, Function<String, String> env) {
        String raw = property.apply("quarkus.profile");
        if (raw == null || raw.isBlank()) {
            raw = env.apply("QUARKUS_PROFILE");
        }
        if (raw == null || raw.isBlank()) {
            return List.of("prod");
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(profile -> !profile.isEmpty())
                .toList();
    }

    /** A UTF-8 stream with line flushing, whatever the locale of the machine (docs/desktop.md CP13). */
    public static PrintStream utf8(OutputStream out) {
        return new PrintStream(out, true, StandardCharsets.UTF_8);
    }

    /**
     * Makes the log of Quarkus UTF-8 whatever the locale (docs/desktop.md CP13). The console handler
     * of the JBoss LogManager chooses its charset once, from {@code stdout.encoding} (the locale's
     * encoding when output is not a terminal: ASCII under {@code LC_ALL=C}, so non-ASCII text came out
     * as "?"). Must run before Quarkus starts the logging; proved on the packaged jar by
     * {@code it/B2AcceptanceIT}.
     */
    public static void useUtf8ForTheLog() {
        System.setProperty("stdout.encoding", "UTF-8");
        System.setProperty("stderr.encoding", "UTF-8");
    }
}
