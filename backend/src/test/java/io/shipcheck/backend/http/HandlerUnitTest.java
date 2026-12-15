package io.shipcheck.backend.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.api.ErrorCode;
import io.shipcheck.backend.startup.RuntimeSettings;
import io.shipcheck.backend.support.Fakes;
import io.shipcheck.backend.support.LogCapture;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.handler.HttpException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * The handlers on plain objects: the branches that the HTTP layer in front of them (Netty) keeps
 * from happening in a functional test, such as a Content-Length that is not a number.
 */
@Tag("unit")
class HandlerUnitTest {

    private static final String TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE";

    /** A value whose getter fails: the mapper cannot serialize it. */
    public static class Exploding {
        public String getValue() {
            throw new IllegalArgumentException("cannot be read");
        }
    }

    private static ErrorWriter writer() {
        ErrorWriter writer = new ErrorWriter();
        writer.mapper = JsonMapper.builder().build();
        return writer;
    }

    @Nested
    class ErrorWriterBehaviour {

        @Test
        void givenACodeAndParams_whenSent_thenTheStatusHeadersAndJsonBodyAreWritten() {
            Fakes.Exchange exchange = new Fakes.Exchange();

            writer().send(exchange.context(), ErrorCode.METHOD_NOT_ALLOWED, Map.of("allowed", List.of("GET")), Map.of("Allow", "GET"));

            assertEquals(405, exchange.status);
            assertEquals("GET", exchange.responseHeaders.get("Allow"));
            assertEquals("application/json", exchange.responseHeaders.get("Content-Type"));
            assertEquals(Integer.toString(exchange.body.length()), exchange.responseHeaders.get("Content-Length"));
            assertEquals("{\"code\":\"method.not_allowed\",\"params\":{\"allowed\":[\"GET\"]}}", exchange.body);
        }

        @Test
        void givenAResponseThatIsAlreadyEnded_whenAnErrorIsSent_thenNothingIsWrittenTwice() {
            Fakes.Exchange exchange = new Fakes.Exchange();
            exchange.ended = true;

            writer().send(exchange.context(), ErrorCode.SERVER_INTERNAL);

            assertNull(exchange.body);
            assertEquals(200, exchange.status);
        }

        @Test
        void givenAResponseWhoseHeadWasWritten_whenAnErrorIsSent_thenNothingIsChanged() {
            Fakes.Exchange exchange = new Fakes.Exchange();
            exchange.headWritten = true;

            writer().send(exchange.context(), ErrorCode.SERVER_INTERNAL);
            writer().sendEmpty(exchange.context(), 403);

            assertNull(exchange.body);
            assertFalse(exchange.ended);
        }

        @Test
        void givenParamsThatCannotBeSerialized_whenSent_thenItFailsWithoutWritingAHalfAnswer() {
            Fakes.Exchange exchange = new Fakes.Exchange();
            Map<String, Object> unserializable = Map.of("x", new Exploding());

            assertThrows(IllegalStateException.class, () -> writer().send(exchange.context(), ErrorCode.SERVER_INTERNAL, unserializable));

            assertNull(exchange.body);
            assertFalse(exchange.ended);
        }

        @Test
        void givenAnEmptyAnswer_whenSent_thenTheStatusAndAZeroLengthAreWritten() {
            Fakes.Exchange exchange = new Fakes.Exchange();

            writer().sendEmpty(exchange.context(), 403);

            assertEquals(403, exchange.status);
            assertEquals("0", exchange.responseHeaders.get("Content-Length"));
            assertTrue(exchange.ended);
            assertNull(exchange.body);
        }
    }

    @Nested
    class FailureHandlerBehaviour {

        private Fakes.Exchange failWith(int status, Throwable failure) {
            Fakes.Exchange exchange = new Fakes.Exchange();
            exchange.failureStatus = status;
            exchange.failure = failure;
            FailureHandler handler = new FailureHandler();
            handler.errors = writer();
            handler.handle(exchange.context());
            return exchange;
        }

        @Test
        void givenAStatus400_whenHandled_thenItIsRequestMalformed() {
            Fakes.Exchange exchange = failWith(400, null);

            assertEquals(400, exchange.status);
            assertEquals("{\"code\":\"request.malformed\",\"params\":{}}", exchange.body);
        }

        @Test
        void givenAStatus404_whenHandled_thenItIsResourceNotFound() {
            Fakes.Exchange exchange = failWith(404, null);

            assertEquals(404, exchange.status);
            assertEquals("{\"code\":\"resource.not_found\",\"params\":{}}", exchange.body);
        }

