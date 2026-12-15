package io.shipcheck.backend.embedded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The small parts of the embedded database: the pid file, the lifeline, the monitor, the table of processes, the failures. */
@Tag("unit")
class SmallPartsTest {

    @TempDir
    Path root;

    // ---- postmaster.pid -------------------------------------------------------------------------------------

    @Test
    void givenAPostmasterPidFile_whenRead_thenTheProcessTheFolderAndThePortAreThere() throws IOException {
        Path file = Files.writeString(
                root.resolve("postmaster.pid"), "123\n/data/postgres/data\n1797348575\n54329\n\n127.0.0.1\n   365588         4\nready   \n");

        assertEquals(Optional.of(new PostmasterPid(123, "/data/postgres/data", 54329, 1797348575L)), PostmasterPid.read(file));
    }

    @Test
    void givenAStartTimeThatIsNotANumber_whenRead_thenItIsMinusOneAndTheRestIsStillThere() throws IOException {
        Path file = Files.writeString(root.resolve("postmaster.pid"), "123\n/data/postgres/data\nyesterday\n54329\n");

        assertEquals(Optional.of(new PostmasterPid(123, "/data/postgres/data", 54329, -1)), PostmasterPid.read(file));
        assertEquals(new PostmasterPid(1, "/d", 2, -1), new PostmasterPid(1, "/d", 2));
    }

    @Test
    void givenNoFileOrNoPostmasterFile_whenRead_thenItIsEmpty() throws IOException {
        assertEquals(Optional.empty(), PostmasterPid.read(root.resolve("missing")));
        assertEquals(Optional.empty(), PostmasterPid.read(Files.writeString(root.resolve("short"), "123\n/data\n")));
        assertEquals(Optional.empty(), PostmasterPid.read(Files.writeString(root.resolve("words"), "abc\n/data\n1\n5432\n")));
        assertEquals(Optional.empty(), PostmasterPid.read(Files.writeString(root.resolve("port"), "123\n/data\n1\nabc\n")));
        assertEquals(Optional.empty(), PostmasterPid.read(Files.writeString(root.resolve("zero"), "0\n/data\n1\n5432\n")));
        assertEquals(Optional.empty(), PostmasterPid.read(Files.writeString(root.resolve("big"), "1\n".repeat(5000))));
        assertEquals(Optional.empty(), PostmasterPid.read(root));
    }

    // ---- the failures of the database ----------------------------------------------------------------------

    @Test
    void givenCausesInAChain_whenAskedWhetherItIsTheDatabase_thenSqlFlywayAgroalAndOurOwnAre() {
        assertTrue(DatabaseFailures.isDatabaseFailure(new RuntimeException("Failed to start", new SQLException("down"))));
        assertTrue(DatabaseFailures.isDatabaseFailure(new RuntimeException(new RuntimeException(new FlywayException("x")))));
        assertTrue(DatabaseFailures.isDatabaseFailure(new DatabaseStartException("x")));
        assertFalse(DatabaseFailures.isDatabaseFailure(new IllegalStateException("something else", new IOException("disk"))));
        assertFalse(DatabaseFailures.isDatabaseFailure(null));
    }

    @Test
    void givenACauseThatIsItsOwnCause_whenAsked_thenItEnds() {
        RuntimeException selfish = new RuntimeException("loop") {
            @Override
            public synchronized Throwable getCause() {
                return this;
            }
        };

        assertFalse(DatabaseFailures.isDatabaseFailure(selfish));
    }

    @Test
    void givenACauseChainThatIsVeryLong_whenAsked_thenItStopsLooking() {
        Throwable chain = new SQLException("too deep to matter");
        for (int i = 0; i < 40; i++) {
            chain = new RuntimeException(chain);
        }

        assertFalse(DatabaseFailures.isDatabaseFailure(chain));
    }

    @Test
    void givenAFailureWithDetails_whenRead_thenTheDetailsAreThereAndAMissingOneIsEmpty() {
        assertEquals("tail", new DatabaseStartException("m", "tail", null).details());
        assertEquals("", new DatabaseStartException("m", null, null).details());
        assertEquals("", new DatabaseStartException("m").details());
        assertEquals("c", new DatabaseStartException("m", new RuntimeException("c")).getCause().getMessage());
    }

    // ---- the lifeline ---------------------------------------------------------------------------------------

    @Test
    void givenAnInputThatEnds_whenTheLifelineReadsIt_thenTheEndIsReportedOnceAfterWhateverWasWritten() throws Exception {
        AtomicInteger closed = new AtomicInteger();

        Thread thread = StdinLifeline.start(new ByteArrayInputStream("ignored bytes".getBytes()), closed::incrementAndGet);
        thread.join(5000);

        assertEquals(1, closed.get());
        assertTrue(thread.isDaemon());
        assertEquals("stdin-lifeline", thread.getName());
    }

