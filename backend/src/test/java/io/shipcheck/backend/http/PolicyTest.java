package io.shipcheck.backend.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The pure rules of the gate: Host, CORS origins, token and media types. */
@Tag("unit")
class PolicyTest {

    @Nested
    class Hosts {

        private final HostPolicy policy = new HostPolicy(List.of("backend", "shipcheck.internal"));

        @ParameterizedTest
        @ValueSource(strings = {"127.0.0.1", "127.0.0.1:8080", "127.0.0.1:49152", "localhost", "localhost:4200", "LOCALHOST:80", "backend", "backend:8080", "Backend:8080", "shipcheck.internal:1"})
        void givenAnAllowedHost_whenChecked_thenItIsAllowedOnAnyPort(String host) {
            assertTrue(policy.allows(List.of(host)));
        }

        @ParameterizedTest
        @ValueSource(strings = {"evil.example", "evil.example:8080", "127.0.0.2", "127.0.0.1.evil.example", "localhost.", "localhost.evil.example", "[::1]", "[::1]:8080", "0.0.0.0", "127.0.0.1:", "127.0.0.1:abc", "127.0.0.1:123456", "localhost:80:80", "", " ", "backend/path", "user@localhost", "127.0.0.1 "})
        void givenAnotherHost_whenChecked_thenItIsRejected(String host) {
            assertFalse(policy.allows(List.of(host)));
        }

        @Test
        void givenNoHostOrSeveral_whenChecked_thenItIsRejected() {
            assertFalse(policy.allows(List.of()));
            assertFalse(policy.allows(List.of("localhost", "localhost")));
            assertFalse(policy.allows(List.of("localhost", "evil.example")));
        }

        @Test
        void givenNoExtraHosts_whenChecked_thenOnlyLoopbackNamesAreAllowed() {
            HostPolicy strict = new HostPolicy(List.of());

            assertTrue(strict.allows(List.of("127.0.0.1:1")));
            assertTrue(strict.allows(List.of("localhost")));
            assertFalse(strict.allows(List.of("backend")));
        }
    }

    @Nested
    class Origins {

        private final CorsPolicy policy = new CorsPolicy(List.of("http://localhost:4200", "app://shipcheck"));

        @Test
        void givenAConfiguredOrigin_whenChecked_thenItMatchesExactly() {
            assertTrue(policy.allows(List.of("app://shipcheck")));
            assertTrue(policy.allows(List.of("http://localhost:4200")));
        }

        @ParameterizedTest
        @ValueSource(strings = {"null", "*", "app://shipcheck/", "APP://shipcheck", "app://shipcheck.evil.example", "http://localhost:4201", "http://localhost", "https://localhost:4200", "app://", ""})
        void givenAnyOtherOrigin_whenChecked_thenItIsRejected(String origin) {
            assertFalse(policy.allows(List.of(origin)));
        }

        @Test
        void givenNoOriginOrSeveral_whenChecked_thenItIsRejected() {
            assertFalse(policy.allows(List.of()));
            assertFalse(policy.allows(List.of("app://shipcheck", "app://shipcheck")));
        }

        @Test
        void givenTheContractConstants_whenRead_thenTheyAreTheOnesOfDocsApi() {
            assertEquals("GET, POST, PATCH, DELETE, OPTIONS", CorsPolicy.ALLOW_METHODS);
            assertEquals("Authorization, Content-Type", CorsPolicy.ALLOW_HEADERS);
            assertEquals("600", CorsPolicy.MAX_AGE_SECONDS);
        }
    }

    @Nested
    class Tokens {

        private static final String TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE";
        private final TokenVerifier verifier = new TokenVerifier(TOKEN);

        @Test
        void givenTheSessionToken_whenChecked_thenItIsAccepted() {
            assertEquals(TokenVerifier.Outcome.OK, verifier.check(List.of("Bearer " + TOKEN)));
        }

        @ParameterizedTest
        @ValueSource(strings = {"Bearer %s", "bearer %s", "BEARER %s", "Bearer   %s"})
        void givenTheSchemeInAnyCaseOrWithSeveralSpaces_whenChecked_thenItIsAccepted(String template) {
            assertEquals(TokenVerifier.Outcome.OK, verifier.check(List.of(template.formatted(TOKEN))));
        }

        @Test
        void givenNoHeader_whenChecked_thenTheTokenIsMissing() {
            assertEquals(TokenVerifier.Outcome.MISSING, verifier.check(List.of()));
        }

        @ParameterizedTest
        @ValueSource(strings = {"Bearer AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdF", "Bearer ", "Bearer", "", "Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ==", "Token AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE", "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE", "Bearer AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE extra", "Bearer \"AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE\"", "Bearer short"})
        void givenAWrongOrMalformedHeader_whenChecked_thenTheTokenIsInvalid(String header) {
            assertEquals(TokenVerifier.Outcome.INVALID, verifier.check(List.of(header)));
        }

        @Test
        void givenSeveralAuthorizationHeaders_whenChecked_thenTheTokenIsInvalidEvenIfOneIsRight() {
            assertEquals(
                    TokenVerifier.Outcome.INVALID,
                    verifier.check(List.of("Bearer " + TOKEN, "Bearer " + TOKEN)));
        }
    }

    @Nested
    class MediaTypes {

        private static final List<String> EXPECTED = List.of("application/merge-patch+json");

        @ParameterizedTest
        @ValueSource(strings = {"application/merge-patch+json", "application/merge-patch+json; charset=utf-8", "application/merge-patch+json;charset=UTF-8", "Application/Merge-Patch+JSON", "application/merge-patch+json ; boundary=x"})
        void givenTheExpectedMediaTypeWithOrWithoutParameters_whenChecked_thenItMatches(String contentType) {
            assertTrue(RequestGate.mediaTypeMatches(contentType, EXPECTED));
        }

        @ParameterizedTest
        @ValueSource(strings = {"application/json", "application/json; charset=utf-8", "text/plain", "application/merge-patch+json2", "application/merge-patch", "", "*/*", "multipart/form-data; x=application/merge-patch+json"})
        void givenAnotherMediaType_whenChecked_thenItDoesNotMatch(String contentType) {
            assertFalse(RequestGate.mediaTypeMatches(contentType, EXPECTED));
        }

        @Test
        void givenNoContentType_whenChecked_thenItDoesNotMatch() {
            assertFalse(RequestGate.mediaTypeMatches(null, EXPECTED));
        }
    }
}
