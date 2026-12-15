package io.shipcheck.backend.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.ws.rs.ext.ReaderInterceptorContext;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@Tag("unit")
class RequestBodyInterceptorTest {

    private final RequestBodyInterceptor interceptor = new RequestBodyInterceptor();

    @Test
    void givenABodyThatIsRead_whenTheReaderSucceeds_thenTheObjectPassesThrough() throws IOException {
        Object body = new Object();

        assertSame(body, interceptor.aroundReadFrom(context(() -> body)));
    }

    @Test
    void givenABodyThatIsNotJson_whenTheReaderFails_thenItIsAMalformedRequestWithoutTheParserMessage() {
        ApiException thrown = assertThrows(ApiException.class, () -> interceptor.aroundReadFrom(context(() -> {
            JsonMapper.builder().build().readTree("{not json");
            return null;
        })));

        assertEquals(ErrorCode.REQUEST_MALFORMED, thrown.code());
        assertEquals("request.malformed", thrown.getMessage());
        assertEquals(java.util.Map.of(), thrown.body().params());
    }

    @Test
    void givenAnotherFailure_whenTheReaderFails_thenItIsNotConvertedToAClientError() {
        IllegalStateException failure = new IllegalStateException("not a parse failure");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> interceptor.aroundReadFrom(context(() -> {
            throw failure;
        })));

        assertSame(failure, thrown);
    }

    private static ReaderInterceptorContext context(Callable<Object> proceed) {
        return (ReaderInterceptorContext) Proxy.newProxyInstance(
                RequestBodyInterceptorTest.class.getClassLoader(),
                new Class<?>[] {ReaderInterceptorContext.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("proceed")) {
                        try {
                            return proceed.call();
                        } catch (RuntimeException | IOException e) {
                            throw e;
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
