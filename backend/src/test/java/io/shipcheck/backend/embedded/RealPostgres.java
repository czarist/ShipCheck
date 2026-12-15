package io.shipcheck.backend.embedded;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * The PostgreSQL 19 binaries of the test image ({@code backend/Dockerfile}, stage {@code test-tools}) and a few things
 * to ask a real server. A test that needs them fails, never skips, when they are not there: the image is the fixture.
 */
public final class RealPostgres {

    /** Where the image installs them; {@code shipcheck.it.pg-bin-dir} points elsewhere on a machine that has them elsewhere. */
    public static final Path BIN_DIR = Path.of(System.getProperty("shipcheck.it.pg-bin-dir", "/usr/lib/postgresql/19/bin"));

    private RealPostgres() {}

    public static void requireBinaries() {
        for (String tool : List.of("initdb", "pg_ctl", "postgres")) {
            if (!Files.isExecutable(BIN_DIR.resolve(tool))) {
                throw new IllegalStateException("the PostgreSQL binary " + tool + " is not in " + BIN_DIR
                        + ": build the image of the backend-test service (make -C backend build)");
            }
        }
    }

    public static Connection open(DatabaseConnection connection) throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", connection.username());
        properties.setProperty("password", connection.password());
        return new org.postgresql.Driver().connect(connection.jdbcUrl(), properties);
    }

    /** The first column of the first row. */
    public static String scalar(DatabaseConnection connection, String sql) throws SQLException {
        try (Connection open = open(connection);
                Statement statement = open.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    public static void execute(DatabaseConnection connection, String sql) throws SQLException {
        try (Connection open = open(connection);
                Statement statement = open.createStatement()) {
            statement.execute(sql);
        }
    }

    /**
     * The processes of this container whose command line or environment holds {@code needle}: what {@code ps} and
     * {@code /proc/<pid>/environ} would show to another user. Processes that cannot be read are not counted, and
     * {@code visible} counts those that could, so a test can see that it looked at something.
     */
    public record Scan(List<String> holders, int visible) {}

    public static Scan processesHolding(String needle) throws IOException {
        byte[] bytes = needle.getBytes(StandardCharsets.UTF_8);
        List<String> holders = new ArrayList<>();
        int visible = 0;
        try (Stream<Path> processes = Files.list(Path.of("/proc"))) {
            for (Path process : processes.filter(p -> p.getFileName().toString().matches("[0-9]+")).toList()) {
                for (String file : List.of("cmdline", "environ")) {
                    try {
                        byte[] content = Files.readAllBytes(process.resolve(file));
                        visible++;
                        if (indexOf(content, bytes) >= 0) {
                            holders.add(process.getFileName() + "/" + file);
                        }
                    } catch (IOException e) {
                        // another user's process, or one that ended meanwhile
                    }
                }
            }
        }
        return new Scan(holders, visible);
    }

    static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** The local addresses (hex, as in {@code /proc/net/tcp}) that listen on {@code port}. */
    public static List<String> listeners(int port) throws IOException {
        String hexPort = String.format("%04X", port);
        List<String> addresses = new ArrayList<>();
        for (String table : List.of("/proc/net/tcp", "/proc/net/tcp6")) {
            Path file = Path.of(table);
            if (!Files.exists(file)) {
                continue;
            }
            for (String line : Files.readAllLines(file).stream().skip(1).toList()) {
                String[] fields = line.trim().split("\\s+");
                String[] local = fields[1].split(":");
                if (local[1].equals(hexPort) && fields[3].equals("0A")) {
                    addresses.add(table + " " + local[0]);
                }
            }
        }
        return addresses;
    }
}
