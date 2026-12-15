package io.shipcheck.backend.api;

import io.shipcheck.backend.model.ArtifactRepository;
import io.shipcheck.backend.model.DeleteOutcome;
import io.shipcheck.backend.model.FindingRepository;
import io.shipcheck.backend.model.ListQuery;
import io.shipcheck.backend.model.ModuleResultRepository;
import io.shipcheck.backend.model.RunRepository;
import io.shipcheck.backend.model.Views.ArtifactView;
import io.shipcheck.backend.model.Views.FindingView;
import io.shipcheck.backend.model.Views.ModuleResultView;
import io.shipcheck.backend.model.Views.Page;
import io.shipcheck.backend.model.Views.RunView;
import io.vertx.core.http.HttpServerRequest;
import jakarta.inject.Inject;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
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

    /** Only the canonical form names a run; anything else names none. */
    private static UUID runId(HttpServerRequest request) {
        return PathIds.of(request.path()).orElseThrow(RunResource::notFound);
    }

    private static ApiException notFound() {
        return new ApiException(ErrorCode.RUN_NOT_FOUND);
    }
}