        @Test
        void givenAnHttpExceptionWith413_whenHandled_thenItIsRequestTooLargeWithTheLimit() {
            Fakes.Exchange exchange = failWith(-1, new HttpException(413));

            assertEquals(413, exchange.status);
            assertEquals("{\"code\":\"request.too_large\",\"params\":{\"max\":65536}}", exchange.body);
        }

        @ParameterizedTest
        @ValueSource(ints = {-1, 401, 403, 500, 503})
        void givenAnyOtherStatusOrNone_whenHandled_thenItIsServerInternalWithoutDetail(int status) {
            Fakes.Exchange exchange = failWith(status, new IllegalStateException("secret detail"));

            assertEquals(500, exchange.status);
            assertEquals("{\"code\":\"server.internal\",\"params\":{}}", exchange.body);
            assertFalse(exchange.body.contains("secret"));
        }

        @Test
        void givenAnUnexpectedFailureWhoseMessageQuotesAPath_whenHandled_thenTheLogHasTheClassAndNotTheMessage() {
            try (LogCapture log = new LogCapture()) {
                failWith(500, new IllegalStateException("cannot read Data/secret-level.bin"));

                assertTrue(log.contains("Unexpected failure while handling a request: java.lang.IllegalStateException"), log.lines().toString());
                assertFalse(log.contains("secret-level"), "the message is not logged: " + log.linesWith("secret-level"));
            }
        }

        @Test
        void givenAnInternalStatusWithoutAnyException_whenHandled_thenTheLogSaysSo() {
            try (LogCapture log = new LogCapture()) {
                Fakes.Exchange exchange = failWith(500, null);

                assertEquals(500, exchange.status);
                assertTrue(log.contains("Unexpected failure while handling a request: no failure"), log.lines().toString());
            }
        }
    }

    @Nested
    class GateBehaviour {

        private RequestGate gate() {
            RouteTable routes = new RouteTable(List.of(new RouteTable.Route("GET", "/x", Pattern.compile("/x"), List.of())));
            RuntimeSettings settings = new RuntimeSettings(TOKEN, List.of("app://shipcheck"), List.of());
            return new RequestGate(settings, routes, writer());
        }

        private Fakes.Exchange authedGet(String contentLength) {
            Fakes.Exchange exchange = new Fakes.Exchange();
            exchange.method = HttpMethod.GET;
            exchange.path = "/x";
            exchange.requestHeaders.add("Host", "localhost");
            exchange.requestHeaders.add("Authorization", "Bearer " + TOKEN);
            if (contentLength != null) {
                exchange.requestHeaders.add("Content-Length", contentLength);
            }
            return exchange;
        }

        @ParameterizedTest
        @ValueSource(strings = {"abc", "-1", "1.5", "", "99999999999999999999"})
        void givenAContentLengthThatIsNotANonNegativeInteger_whenGated_thenItIsRequestMalformed(String contentLength) {
            Fakes.Exchange exchange = authedGet(contentLength);

            gate().handle(exchange.context());

            assertEquals(400, exchange.status);
            assertEquals("{\"code\":\"request.malformed\",\"params\":{}}", exchange.body);
            assertFalse(exchange.nextCalled);
        }

        @Test
        void givenAValidRequest_whenGated_thenItPassesToTheNextHandler() {
            Fakes.Exchange exchange = authedGet("0");

            gate().handle(exchange.context());

            assertTrue(exchange.nextCalled);
            assertNull(exchange.body);
        }

        @Test
        void givenARequestThatPassed_whenTheHeadersAreWritten_thenNoStoreIsSetAndNoOriginIsEchoed() {
            Fakes.Exchange exchange = authedGet(null);
            exchange.requestHeaders.add("Origin", "http://evil.example");

            gate().handle(exchange.context());
            exchange.headersEndHandler.handle(null);

            assertEquals("no-store", exchange.responseHeaders.get("Cache-Control"));
            assertNull(exchange.responseHeaders.get("Access-Control-Allow-Origin"));
        }
    }

    @Nested
    class TokenDigest {

        @Test
        void givenAnAlgorithmTheJavaPlatformDoesNotHave_whenDigested_thenItFailsLoudly() {
            assertThrows(IllegalStateException.class, () -> TokenVerifier.digest("NO-SUCH-ALGORITHM", "x"));
            assertEquals(32, TokenVerifier.digest("SHA-256", "x").length);
        }
    }
}
