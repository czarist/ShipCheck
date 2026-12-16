package io.shipcheck.backend.api;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.core.RunWorker;
import io.shipcheck.backend.ingest.InputChecks;
import io.shipcheck.backend.ingest.InputPath;
import io.shipcheck.backend.model.DeleteOutcome;
import io.shipcheck.backend.model.ListQuery;
import io.shipcheck.backend.model.ProjectRepository;
import io.shipcheck.backend.model.RunLifecycle;
import io.shipcheck.backend.model.RunRepository;
import io.shipcheck.backend.model.Timestamps;
import io.shipcheck.backend.model.Views.Page;
import io.shipcheck.backend.model.Views.ProjectView;
import io.shipcheck.backend.model.Views.RunView;
import io.vertx.core.http.HttpServerRequest;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The projects of docs/api.md: create, list, read and delete, and the runs of a project. The order of
 * the checks is the contract's: the body or query is validated (400) before the resource named in the
 * path is looked up (404), and the state of the resource (409) comes last.
 */
@Path("/api/v1/projects")
@Produces(MediaType.APPLICATION_JSON)
public class ProjectResource {

    @Inject
    ProjectRepository projects;

    @Inject
    RunRepository runs;

    @Inject
    RunLifecycle lifecycle;

    @Inject
    RunWorker worker;

    @Inject
    InputPath.Platform platform;

    @Inject
    ModuleRegistry modules;

    @GET
    public Page<ProjectView> list(@Context UriInfo uri) {
        ListQuery query = QueryValidator.validate(uri.getQueryParameters(), QueryValidator.PROJECTS);
        return projects.list(query);
    }

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public Response create(JsonNode body) {
        String name = parseName(body);
        ProjectView project = projects.create(name, Timestamps.now());
        return Response.status(201)
                .header("Location", "/api/v1/projects/" + project.id())
                .entity(project)
                .build();
    }

    @GET
    @Path("/{projectId}")
    public ProjectView get(@Context HttpServerRequest request) {
        return projects.find(projectId(request)).orElseThrow(ProjectResource::notFound);
    }

    @DELETE
    @Path("/{projectId}")
    public Response delete(@Context HttpServerRequest request) {
        DeleteOutcome outcome = projects.delete(projectId(request));
        return switch (outcome) {
            case DELETED -> Response.noContent().build();
            case NOT_FOUND -> throw notFound();
            case IN_PROGRESS -> throw new ApiException(ErrorCode.RUN_IN_PROGRESS);
        };
    }

    @GET
    @Path("/{projectId}/runs")
    public Page<RunView> listRuns(@Context HttpServerRequest request, @Context UriInfo uri) {
        ListQuery query = QueryValidator.validate(uri.getQueryParameters(), QueryValidator.RUNS);
        return runs.listByProject(projectId(request), query).orElseThrow(ProjectResource::notFound);
    }

    /**
     * Queues a run: the body is validated (400), then the project must exist (404), then the input is stat-checked
     * (422), and only then is the run created, {@code queued}, and the worker woken. What happens to the input after
     * this answer (a path that vanished, an archive that turns out to be bad) is the worker's business and ends in a
     * finding or a {@code failed} run, not in an error of this request. The path is never logged.
     */
    @POST
    @Path("/{projectId}/runs")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response startRun(@Context HttpServerRequest request, JsonNode body) {
        StartRun.Input input = StartRun.parse(
                body, platform, id -> !CoreModule.ID.equals(id) && modules.find(id).isPresent());
        UUID projectId = projectId(request);
        if (!projects.exists(projectId)) {
            throw notFound();
        }
        InputChecks.check(input.kind(), input.path()).ifPresent(problem -> {
            throw rejected(problem);
        });
        worker.awaitRecovery();
        RunView run = lifecycle.create(projectId, input.kind(), input.path(), input.moduleIds(), Timestamps.now())
                .orElseThrow(ProjectResource::notFound);
        worker.wake();
        return Response.status(202)
                .header("Location", "/api/v1/runs/" + run.id())
                .entity(run)
                .build();
    }

    private static ApiException rejected(InputChecks.Rejection problem) {
        return switch (problem.problem()) {
            case NOT_FOUND -> new ApiException(ErrorCode.INPUT_NOT_FOUND);
            case NOT_READABLE -> new ApiException(ErrorCode.INPUT_NOT_READABLE);
            case KIND_MISMATCH ->
                new ApiException(ErrorCode.INPUT_KIND_MISMATCH, Map.of("actualKind", problem.actualKind()));
            case ARCHIVE_UNREADABLE -> new ApiException(ErrorCode.INPUT_ARCHIVE_UNREADABLE);
        };
    }

    /** Only the canonical form, as written in the path, names a project; anything else names none. */
    private static UUID projectId(HttpServerRequest request) {
        return PathIds.of(request.path()).orElseThrow(ProjectResource::notFound);
    }

    private static ApiException notFound() {
        return new ApiException(ErrorCode.PROJECT_NOT_FOUND);
    }

    /** The name of a valid body; otherwise {@code validation.failed} with every violation. */
    static String parseName(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw Violation.failed(List.of(Violation.expected("", "object")));
        }
        List<Violation> violations = new ArrayList<>();
        String name = null;
        JsonNode submitted = body.get("name");
        if (submitted == null) {
            violations.add(Violation.of("/name", ViolationCode.REQUIRED));
        } else if (!submitted.isString()) {
            violations.add(Violation.expected("/name", "string"));
        } else {
            ProjectName.Result result = ProjectName.check(submitted.asString());
            result.problem().ifPresent(violations::add);
            name = result.name();
        }
        for (Map.Entry<String, JsonNode> member : body.properties()) {
            if (!member.getKey().equals("name")) {
                violations.add(Violation.unknownField("", member.getKey()));
            }
        }
        if (!violations.isEmpty()) {
            throw Violation.failed(violations);
        }
        return name;
    }
}
