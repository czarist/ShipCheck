package io.shipcheck.backend.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The cleaning of the test databases (F10): a database that a killed run left behind is dropped by the next run,
 * once it is old enough and when no session uses it, and the ones that do not qualify are left alone; one that a JVM
 * created and never closed is dropped when the JVM ends.
 */
@Tag("integration")
class ThrowawayDatabaseTest {

    private static boolean exists(String name) throws SQLException {
        try (Connection admin = ThrowawayDatabase.admin();
                PreparedStatement statement = admin.prepareStatement("SELECT count(*) FROM pg_database WHERE datname = ?")) {
            statement.setString(1, name);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1) == 1;
            }
        }
    }

    /** A database that nothing created through {@link ThrowawayDatabase}: a name and a comment of the test's choosing. */
    private static void stage(String name, String comment) throws SQLException {
        try (Connection admin = ThrowawayDatabase.admin(); Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name + " TEMPLATE template0");
            if (comment != null) {
                statement.execute("COMMENT ON DATABASE " + name + " IS '" + comment + "'");
            }
        }
    }

    private static void remove(List<String> names) throws SQLException {
        try (Connection admin = ThrowawayDatabase.admin(); Statement statement = admin.createStatement()) {
            for (String name : names) {
                statement.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
            }
        }
    }

    @Test
    void givenDatabasesOfEarlierRuns_whenTheStaleOnesAreDropped_thenOnlyOldUnusedOnesOfTheTestNameGo() throws SQLException {
        String oldUnused = "shipcheck_it_aaaaaaaaaaa1";
        String oldInUse = "shipcheck_it_aaaaaaaaaaa2";
        String fresh = "shipcheck_it_aaaaaaaaaaa3";
        String withoutComment = "shipcheck_it_aaaaaaaaaaa4";
        String garbledComment = "shipcheck_it_aaaaaaaaaaa5";
        String notTheNameOfOne = "shipcheck_it_not_hex_at_all";
        String otherPrefix = "shipcheck_dev_aaaaaaaaaaa6";
        List<String> all = List.of(oldUnused, oldInUse, fresh, withoutComment, garbledComment, notTheNameOfOne, otherPrefix);
        try {
            stage(oldUnused, "shipcheck-test 0");
            stage(oldInUse, "shipcheck-test 0");
            stage(fresh, "shipcheck-test " + System.currentTimeMillis());
            stage(withoutComment, null);
            stage(garbledComment, "shipcheck-test not-a-number");
            stage(notTheNameOfOne, "shipcheck-test 0");
            stage(otherPrefix, "shipcheck-test 0");

            List<String> dropped;
            try (Connection session = ThrowawayDatabase.connectTo(oldInUse)) {
                assertTrue(session.isValid(2));

                dropped = ThrowawayDatabase.dropStale();
            }

            assertTrue(dropped.containsAll(List.of(oldUnused, withoutComment, garbledComment)), dropped.toString());
            for (String kept : List.of(oldInUse, fresh, notTheNameOfOne, otherPrefix)) {
                assertFalse(dropped.contains(kept), kept);
                assertTrue(exists(kept), kept + " must stay");
            }
            for (String gone : List.of(oldUnused, withoutComment, garbledComment)) {
                assertFalse(exists(gone), gone + " must be dropped");
            }
        } finally {
            remove(all);
        }
    }

    @Test
    void givenADatabaseOfThisRun_whenTheStaleOnesAreDropped_thenItStays() throws SQLException {
        try (ThrowawayDatabase mine = ThrowawayDatabase.create()) {
            ThrowawayDatabase.dropStale();

            assertTrue(exists(mine.name()), "a database that is in use, and new, is not stale");
            assertEquals(0, mine.count("SELECT count(*) FROM project"), "and it is still usable");
        }
    }

    @Test
    void givenTheOpenDatabases_whenOneIsClosed_thenOnlyTheOtherIsStillTracked() {
        ThrowawayDatabase first = ThrowawayDatabase.createEmpty();
        ThrowawayDatabase second = ThrowawayDatabase.createEmpty();
        try {
            assertTrue(ThrowawayDatabase.openNames().containsAll(List.of(first.name(), second.name())));

            first.close();

            assertFalse(ThrowawayDatabase.openNames().contains(first.name()));
            assertTrue(ThrowawayDatabase.openNames().contains(second.name()));
        } finally {
            first.close();
            second.close();
        }
    }

    @Test
    void givenAJvmThatCreatesADatabaseAndEndsWithoutClosingIt_whenItHasEnded_thenTheShutdownHookDroppedIt() throws Exception {
        Path log = Files.createTempFile("shipcheck-hook", ".log");
        try {
            List<String> command = new ArrayList<>();
            command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            command.add("-cp");
            command.add(System.getProperty("java.class.path"));
            command.add(ThrowawayDatabaseHookProbe.class.getName());
            Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            assertTrue(process.waitFor(120, TimeUnit.SECONDS), "the probe did not end");
            String output = Files.readString(log);

            assertEquals(0, process.exitValue(), output);
            String name = output.lines().filter(line -> line.startsWith("DB=")).findFirst().orElseThrow().substring(3);
            assertTrue(name.startsWith(ThrowawayDatabase.PREFIX), name);
            assertFalse(exists(name), "the hook of the ended JVM drops the database it left open");
        } finally {
            Files.deleteIfExists(log);
        }
    }

    @Test
    void givenAnEncodingThatIsNotAName_whenADatabaseIsRequested_thenItIsRefusedBeforeAnySql() {
        assertThrows(IllegalArgumentException.class, () -> ThrowawayDatabase.createEmptyWithEncoding("UTF8'; DROP DATABASE postgres; --"));
    }
}
