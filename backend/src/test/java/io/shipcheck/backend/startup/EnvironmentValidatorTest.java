package io.shipcheck.backend.startup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("unit")
class EnvironmentValidatorTest {

    /** 43 characters, the size of a 256-bit token in base64url. */
    static final String TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE";

    private static final List<String> DESKTOP = List.of("desktop");
    private static final List<String> DEV = List.of("dev");

    private static Map<String, String> env(String... pairs) {
        Map<String, String> env = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            env.put(pairs[i], pairs[i + 1]);
        }
        return env;
    }

    private static EnvironmentValidator.Result desktop(Map<String, String> env) {
        return EnvironmentValidator.validate(env::get, DESKTOP);
    }

    private static Map<String, String> validDesktop() {
        return env(
                EnvironmentValidator.SESSION_TOKEN, TOKEN,
                EnvironmentValidator.PORT, "49152",
                EnvironmentValidator.ALLOWED_ORIGINS, "app://shipcheck");
    }

    @Test
    void givenTheDesktopEnvironmentOfElectron_whenValidated_thenTheSettingsAreReturned() {
        EnvironmentValidator.Result result = desktop(validDesktop());

        assertTrue(result.valid());
        assertEquals(TOKEN, result.settings().sessionToken());
        assertEquals(List.of("app://shipcheck"), result.settings().allowedOrigins());
        assertEquals(List.of(), result.settings().allowedHosts());
        assertTrue(result.warnings().isEmpty());
    }

    @Test
    void givenNoEnvironmentAtAll_whenValidatedInTheDesktopProfile_thenTokenPortAndOriginsAreRequired() {
        EnvironmentValidator.Result result = desktop(env());

        assertFalse(result.valid());
        assertNull(result.settings());
        assertEquals(
                List.of("SHIPCHECK_SESSION_TOKEN", "SHIPCHECK_PORT", "SHIPCHECK_ALLOWED_ORIGINS"),
                result.issues().stream().map(ConfigIssue::variable).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "short", "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCd", "has space AbCdEfGhIjKlMnOpQrStUvWxYz012345", "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789+/AbCdEfG==", "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE\n"})
    void givenAnInvalidToken_whenValidated_thenItIsRejectedWithoutEchoingIt(String token) {
        Map<String, String> env = validDesktop();
        env.put(EnvironmentValidator.SESSION_TOKEN, token);

        EnvironmentValidator.Result result = desktop(env);

        assertFalse(result.valid());
        assertEquals(1, result.issues().size());
        assertEquals(EnvironmentValidator.SESSION_TOKEN, result.issues().get(0).variable());
        if (!token.isEmpty()) {
            assertFalse(result.issues().get(0).describe().contains(token.trim()));
        }
    }

    @Test
    void givenALongerBase64UrlToken_whenValidated_thenItIsAccepted() {
        Map<String, String> env = validDesktop();
        env.put(EnvironmentValidator.SESSION_TOKEN, TOKEN + TOKEN);

        assertTrue(desktop(env).valid());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1024", "8080", "49152", "65535"})
    void givenAPortInRange_whenValidated_thenItIsAccepted(String port) {
        Map<String, String> env = validDesktop();
        env.put(EnvironmentValidator.PORT, port);

        assertTrue(desktop(env).valid());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "abc", "0", "80", "1023", "65536", "99999", "08080", "-1", "8080 ", "1e4", "123456789012"})
    void givenAPortOutOfRangeOrMalformed_whenValidated_thenItIsRejected(String port) {
        Map<String, String> env = validDesktop();
        env.put(EnvironmentValidator.PORT, port);

        EnvironmentValidator.Result result = desktop(env);

        assertFalse(result.valid());
        assertEquals(EnvironmentValidator.PORT, result.issues().get(0).variable());
    }

    @Test
    void givenNoPort_whenValidatedInTheDevProfile_thenTheDefaultAppliesAndNoIssueIsRaised() {
        EnvironmentValidator.Result result =
                EnvironmentValidator.validate(env(EnvironmentValidator.SESSION_TOKEN, TOKEN)::get, DEV);

        assertTrue(result.valid());
        assertEquals(List.of("http://localhost:4200"), result.settings().allowedOrigins());
    }

    @Test
    void givenAnInvalidPort_whenValidatedInTheDevProfile_thenItIsStillRejected() {
        Map<String, String> env = env(EnvironmentValidator.SESSION_TOKEN, TOKEN, EnvironmentValidator.PORT, "x");

        assertFalse(EnvironmentValidator.validate(env::get, DEV).valid());
    }

    @Test
    void givenNoToken_whenValidatedInTheDevProfile_thenItIsStillRequired() {
        assertFalse(EnvironmentValidator.validate(env()::get, DEV).valid());
    }

    @ParameterizedTest
    @ValueSource(strings = {"*", "http://localhost:4200,*", "null", "NULL", "http://localhost:4200,,app://shipcheck", ",", "http://localhost:4200/", "localhost:4200", "HTTP://localhost:4200", "http://local host", "app://shipcheck/index.html", " "})
    void givenAnInvalidOriginList_whenValidated_thenItIsRejected(String origins) {
        Map<String, String> env = validDesktop();
        env.put(EnvironmentValidator.ALLOWED_ORIGINS, origins);

        EnvironmentValidator.Result result = desktop(env);

        assertFalse(result.valid());
        assertEquals(EnvironmentValidator.ALLOWED_ORIGINS, result.issues().get(0).variable());
    }

    @Test
    void givenSeveralOrigins_whenValidated_thenTheyAreTrimmedAndDeduplicatedInOrder() {
        Map<String, String> env = validDesktop();
        env.put(
                EnvironmentValidator.ALLOWED_ORIGINS,
                " http://localhost:4200 , app://shipcheck,http://localhost:4200,http://[::1]:4200");

        assertEquals(
                List.of("http://localhost:4200", "app://shipcheck", "http://[::1]:4200"),
                desktop(env).settings().allowedOrigins());
    }

    @Test
    void givenExtraHosts_whenValidatedInTheDevProfile_thenTheyAreLowerCasedAndDeduplicated() {
        Map<String, String> env = env(
                EnvironmentValidator.SESSION_TOKEN, TOKEN,
                EnvironmentValidator.ALLOWED_HOSTS, "Backend, backend ,shipcheck-backend.internal");

        EnvironmentValidator.Result result = EnvironmentValidator.validate(env::get, DEV);

        assertEquals(List.of("backend", "shipcheck-backend.internal"), result.settings().allowedHosts());
    }

    @ParameterizedTest
    @ValueSource(strings = {"backend:8080", "*", "back end", "a,,b", ".backend", "backend.", "http://backend", "-backend"})
    void givenAnInvalidHostEntry_whenValidatedInTheDevProfile_thenItIsRejected(String hosts) {
        Map<String, String> env = env(EnvironmentValidator.SESSION_TOKEN, TOKEN, EnvironmentValidator.ALLOWED_HOSTS, hosts);

        EnvironmentValidator.Result result = EnvironmentValidator.validate(env::get, DEV);

        assertFalse(result.valid());
        assertEquals(EnvironmentValidator.ALLOWED_HOSTS, result.issues().get(0).variable());
    }

    @Test
    void givenExtraHosts_whenValidatedOutsideTheDevProfile_thenTheyAreIgnoredWithAWarning() {
        Map<String, String> env = validDesktop();
        env.put(EnvironmentValidator.ALLOWED_HOSTS, "backend");

        EnvironmentValidator.Result result = desktop(env);

        assertTrue(result.valid());
        assertEquals(List.of(), result.settings().allowedHosts());
        assertEquals(List.of("SHIPCHECK_ALLOWED_HOSTS is ignored outside the dev profile"), result.warnings());
    }

    @Test
    void givenEveryProblemAtOnce_whenValidated_thenAllAreReportedTogether() {
        Map<String, String> env = env(
                EnvironmentValidator.SESSION_TOKEN, "short",
                EnvironmentValidator.PORT, "70000",
                EnvironmentValidator.ALLOWED_ORIGINS, "*");

        assertEquals(3, desktop(env).issues().size());
    }

    @Test
    void givenTheProfiles_whenAskedIfLenient_thenOnlyDevAndTestAre() {
        assertTrue(EnvironmentValidator.lenient(List.of("dev")));
        assertTrue(EnvironmentValidator.lenient(List.of("prod", "test")));
        assertFalse(EnvironmentValidator.lenient(List.of("desktop")));
        assertFalse(EnvironmentValidator.lenient(List.of("prod")));
        assertFalse(EnvironmentValidator.lenient(List.of()));
    }

    @Test
    void givenRuntimeSettings_whenPrinted_thenTheTokenIsRedacted() {
        RuntimeSettings settings = new RuntimeSettings(TOKEN, List.of("app://shipcheck"), List.of("backend"));

        assertFalse(settings.toString().contains(TOKEN));
        assertTrue(settings.toString().contains("[redacted]"));
        assertTrue(settings.toString().contains("app://shipcheck"));
    }

    @Test
    void givenTheExitCodes_whenRead_thenTheyAreTheOnesOfTheDesktopContract() {
        assertEquals(78, ExitCodes.CONFIG);
        assertEquals(69, ExitCodes.DATABASE);
    }
}
