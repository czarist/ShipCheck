package io.shipcheck.backend.embedded;

import io.shipcheck.backend.startup.ConfigIssue;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Where the embedded PostgreSQL of the {@code desktop} profile lives and where its binaries are
 * ({@code docs/desktop.md} 2.5 and 2.6, {@code DECISIONS.md} #25 point 7).
 *
 * <p>The data folder is {@code SHIPCHECK_DATA_DIR} (set by Electron to {@code <userData>/data}); the database
 * takes {@code <SHIPCHECK_DATA_DIR>/postgres}, beside the key store ({@code secrets}) and the run folders
 * ({@code work}) of the same data folder. The binaries are the folder of the property
 * {@code shipcheck.pg.bin-dir}, by default {@code postgres/bin} below the working directory of the backend
 * (the packaged layout of {@code docs/desktop.md} 2.6: {@code <resources>/backend/postgres/bin}).
 *
 * <p>Problems name the variable and the rule, never the value.
 */
public record EmbeddedSettings(Path dataDir, Path binDir) {

    /** The data folder of the desktop app (an environment variable, DECISIONS.md #25 point 7). */
    public static final String DATA_DIR = "SHIPCHECK_DATA_DIR";

    /** The folder of the PostgreSQL binaries (a system property, for example {@code -Dshipcheck.pg.bin-dir=...}). */
    public static final String BIN_DIR_PROPERTY = "shipcheck.pg.bin-dir";

    /** Relative to the working directory of the backend: the layout of {@code docs/desktop.md} 2.6. */
    public static final String DEFAULT_BIN_DIR = "postgres/bin";

    /**
     * The role of the application and of Flyway: it owns {@link #DATABASE} and is no superuser, cannot create roles
     * or databases and cannot replicate, so no SQL of the application can run a program or read a file of the server.
     */
    public static final String USER = "shipcheck";

    /** The database of the application's tables, created on the first start and owned by {@link #USER}. */
    public static final String DATABASE = "shipcheck";

    /**
     * The superuser that {@code initdb} makes. Only the first start uses it, to create {@link #USER} and
     * {@link #DATABASE}; the application never connects with it.
     */
    public static final String ADMIN_USER = "shipcheck_admin";

    /** The database that {@code initdb} makes, where the administrator connects. */
    public static final String ADMIN_DATABASE = "postgres";

    /** The settings, or the issues that make the configuration invalid. */
    public record Result(EmbeddedSettings settings, List<ConfigIssue> issues) {

        public Result {
            issues = List.copyOf(issues);
        }

        public boolean valid() {
            return issues.isEmpty();
        }
    }

    public static Result read(
            Function<String, String> env, Function<String, String> property, Path workingDirectory) {
        List<ConfigIssue> issues = new ArrayList<>();
        Path data = dataDir(env.apply(DATA_DIR), issues);
        Path bin = binDir(property.apply(BIN_DIR_PROPERTY), workingDirectory, issues);
        return new Result(issues.isEmpty() ? new EmbeddedSettings(data, bin) : null, issues);
    }

    private static Path dataDir(String raw, List<ConfigIssue> issues) {
        if (raw == null || raw.isBlank()) {
            issues.add(new ConfigIssue(DATA_DIR, "is required in the desktop profile"));
            return null;
        }
        try {
            Path path = Path.of(raw);
            if (!path.isAbsolute()) {
                issues.add(new ConfigIssue(DATA_DIR, "must be an absolute path"));
                return null;
            }
            return path.normalize();
        } catch (InvalidPathException e) {
            issues.add(new ConfigIssue(DATA_DIR, "must be a valid path"));
            return null;
        }
    }

    private static Path binDir(String raw, Path workingDirectory, List<ConfigIssue> issues) {
        String value = raw == null || raw.isBlank() ? DEFAULT_BIN_DIR : raw;
        try {
            return workingDirectory.toAbsolutePath().resolve(value).normalize();
        } catch (InvalidPathException e) {
            issues.add(new ConfigIssue(BIN_DIR_PROPERTY, "must be a valid path"));
            return null;
        }
    }

    /** {@code <data>/postgres}: everything of the database, owner-only. */
    public Path postgresDir() {
        return dataDir.resolve("postgres");
    }

    /** The cluster ({@code PGDATA}). */
    public Path clusterDir() {
        return postgresDir().resolve("data");
    }

    /** Where {@code initdb} builds the cluster before it is moved to {@link #clusterDir()}. */
    public Path newClusterDir() {
        return postgresDir().resolve("data.new");
    }

    /** The generated password of the application's role: one line, owner-only. */
    public Path passwordFile() {
        return postgresDir().resolve("password");
    }

    /** The generated password of the administrator, used by the first start alone: one line, owner-only. */
    public Path adminPasswordFile() {
        return postgresDir().resolve("admin-password");
    }

    /** Held (an exclusive lock) by the backend while it starts the database, so two never build or start the same cluster. */
    public Path lockFile() {
        return postgresDir().resolve("start.lock");
    }

    /** The server log (stdout and stderr of the postmaster). */
    public Path logFile() {
        return postgresDir().resolve("postgres.log");
    }

    /** Where the output of the last tool run is kept. */
    public Path toolOutput() {
        return postgresDir().resolve("tool.out");
    }

    public Path pidFile() {
        return clusterDir().resolve("postmaster.pid");
    }

    /** The settings that ShipCheck writes at every start (included from {@code postgresql.conf}). */
    public Path configFile() {
        return clusterDir().resolve("shipcheck.conf");
    }

    public Path tool(String name) {
        boolean windows = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
        return binDir.resolve(windows ? name + ".exe" : name);
    }
}
