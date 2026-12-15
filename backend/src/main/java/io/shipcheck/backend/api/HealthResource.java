package io.shipcheck.backend.api;

import io.shipcheck.backend.db.DatabaseProbe;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Map;

/** {@code GET /api/v1/health}: readiness. 200 when every check is UP, 503 with the same body otherwise. */
@Path("/api/v1/health")
public class HealthResource {

    @Inject
    DatabaseProbe database;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response health() {
        boolean up = database.isUp();
        String status = up ? "UP" : "DOWN";
        return Response.status(up ? 200 : 503)
                .entity(new Health(status, Map.of("database", status)))
                .build();
    }

    /** The body of docs/api.md "GET /health": an overall status and one entry per check. */
    public record Health(String status, Map<String, String> checks) {}
}
