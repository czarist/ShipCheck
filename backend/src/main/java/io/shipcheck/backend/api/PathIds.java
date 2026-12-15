package io.shipcheck.backend.api;

import io.shipcheck.backend.core.Ids;
import java.util.Optional;
import java.util.UUID;

/**
 * The id in a path of the form {@code /api/v1/<collection>/<id>[/...]}, as the client wrote it. The framework
 * hands a resource the percent-decoded segment, so {@code %30} would be read as {@code 0} and one resource would
 * have more than one spelling; docs/api.md ("Ids and timestamps") lets only the canonical form name a resource.
 * The raw path of the request is read here instead, and the same strict parser as everywhere decides.
 */
final class PathIds {

    /** Segments of {@code api/v1/projects/<id>} once the leading slash is gone: api, v1, collection, id. */
    private static final int ID_SEGMENT = 3;

    private PathIds() {}

    /**
     * @param rawPath the path of the request line, percent-encoded as sent, without the query
     * @return the id, or empty when it is not the canonical form (the resource then does not exist)
     */
    static Optional<UUID> of(String rawPath) {
        String[] segments = (rawPath.startsWith("/") ? rawPath.substring(1) : rawPath).split("/", -1);
        return segments.length > ID_SEGMENT ? Ids.parse(segments[ID_SEGMENT]) : Optional.empty();
    }
}
