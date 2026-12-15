package io.shipcheck.backend.api;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** {@code GET /api/v1/version}: the application version and the version of the REST contract. */
@Path("/api/v1/version")
public class VersionResource {

    /**
     * Version of docs/api.md and docs/api.openapi.yaml implemented here. A contract test compares it
     * with {@code info.version} of the YAML and with the header of the Markdown.
     */
    public static final String API_VERSION = "0.2.3";

    /** The Maven project version, which {@code make version} sets from the root {@code VERSION} file. */
    @ConfigProperty(name = "quarkus.application.version")
    String version;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public VersionInfo version() {
        return new VersionInfo(version, API_VERSION);
    }

    /** The body of docs/api.md "GET /version". */
    public record VersionInfo(String version, String apiVersion) {}
}
