package io.shipcheck.backend.support;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import io.shipcheck.backend.api.ApiException;
import io.shipcheck.backend.api.ErrorCode;
import io.shipcheck.backend.db.Transactions;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.NotSupportedException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;

/**
 * Operations that exist only in the tests. They stand in for the endpoints of later tasks (a PATCH
 * with a merge-patch body, handlers that fail) so the cross-cutting rules of B2 are proved without
 * waiting for B6.
 */
@Path("/api/v1/_test")
@Produces(MediaType.APPLICATION_JSON)
public class TestSupportResource {

    public static final String SECRET = "do-not-leak-this-secret-text";

    /** A path that must never reach a log line. */
    public static final String PATH_MARKER = "secret-path-marker/ü.bin";

    @Inject
    Transactions transactions;

    /** A body-taking operation like PATCH /settings: merge-patch JSON only. */
    @PATCH
    @Path("/patch")
    @Consumes("application/merge-patch+json")
    public Map<String, Object> patch(JsonNode body) {
        return Map.of("type", body.getNodeType().name(), "size", body.size());
    }

    @POST
    @Path("/post")
    @Consumes({"application/json", "text/plain"})
    public Map<String, String> post(String body) {
        return Map.of("length", Integer.toString(body.length()));
    }

    @GET
    @Path("/boom")
    public String boom() {
        throw new IllegalStateException(SECRET);
    }

    /** A Jackson failure that escapes a handler: a body that is not JSON. */
    @GET
    @Path("/jackson")
    public String jackson() {
        return JsonMapper.builder().build().readTree("{not json").toString();
    }

    /**
     * A database failure whose message, in the driver, quotes the row: a CHECK violation of an artifact with a
     * negative size ("Failing row contains (..., secret-path-marker/ü.bin, -1)"). The log must name the constraint
     * and never the path.
     */
    @GET
    @Path("/db-check-violation")
    public String dbCheckViolation() {
        return insertArtifact("gen_random_uuid()", -1);
    }

    /** A unique violation on a path of a run, whose detail in the driver quotes the key. */
    @GET
    @Path("/db-unique-violation/{run}")
    public String dbUniqueViolation(@PathParam("run") String run) {
        return insertArtifact("'" + run + "'::uuid", 1);
    }

    private String insertArtifact(String runExpression, long size) {
        return transactions.write(connection -> {
            // fail closed: these routes insert, so they run on a test database only
            TestDatabases.requireTestDatabase(connection);
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO artifact (id, run_id, path, size_bytes) VALUES (gen_random_uuid(), " + runExpression + ", ?, ?)")) {
                statement.setString(1, PATH_MARKER);
                statement.setLong(2, size);
                statement.executeUpdate();
                return "inserted";
            }
        });
    }

    @GET
    @Path("/api-exception")
    public String apiException() {
        throw new ApiException(ErrorCode.VALIDATION_FAILED, Map.of("violations", List.of(Map.of("field", "/x"))));
    }

    @GET
    @Path("/status/{status}")
    public String status(@PathParam("status") int status) {
        throw new WebApplicationException(SECRET, status);
    }

    @GET
    @Path("/not-found")
    public String notFound() {
        throw new NotFoundException(SECRET);
    }

    @GET
    @Path("/not-allowed")
    public String notAllowed() {
        throw new NotAllowedException("GET", new String[] {"PATCH", "OPTIONS"});
    }

    @GET
    @Path("/not-supported")
    public String notSupported() {
        throw new NotSupportedException(SECRET);
    }
}
