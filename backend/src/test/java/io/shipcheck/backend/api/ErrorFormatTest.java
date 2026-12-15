package io.shipcheck.backend.api;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.TestSupportResource;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Every failure inside the application ends as the single error format, with no detail leaked. */
@QuarkusTest
@Tag("functional")
class ErrorFormatTest {

    private static final String BASE = "/api/v1/_test";

    @Test
    void givenAnUnexpectedException_whenAHandlerThrows_thenItIs500InternalWithoutAnyDetail() {
        Response response = authed().get(BASE + "/boom");

        Errors.assertError(response, 500, "server.internal", Map.of());
        assertFalse(response.asString().contains(TestSupportResource.SECRET));
        assertFalse(response.asString().contains("IllegalStateException"));
        assertFalse(response.asString().contains("at io.shipcheck"));
    }

    @Test
    void givenAnApiException_whenAHandlerThrowsIt_thenTheCodeAndParamsAreSent() {
        Response response = authed().get(BASE + "/api-exception");

        Errors.assertError(response, 400, "validation.failed");
        assertEquals(List.of(Map.of("field", "/x")), response.jsonPath().getList("params.violations"));
    }

    @Test
    void givenAJacksonFailureOutsideTheRequestBody_whenAHandlerLetsItEscape_thenItIs500NotAClientError() {
        Response response = authed().get(BASE + "/jackson");

        Errors.assertError(response, 500, "server.internal", Map.of());
        assertFalse(response.asString().contains("not json"));
    }

    @Test
    void givenABodyThatIsNotJson_whenTheRequestBodyIsRead_thenItIs400MalformedWithoutTheParserMessage() {
        Response response = authed().contentType("application/merge-patch+json").body("{not json").patch(BASE + "/patch");

        Errors.assertError(response, 400, "request.malformed", Map.of());
        assertFalse(response.asString().contains("not json"));
    }

    @Test
    void givenABadRequestStatus_whenAHandlerThrowsIt_thenItIs400Malformed() {
        Errors.assertError(authed().get(BASE + "/status/400"), 400, "request.malformed", Map.of());
    }

    @Test
    void givenAnEntityTooLargeStatus_whenAHandlerThrowsIt_thenItIs413WithTheLimit() {
        Errors.assertError(authed().get(BASE + "/status/413"), 413, "request.too_large", Map.of("max", 65536));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 406, 418, 502, 503})
    void givenAnyOtherStatus_whenAHandlerThrowsIt_thenItIs500Internal(int status) {
        Response response = authed().get(BASE + "/status/" + status);

        Errors.assertError(response, 500, "server.internal", Map.of());
        assertFalse(response.asString().contains(TestSupportResource.SECRET));
    }

    @Test
    void givenAMissingResource_whenAHandlerThrowsNotFound_thenItIs404WithoutTheMessage() {
        Response response = authed().get(BASE + "/not-found");

        Errors.assertError(response, 404, "resource.not_found", Map.of());
        assertFalse(response.asString().contains(TestSupportResource.SECRET));
    }

    @Test
    void givenAMethodThatIsNotAllowed_whenAHandlerThrowsIt_thenAllowIsSortedAndMatchesTheParam() {
        Response response = authed().get(BASE + "/not-allowed");

        Errors.assertError(response, 405, "method.not_allowed", Map.of("allowed", List.of("GET", "PATCH", "OPTIONS")));
        assertEquals("GET, PATCH, OPTIONS", response.header("Allow"));
    }

    @Test
    void givenAnUnsupportedMediaType_whenAHandlerThrowsIt_thenItIs415WithoutTheMessage() {
        Response response = authed().get(BASE + "/not-supported");

        Errors.assertError(response, 415, "request.unsupported_media_type");
        assertFalse(response.asString().contains(TestSupportResource.SECRET));
    }
}
