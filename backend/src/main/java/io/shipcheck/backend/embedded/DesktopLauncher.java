package io.shipcheck.backend.embedded;

import io.quarkus.runtime.Quarkus;
import io.shipcheck.backend.startup.ExitCodes;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;

/**
 * The start and the stop of the backend in the {@code desktop} profile ({@code docs/desktop.md} 2.6 to 2.8,
 * {@code DECISIONS.md} #25 point 7): after the configuration check and before Quarkus, it starts the embedded
 * PostgreSQL and points the datasource at it; then it runs Quarkus (whose Flyway migrates at start).
 *
 * <ul>
 *   <li><b>Exit 69</b> when the database cannot start (binaries, {@code initdb}, a server left by an earlier run
 *       that cannot be stopped, a refused connection), when a migration or the pool fails at start, and when the
 *       server process ends while the backend runs. Exit 78 for a bad {@code SHIPCHECK_DATA_DIR}.
 *   <li><b>Stop request:</b> end of file on standard input (Electron closed the lifeline or died) asks Quarkus to exit
 *       with 0, or, while the database is still starting, cancels the start (the tool that runs is ended, nothing else
 *       is started, the process exits 0). If the process is still alive after {@link #WATCHDOG} the database is stopped
 *       in a thread of its own, and at {@link #HALT_AFTER} the JVM is halted whatever the stop is doing.
 *   <li><b>The database outlives the application by design:</b> a JVM shutdown hook stops it only after Quarkus has
 *       stopped (after the {@code ShutdownEvent} observers, so a run in progress ends against a live database), or,
 *       when Quarkus never started or hangs, after {@link #HOOK_WAIT}; the stop gets {@link #DATABASE_STOP_BUDGET}.
 * </ul>
 *
 * <p><b>The time of a stop</b> (STOP_GRACE_MS is 10 s from the request): end of file on standard input: the application
 * has 5 s ({@link #WATCHDOG}), the database 3.5 s more in the hook, and the watchdog halts at 9 s whatever happens.
 * SIGTERM: the hook waits 5 s for the application and gives the database 3.5 s, 8.5 s at most, and arms the same
 * watchdog (halt at 9 s) in case another hook never returns. A database that did not stop in its budget is left
 * to the next start, which stops it (and a halt at 9 s may leave one that was still stopping).
 * A stop that ends {@code pg_ctl start} waits up to 1.5 s more for the pid file of a server that was forked while the
 * tool was killed (so that it is found and stopped, never left running); that wait is inside the same 3.5 s budget: 1.5 s
 * of waiting, then a fast stop of 2 s at most when the server is found. The bound is 5 s + 3.5 s = 8.5 s, under the halt
 * at 9 s and the 10 s grace; a slower stop (the immediate step of 1 s after a fast stop that did not finish) is cut
 * by the halt and finished by the next start.
 *
 * <p>The password of the database goes to Quarkus as system properties of this process: in no argument and no
 * environment variable, and never printed.
 */
public final class DesktopLauncher {

    /** After a stop request, how long the application has before the database is stopped anyway (STOP_GRACE_MS is 10 s). */
    static final Duration WATCHDOG = Duration.ofSeconds(5);

    /** After a stop request, when the JVM is halted whatever the stop of the database is doing. */
    static final Duration HALT_AFTER = Duration.ofSeconds(9);

    /** How long the shutdown hook waits for Quarkus to finish before it stops the database anyway. */
    static final Duration HOOK_WAIT = Duration.ofSeconds(5);

    /** How long a stop of the database is waited for: two {@code pg_ctl stop} of 2 and 1 seconds fit when the server answers. */
    static final Duration DATABASE_STOP_BUDGET = Duration.ofMillis(3500);

    private static volatile DesktopLauncher active;

    /** Runs the application and reports how it ended: the exit code and the failure of the start, if any. */
    @FunctionalInterface
    interface Application {
        void run(BiConsumer<Integer, Throwable> onExit);
    }

