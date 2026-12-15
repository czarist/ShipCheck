package io.shipcheck.backend.support;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import io.shipcheck.backend.api.ApiException;
import io.shipcheck.backend.api.ErrorCode;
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
