package io.shipcheck.backend.api;

import io.shipcheck.backend.model.ArtifactRepository;
import io.shipcheck.backend.model.DeleteOutcome;
import io.shipcheck.backend.model.FindingRepository;
import io.shipcheck.backend.model.ListQuery;
import io.shipcheck.backend.model.ModuleResultRepository;
import io.shipcheck.backend.model.RunRepository;
import io.shipcheck.backend.model.Views.AiReportPreviewView;
import io.shipcheck.backend.model.Views.AiReportView;
import io.shipcheck.backend.model.Views.ArtifactView;
import io.shipcheck.backend.model.Views.FindingView;
import io.shipcheck.backend.model.Views.ModuleResultView;
import io.shipcheck.backend.model.Views.Page;
import io.shipcheck.backend.model.Views.RunView;
import io.shipcheck.backend.report.AiReportService;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.ext.web.RoutingContext;
import jakarta.inject.Inject;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.util.UUID;

/**
 * The runs of docs/api.md: read and delete one, and read its findings and its artifacts. A run is created
 * by {@code POST /projects/{projectId}/runs} (B4). The check order is the contract's: the query is validated
 * (400) before the run is looked up (404). The id comes from the raw path ({@link PathIds}), so only its
 * canonical spelling names a run.
 */
@Path("/api/v1/runs")
@Produces(MediaType.APPLICATION_JSON)
public class RunResource {

    @Inject
    RunRepository runs;

    @Inject
    FindingRepository findings;

    @Inject
    ArtifactRepository artifacts;

    @Inject
    ModuleResultRepository results;

    @Inject
    AiReportService aiReports;

    @GET
    @Path("/{runId}")
    public RunView get(@Context HttpServerRequest request) {
        return runs.find(runId(request)).orElseThrow(RunResource::notFound);
    }

    @DELETE
    @Path("/{runId}")
    public Response delete(@Context HttpServerRequest request) {
        DeleteOutcome outcome = runs.delete(runId(request));
        return switch (outcome) {
            case DELETED -> Response.noContent().build();
            case NOT_FOUND -> throw notFound();
            case IN_PROGRESS -> throw new ApiException(ErrorCode.RUN_IN_PROGRESS);
        };
    }

    @GET
    @Path("/{runId}/findings")
    public Page<FindingView> listFindings(@Context HttpServerRequest request, @Context UriInfo uri) {
        ListQuery query = QueryValidator.validate(uri.getQueryParameters(), QueryValidator.FINDINGS);
        return findings.list(runId(request), query).orElseThrow(RunResource::notFound);
    }

    @GET
    @Path("/{runId}/artifacts")
    public Page<ArtifactView> listArtifacts(@Context HttpServerRequest request, @Context UriInfo uri) {
        ListQuery query = QueryValidator.validate(uri.getQueryParameters(), QueryValidator.ARTIFACTS);
        return artifacts.list(runId(request), query).orElseThrow(RunResource::notFound);
    }

    /**
     * The result document of a module in a run. The order of the checks is the contract's: the run (404), then the
     * module (a malformed or unknown id is {@code module_run.not_found}, never a 400), then whether it has ended (409).
     */
    @GET
    @Path("/{runId}/modules/{moduleId}/result")
    public ModuleResultView getModuleResult(@Context HttpServerRequest request) {
        UUID run = runId(request);
        ModuleResultRepository.Lookup lookup = results.find(run, PathIds.moduleId(request.path()).orElse(null));
        return switch (lookup.status()) {
            case RUN_NOT_FOUND -> throw notFound();
            case IN_PROGRESS -> throw new ApiException(ErrorCode.MODULE_RUN_IN_PROGRESS);
            case NOT_FOUND -> throw new ApiException(ErrorCode.MODULE_RUN_NOT_FOUND);
            case FOUND -> lookup.view();
        };
    }

    /**
     * What the next {@code POST} of the AI report would send, whatever the AI settings are; it never contacts a server. The
     * module id is read from the raw path like the run id, so only its canonical spelling names a module.
     */
    @GET
    @Path("/{runId}/modules/{moduleId}/ai-report/preview")
    public AiReportPreviewView getAiReportPreview(@Context HttpServerRequest request) {
        return aiReports.preview(runId(request), moduleId(request));
    }

    /** The AI report of a module in a run, in any status. */
    @GET
    @Path("/{runId}/modules/{moduleId}/ai-report")
    public AiReportView getAiReport(@Context HttpServerRequest request) {
        return aiReports.get(runId(request), moduleId(request));
    }

    /**
     * Asks for an AI report: 202 with the report {@code pending}, which the worker writes one at a time. The operation
     * takes no body (400 {@code request.malformed} for one that is not empty), and the check order is the gate's, then the
     * body, then the run, the module's row, the AI settings and the report that may be pending.
     */
    @POST
    @Path("/{runId}/modules/{moduleId}/ai-report")
    public Response requestAiReport(@Context HttpServerRequest request, @Context RoutingContext context) {
        NoBody.require(request, context);
        AiReportView report = aiReports.request(runId(request), moduleId(request));
        return Response.status(202)
                .header("Location", "/api/v1/runs/" + report.runId() + "/modules/" + report.moduleId() + "/ai-report")
                .entity(report)
                .build();
    }

    private static String moduleId(HttpServerRequest request) {
        return PathIds.moduleId(request.path()).orElse(null);
    }

    /** Only the canonical form names a run; anything else names none. */
    private static UUID runId(HttpServerRequest request) {
        return PathIds.of(request.path()).orElseThrow(RunResource::notFound);
    }

    private static ApiException notFound() {
        return new ApiException(ErrorCode.RUN_NOT_FOUND);
    }
}
