package io.shipcheck.backend.model;

import java.util.List;
import java.util.Map;

/**
 * The resources of docs/api.md as the repositories return them and the resources serialize them. Member
 * names are the contract's; timestamps are already RFC 3339 strings ({@link Timestamps}); a member that
 * is null on the wire is a null here (the JSON mapper writes nulls).
 */
public final class Views {

    private Views() {}

    /** {@code { items, total, limit, offset }} of every paged list. */
    public record Page<T>(List<T> items, long total, int limit, int offset) {}

    public record InputView(String kind, String path) {}

    /** {@code bySeverity} always has the five severities, most severe first. */
    public record SummaryView(long artifacts, long findings, Map<String, Long> bySeverity) {}

    /** {@code hasResult} is true when the module's result document is stored (it ended {@code completed} and put one). */
    public record ModuleRunView(String moduleId, String version, String status, long findings, boolean hasResult) {}

    public record RunView(
            String id,
            String projectId,
            String status,
            String phase,
            InputView input,
            String engine,
            String createdAt,
            String startedAt,
            String finishedAt,
            SummaryView summary,
            List<ModuleRunView> modules) {}

    public record ProjectView(String id, String name, String createdAt, long runCount, RunView lastRun) {}

    public record ArtifactView(String id, String path, long sizeBytes) {}

    public record LocationView(String path, Integer line) {}

    public record EvidenceView(String excerpt) {}

    public record FindingView(
            String id,
            String runId,
            String moduleId,
            String code,
            String severity,
            Map<String, Object> params,
            LocationView location,
            EvidenceView evidence) {}

    /** {@code GET /runs/{runId}/modules/{moduleId}/result}: the document is the module's own, as it stored it. */
    public record ModuleResultView(
            String runId, String moduleId, String moduleVersion, String schema, Map<String, Object> document) {}

    /** {@code failure} of an AI report: the lower case {@code AiResult} status (or {@code interrupted}) and cause. */
    public record AiReportFailureView(String status, String cause) {}

    public record AiReportFactsView(int sent, boolean truncated) {}

    /**
     * {@code GET /runs/{runId}/modules/{moduleId}/ai-report}: {@code text} is the plain text answer (only when
     * {@code ready}), {@code failure} is set only when {@code failed}.
     */
    public record AiReportView(
            String runId,
            String moduleId,
            String instructionId,
            String status,
            String language,
            String createdAt,
            String finishedAt,
            String text,
            AiReportFailureView failure,
            AiReportFactsView facts) {}

    public record AiReportFactView(String label, String value) {}

    /** {@code GET .../ai-report/preview}: what the next request would send. */
    public record AiReportPreviewView(
            String runId,
            String moduleId,
            String instructionId,
            String instruction,
            String systemMessage,
            String language,
            List<AiReportFactView> facts,
            boolean truncated) {}

    /** {@code aiReport} is whether the module can write an AI report (it implements {@code ReportEnricher}). */
    public record ModuleView(String id, String version, String state, List<String> findingCodes, boolean aiReport) {}
}
