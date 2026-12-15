package io.shipcheck.backend.embedded;

import io.shipcheck.backend.embedded.EmbeddedPostgres.ServerInfo;
import io.shipcheck.backend.embedded.ToolRunner.ToolResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * A PostgreSQL that exists only as files and numbers: the tools it "runs" make the files that the real ones make
 * (a cluster with a {@code PG_VERSION}, a {@code postmaster.pid}), the process table it keeps says which processes
 * are alive and what each one is, and the probe answers as a server of the version it was given (and refuses the
 * application's role until the administrator has made it, like a new cluster). Every command that was run is recorded.
 */
final class FakeServer implements ToolRunner, ProcessTable {

    /** The time every fake server started, and what its {@code postmaster.pid} says. */
    static final long STARTED_AT = 1797348575L;

    /** Process ids that a started server gets, one after the other. */
    private long nextPid = 4000;

    final List<List<String>> commands = Collections.synchronizedList(new ArrayList<>());
    final Set<Long> alive = ConcurrentHashMap.newKeySet();
    final Map<Long, Details> details = new ConcurrentHashMap<>();
    final Deque<Integer> ports = new ArrayDeque<>(List.of(41001, 41002, 41003, 41004));
    final List<String> bootstraps = Collections.synchronizedList(new ArrayList<>());

    /** The answer to a tool: by default every tool succeeds. */
    volatile Function<List<String>, ToolResult> override = command -> null;

    /** Whether a {@code pg_ctl stop} really ends the server (a test can make a server that does not stop). */
    boolean stopsWork = true;

    /** Whether the fast stop alone is enough (otherwise only an immediate stop ends it). */
    boolean fastStopWorks = true;

    /** False until the administrator has made the role and the database of the application. */
    boolean bootstrapped;

    ServerInfo info = new ServerInfo(190000, "19.0", "UTF8");

    private final CountDownLatch cancelled = new CountDownLatch(1);

    /** A server process as {@code ps} shows it: the program, {@code -D <folder>}, the start time, and the folder. */
    static Details postgresOn(Path cluster) {
        return new Details(
                "/usr/lib/postgresql/19/bin/postgres",
                List.of("-D", cluster.toString()),
                Optional.of(Instant.ofEpochSecond(STARTED_AT)),
                Optional.of(cluster));
    }

    @Override
    public ToolResult run(List<String> command, java.time.Duration timeout) throws IOException {
        if (cancelled.getCount() == 0) {
            return new ToolResult(-1, false, true, "");
        }
        return execute(command);
    }

    @Override
    public ToolResult runCleanup(List<String> command, java.time.Duration timeout) throws IOException {
        return execute(command);
    }

    private ToolResult execute(List<String> command) throws IOException {
        commands.add(List.copyOf(command));
        ToolResult forced = override.apply(command);
        if (forced != null) {
            return forced;
        }
        String tool = Path.of(command.get(0)).getFileName().toString();
        switch (tool) {
            case "initdb" -> initdb(command);
            case "pg_ctl" -> pgCtl(command);
            default -> throw new IllegalArgumentException(tool);
        }
        return new ToolResult(0, false, "");
    }

    @Override
    public void cancel() {
        cancelled.countDown();
    }

    /** Blocks the tool that calls it until {@link #cancel()}, as a slow {@code initdb} ends when it is killed. */
    ToolResult blockUntilCancelled() {
        try {
            cancelled.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return new ToolResult(-1, false, true, "");
    }

    private void initdb(List<String> command) throws IOException {
        Path folder = Path.of(command.get(command.indexOf("-D") + 1));
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("PG_VERSION"), "19\n");
        Files.writeString(folder.resolve("postgresql.conf"), "# defaults\n");
    }

    private void pgCtl(List<String> command) throws IOException {
        Path cluster = Path.of(command.get(command.indexOf("-D") + 1));
        Path pidFile = cluster.resolve("postmaster.pid");
        switch (command.get(1)) {
            case "start" -> {
                long pid = nextPid++;
                alive.add(pid);
                details.put(pid, postgresOn(cluster));
                int port = Integer.parseInt(Files.readString(cluster.resolve("shipcheck.conf"))
                        .lines()
                        .filter(line -> line.startsWith("port = "))
                        .findFirst()
                        .orElseThrow()
                        .substring("port = ".length())
                        .strip());
                writePid(pidFile, pid, cluster.toString(), port);
            }
            case "stop" -> {
                String mode = command.get(command.indexOf("-m") + 1);
                if (stopsWork && (mode.equals("immediate") || fastStopWorks)) {
                    for (long pid : new ArrayList<>(alive)) {
                        Details process = details.get(pid);
                        if (process != null && process.program().equals("postgres")) {
                            alive.remove(pid);
                        }
                    }
                    Files.deleteIfExists(pidFile);
                }
            }
            default -> throw new IllegalArgumentException(command.get(1));
        }
    }

    static void writePid(Path file, long pid, String dataDirectory, int port) throws IOException {
        Files.writeString(
                file, pid + "\n" + dataDirectory + "\n" + STARTED_AT + "\n" + port + "\n\n127.0.0.1\n   365588         4\nready   \n");
    }

    /** A server that an earlier run left behind: alive, a PostgreSQL on the folder, with its pid file in it. */
    long leftBehind(Path cluster, int port) throws IOException {
        long pid = nextPid++;
        alive.add(pid);
        details.put(pid, postgresOn(cluster));
        Files.createDirectories(cluster);
        Files.writeString(cluster.resolve("PG_VERSION"), "19\n");
        writePid(cluster.resolve("postmaster.pid"), pid, cluster.toString(), port);
        return pid;
    }

    /** A process of the user that is alive and is this program, started with these arguments. */
    long process(String command, List<String> arguments, Optional<Instant> startedAt, Optional<Path> workingDirectory) {
        long pid = nextPid++;
        alive.add(pid);
        details.put(pid, new Details(command, arguments, startedAt, workingDirectory));
        return pid;
    }

    @Override
    public boolean isAlive(long pid) {
        return alive.contains(pid);
    }

    @Override
    public Optional<Details> details(long pid) {
        if (!alive.contains(pid)) {
            return Optional.empty();
        }
        return Optional.of(details.getOrDefault(pid, new Details("/usr/bin/some-program", List.of(), Optional.empty(), Optional.empty())));
    }

    /** What a server of the given version answers to the application's probe. */
    ServerInfo ask(String url, Properties properties) throws SQLException {
        if (!bootstrapped) {
            throw new SQLException("FATAL: password authentication failed", "28P01");
        }
        return info;
    }

    void bootstrap(String url, Properties properties, String applicationPassword) {
        bootstraps.add(properties.getProperty("user") + " " + url);
        bootstrapped = true;
    }

    /** The paths of the {@code postgres} processes in the table that have not ended. */
    Set<Long> servers() {
        Set<Long> servers = new HashSet<>();
        for (long pid : alive) {
            if (details.containsKey(pid) && details.get(pid).program().equals("postgres")) {
                servers.add(pid);
            }
        }
        return servers;
    }

    List<String> subcommands(String tool) {
        return commands.stream()
                .filter(command -> Path.of(command.get(0)).getFileName().toString().equals(tool))
                .map(command -> tool.equals("pg_ctl") ? command.get(1) + ":" + modeOf(command) : tool)
                .toList();
    }

    private static String modeOf(List<String> command) {
        int mode = command.indexOf("-m");
        return mode < 0 ? "" : command.get(mode + 1);
    }
}
