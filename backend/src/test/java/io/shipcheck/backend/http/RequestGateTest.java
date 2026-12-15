package io.shipcheck.backend.http;

import static io.shipcheck.backend.support.Api.authed;
import static io.shipcheck.backend.support.Api.token;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.RawHttp;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The cross-cutting rules of docs/api.md, one nested group per rule. */
@QuarkusTest
@Tag("functional")
class RequestGateTest {

    private static final String MERGE_PATCH = "application/merge-patch+json";
    private static final String PATCH_ROUTE = "/api/v1/_test/patch";

    private static RequestSpecification noRedirect() {
        return given().redirects().follow(false);
    }

    private static String body(int bytes) {
        return "x".repeat(bytes);
    }

    /** A request with a body that a normal client refuses to send (GET and OPTIONS with a body). */
    private static RawHttp.Response raw(String method, String path, String extraHeaders, String body) throws IOException {
        return RawHttp.send(method + " " + path + " HTTP/1.1\r\nHost: localhost\r\n" + extraHeaders
                + "Content-Length: " + body.length() + "\r\nConnection: close\r\n\r\n" + body);
    }

    private static String auth() {
        return "Authorization: Bearer " + token() + "\r\n";
    }

    /** A JSON object of exactly {@code bytes} bytes. */
    private static String jsonOf(int bytes) {
        return "{\"k\":\"" + "a".repeat(bytes - 8) + "\"}";
    }

    @Nested
    class HostRule {

        @ParameterizedTest
        @ValueSource(strings = {"evil.example", "evil.example:8080", "127.0.0.2", "localhost.evil.example", "[::1]:8080", "0.0.0.0"})
        void givenAnotherHost_whenAnyRequestIsMade_thenItIs403HostNotAllowedEvenWithTheToken(String host) {
            Response response = authed().header("Host", host).get("/api/v1/health");

            Errors.assertError(response, 403, "request.host_not_allowed", Map.of());
        }

        @Test
        void givenAnotherHostAndNoToken_whenARequestIsMade_thenTheHostRuleWinsOverTheTokenRule() {
            Errors.assertError(given().header("Host", "evil.example").get("/api/v1/health"), 403, "request.host_not_allowed");
        }

        @ParameterizedTest
        @ValueSource(strings = {"127.0.0.1", "127.0.0.1:1", "localhost", "localhost:4200", "LOCALHOST:8080", "backend", "backend:8080", "Backend:9"})
        void givenALoopbackNameOrAConfiguredHost_whenARequestIsMade_thenItIsAccepted(String host) {
            authed().header("Host", host).get("/api/v1/version").then().statusCode(200);
        }

        @Test
        void givenARequestWithoutAHostHeader_whenMadeOverHttp10_thenItIs403() throws IOException {
            RawHttp.Response response = RawHttp.send("GET /api/v1/health HTTP/1.0\r\nAuthorization: Bearer " + token() + "\r\n\r\n");

            assertEquals(403, response.status());
            assertTrue(response.body().contains("request.host_not_allowed"));
        }

        @Test
        void givenTwoHostHeaders_whenARequestIsMade_thenItIs403() throws IOException {
            RawHttp.Response response = RawHttp.send("GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\nHost: localhost\r\n"
                    + "Authorization: Bearer " + token() + "\r\nConnection: close\r\n\r\n");

            assertEquals(403, response.status());
        }

        @Test
        void givenAnotherHost_whenAPreflightIsMade_thenItIsAJson403NotTheEmptyOne() {
            Response response = given()
                    .header("Host", "evil.example")
                    .header("Origin", "app://shipcheck")
                    .header("Access-Control-Request-Method", "PATCH")
                    .options("/api/v1/settings");

            Errors.assertError(response, 403, "request.host_not_allowed");
        }
    }

    @Nested
    class CorsRule {

        private Response preflight(String origin, String path) {
            RequestSpecification request = given()
                    .header("Access-Control-Request-Method", "PATCH")
                    .header("Access-Control-Request-Headers", "authorization,content-type");
            if (origin != null) {
                request = request.header("Origin", origin);
            }
            return request.options(path);
        }

