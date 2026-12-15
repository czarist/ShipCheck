package io.shipcheck.backend.api;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.ext.Provider;
import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.ReaderInterceptorContext;
import java.io.IOException;
import tools.jackson.core.JacksonException;

/**
 * The JSON parse step of the check order: a request body that Jackson cannot read is the client's
 * mistake (400 {@code request.malformed}). Only the reading of the body is covered, on purpose. A
 * Jackson failure anywhere else (writing a response, a handler's own parsing) is a server fault and
 * stays a 500 {@code server.internal}, logged locally by {@link ErrorMappers}.
 */
@Provider
public class RequestBodyInterceptor implements ReaderInterceptor {

    @Override
    public Object aroundReadFrom(ReaderInterceptorContext context) throws IOException, WebApplicationException {
        try {
            return context.proceed();
        } catch (JacksonException e) {
            // The parser message quotes the body: it is neither logged nor sent.
            throw new ApiException(ErrorCode.REQUEST_MALFORMED);
        }
    }
}
