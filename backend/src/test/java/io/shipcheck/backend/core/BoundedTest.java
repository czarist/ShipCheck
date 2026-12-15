package io.shipcheck.backend.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.Bounded.Result;
import io.shipcheck.backend.core.Bounded.Status;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The time budget of a module or an engine adapter (docs/module-interface.md, "Time budget and stopping"). */
@Tag("unit")
class BoundedTest {

    private static final Duration GENEROUS = Duration.ofSeconds(30);
    private static final Duration SHORT = Duration.ofMillis(150);

    @Test
    void givenCodeThatReturns_whenCalled_thenItsValueIsHandedBackFromAThreadOfItsOwn() {
        AtomicReference<Thread> ran = new AtomicReference<>();

        Result<String> result = Bounded.call("shipcheck-test-one", GENEROUS, GENEROUS, () -> false, () -> {}, () -> {
            ran.set(Thread.currentThread());
            return "value";
        });

        assertEquals(Status.DONE, result.status());
        assertEquals("value", result.value());
        assertNull(result.failure());
        assertEquals("shipcheck-test-one", ran.get().getName());
        assertTrue(ran.get() != Thread.currentThread());
        assertTrue(ran.get().isDaemon());
    }

    @Test
    void givenCodeThatReturnsNothing_whenCalled_thenItIsDoneWithNoValue() {
        Result<Object> result = Bounded.call("t", GENEROUS, GENEROUS, () -> false, () -> {}, () -> null);

        assertEquals(Status.DONE, result.status());
        assertNull(result.value());
    }

    @Test
    void givenCodeThatThrows_whenCalled_thenTheThrowableIsHandedBackAndNeverLogged() {
        IllegalStateException failure = new IllegalStateException("a message that quotes a file name");
        AssertionError error = new AssertionError("an error");

        Result<Object> thrown = Bounded.call("t", GENEROUS, GENEROUS, () -> false, () -> {}, () -> {
            throw failure;
        });
        Result<Object> fatal = Bounded.call("t", GENEROUS, GENEROUS, () -> false, () -> {}, () -> {
            throw error;
        });
        Result<Object> checked = Bounded.call("t", GENEROUS, GENEROUS, () -> false, () -> {}, () -> {
            throw new java.io.IOException("io");
        });

        assertEquals(Status.FAILED, thrown.status());
        assertSame(failure, thrown.failure());
        assertNull(thrown.value());
        assertEquals(Status.FAILED, fatal.status());
        assertSame(error, fatal.failure());
        assertEquals(Status.FAILED, checked.status());
        assertInstanceOf(java.io.IOException.class, checked.failure());
    }

    @Test
    void givenCodeThatSawTheStopAndLeftByTheInterruptionTheContractAsksFor_whenItReturns_thenTheVerdictIsStoppedNotFailed() {
        AtomicBoolean stopping = new AtomicBoolean();

        Result<Object> result = Bounded.call("t", GENEROUS, GENEROUS, stopping::get, () -> {}, () -> {
            stopping.set(true);
            throw new InterruptedException("the run was asked to stop");
        });

        assertEquals(Status.STOPPED, result.status());
        assertNull(result.failure());
    }

    @Test
    void givenCodeThatThrowsTheInterruptionWithoutAnyStop_whenCalled_thenItIsAFailureOfTheCode() {
        InterruptedException interruption = new InterruptedException("by itself");

        Result<Object> result = Bounded.call("t", GENEROUS, GENEROUS, () -> false, () -> {}, () -> {
            throw interruption;
        });

        assertEquals(Status.FAILED, result.status());
        assertSame(interruption, result.failure());
    }

    @Test
    void givenCodeThatOutlastsItsBudget_whenCalled_thenItIsAskedToStopAndTheVerdictIsTimedOut() {
        AtomicBoolean timeoutHook = new AtomicBoolean();
        AtomicBoolean interrupted = new AtomicBoolean();

        Result<Object> result = Bounded.call("t", SHORT, GENEROUS, () -> false, () -> timeoutHook.set(true), () -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
            return "late";
        });

