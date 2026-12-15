package io.shipcheck.backend.report;

import io.shipcheck.backend.ai.AiAnalysisService;
import io.shipcheck.backend.ai.AiAvailability;
import io.shipcheck.backend.ai.AiPreview;
import io.shipcheck.backend.api.ApiException;
import io.shipcheck.backend.api.ErrorCode;
import io.shipcheck.backend.model.AiReportRepository;
import io.shipcheck.backend.model.AiReportRepository.Found;
import io.shipcheck.backend.model.AiReportRepository.Requested;
import io.shipcheck.backend.model.AiReportRepository.Row;
import io.shipcheck.backend.model.Timestamps;
import io.shipcheck.backend.model.Views.AiReportFactView;
import io.shipcheck.backend.model.Views.AiReportPreviewView;
import io.shipcheck.backend.model.Views.AiReportView;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The three AI report operations of docs/api.md (0.3.0): the preview of what the next request would send, the request
 * (which stores a {@code pending} report and wakes the worker) and the read of the report. The order of the checks is the
 * contract's: the run (404), the module's row in it (404, 409 {@code module_run.in_progress}), whether the module has an
 * AI report at all (404 {@code module_run.not_found}), then the operation's own checks: AI available (409
 * {@code ai.not_available}) and no report pending (409 {@code ai_report.in_progress}).
 *
 * <p>A request never calls the AI: the worker does, one report at a time. A failing call is a {@code failed} report, never
 * an HTTP error.
 */
@ApplicationScoped
public class AiReportService {

    private final AiReportRepository reports;
    private final ReportPrompts prompts;
    private final AiAnalysisService ai;
    private final AiReportWorker worker;

    @Inject
    public AiReportService(AiReportRepository reports, ReportPrompts prompts, AiAnalysisService ai, AiReportWorker worker) {
        this.reports = reports;
        this.prompts = prompts;
        this.ai = ai;
        this.worker = worker;
    }

    /**
     * What the next request would send, as it would be sent, whatever the AI settings are and without contacting any
     * server. {@code moduleId} is {@code null} for an id that is not a module id.
     */
    public AiReportPreviewView preview(UUID runId, String moduleId) {
        checkModule(runId, moduleId);
        PromptSource.Built built = built(runId, moduleId);
        AiPreview preview = ai.preview(built.prompt());
        List<AiReportFactView> facts =
                preview.facts().stream().map(fact -> new AiReportFactView(fact.label(), fact.value())).toList();
        return new AiReportPreviewView(
                runId.toString(),
                moduleId,
                built.instructionId(),
                preview.instruction(),
                preview.systemMessage(),
                preview.language(),
                facts,
                preview.truncated());
    }

    /** Stores a new {@code pending} report (replacing a {@code ready} or {@code failed} one) and wakes the worker. */
    public AiReportView request(UUID runId, String moduleId) {
        worker.awaitRecovery();
        checkModule(runId, moduleId);
        switch (ai.availability()) {
            case DISABLED -> throw new ApiException(ErrorCode.AI_NOT_AVAILABLE, Map.of("reason", "disabled"));
            case NOT_CONFIGURED -> throw new ApiException(ErrorCode.AI_NOT_AVAILABLE, Map.of("reason", "not_configured"));
            case AVAILABLE -> {
                // go on
            }
        }
        PromptSource.Built built = built(runId, moduleId);
        // the language and the facts that the report records are those of the preview, which is the function of the request
        AiPreview preview = ai.preview(built.prompt());
        Requested requested = reports.request(
                runId,
                moduleId,
                built.instructionId(),
                preview.language(),
                preview.facts().size(),
                preview.truncated(),
                Timestamps.now());
        return switch (requested.started()) {
            case STARTED -> {
                worker.wake();
                yield requested.view();
            }
            case IN_PROGRESS -> throw new ApiException(ErrorCode.AI_REPORT_IN_PROGRESS);
            case GONE -> throw new ApiException(ErrorCode.RUN_NOT_FOUND);
        };
    }

    /** The report in any status, or 404: the run, the module's row or the report is missing. */
    public AiReportView get(UUID runId, String moduleId) {
        Found found = reports.find(runId, moduleId);
        return switch (found.presence()) {
            case FOUND -> found.view();
            case RUN_NOT_FOUND -> throw new ApiException(ErrorCode.RUN_NOT_FOUND);
            case NO_MODULE -> throw new ApiException(ErrorCode.MODULE_RUN_NOT_FOUND);
            case NOT_REQUESTED -> throw new ApiException(
                    prompts.enricher(moduleId).isPresent() ? ErrorCode.AI_REPORT_NOT_FOUND : ErrorCode.MODULE_RUN_NOT_FOUND);
        };
    }

    /** The checks that the preview and the request share: the run, the module's row, and that the module has an AI report. */
    private void checkModule(UUID runId, String moduleId) {
        Row row = reports.row(runId, moduleId);
        switch (row) {
            case RUN_NOT_FOUND -> throw new ApiException(ErrorCode.RUN_NOT_FOUND);
            case IN_PROGRESS -> throw new ApiException(ErrorCode.MODULE_RUN_IN_PROGRESS);
            case NOT_FOUND -> throw new ApiException(ErrorCode.MODULE_RUN_NOT_FOUND);
            case COMPLETED -> {
                if (prompts.enricher(moduleId).isEmpty()) {
                    throw new ApiException(ErrorCode.MODULE_RUN_NOT_FOUND);
                }
            }
        }
    }

    /** The module's prompt for the run; the run vanishing between the checks and now is a 404 of the run. */
    private PromptSource.Built built(UUID runId, String moduleId) {
        return prompts.build(runId, moduleId).orElseThrow(() -> new ApiException(ErrorCode.RUN_NOT_FOUND));
    }
}
