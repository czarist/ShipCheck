package io.shipcheck.backend.support;

import io.shipcheck.backend.startup.EnvironmentValidator;
import io.shipcheck.backend.startup.ProcessEnvironment;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;

/**
 * The environment of every {@code @QuarkusTest}: a random session token created per run (no token in
 * a versioned file), the origins and the extra host the gate tests need. It replaces the process
 * environment bean, so the code under test reads these exactly as it reads the four variables.
 */
@Alternative
@Priority(1)
@ApplicationScoped
public class TestEnvironment extends ProcessEnvironment {

    public static final String TOKEN = randomToken();

    private static final Map<String, String> VARIABLES = Map.of(
            EnvironmentValidator.SESSION_TOKEN, TOKEN,
            EnvironmentValidator.ALLOWED_ORIGINS, "http://localhost:4200,app://shipcheck",
            EnvironmentValidator.ALLOWED_HOSTS, "backend");

    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Override
    public String get(String variable) {
        return VARIABLES.get(variable);
    }
}
