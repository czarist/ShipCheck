package io.shipcheck.backend.api;

import io.shipcheck.backend.http.Failures;
import io.shipcheck.backend.http.RequestGate;
import io.shipcheck.backend.http.RouteTable;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.NotSupportedException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

/**
 * Every exception that reaches the JAX-RS layer becomes the single error format of docs/api.md.
 * Nothing about the exception (message, class, stack) goes into the response; an unexpected one is
 * logged locally and answered as {@code server.internal}.
 */
public class ErrorMappers {

    private static final Logger LOG = Logger.getLogger(ErrorMappers.class);

    @ServerExceptionMapper
    public Response apiException(ApiException e) {
        return response(e.code(), e.body().params());
    }

    @ServerExceptionMapper
    public Response notAllowed(NotAllowedException e) {
        List<String> allowed = e.getResponse().getAllowedMethods().stream()
                .sorted(Comparator.comparingInt(RouteTable::order))
                .toList();
        return Response.status(ErrorCode.METHOD_NOT_ALLOWED.status())
                .header("Allow", String.join(", ", allowed))
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(new ErrorBody(ErrorCode.METHOD_NOT_ALLOWED.wire(), Map.of("allowed", allowed)))
                .build();
    }

    @ServerExceptionMapper
    public Response notFound(NotFoundException e) {
        return response(ErrorCode.RESOURCE_NOT_FOUND, Map.of());
    }

    @ServerExceptionMapper
    public Response unsupportedMediaType(NotSupportedException e) {
        return response(ErrorCode.REQUEST_UNSUPPORTED_MEDIA_TYPE, Map.of());
    }

    /** Other framework exceptions carry a status; map the ones the catalogue knows, the rest is internal. */
    @ServerExceptionMapper
    public Response webApplication(WebApplicationException e) {
        return switch (e.getResponse().getStatus()) {
            case 400 -> response(ErrorCode.REQUEST_MALFORMED, Map.of());
            case 413 -> response(ErrorCode.REQUEST_TOO_LARGE, Map.of("max", RequestGate.MAX_BODY_BYTES));
            default -> unexpected(e);
        };
    }

    /** Logged by class and place only: a message may quote a path, a name or a row (see {@link Failures}). */
    @ServerExceptionMapper
    public Response unexpected(Throwable e) {
        LOG.errorf("Unexpected failure while handling a request: %s", Failures.describe(e));
        return response(ErrorCode.SERVER_INTERNAL, Map.of());
    }

    private static Response response(ErrorCode code, Map<String, Object> params) {
        return Response.status(code.status())
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(new ErrorBody(code.wire(), params))
                .build();
    }
}