    /** What the launcher uses from the process around it; the real ones are {@link #system}. */
    record Environment(
            Consumer<Runnable> lifeline,
            BiConsumer<String, String> setProperty,
            Consumer<Thread> addShutdownHook,
            IntConsumer requestExit,
            IntConsumer exit,
            IntConsumer halt,
            Duration watchdog,
            Duration haltAfter,
            Duration hookWait,
            Duration stopBudget,
            Duration monitorInterval,
            ProcessTable processes) {}

    private final EmbeddedSettings settings;
    private final EmbeddedDatabase database;
    private final Environment environment;
    private final Application application;
    private final PrintStream err;
    private final CountDownLatch applicationStopped = new CountDownLatch(1);

    /** Counted when Quarkus has returned from its stop, after its last log line (the exit callback of {@code Quarkus.run}). */
    private final CountDownLatch applicationExited = new CountDownLatch(1);

    /** The status a JVM ends with after SIGTERM (128 + 15), for the halt that cuts a hook that never returns. */
    private static final int HALT_CODE_OF_A_SIGNAL = 143;

    private final java.util.concurrent.atomic.AtomicBoolean watchdogArmed = new java.util.concurrent.atomic.AtomicBoolean();

    private volatile boolean stopRequested;
    private volatile boolean applicationRunning;
    private volatile boolean vmShuttingDown;
    private volatile DatabaseConnection connection;

    DesktopLauncher(
            EmbeddedSettings settings,
            EmbeddedDatabase database,
            Environment environment,
            Application application,
            PrintStream err) {
        this.settings = settings;
        this.database = database;
        this.environment = environment;
        this.application = application;
        this.err = err;
    }

    /**
     * The launcher of this process: reads the settings (exit 78 when invalid), then starts everything.
     *
     * @param exit receives the exit code when the configuration is invalid, and the exit code of the process
     */
    public static void launch(
            Function<String, String> env,
            Function<String, String> property,
            Path workingDirectory,
            InputStream stdin,
            PrintStream err,
            IntConsumer exit,
            String... args) {
        EmbeddedSettings.Result result = EmbeddedSettings.read(env, property, workingDirectory);
        if (!result.valid()) {
            err.println("ERROR invalid configuration, the backend did not start (exit " + ExitCodes.CONFIG + ")");
            result.issues().forEach(issue -> err.println("ERROR " + issue.describe()));
            err.flush();
            exit.accept(ExitCodes.CONFIG);
            return;
        }
        new DesktopLauncher(
                        result.settings(),
                        new EmbeddedPostgres(result.settings()),
                        system(stdin, exit),
                        onExit -> Quarkus.run(null, onExit, args),
                        err)
                .run();
    }

    private static Environment system(InputStream stdin, IntConsumer exit) {
        return new Environment(
                onClosed -> StdinLifeline.start(stdin, onClosed),
                System::setProperty,
                Runtime.getRuntime()::addShutdownHook,
                Quarkus::asyncExit,
                exit,
                code -> Runtime.getRuntime().halt(code),
                WATCHDOG,
                HALT_AFTER,
                HOOK_WAIT,
                DATABASE_STOP_BUDGET,
                Duration.ofSeconds(1),
                ProcessTable.SYSTEM);
    }

    /** The launcher of this process, once {@link #run()} began; the observers of the application use it. */
    static Optional<DesktopLauncher> active() {
        return Optional.ofNullable(active);
    }

    void run() {
        active = this;
        environment.addShutdownHook().accept(new Thread(this::onVmShutdown, "embedded-database-stop"));
        environment.lifeline().accept(this::onLifelineClosed);
        try {
            connection = database.start();
        } catch (StartCancelledException e) {
            // a stop request came while the database was starting: the tool that ran was ended, nothing is left
            database.stop();
            if (!vmShuttingDown) {
                environment.exit().accept(0);
            }
            return;
        } catch (DatabaseStartException e) {
            err.println("ERROR the embedded database could not start (exit " + ExitCodes.DATABASE + "): " + e.getMessage());
            if (!e.details().isBlank()) {
                err.println(e.details());
            }
            err.flush();
            environment.exit().accept(ExitCodes.DATABASE);
            return;
        }
        if (stopRequested) {
            database.stop();
            environment.exit().accept(0);
            return;
        }
        environment.setProperty().accept("quarkus.datasource.jdbc.url", connection.jdbcUrl());
        environment.setProperty().accept("quarkus.datasource.username", connection.username());
        environment.setProperty().accept("quarkus.datasource.password", connection.password());
        long server = database.postmasterPid();
        if (server > 0) {
            PostmasterMonitor.start(
                    server,
                    environment.processes(),
                    environment.monitorInterval(),
                    () -> stopRequested || vmShuttingDown || applicationStopped.getCount() == 0,
                    this::onDatabaseLost,
                    database::maintain);
        }
        applicationRunning = true;
        if (stopRequested) {
            environment.requestExit().accept(0);
        }
        application.run(this::onApplicationExit);
    }

