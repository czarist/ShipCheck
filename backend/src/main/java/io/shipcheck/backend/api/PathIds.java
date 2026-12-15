package io.shipcheck.backend.api;

import io.shipcheck.backend.core.Ids;
import io.shipcheck.backend.core.ModuleRegistry;
import java.util.Optional;
import java.util.UUID;

/**
 * The id in a path of the form {@code /api/v1/<collection>/<id>[/...]}, as the client wrote it. The framework
 * hands a resource the percent-decoded segment, so {@code %30} would be read as {@code 0} and one resource would
 * have more than one spelling; docs/api.md ("Ids and timestamps") lets only the canonical form name a resource.
 * The raw path of the request is read here instead, and the same strict parser as everywhere decides.
 *
 * <p>The router, on the other hand, chooses the route by the normalized path ({@code /projects/A/../B} is the
 * route of {@code B}), and a resource that read {@code A} from the raw path would act on a resource that the route
 * does not name. A path that has a dot segment ({@code .} or {@code ..}, written or percent-encoded) therefore
 * names no resource at all: it is {@code resource.not_found}, whatever the router made of it.
 */
final class PathIds {

    /** Segments of {@code api/v1/projects/<id>} once the leading slash is gone: api, v1, collection, id. */
    private static final int ID_SEGMENT = 3;

    private PathIds() {}

    /**
     * @param rawPath the path of the request line, percent-encoded as sent, without the query
     * @return the id, or empty when it is not the canonical form (the resource then does not exist)
     * @throws ApiException {@code resource.not_found} when the path has a dot segment
     */
    static Optional<UUID> of(String rawPath) {
        String[] segments = (rawPath.startsWith("/") ? rawPath.substring(1) : rawPath).split("/", -1);
        for (String segment : segments) {
            if (isDotSegment(segment)) {
                throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
            }
        }
        return segments.length > ID_SEGMENT ? Ids.parse(segments[ID_SEGMENT]) : Optional.empty();
    }

    /** Segments of {@code api/v1/runs/<id>/modules/<moduleId>}: api, v1, runs, id, modules, moduleId. */
    private static final int MODULE_SEGMENT = 5;

    /**
     * The module id of {@code /api/v1/runs/<id>/modules/<moduleId>/...}, as the client wrote it. A segment that is not a
     * module id ({@code ^[a-z][a-z0-9_]{0,39}$}, so any percent-encoded spelling too) names no module.
     */
    static Optional<String> moduleId(String rawPath) {
        String[] segments = (rawPath.startsWith("/") ? rawPath.substring(1) : rawPath).split("/", -1);
        if (segments.length <= MODULE_SEGMENT || !ModuleRegistry.MODULE_ID.matcher(segments[MODULE_SEGMENT]).matches()) {
            return Optional.empty();
        }
        return Optional.of(segments[MODULE_SEGMENT]);
    }

    /** {@code .} or {@code ..}, with any of its dots written as {@code %2e} or {@code %2E}. */
    private static boolean isDotSegment(String segment) {
        if (segment.length() > "%2e%2e".length()) {
            return false;
        }
        String dots = segment.replace("%2e", ".").replace("%2E", ".");
        return dots.equals(".") || dots.equals("..");
    }
}