        @ParameterizedTest
        @ValueSource(strings = {"app://shipcheck", "http://localhost:4200"})
        void givenAnAllowedOrigin_whenAPreflightIsMade_thenItIs204WithTheFixedHeadersAndNoBody(String origin) {
            Response response = preflight(origin, "/api/v1/settings");

            assertEquals(204, response.statusCode());
            assertEquals(origin, response.header("Access-Control-Allow-Origin"));
            assertEquals("GET, POST, PATCH, DELETE, OPTIONS", response.header("Access-Control-Allow-Methods"));
            assertEquals("Authorization, Content-Type", response.header("Access-Control-Allow-Headers"));
            assertEquals("600", response.header("Access-Control-Max-Age"));
            assertEquals("Origin", response.header("Vary"));
            assertEquals("no-store", response.header("Cache-Control"));
            assertEquals("", response.asString());
        }

        @Test
        void givenAnAllowedOrigin_whenAPreflightIsMadeForAnUnknownPath_thenItIsStill204WithoutAToken() {
            assertEquals(204, preflight("app://shipcheck", "/anything/at/all").statusCode());
        }

        @ParameterizedTest
        @ValueSource(strings = {"null", "*", "https://evil.example", "app://shipcheck/", "http://localhost:4201", "APP://shipcheck"})
        void givenADisallowedOrigin_whenAPreflightIsMade_thenItIsAnEmpty403WithNoCorsHeaders(String origin) {
            Response response = preflight(origin, "/api/v1/settings");

            assertEquals(403, response.statusCode());
            assertEquals("", response.asString());
            assertNull(response.header("Content-Type"));
            assertNull(response.header("Access-Control-Allow-Origin"));
            assertNull(response.header("Access-Control-Allow-Methods"));
            assertNull(response.header("Vary"));
            assertEquals("no-store", response.header("Cache-Control"));
        }

