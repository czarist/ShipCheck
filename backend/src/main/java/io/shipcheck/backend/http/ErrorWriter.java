package io.shipcheck.backend.http;

import io.shipcheck.backend.api.ErrorBody;
import io.shipcheck.backend.api.ErrorCode;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Writes the single error format of docs/api.md from code that runs outside the JAX-RS layer. */
@ApplicationScoped
public class ErrorWriter {

    @Inject
    ObjectMapper mapper;

    public void send(RoutingContext context, ErrorCode code) {
        send(context, code, Map.of(), Map.of());
    }

    public void send(RoutingContext context, ErrorCode code, Map<String, Object> params) {
        send(context, code, params, Map.of());
    }

    public void send(RoutingContext context, ErrorCode code, Map<String, Object> params, Map<String, String> headers) {
        HttpServerResponse response = context.response();
        if (response.ended() || response.headWritten()) {
            return;
        }
        byte[] json;
        try {
            json = mapper.writeValueAsBytes(new ErrorBody(code.wire(), params));
        } catch (JacksonException e) {
            throw new IllegalStateException("The error body of " + code.wire() + " cannot be serialized", e);
        }
        response.setStatusCode(code.status());
        headers.forEach(response::putHeader);
        response.putHeader("Content-Type", "application/json");
        response.putHeader("Content-Length", Integer.toString(json.length));
        response.end(Buffer.buffer(json));
    }

    /** A response with a status and no body, used where the contract says "empty body". */
    public void sendEmpty(RoutingContext context, int status) {
        HttpServerResponse response = context.response();
        if (response.ended() || response.headWritten()) {
            return;
        }
        response.setStatusCode(status);
        response.putHeader("Content-Length", "0");
        response.end();
    }
}
