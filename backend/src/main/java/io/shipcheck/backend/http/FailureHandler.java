package io.shipcheck.backend.http;

import io.shipcheck.backend.api.ErrorCode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.HttpException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.util.Map;
import org.jboss.logging.Logger;

/**
 * Last resort for failures raised outside the JAX-RS layer (the body reader, the gate itself): they
 * become the single error format, and an unexpected one becomes {@code server.internal} with no
 * detail in the response (the detail goes to the local log only).
 */
@ApplicationScoped
public class FailureHandler {

    private static final Logger LOG = Logger.getLogger(FailureHandler.class);

    @Inject
    ErrorWriter errors;

    void install(@Observes Router router) {
        router.route().failureHandler(this::handle);
    }

    void handle(RoutingContext context) {
        Throwable failure = context.failure();
        int status = context.statusCode();
        if (failure instanceof HttpException http) {
            status = http.getStatusCode();
        }
        switch (status) {
            case 400 -> errors.send(context, ErrorCode.REQUEST_MALFORMED);
            case 404 -> errors.send(context, ErrorCode.RESOURCE_NOT_FOUND);
            case 413 -> errors.send(context, ErrorCode.REQUEST_TOO_LARGE, Map.of("max", RequestGate.MAX_BODY_BYTES));
            default -> {
                // by class and place only: a message may quote what the request contained (see Failures)
                LOG.errorf("Unexpected failure while handling a request: %s", failure == null ? "no failure" : Failures.describe(failure));
                errors.send(context, ErrorCode.SERVER_INTERNAL);
            }
        }
    }
}
