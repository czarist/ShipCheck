package io.shipcheck.backend.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ai.AiPrompt;
import io.shipcheck.backend.ai.AiTestKit;
import io.shipcheck.backend.ai.FakeWire;
import io.shipcheck.backend.model.AiReportRepository;
import io.shipcheck.backend.model.Views.AiReportView;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The worker over the real table: what the last process left {@code pending} is failed {@code interrupted} at start, before
 * the first turn, and what was requested after the start is written in its turn.
 */
@Tag("integration")
class AiReportWorkerDatabaseTest {

    private static final String MODULE = "build_integrity";
    private static final String CREATED = "2026-12-15T10:00:00Z";

    private static ThrowawayDatabase db;
    private static AiReportRepository reports;
    private static Fixtures fixtures;

    private final FakeWire wire = new FakeWire();
    private AiReportWorker worker;
    private UUID project;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
        reports = new AiReportRepository(db.transactions());
        fixtures = db.fixtures();
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    @BeforeEach
    void emptyModel() {
        fixtures.reset();
        project = fixtures.project("Starfall", CREATED);
        wire.answer("Written.");
    }

    @AfterEach
    void stopWorker() {
        if (worker != null) {
            worker.stop();
        }
    }

    private UUID completedRun() {
        UUID run = fixtures.run(project, "completed", CREATED);
        fixtures.runModule(run, 0, MODULE, "completed");
        return run;
    }

    private AiReportWorker worker() {
        PromptSource prompts = (run, module) ->
                Optional.of(new PromptSource.Built("build_integrity.report/1", AiPrompt.of("Say it.", new AiPrompt.Fact("a", "b"))));
        return new AiReportWorker(
                reports,
                prompts,
                AiTestKit.service(wire, AiTestKit.working("en")),
                true,
                Duration.ofSeconds(2),
                Duration.ofMillis(20),
                Duration.ofSeconds(10),
                Clock.systemUTC());
    }

    private static void eventually(BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("the condition did not become true in 20 seconds");
            }
            Thread.sleep(10);
        }
    }

    @Test
    void givenAReportThatTheLastProcessLeftPending_whenTheWorkerStarts_thenItIsFailedInterruptedBeforeAnyCallAndTheNewOnesAreWritten()
            throws Exception {
        UUID left = completedRun();
        UUID fresh = completedRun();
        Instant lastProcess = Instant.now().minusSeconds(3600);
        reports.request(left, MODULE, "build_integrity.report/1", "en", 1, false, lastProcess);
        worker = worker();

        worker.start();
        worker.awaitRecovery();

        AiReportView interrupted = reports.find(left, MODULE).view();
        assertEquals("failed", interrupted.status());
        assertEquals("interrupted", interrupted.failure().status());
        assertNull(interrupted.failure().cause());
        assertEquals(0, wire.calls().size(), "a left-over report is never asked again");

        reports.request(fresh, MODULE, "build_integrity.report/1", "en", 1, false, Instant.now());
        worker.wake();
        eventually(() -> "ready".equals(reports.find(fresh, MODULE).view().status()));

        AiReportView written = reports.find(fresh, MODULE).view();
        assertEquals("Written.", written.text());
        assertTrue(written.finishedAt() != null);
        assertEquals(1, wire.calls().size());
    }

}