    /** What the log says about the database once the application is up (the observer of the start event calls this). */
    void report(Consumer<String> log) {
        DatabaseConnection reached = connection;
        if (reached != null) {
            log.accept("embedded PostgreSQL " + reached.serverVersion() + " on 127.0.0.1:" + reached.port()
                    + ", data folder " + settings.postgresDir());
        }
        database.notes().forEach(log);
    }

    /** Quarkus has stopped serving and its shutdown observers have run (the observer of the stop event calls this). */
    void applicationStopped() {
        applicationStopped.countDown();
    }

    private void onApplicationExit(Integer code, Throwable failure) {
        int exitCode = failure != null && DatabaseFailures.isDatabaseFailure(failure) ? ExitCodes.DATABASE : code;
        applicationStopped.countDown();
        applicationExited.countDown();
        if (!vmShuttingDown) {
            environment.exit().accept(exitCode);
        }
    }

    private void onLifelineClosed() {
        stopRequested = true;
        if (applicationRunning) {
            environment.requestExit().accept(0);
        } else {
            // never behind the start: the tool that runs is ended and the start gives up
            database.cancel();
        }
        armWatchdog(1);
    }

    private void onDatabaseLost() {
        err.println("ERROR the embedded database stopped while the backend was running (exit " + ExitCodes.DATABASE + ")");
        err.flush();
        environment.requestExit().accept(ExitCodes.DATABASE);
        armWatchdog(ExitCodes.DATABASE);
    }

    /**
     * Whatever happens to the orderly stop, the process ends within the grace of the shell: after {@code watchdog} the
     * database is stopped in a thread of its own, and at {@code haltAfter} the JVM is halted whatever that thread is
     * doing. Armed once.
     */
    private void armWatchdog(int haltCode) {
        if (!watchdogArmed.compareAndSet(false, true)) {
            return;
        }
        Thread watchdog = new Thread(
                () -> {
                    try {
                        Thread.sleep(environment.watchdog().toMillis());
                        vmShuttingDown = true;
                        Duration left = environment.haltAfter().minus(environment.watchdog());
                        stopDatabase(left.isNegative() ? Duration.ZERO : left);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    environment.halt().accept(haltCode);
                },
                "stop-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /** Stops the database on a thread of its own and waits for it at most {@code budget}; true when it finished. */
    private boolean stopDatabase(Duration budget) throws InterruptedException {
        Thread stop = new Thread(database::stop, "database-stop");
        stop.setDaemon(true);
        stop.start();
        stop.join(budget.toMillis());
        return !stop.isAlive();
    }

    /** The JVM is ending (SIGTERM, System.exit, a kill by the shell): the database goes after the application. */
    private void onVmShutdown() {
        vmShuttingDown = true;
        // a start in progress is ended at once; a hook of another component that never returns is cut by the watchdog
        database.cancel();
        armWatchdog(HALT_CODE_OF_A_SIGNAL);
        long deadline = System.nanoTime() + environment.hookWait().toNanos();
        try {
            if (applicationRunning && !applicationStopped.await(environment.hookWait().toMillis(), TimeUnit.MILLISECONDS)) {
                err.println("WARN the application did not stop in time; the embedded database is stopped anyway");
            }
            if (!stopDatabase(environment.stopBudget())) {
                err.println("WARN the embedded database did not stop in time; the next start stops it");
            }
            // Quarkus logs "stopped in" after its observers and may return from its own hook before that line is
            // written (its hook skips the wait once the application is cleared): the JVM must not end before the
            // application has returned from its stop, within the same hook wait as above.
            if (applicationRunning) {
                applicationExited.await(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
