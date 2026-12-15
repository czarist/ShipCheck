package io.shipcheck.backend.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.shipcheck.backend.ai.AiPrompt;
import io.shipcheck.backend.ai.AiTestKit;
import io.shipcheck.backend.ai.FakeWire;
import io.shipcheck.backend.api.ApiException;
import io.shipcheck.backend.api.ErrorCode;
import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.model.AiReportRepository;
import io.shipcheck.backend.model.AiReportRepository.Found;
import io.shipcheck.backend.model.AiReportRepository.Presence;
import io.shipcheck.backend.model.AiReportRepository.Requested;
import io.shipcheck.backend.model.AiReportRepository.Row;
import io.shipcheck.backend.model.AiReportRepository.Started;
import io.shipcheck.backend.model.Views;
import io.shipcheck.backend.model.Views.AiReportView;
import io.shipcheck.backend.modules.build_integrity.BuildIntegrityModule;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The races that the service must answer and that the HTTP tests cannot make: the run or the module's row that vanishes
 * between a check and the storing of the report, and the answer of each outcome of the repository.
 */
@Tag("unit")
class AiReportServiceTest {

    private static final UUID RUN = UUID.fromString("019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f");
    private static final String MODULE = "build_integrity";

    private Row row = Row.COMPLETED;
    private Started started = Started.STARTED;
    private Presence presence = Presence.FOUND;
    private boolean promptThere = true;
    private final AiReportView view = new AiReportView(RUN.toString(), MODULE, "build_integrity.report/1", "pending", "en",
            "2026-12-15T14:03:11.204Z", null, null, null, new Views.AiReportFactsView(1, false));

    private final AiReportRepository repository = new AiReportRepository(null) {
        @Override
        public Row row(UUID runId, String moduleId) {
            return row;
        }

        @Override
        public Requested request(UUID runId, String moduleId, String instructionId, String language, int factsSent, boolean truncated, Instant now) {
            return new Requested(started, started == Started.STARTED ? view : null);
        }

        @Override
        public Found find(UUID runId, String moduleId) {
            return new Found(presence, presence == Presence.FOUND ? view : null);
        }
    };

    private final ReportPrompts prompts = new ReportPrompts(new ModuleRegistry(List.of(new CoreModule(), new BuildIntegrityModule())), repository) {
        @Override
        public Optional<Built> build(UUID runId, String moduleId) {
            return promptThere
                    ? Optional.of(new Built("build_integrity.report/1", AiPrompt.of("Say it.", new AiPrompt.Fact("a", "b"))))
                    : Optional.empty();
        }
    };

    private final AiReportWorker worker = new AiReportWorker(
            null, null, null, false, Duration.ofSeconds(1), Duration.ofMillis(10), Duration.ofMillis(10), Clock.systemUTC());

    private final AiReportService service =
            new AiReportService(repository, prompts, AiTestKit.service(new FakeWire(), AiTestKit.working("en")), worker);

    private static ErrorCode code(Runnable call) {
        return assertThrows(ApiException.class, call::run).code();
    }

    @Test
    void givenARunThatVanishesAfterTheChecks_whenAPreviewOrARequestIsMade_thenItIsRunNotFound() {
        promptThere = false;

        assertEquals(ErrorCode.RUN_NOT_FOUND, code(() -> service.preview(RUN, MODULE)));
        assertEquals(ErrorCode.RUN_NOT_FOUND, code(() -> service.request(RUN, MODULE)));
    }

    @Test
    void givenAModuleThatDidNotCompleteBeforeTheInsert_whenAReportIsRequested_thenItIsRunNotFound() {
        started = Started.GONE;

        assertEquals(ErrorCode.RUN_NOT_FOUND, code(() -> service.request(RUN, MODULE)));
    }

    @Test
    void givenAPendingReport_whenAnotherIsRequested_thenItIsInProgress() {
        started = Started.IN_PROGRESS;

        assertEquals(ErrorCode.AI_REPORT_IN_PROGRESS, code(() -> service.request(RUN, MODULE)));
    }

    @Test
    void givenAStartedReport_whenItIsRequested_thenTheViewOfTheRepositoryIsAnswered() {
        assertSame(view, service.request(RUN, MODULE));
    }

    @Test
    void givenEachStateOfTheModuleRow_whenAPreviewIsAsked_thenTheErrorIsTheContractsError() {
        row = Row.RUN_NOT_FOUND;
        assertEquals(ErrorCode.RUN_NOT_FOUND, code(() -> service.preview(RUN, MODULE)));
        row = Row.IN_PROGRESS;
        assertEquals(ErrorCode.MODULE_RUN_IN_PROGRESS, code(() -> service.preview(RUN, MODULE)));
        row = Row.NOT_FOUND;
        assertEquals(ErrorCode.MODULE_RUN_NOT_FOUND, code(() -> service.preview(RUN, MODULE)));
        row = Row.COMPLETED;
        assertEquals(ErrorCode.MODULE_RUN_NOT_FOUND, code(() -> service.preview(RUN, "core")), "core writes no report");
        assertEquals(MODULE, service.preview(RUN, MODULE).moduleId());
    }

    @Test
    void givenEachPresence_whenTheReportIsRead_thenTheAnswerIsTheReportOrTheRightNotFound() {
        assertSame(view, service.get(RUN, MODULE));
        presence = Presence.RUN_NOT_FOUND;
        assertEquals(ErrorCode.RUN_NOT_FOUND, code(() -> service.get(RUN, MODULE)));
        presence = Presence.NO_MODULE;
        assertEquals(ErrorCode.MODULE_RUN_NOT_FOUND, code(() -> service.get(RUN, MODULE)));
        presence = Presence.NOT_REQUESTED;
        assertEquals(ErrorCode.AI_REPORT_NOT_FOUND, code(() -> service.get(RUN, MODULE)));
        assertEquals(ErrorCode.MODULE_RUN_NOT_FOUND, code(() -> service.get(RUN, "core")), "a module without a report has none to find");
    }
}