        @Test
        void givenTwoOriginHeaders_whenAPreflightIsMade_thenItIsRejected() throws IOException {
            RawHttp.Response response = RawHttp.send("OPTIONS /api/v1/settings HTTP/1.1\r\nHost: localhost\r\n"
                    + "Origin: app://shipcheck\r\nOrigin: app://shipcheck\r\nAccess-Control-Request-Method: PATCH\r\n"
                    + "Connection: close\r\n\r\n");

            assertEquals(403, response.status());
            assertNull(response.header("Access-Control-Allow-Origin"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"app://shipcheck", "http://localhost:4200"})
        void givenARequestFromAnAllowedOrigin_whenAnswered_thenTheOriginIsEchoedWithVary(String origin) {
            Response response = authed().header("Origin", origin).get("/api/v1/version");

            assertEquals(200, response.statusCode());
            assertEquals(origin, response.header("Access-Control-Allow-Origin"));
            assertEquals("Origin", response.header("Vary"));
            assertNull(response.header("Access-Control-Allow-Methods"));
        }

        @Test
        void givenARequestFromAnAllowedOrigin_whenItFails_thenTheErrorCarriesTheCorsHeadersToo() {
            Response noToken = given().header("Origin", "app://shipcheck").get("/api/v1/health");
            Response notFound = authed().header("Origin", "app://shipcheck").get("/api/v1/nothing");

            assertEquals("app://shipcheck", noToken.header("Access-Control-Allow-Origin"));
            assertEquals("Origin", noToken.header("Vary"));
            assertEquals("app://shipcheck", notFound.header("Access-Control-Allow-Origin"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"null", "https://evil.example", "http://localhost:9999"})
        void givenARequestFromAnotherOrigin_whenAnswered_thenItIsProcessedButCarriesNoCorsHeaders(String origin) {
            Response response = authed().header("Origin", origin).get("/api/v1/version");

            assertEquals(200, response.statusCode());
            assertNull(response.header("Access-Control-Allow-Origin"));
            assertNull(response.header("Vary"));
        }

        @Test
        void givenAnAllowedOrigin_whenAnswered_thenTheHeaderIsNeverAWildcard() {
            Response response = authed().header("Origin", "app://shipcheck").get("/api/v1/version");

            assertFalse("*".equals(response.header("Access-Control-Allow-Origin")));
        }

        @Test
        void givenAnOptionsRequestWithoutARequestedMethod_whenMade_thenItIsNotAPreflightAndNeedsTheToken() {
            Response noToken = given().header("Origin", "app://shipcheck").options("/api/v1/health");
            Response withToken = authed().header("Origin", "app://shipcheck").options("/api/v1/health");

            Errors.assertError(noToken, 401, "auth.token_missing");
            Errors.assertError(withToken, 405, "method.not_allowed", Map.of("allowed", List.of("GET")));
            assertEquals("GET", withToken.header("Allow"));
        }

        @Test
        void givenAnOptionsRequestWithoutAnOrigin_whenMade_thenItIsAnOrdinaryRequest() {
            Errors.assertError(given().options("/api/v1/health"), 401, "auth.token_missing");
            Errors.assertError(authed().options("/api/v1/health"), 405, "method.not_allowed");
        }
    }

    @Nested
    class TokenRule {

        @Test
        void givenNoAuthorizationHeader_whenARequestIsMade_thenItIs401TokenMissingWithTheChallenge() {
            Response response = given().get("/api/v1/health");

            Errors.assertError(response, 401, "auth.token_missing", Map.of());
            assertEquals("Bearer", response.header("WWW-Authenticate"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"Bearer wrong", "Bearer ", "Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ==", "Token abc", "abc"})
        void givenAWrongOrMalformedHeader_whenARequestIsMade_thenItIs401TokenInvalidWithTheChallenge(String header) {
            Response response = given().header("Authorization", header).get("/api/v1/health");

            Errors.assertError(response, 401, "auth.token_invalid", Map.of());
            assertEquals("Bearer", response.header("WWW-Authenticate"));
            assertFalse(response.asString().contains(header.trim()) && header.length() > 8);
        }

        @Test
        void givenTheTokenWithOneCharacterChanged_whenARequestIsMade_thenItIsInvalid() {
            String real = token();
            String changed = real.substring(0, real.length() - 1) + (real.endsWith("A") ? "B" : "A");

            Errors.assertError(given().header("Authorization", "Bearer " + changed).get("/api/v1/health"), 401, "auth.token_invalid");
        }

        @Test
        void givenTheTokenWithAnotherCaseOfTheScheme_whenARequestIsMade_thenItIsAccepted() {
            given().header("Authorization", "bearer " + token()).get("/api/v1/version").then().statusCode(200);
        }

        @Test
        void givenAnEmptyAuthorizationHeader_whenARequestIsMade_thenItIsInvalidNotMissing() throws IOException {
            RawHttp.Response response = RawHttp.send("GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\nAuthorization:\r\nConnection: close\r\n\r\n");

            assertEquals(401, response.status());
            assertTrue(response.body().contains("auth.token_invalid"));
        }

        @Test
        void givenTwoAuthorizationHeaders_whenARequestIsMade_thenItIsInvalidEvenIfOneIsRight() throws IOException {
            RawHttp.Response response = RawHttp.send("GET /api/v1/health HTTP/1.1\r\nHost: localhost\r\n"
                    + "Authorization: Bearer " + token() + "\r\nAuthorization: Bearer " + token() + "\r\nConnection: close\r\n\r\n");

            assertEquals(401, response.status());
            assertTrue(response.body().contains("auth.token_invalid"));
        }

        @Test
        void givenAnyAnswer_whenTheTokenIsSent_thenItIsNeverEchoedBack() {
            Response ok = authed().get("/api/v1/version");
            Response wrong = given().header("Authorization", "Bearer " + token() + "x").get("/api/v1/health");

            assertFalse(ok.asString().contains(token()));
            assertFalse(ok.headers().toString().contains(token()));
            assertFalse(wrong.asString().contains(token()));
            assertFalse(wrong.headers().toString().contains(token()));
        }
    }

    @Nested
    class RoutingRule {

        @ParameterizedTest
        @ValueSource(strings = {"/", "/nothing", "/api", "/api/v1", "/api/v1/", "/api/v2/health", "/api/v1/nothing", "/api/v1/settings/x", "/health", "/index.html", "/favicon.ico"})
        void givenAnUnknownPath_whenAuthenticated_thenItIs404ResourceNotFound(String path) {
            Errors.assertError(authed().get(path), 404, "resource.not_found", Map.of());
        }

        @ParameterizedTest
        @ValueSource(strings = {"POST", "PUT", "DELETE"})
        void givenAnotherMethodOnTheSettingsPath_whenAuthenticated_thenItIs405WithAllowGetAndPatch(String method) {
            Response response = authed().request(method, "/api/v1/settings");

            assertEquals(405, response.statusCode());
            assertEquals("GET, PATCH", response.header("Allow"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"/api/v1/health/", "/api/v1/health;x=1", "/api/v1/./health", "/api/v1/%68ealth", "/API/V1/HEALTH", "/api/v1/health%2F", "/api/v1//health"})
        void givenAPathThatOnlyLooksLikeAnOperation_whenAuthenticated_thenItIs404AndNeverARedirect(String path) {
            Response response = noRedirect().header("Authorization", "Bearer " + token()).get(path);

            assertEquals(404, response.statusCode(), path);
            assertTrue(response.contentType().startsWith("application/json"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"POST", "PUT", "DELETE", "PATCH", "OPTIONS", "HEAD"})
        void givenAnotherMethodOnAReadOnlyPath_whenAuthenticated_thenItIs405WithAllowGet(String method) {
            Response response = authed().request(method, "/api/v1/health");

            assertEquals(405, response.statusCode());
            assertEquals("GET", response.header("Allow"));
            assertEquals("no-store", response.header("Cache-Control"));
            if (!method.equals("HEAD")) {
                Errors.assertError(response, 405, "method.not_allowed", Map.of("allowed", List.of("GET")));
            }
        }

        @Test
        void givenAnUnusualMethod_whenAuthenticated_thenItIs405Too() throws IOException {
            RawHttp.Response response = RawHttp.send("TRACE /api/v1/version HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer "
                    + token() + "\r\nConnection: close\r\n\r\n");

            assertEquals(405, response.status());
            assertEquals("GET", response.header("allow"));
        }

        @Test
        void givenAnAbsoluteFormRequestTarget_whenMade_thenOnlyThePathIsRouted() throws IOException {
            RawHttp.Response response = RawHttp.send("GET http://localhost/api/v1/version?x=1 HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer "
                    + token() + "\r\nConnection: close\r\n\r\n");

            assertEquals(200, response.status());
        }

        @Test
        void givenAQueryString_whenARequestIsMade_thenItDoesNotChangeTheRoute() {
            authed().queryParam("a", "b").get("/api/v1/version").then().statusCode(200);
        }

        @Test
        void givenAnUnauthenticatedCaller_whenAskingForAnUnknownPathOrWrongMethod_thenItAlwaysGets401() {
            Errors.assertError(given().get("/api/v1/nothing"), 401, "auth.token_missing");
            Errors.assertError(given().post("/api/v1/health"), 401, "auth.token_missing");
            Errors.assertError(given().header("Authorization", "Bearer x").delete("/nothing"), 401, "auth.token_invalid");
        }
    }

    @Nested
    class FrameworkEndpoints {

        @ParameterizedTest
        @ValueSource(strings = {"/q", "/q/health", "/q/health/live", "/q/health-ui", "/q/dev-ui", "/q/dev", "/q/openapi", "/q/swagger-ui", "/q/metrics"})
        void givenTheDevelopmentEndpointsOfTheFramework_whenAskedInThisProfile_thenTheyDoNotExist(String path) {
            Errors.assertError(authed().get(path), 404, "resource.not_found");
            Errors.assertError(given().get(path), 401, "auth.token_missing");
        }
    }

    @Nested
    class BodyRules {

        @Test
        void givenABodyOfExactlyTheLimit_whenSentToAnOperationThatIgnoresIt_thenItIsAccepted() throws IOException {
            assertEquals(200, raw("GET", "/api/v1/version", auth(), body(65_536)).status());
        }

        @Test
        void givenABodyOneByteOverTheLimit_whenSent_thenItIs413WithTheLimit() throws IOException {
            RawHttp.Response response = raw("GET", "/api/v1/version", auth(), body(65_537));

            assertEquals(413, response.status());
            assertEquals("{\"code\":\"request.too_large\",\"params\":{\"max\":65536}}", response.body());
            assertEquals("no-store", response.header("cache-control"));
        }

        @Test
        void givenAnUnknownLength_whenTheBodyIsChunkedAndOverTheLimit_thenItIs413() throws IOException {
            RawHttp.Response response = RawHttp.sendChunked(
                    "GET /api/v1/version HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer " + token() + "\r\n",
                    List.of(body(40_000).getBytes(StandardCharsets.UTF_8), body(30_000).getBytes(StandardCharsets.UTF_8)));

            assertEquals(413, response.status());
            assertTrue(response.body().contains("request.too_large"));
            assertEquals("no-store", response.header("cache-control"));
        }

        @Test
        void givenAnUnknownLength_whenTheBodyIsChunkedAndSmall_thenItIsAccepted() throws IOException {
            RawHttp.Response response = RawHttp.sendChunked(
                    "GET /api/v1/version HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer " + token() + "\r\n",
                    List.of("hello".getBytes(StandardCharsets.UTF_8)));

            assertEquals(200, response.status());
        }

        @Test
        void givenAnInvalidContentLength_whenSent_thenItIs400Malformed() throws IOException {
            RawHttp.Response response = RawHttp.send("GET /api/v1/version HTTP/1.1\r\nHost: localhost\r\nContent-Length: abc\r\n"
                    + "Authorization: Bearer " + token() + "\r\nConnection: close\r\n\r\n");

            assertEquals(400, response.status());
        }

        @Test
        void givenNoBodyAtAll_whenAnOperationRequiresOne_thenItIs400MalformedNotUnsupportedMediaType() {
            Errors.assertError(authed().patch(PATCH_ROUTE), 400, "request.malformed", Map.of());
        }

        @Test
        void givenAnEmptyBodyWithAWrongContentType_whenAnOperationRequiresOne_thenTheEmptyBodyIsReportedFirst() {
            Errors.assertError(
                    authed().contentType("application/json").body("").patch(PATCH_ROUTE), 400, "request.malformed");
        }

        @ParameterizedTest
        @ValueSource(strings = {"application/json", "text/plain", "application/merge-patch+json2"})
        void givenTheWrongContentType_whenABodyIsSent_thenItIs415WithTheExpectedType(String contentType) {
            Errors.assertError(
                    authed().contentType(contentType).body("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8)).patch(PATCH_ROUTE),
                    415,
                    "request.unsupported_media_type",
                    Map.of("expected", MERGE_PATCH));
        }

        @Test
        void givenABodyWithoutAContentType_whenSent_thenItIs415() throws IOException {
            RawHttp.Response response = RawHttp.send("PATCH " + PATCH_ROUTE + " HTTP/1.1\r\nHost: localhost\r\nContent-Length: 2\r\n"
                    + "Authorization: Bearer " + token() + "\r\nConnection: close\r\n\r\n{}");

            assertEquals(415, response.status());
        }

        @ParameterizedTest
        @ValueSource(strings = {"application/merge-patch+json", "application/merge-patch+json; charset=utf-8", "Application/Merge-Patch+JSON;charset=UTF-8"})
        void givenTheExpectedContentTypeWithOrWithoutParameters_whenAJsonObjectIsSent_thenItIsAccepted(String contentType) {
            authed().contentType(contentType).body("{\"a\":1,\"b\":2}").patch(PATCH_ROUTE).then()
                    .statusCode(200)
                    .body("type", org.hamcrest.Matchers.equalTo("OBJECT"))
                    .body("size", org.hamcrest.Matchers.equalTo(2));
        }

        @ParameterizedTest
        @ValueSource(strings = {"{", "not json", "{\"a\":", "{'a':1}", "{\"a\":1}}"})
        void givenABodyThatIsNotValidJson_whenSentWithTheRightType_thenItIs400Malformed(String json) {
            Errors.assertError(authed().contentType(MERGE_PATCH).body(json).patch(PATCH_ROUTE), 400, "request.malformed", Map.of());
        }

        @Test
        void givenValidJsonThatIsNotAnObject_whenSent_thenTheGateLetsItThroughForValidationToJudge() {
            authed().contentType(MERGE_PATCH).body("[1,2]").patch(PATCH_ROUTE).then()
                    .statusCode(200)
                    .body("type", org.hamcrest.Matchers.equalTo("ARRAY"));
        }

        @Test
        void givenABodyOfExactlyTheLimit_whenSentWithTheRightType_thenItIsAccepted() {
            authed().contentType(MERGE_PATCH).body(jsonOf(65_536)).patch(PATCH_ROUTE).then().statusCode(200);
        }

        @Test
        void givenABodyOverTheLimit_whenSentWithTheRightType_thenItIs413() {
            Errors.assertError(
                    authed().contentType(MERGE_PATCH).body(jsonOf(65_537)).patch(PATCH_ROUTE),
                    413,
                    "request.too_large",
                    Map.of("max", 65_536));
        }

        @Test
        void givenAChunkedJsonBody_whenSentWithTheRightType_thenTheResourceStillReadsIt() throws IOException {
            RawHttp.Response response = RawHttp.sendChunked(
                    "PATCH " + PATCH_ROUTE + " HTTP/1.1\r\nHost: localhost\r\nContent-Type: " + MERGE_PATCH
                            + "\r\nAuthorization: Bearer " + token() + "\r\n",
                    List.of("{\"a\":".getBytes(StandardCharsets.UTF_8), "1,\"b\":2}".getBytes(StandardCharsets.UTF_8)));

            assertEquals(200, response.status(), response.body());
            assertTrue(response.body().contains("\"size\":2"), response.body());
        }

        @Test
        void givenAChunkedJsonBodyOverTheLimit_whenSentWithTheRightType_thenItIs413() throws IOException {
            RawHttp.Response response = RawHttp.sendChunked(
                    "PATCH " + PATCH_ROUTE + " HTTP/1.1\r\nHost: localhost\r\nContent-Type: " + MERGE_PATCH
                            + "\r\nAuthorization: Bearer " + token() + "\r\n",
                    List.of(jsonOf(40_000).getBytes(StandardCharsets.UTF_8), body(30_000).getBytes(StandardCharsets.UTF_8)));

            assertEquals(413, response.status());
        }
    }

    @Nested
    class CheckOrder {

        private final String huge = body(65_537);

        @Test
        void givenBadHostAndAPreflightAndNoTokenAndAnUnknownPath_whenAsked_thenHostIsFirst() {
            Response response = given()
                    .header("Host", "evil.example")
                    .header("Origin", "app://shipcheck")
                    .header("Access-Control-Request-Method", "GET")
                    .options("/nothing");

            Errors.assertError(response, 403, "request.host_not_allowed");
        }

        @Test
        void givenAPreflightAndNoTokenOnAnUnknownPath_whenAsked_thenThePreflightIsAnsweredBeforeTheTokenAndRouting() throws IOException {
            RawHttp.Response response = raw(
                    "OPTIONS", "/nothing", "Origin: app://shipcheck\r\nAccess-Control-Request-Method: GET\r\n", huge);

            assertEquals(204, response.status());
        }

        @Test
        void givenNoTokenAndEveryOtherProblem_whenAsked_thenItIs401() {
            Errors.assertError(given().body(huge).post("/nothing"), 401, "auth.token_missing");
            Errors.assertError(given().body(huge).post("/api/v1/health"), 401, "auth.token_missing");
            Errors.assertError(given().body(huge).patch(PATCH_ROUTE), 401, "auth.token_missing");
        }

        @Test
        void givenAnUnknownPathAndAHugeBody_whenAuthenticated_thenRoutingComesBeforeTheSizeRule() throws IOException {
            RawHttp.Response response = raw("GET", "/nothing", auth(), huge);

            assertEquals(404, response.status());
            assertTrue(response.body().contains("resource.not_found"));
        }

        @Test
        void givenAWrongMethodAndAHugeBody_whenAuthenticated_thenRoutingComesBeforeTheSizeRule() {
            Errors.assertError(authed().body(huge).post("/api/v1/health"), 405, "method.not_allowed");
        }

        @Test
        void givenNoBodyAndAWrongContentType_whenAuthenticated_thenEmptyComesBeforeMediaType() {
            Errors.assertError(authed().contentType("text/plain").patch(PATCH_ROUTE), 400, "request.malformed");
        }

        @Test
        void givenAWrongContentTypeAndAHugeBody_whenAuthenticated_thenMediaTypeComesBeforeSize() {
            Errors.assertError(
                    authed().contentType("application/json").body(huge).patch(PATCH_ROUTE), 415, "request.unsupported_media_type");
        }

        @Test
        void givenAHugeBodyAndInvalidJson_whenAuthenticatedWithTheRightType_thenSizeComesBeforeParsing() {
            Errors.assertError(authed().contentType(MERGE_PATCH).body(huge).patch(PATCH_ROUTE), 413, "request.too_large");
        }
    }

    @Nested
    class ResponseHeaders {

        @ParameterizedTest
        @ValueSource(strings = {"/api/v1/health", "/api/v1/version", "/api/v1/nothing", "/", "/q/health"})
        void givenAnyAuthenticatedAnswer_whenRead_thenItIsNoStoreJsonAndNeverARedirect(String path) {
            Response response = noRedirect().header("Authorization", "Bearer " + token()).get(path);

            assertEquals("no-store", response.header("Cache-Control"), path);
            assertTrue(response.contentType().startsWith("application/json"), path);
            assertTrue(response.statusCode() < 300 || response.statusCode() >= 400, path);
        }

        @Test
        void givenAnUnauthenticatedAnswer_whenRead_thenItIsNoStoreToo() {
            assertEquals("no-store", given().get("/api/v1/health").header("Cache-Control"));
            assertEquals("no-store", given().header("Host", "evil.example").get("/").header("Cache-Control"));
        }
    }
}