        assertEquals(Status.TIMED_OUT, result.status());
        assertNull(result.value());
        assertTrue(timeoutHook.get(), "the hook that makes the Cancellation say so ran");
        assertTrue(interrupted.get(), "the thread of the code was interrupted");
    }

    @Test
    void givenCodeThatIgnoresTheRequestToStop_whenTheGracePasses_thenItIsAbandonedAndTheVerdictStays() {
        AtomicBoolean release = new AtomicBoolean();
        long start = System.nanoTime();
        try {
            Result<Object> result = Bounded.call("shipcheck-test-stubborn", SHORT, SHORT, () -> false, () -> {}, () -> {
                while (!release.get()) {
                    Thread.onSpinWait();
                }
                return null;
            });

            assertEquals(Status.TIMED_OUT, result.status());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(10)) < 0, "the caller did not wait for ever");
        } finally {
            release.set(true);
        }
    }

    /** What the worker gives: the time that is left until a fixed instant, not a fresh span at every look. */
    private static java.util.function.Supplier<Duration> leftOf(Duration span) {
        long until = System.nanoTime() + span.toNanos();
        return () -> Duration.ofNanos(Math.max(0, until - System.nanoTime()));
    }

    @Test
    void givenTheBackendIsStoppingAndTheCodeIgnoresIt_whenTheStopWaitIsShort_thenTheCallerWaitsThatLongNotTheModuleGrace() {
        AtomicBoolean release = new AtomicBoolean();
        long start = System.nanoTime();
        try {
            Result<Object> result = Bounded.call(
                    "shipcheck-test-stubborn-stop", GENEROUS, Duration.ofSeconds(30), () -> true, leftOf(Duration.ofMillis(300)), () -> {}, () -> {
                        while (!release.get()) {
                            Thread.onSpinWait();
                        }
                        return null;
                    });

            assertEquals(Status.STOPPED, result.status());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0, "the 30 s of the grace were not waited");
        } finally {
            release.set(true);
        }
    }

    @Test
    void givenTheBackendStopsWhileTheGraceOfATimeoutRuns_whenTheCodeIgnoresIt_thenTheWaitIsCutToTheStopWait() throws Exception {
        AtomicBoolean release = new AtomicBoolean();
        AtomicBoolean stopping = new AtomicBoolean();
        Thread flipper = new Thread(() -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            stopping.set(true);
        });
        flipper.start();
        long start = System.nanoTime();
        try {
            Result<Object> result = Bounded.call(
                    "shipcheck-test-stubborn-grace", Duration.ofMillis(100), Duration.ofSeconds(30), stopping::get, leftOf(Duration.ofMillis(800)), () -> {}, () -> {
                        while (!release.get()) {
                            Thread.onSpinWait();
                        }
                        return null;
                    });

            assertEquals(Status.TIMED_OUT, result.status());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0);
        } finally {
            release.set(true);
            flipper.join();
        }
    }

    @Test
    void givenTheBackendIsStopping_whenTheCodeIsStillRunning_thenTheVerdictIsStoppedAtOnce() {
        AtomicBoolean stopping = new AtomicBoolean();
        CountDownLatch started = new CountDownLatch(1);
        Thread flipper = new Thread(() -> {
            try {
                started.await();
                Thread.sleep(100);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            stopping.set(true);
        });
        flipper.start();
        AtomicBoolean timeoutHook = new AtomicBoolean();

        Result<Object> result = Bounded.call("t", GENEROUS, GENEROUS, stopping::get, () -> timeoutHook.set(true), () -> {
            started.countDown();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                return "stopped by the interrupt";
            }
            return "not stopped";
        });

        assertEquals(Status.STOPPED, result.status());
        assertTrue(timeoutHook.get());
    }

    @Test
    void givenTheOwnerOfTheWorkerGivesUpWaiting_whenItsThreadIsInterrupted_thenTheCodeIsAskedToStopAndTheVerdictIsStopped() throws Exception {
        AtomicReference<Status> status = new AtomicReference<>();
        AtomicBoolean hook = new AtomicBoolean();
        CountDownLatch inside = new CountDownLatch(1);
        Thread caller = new Thread(() -> status.set(Bounded.call("t", GENEROUS, GENEROUS, () -> false, () -> hook.set(true), () -> {
            inside.countDown();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                return null;
            }
            return null;
        }).status()));
        caller.start();
        assertTrue(inside.await(10, TimeUnit.SECONDS));

        caller.interrupt();
        caller.join(10_000);

        assertFalse(caller.isAlive());
        assertEquals(Status.STOPPED, status.get());
        assertTrue(hook.get());
    }

    @Test
    void givenAnInterruptDuringTheGrace_whenTheCodeIgnoresTheStop_thenTheCallerStopsWaitingAndKeepsTheInterrupt() throws Exception {
        AtomicBoolean release = new AtomicBoolean();
        AtomicReference<Status> status = new AtomicReference<>();
        AtomicBoolean flagAfter = new AtomicBoolean();
        CountDownLatch hookRan = new CountDownLatch(1);
        Thread caller = new Thread(() -> {
            status.set(Bounded.call("shipcheck-test-stubborn", GENEROUS, GENEROUS, () -> false, hookRan::countDown, () -> {
                while (!release.get()) {
                    Thread.onSpinWait();
                }
                return null;
            }).status());
            flagAfter.set(Thread.currentThread().isInterrupted());
        });
        caller.start();
        try {
            Thread.sleep(100);
            caller.interrupt();
            assertTrue(hookRan.await(10, TimeUnit.SECONDS), "the first interrupt starts the stop");
            Thread.sleep(100);
            caller.interrupt();
            caller.join(10_000);

            assertFalse(caller.isAlive());
            assertEquals(Status.STOPPED, status.get());
            assertTrue(flagAfter.get(), "the second interrupt is not swallowed");
        } finally {
            release.set(true);
        }
    }
}
