package io.shipcheck.backend.support;

import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;

/**
 * One HTTP exchange as plain objects, for unit tests of the handlers that take a Vert.x
 * {@link RoutingContext}: a request with headers, a method and a path, a failure to report, and a
 * response that records what was written. Only the methods the handlers use exist; any other call
 * fails the test with the method name.
 */
public final class Fakes {

    private Fakes() {}

    public static final class Exchange {

        // request side
        public final MultiMap requestHeaders = MultiMap.caseInsensitiveMultiMap();
        public HttpMethod method = HttpMethod.GET;
        public String path = "/";
        public Throwable failure;
        public int failureStatus = -1;

        // response side
        public int status = 200;
        public final MultiMap responseHeaders = MultiMap.caseInsensitiveMultiMap();
        public String body;
        public boolean ended;
        public boolean headWritten;
        public boolean nextCalled;
        public Handler<Void> headersEndHandler;

        private final RoutingContext context;

        public Exchange() {
            HttpServerResponse response = proxy(HttpServerResponse.class, (self, call, args) -> switch (call.getName()) {
                case "ended" -> ended;
                case "headWritten" -> headWritten;
                case "headers" -> responseHeaders;
                case "setStatusCode" -> {
                    status = (int) args[0];
                    yield self;
                }
                case "putHeader" -> {
                    responseHeaders.set(String.valueOf(args[0]), String.valueOf(args[1]));
                    yield self;
                }
                case "end" -> {
                    if (args != null && args.length == 1 && args[0] instanceof Buffer buffer) {
                        body = buffer.toString(StandardCharsets.UTF_8);
                    }
                    ended = true;
                    yield null;
                }
                default -> unsupported(call.getName());
            });
            HttpServerRequest request = proxy(HttpServerRequest.class, (self, call, args) -> switch (call.getName()) {
                case "headers" -> requestHeaders;
                case "getHeader" -> requestHeaders.get(String.valueOf(args[0]));
                case "method" -> method;
                case "path" -> path;
                case "response" -> response;
                default -> unsupported(call.getName());
            });
            context = proxy(RoutingContext.class, (self, call, args) -> switch (call.getName()) {
                case "request" -> request;
                case "response" -> response;
                case "failure" -> failure;
                case "statusCode" -> failureStatus;
                case "next" -> {
                    nextCalled = true;
                    yield null;
                }
                case "addHeadersEndHandler" -> {
                    @SuppressWarnings("unchecked")
                    Handler<Void> handler = (Handler<Void>) args[0];
                    headersEndHandler = handler;
                    yield 0;
                }
                default -> unsupported(call.getName());
            });
        }

        public RoutingContext context() {
            return context;
        }
    }

    private interface Call {
        Object handle(Object self, java.lang.reflect.Method method, Object[] args);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Call call) {
        InvocationHandler handler = (self, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "toString" -> "fake " + type.getSimpleName();
                    case "hashCode" -> System.identityHashCode(self);
                    default -> self == args[0];
                };
            }
            Object result = call.handle(self, method, args);
            if (result == null && method.getReturnType().isPrimitive()) {
                return method.getReturnType() == boolean.class ? Boolean.FALSE : Integer.valueOf(0);
            }
            return result;
        };
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object unsupported(String name) {
        throw new UnsupportedOperationException("the fake exchange does not implement " + name);
    }
}
