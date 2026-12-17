package io.shipcheck.backend.embedded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The sequence of the desktop start and stop: what runs in which order, which exit code each ending has, and that
 * nothing the process prints holds the password. The process around it is a fake; the real one is {@code B12AcceptanceIT}.
 */
@Tag("unit")
class DesktopLauncherTest {

    private static final String PASSWORD = "pw-0123456789-abcdefghijklmnopqrstuvwxyz";

    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8);
    private final List<String> events = new CopyOnWriteArrayList<>();
    private final List<Integer> exits = new CopyOnWriteArrayList<>();
    private final List<Integer> exitRequests = new CopyOnWriteArrayList<>();
    private final List<Integer> halts = new CopyOnWriteArrayList<>();
    private final Map<String, String> properties = new java.util.concurrent.ConcurrentHashMap<>();
    private final List<Thread> hooks = new ArrayList<>();
    private final List<Runnable> lifelines = new ArrayList<>();
    private final FakeDatabase database = new FakeDatabase();
    private BiConsumer<Integer, Throwable> onExit;

    /** The embedded database as a recording fake. */
    private final class FakeDatabase implements EmbeddedDatabase {
        DatabaseStartException failure;
        Runnable duringStart = () -> {};
        long pid = 4321;
        volatile int stops;
        volatile int cancels;
        volatile int maintenance;
        /** A start that does not end until the stop request: like an initdb that takes a minute. */
        boolean slowStart;
        /** A stop that does not return for this long. */
        long stopTakes;
        final java.util.concurrent.CountDownLatch cancelled = new java.util.concurrent.CountDownLatch(1);

        @Override
        public DatabaseConnection start() {
            events.add("database.start");
            duringStart.run();
            if (slowStart) {
                try {
                    cancelled.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw new StartCancelledException();
            }
            if (failure != null) {
                throw failure;
            }
            return new DatabaseConnection("jdbc:postgresql://127.0.0.1:41001/shipcheck", "shipcheck", PASSWORD, 41001, "19.0");
        }

        @Override
        public void cancel() {
            cancels++;
            events.add("database.cancel");
            cancelled.countDown();
        }

        @Override
        public void maintain() {
            maintenance++;
        }

        @Override
        public void stop() {
            stops++;
            events.add("database.stop");
            if (stopTakes > 0) {
                try {
                    Thread.sleep(stopTakes);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        @Override
        public long postmasterPid() {
            return pid;
        }

        @Override
        public List<String> notes() {
            return List.of("a note");
        }
    }

    private final ProcessTable table = new ProcessTable() {
        @Override
        public java.util.Optional<Details> details(long pid) {
            return databaseIsDead
                    ? java.util.Optional.empty()
                    : java.util.Optional.of(new Details("postgres", List.of(), java.util.Optional.empty(), java.util.Optional.empty()));
        }

        @Override
        public boolean isAlive(long pid) {
            return !databaseIsDead;
        }
    };

    private volatile boolean databaseIsDead;

    private DesktopLauncher launcher(Duration watchdog, Duration hookWait) {
        return launcher(watchdog, watchdog.plusMillis(200), hookWait, Duration.ofSeconds(5));
    }

    private DesktopLauncher launcher(Duration watchdog, Duration haltAfter, Duration hookWait, Duration stopBudget) {
        DesktopLauncher.Environment environment = new DesktopLauncher.Environment(
                lifelines::add,
                (name, value) -> {
                    properties.put(name, value);
                    events.add("property " + name);
                },
                hooks::add,
                code -> exitRequests.add(code),
                code -> exits.add(code),
                code -> halts.add(code),
                watchdog,
                haltAfter,
                hookWait,
                stopBudget,
                Duration.ofMillis(20),
                table);
        return new DesktopLauncher(
                new EmbeddedSettings(Path.of("/data"), Path.of("/bin")),
                database,
                environment,
                handler -> {
                    events.add("application.run");
                    onExit = handler;
                },
                err);
    }

    /** A launcher whose watchdog would fire in 30 seconds, that is never within a test. */
    private DesktopLauncher launcher() {
        return launcher(Duration.ofSeconds(30), Duration.ofMillis(100));
    }

    /** A launcher whose watchdog fires after 100 milliseconds. */
    private DesktopLauncher launcherWithAQuickWatchdog() {
        return launcher(Duration.ofMillis(100), Duration.ofMillis(100));
    }

    private String errors() {
        return stderr.toString(StandardCharsets.UTF_8);
    }

    // ---- the start -------------------------------------------------------------------------------------------

    @Test
    void givenADatabaseThatStarts_whenRun_thenTheDatasourceIsSetBeforeTheApplicationRunsAndNothingIsPrinted() {
        DesktopLauncher launcher = launcher();

        launcher.run();

        assertEquals(
                List.of(
                        "database.start",
                        "property quarkus.datasource.jdbc.url",
                        "property quarkus.datasource.username",
                        "property quarkus.datasource.password",
                        "application.run"),
                events);
        assertEquals("jdbc:postgresql://127.0.0.1:41001/shipcheck", properties.get("quarkus.datasource.jdbc.url"));
        assertEquals("shipcheck", properties.get("quarkus.datasource.username"));
        assertEquals(PASSWORD, properties.get("quarkus.datasource.password"));
        assertEquals("", errors());
        assertEquals(1, hooks.size());
        assertEquals(1, lifelines.size());
        assertTrue(DesktopLauncher.active().isPresent());
    }

    @Test
    void givenADatabaseThatCannotStart_whenRun_thenItExits69WithTheReasonAndTheApplicationNeverRuns() {
        database.failure = new DatabaseStartException("initdb failed (exit 1)", "initdb: error: disk full", null);
        DesktopLauncher launcher = launcher();

        launcher.run();

        assertEquals(List.of(69), exits);
        assertEquals(List.of("database.start"), events);
        assertTrue(errors().contains("ERROR the embedded database could not start (exit 69): initdb failed (exit 1)"), errors());
        assertTrue(errors().contains("initdb: error: disk full"));
        assertFalse(errors().contains(PASSWORD));
    }

    @Test
    void givenAFailureWithNoDetails_whenRun_thenOnlyTheMessageIsPrinted() {
        database.failure = new DatabaseStartException("the PostgreSQL binary initdb is missing");

        launcher().run();

        assertEquals(1, errors().lines().count());
    }

    @Test
    void givenTheLifelineClosedWhileTheDatabaseStarts_whenItIsUp_thenItIsStoppedAndTheProcessExits0WithoutTheApplication() {
        DesktopLauncher launcher = launcher();
        database.duringStart = () -> lifelines.get(0).run();

        launcher.run();

        assertEquals(List.of(0), exits);
        assertEquals(List.of("database.start", "database.cancel", "database.stop"), events);
        assertEquals(1, database.stops);
    }

    // ---- a stop request never waits behind the start ---------------------------------------------------------------

    private Thread runInAThread(DesktopLauncher launcher) throws InterruptedException {
        Thread thread = new Thread(launcher::run, "the-start");
        thread.setDaemon(true);
        thread.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!events.contains("database.start") && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertTrue(events.contains("database.start"), "the database never began to start");
        return thread;
    }

    @Test
    void givenADatabaseThatIsStartingSlowly_whenTheLifelineCloses_thenTheStartIsCancelledAtOnceAndTheProcessExits0() throws Exception {
        database.slowStart = true;
        Thread start = runInAThread(launcher());

        lifelines.get(0).run();
        start.join(5000);

        assertFalse(start.isAlive(), "the start did not end after the stop request");
        assertEquals(List.of(0), exits, "a stop that was asked for is not a failure");
        assertEquals(1, database.cancels);
        assertEquals(1, database.stops, "the clean-up of what the start left");
        assertFalse(events.contains("application.run"));
        assertEquals("", errors());
    }

    @Test
    void givenADatabaseThatIsStartingSlowly_whenTheVmShutsDown_thenTheStartIsCancelledAndNeverCallsExit() throws Exception {
        database.slowStart = true;
        Thread start = runInAThread(launcher());

        hooks.get(0).run();
        start.join(5000);

        assertFalse(start.isAlive());
        assertEquals(List.of(), exits, "System.exit inside a shutdown would never return");
        assertTrue(database.cancels >= 1);
        assertTrue(database.stops >= 1);
    }

    @Test
    void givenAStopOfTheDatabaseThatHangs_whenTheLifelineCloses_thenTheProcessIsHaltedAtTheFixedDeadlineAnyway() throws Exception {
        database.stopTakes = 20_000;
        launcher(Duration.ofMillis(100), Duration.ofMillis(400), Duration.ofMillis(100), Duration.ofSeconds(5)).run();

        long begin = System.nanoTime();
        lifelines.get(0).run();
        awaitHalts();

        long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
        assertTrue(took < 3000, "halted at the deadline, not after the stop: " + took + " ms");
        assertEquals(List.of(1), halts);
        assertEquals(1, database.stops, "the stop had begun and was still going");
    }

    @Test
    void givenAHookWhoseStopOfTheDatabaseHangs_whenTheVmShutsDown_thenItReturnsAfterTheBudgetAndSaysSo() throws Exception {
        database.stopTakes = 20_000;
        launcher(Duration.ofSeconds(30), Duration.ofSeconds(31), Duration.ofMillis(50), Duration.ofMillis(300)).run();

        long begin = System.nanoTime();
        hooks.get(0).run();

        long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
        assertTrue(took < 3000, "the hook gave up on the stop after its budget: " + took + " ms");
        assertTrue(errors().contains("WARN the embedded database did not stop in time"), errors());
    }

    @Test
    void givenAHookThatEndsTheJvmNever_whenTheVmShutsDown_thenTheWatchdogHaltsWithTheCodeOfASignal() throws Exception {
        launcher(Duration.ofMillis(100), Duration.ofMillis(300), Duration.ofMillis(50), Duration.ofMillis(100)).run();

        hooks.get(0).run();
        awaitHalts();

        assertEquals(List.of(143), halts);
    }

    @Test
    void givenTwoStopRequests_whenTheLifelineClosesTwice_thenTheWatchdogRunsOnce() throws Exception {
        launcherWithAQuickWatchdog().run();

        lifelines.get(0).run();
        lifelines.get(0).run();
        awaitHalts();
        Thread.sleep(300);

        assertEquals(List.of(1), halts);
        assertEquals(1, database.stops);
    }

    @Test
    void givenARunningDatabase_whenTheMonitorPolls_thenTheHousekeepingOfTheDatabaseRuns() throws Exception {
        launcher().run();

        Thread.sleep(150);

        assertTrue(database.maintenance >= 2, "maintenance runs: " + database.maintenance);
    }

    // ---- the end of the application ----------------------------------------------------------------------

    @Test
    void givenAnApplicationThatEndsNormally_whenItExits_thenTheProcessExitsWithItsCode() {
        launcher().run();

        onExit.accept(0, null);

        assertEquals(List.of(0), exits);
    }

    @Test
    void givenAStartFailureOfFlyway_whenTheApplicationExits_thenTheExitCodeIs69() {
        launcher().run();

        onExit.accept(1, new RuntimeException("Failed to start quarkus", new FlywayException("migration failed")));

        assertEquals(List.of(69), exits);
    }

    @Test
    void givenAStartFailureThatIsNotTheDatabase_whenTheApplicationExits_thenTheCodeIsKept() {
        launcher().run();

        onExit.accept(1, new IllegalStateException("something else"));

        assertEquals(List.of(1), exits);
    }

    @Test
    void givenTheVmIsAlreadyShuttingDown_whenTheApplicationExits_thenExitIsNotCalledAgain() throws Exception {
        DesktopLauncher launcher = launcher();
        launcher.run();
        launcher.applicationStopped();
        hooks.get(0).run();

        onExit.accept(0, null);

        assertEquals(List.of(), exits, "System.exit inside a shutdown would never return");
    }

    // ---- the lifeline -------------------------------------------------------------------------------------------

    @Test
    void givenARunningApplication_whenTheLifelineCloses_thenItIsAskedToExitWith0AndTheWatchdogHaltsTheProcessIfItDoesNot()
            throws Exception {
        launcherWithAQuickWatchdog().run();

        lifelines.get(0).run();

        assertEquals(List.of(0), exitRequests);
        awaitHalts();
        assertEquals(List.of(1), halts);
        assertEquals(1, database.stops, "the database was stopped before the halt");
    }

    @Test
    void givenARunningApplication_whenTheLifelineClosesAndTheApplicationEnds_thenTheExitIsTheNormalOne() {
        launcher().run();

        lifelines.get(0).run();
        onExit.accept(0, null);

        assertEquals(List.of(0), exits);
    }

    // ---- the database is lost -------------------------------------------------------------------------------

    @Test
    void givenARunningApplication_whenTheServerProcessEnds_thenItIsAskedToExitWith69AndTheMessageSaysWhy() throws Exception {
        launcherWithAQuickWatchdog().run();

        databaseIsDead = true;

        awaitExitRequest();
        assertEquals(List.of(69), exitRequests);
        assertTrue(errors().contains("ERROR the embedded database stopped while the backend was running (exit 69)"), errors());
        awaitHalts();
        assertEquals(List.of(69), halts);
    }

    @Test
    void givenAServerWithNoKnownProcess_whenRun_thenNothingWatchesIt() throws Exception {
        database.pid = 0;
        launcher().run();

        databaseIsDead = true;
        Thread.sleep(150);

        assertEquals(List.of(), exitRequests);
    }

    @Test
    void givenAnApplicationThatStopped_whenTheServerEnds_thenItIsNotALoss() throws Exception {
        DesktopLauncher launcher = launcher();
        launcher.run();
        launcher.applicationStopped();

        databaseIsDead = true;
        Thread.sleep(150);

        assertEquals(List.of(), exitRequests);
        assertEquals("", errors());
    }

    // ---- the stop of the database ---------------------------------------------------------------------------------

    @Test
    void givenARunningApplication_whenTheVmShutsDown_thenTheDatabaseStopsOnlyAfterTheApplicationStopped() throws Exception {
        DesktopLauncher launcher = launcher(Duration.ofSeconds(30), Duration.ofSeconds(30));
        launcher.run();
        Thread hook = hooks.get(0);

        hook.start();
        Thread.sleep(200);
        assertEquals(0, database.stops, "Quarkus is still stopping: the run in progress needs the database");
        launcher.applicationStopped();
        awaitDatabaseStops(1);
        onExit.accept(0, null);
        hook.join(5000);

        assertFalse(hook.isAlive());
        assertEquals(1, database.stops);
    }

    /** Regression test B16: the SIGTERM hook ended the JVM between the stop of Quarkus and its "stopped in" line. */
    @Test
    void givenAStopOfQuarkusThatHasNotReturnedYet_whenTheVmShutsDown_thenTheHookWaitsForTheApplicationToReturnBeforeTheJvmEnds()
            throws Exception {
        DesktopLauncher launcher = launcher(Duration.ofSeconds(30), Duration.ofSeconds(30));
        launcher.run();
        Thread hook = hooks.get(0);
        hook.start();
        launcher.applicationStopped();
        awaitDatabaseStops(1);

        hook.join(300);
        assertTrue(hook.isAlive(), "the database is stopped, but Quarkus has not written its last line: the JVM must live on");

        onExit.accept(0, null);
        hook.join(5000);

        assertFalse(hook.isAlive());
        assertEquals(List.of(), exits, "System.exit inside a shutdown would never return");
    }

    @Test
    void givenAnApplicationThatStoppedButNeverReturns_whenTheVmShutsDown_thenTheHookEndsAtTheHookWait() throws Exception {
        DesktopLauncher launcher = launcher(Duration.ofSeconds(30), Duration.ofMillis(400));
        launcher.run();
        launcher.applicationStopped();
        long begin = System.nanoTime();

        hooks.get(0).run();

        assertEquals(1, database.stops);
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin) < 3000, "the extra wait is inside the hook wait");
    }

    private void awaitDatabaseStops(int stops) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (database.stops < stops && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(stops, database.stops);
    }

    @Test
    void givenAnApplicationThatNeverStops_whenTheVmShutsDown_thenTheDatabaseIsStoppedAfterTheWaitAndThePasswordIsNotPrinted()
            throws Exception {
        DesktopLauncher launcher = launcher(Duration.ofSeconds(30), Duration.ofMillis(100));
        launcher.run();

        hooks.get(0).run();

        assertEquals(1, database.stops);
        assertTrue(errors().contains("WARN the application did not stop in time"), errors());
        assertFalse(errors().contains(PASSWORD));
    }

    @Test
    void givenNoApplicationRunning_whenTheVmShutsDown_thenTheDatabaseIsStoppedAtOnce() {
        DesktopLauncher launcher = launcher(Duration.ofSeconds(30), Duration.ofSeconds(30));
        database.failure = new DatabaseStartException("failed");
        launcher.run();

        hooks.get(0).run();

        assertEquals(1, database.stops);
    }

    // ---- what the log says ---------------------------------------------------------------------------------------

    @Test
    void givenARunningDatabase_whenReported_thenTheLogSaysWhereItIsAndWhatTheStartDidAndNeverThePassword() {
        DesktopLauncher launcher = launcher();
        launcher.run();
        List<String> lines = new ArrayList<>();

        launcher.report(lines::add);

        assertEquals(
                List.of("embedded PostgreSQL 19.0 on 127.0.0.1:41001, data folder " + Path.of("/data/postgres"), "a note"), lines);
        assertTrue(lines.stream().noneMatch(line -> line.contains(PASSWORD)));
    }

    @Test
    void givenADatabaseThatDidNotStart_whenReported_thenOnlyTheNotesAreSaid() {
        database.failure = new DatabaseStartException("failed");
        DesktopLauncher launcher = launcher();
        launcher.run();
        List<String> lines = new ArrayList<>();

        launcher.report(lines::add);

        assertEquals(List.of("a note"), lines);
    }

    // ---- the static entry ------------------------------------------------------------------------------------------

    @Test
    void givenNoDataFolder_whenLaunched_thenItExits78NamingTheVariableAndNothingStarts() {
        List<Integer> codes = new ArrayList<>();

        DesktopLauncher.launch(
                Map.<String, String>of()::get,
                Map.<String, String>of()::get,
                Path.of("/opt/backend"),
                new ByteArrayInputStream(new byte[0]),
                err,
                codes::add);

        assertEquals(List.of(78), codes);
        assertTrue(errors().contains("ERROR invalid configuration, the backend did not start (exit 78)"), errors());
        assertTrue(errors().contains("ERROR SHIPCHECK_DATA_DIR: is required in the desktop profile"), errors());
    }

    @Test
    void givenARelativeDataFolder_whenLaunched_thenTheValueIsNotEchoed() {
        List<Integer> codes = new ArrayList<>();

        DesktopLauncher.launch(
                Map.of("SHIPCHECK_DATA_DIR", "relative/secret-looking-path")::get,
                Map.<String, String>of()::get,
                Path.of("/opt/backend"),
                new ByteArrayInputStream(new byte[0]),
                err,
                codes::add);

        assertEquals(List.of(78), codes);
        assertFalse(errors().contains("secret-looking-path"));
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private void awaitHalts() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (halts.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertFalse(halts.isEmpty(), "the watchdog never halted the process");
    }

    private void awaitExitRequest() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (exitRequests.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertNotNull(exitRequests.isEmpty() ? null : exitRequests.get(0), "the loss of the database was never noticed");
    }
}