    @Test
    void givenAnInputThatIsBroken_whenTheLifelineReadsIt_thenItIsTheSameAsTheEnd() throws Exception {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("broken pipe");
            }
        };
        AtomicInteger closed = new AtomicInteger();

        StdinLifeline.start(broken, closed::incrementAndGet).join(5000);

        assertEquals(1, closed.get());
    }

    @Test
    void givenAnInputThatStaysOpen_whenTheLifelineReadsIt_thenNothingIsReported() throws Exception {
        java.io.PipedOutputStream writer = new java.io.PipedOutputStream();
        java.io.PipedInputStream reader = new java.io.PipedInputStream(writer);
        AtomicInteger closed = new AtomicInteger();

        Thread thread = StdinLifeline.start(reader, closed::incrementAndGet);
        writer.write(1);
        writer.flush();
        Thread.sleep(150);

        assertEquals(0, closed.get(), "bytes are not a stop request");
        assertTrue(thread.isAlive());
        writer.close();
        thread.join(5000);
        assertEquals(1, closed.get());
    }

    // ---- the monitor ------------------------------------------------------------------------------------------

    @Test
    void givenAServerThatEnds_whenMonitored_thenTheLossIsReportedOnce() throws Exception {
        AtomicBoolean alive = new AtomicBoolean(true);
        AtomicInteger lost = new AtomicInteger();

        Thread thread = PostmasterMonitor.start(7, table(alive), Duration.ofMillis(10), () -> false, lost::incrementAndGet);
        Thread.sleep(50);
        assertEquals(0, lost.get());
        alive.set(false);
        thread.join(5000);

        assertEquals(1, lost.get());
        assertTrue(thread.isDaemon());
    }

    @Test
    void givenAServerThatEndsWhileStopping_whenMonitored_thenItIsNotALoss() throws Exception {
        AtomicBoolean alive = new AtomicBoolean(false);
        AtomicBoolean stopping = new AtomicBoolean(true);
        AtomicInteger lost = new AtomicInteger();

        PostmasterMonitor.start(7, table(alive), Duration.ofMillis(10), stopping::get, lost::incrementAndGet).join(5000);

        assertEquals(0, lost.get());
    }

    @Test
    void givenAServerThatEndsJustAsTheStopBegins_whenMonitored_thenItIsNotALoss() throws Exception {
        AtomicBoolean alive = new AtomicBoolean(false);
        AtomicInteger asked = new AtomicInteger();
        AtomicInteger lost = new AtomicInteger();

        // not stopping when the loop begins, stopping when the loss is about to be reported
        PostmasterMonitor.start(7, table(alive), Duration.ofMillis(10), () -> asked.getAndIncrement() >= 1, lost::incrementAndGet)
                .join(5000);

        assertEquals(0, lost.get());
    }

    @Test
    void givenAMonitorThatIsInterrupted_whenItSleeps_thenItEnds() throws Exception {
        Thread thread = PostmasterMonitor.start(7, table(new AtomicBoolean(true)), Duration.ofSeconds(30), () -> false, () -> {});
        Thread.sleep(50);

        thread.interrupt();
        thread.join(5000);

        assertFalse(thread.isAlive());
    }

    private static ProcessTable table(AtomicBoolean alive) {
        return new ProcessTable() {
            @Override
            public Optional<Details> details(long pid) {
                return alive.get() ? Optional.of(new Details("postgres", java.util.List.of(), Optional.empty(), Optional.empty())) : Optional.empty();
            }

            @Override
            public boolean isAlive(long pid) {
                return alive.get();
            }
        };
    }

    @Test
    void givenTheMonitor_whenTheServerLives_thenTheHousekeepingRunsAtEveryPoll() throws Exception {
        AtomicBoolean alive = new AtomicBoolean(true);
        AtomicInteger ticks = new AtomicInteger();

        Thread thread = PostmasterMonitor.start(7, table(alive), Duration.ofMillis(10), () -> false, () -> {}, ticks::incrementAndGet);
        Thread.sleep(100);
        alive.set(false);
        thread.join(5000);

        assertTrue(ticks.get() >= 2, "ticks: " + ticks.get());
    }

    @Test
    void givenTheRealTable_whenAskedForThisProcess_thenItSaysItsProgramItsStartAndItsFolder() {
        ProcessTable.Details self = ProcessTable.SYSTEM.details(ProcessHandle.current().pid()).orElseThrow();

        assertEquals("java", self.program());
        assertTrue(self.startedAt().isPresent());
        assertEquals(Path.of(System.getProperty("user.dir")).toAbsolutePath(), self.workingDirectory().orElseThrow());
        assertEquals(Optional.empty(), ProcessTable.SYSTEM.details(4_000_000_000L));
    }

    @Test
    void givenDetailsWithNoCommand_whenAskedForTheProgram_thenItIsEmpty() {
        assertEquals("", new ProcessTable.Details("", java.util.List.of(), Optional.empty(), Optional.empty()).program());
        assertEquals("postgres.exe", new ProcessTable.Details("C:\\pg\\bin\\POSTGRES.EXE".replace('\\', '/'), java.util.List.of(), Optional.empty(), Optional.empty()).program());
    }

    // ---- the table of processes ---------------------------------------------------------------------------------

    @Test
    void givenTheRealTable_whenAskedAboutThisProcess_thenItIsAliveAndNotAPostgres() {
        long self = ProcessHandle.current().pid();

        assertTrue(ProcessTable.SYSTEM.isAlive(self));
        assertFalse(ProcessTable.SYSTEM.isPostgres(self));
        assertFalse(ProcessTable.zombie(self));
    }

    @Test
    void givenAProcessThatDoesNotExist_whenAsked_thenItIsNeitherAliveNorAPostgres() {
        long absent = 4_000_000_000L;

        assertFalse(ProcessTable.SYSTEM.isAlive(absent));
        assertFalse(ProcessTable.SYSTEM.isPostgres(absent));
        assertFalse(ProcessTable.zombie(absent));
    }

    @Test
    void givenAChildThatEnded_whenAsked_thenItIsNotAlive() throws Exception {
        Process child = new ProcessBuilder("true").start();
        child.waitFor(10, TimeUnit.SECONDS);

        assertFalse(ProcessTable.SYSTEM.isAlive(child.pid()));
    }
}
