package io.shipcheck.backend.startup;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * The process environment, the only place the four variables of DECISIONS.md #23 are read from
 * (SHIPCHECK_SESSION_TOKEN, SHIPCHECK_PORT, SHIPCHECK_ALLOWED_ORIGINS, SHIPCHECK_ALLOWED_HOSTS). It
 * is a bean so a test can replace it with its own values; the application never reads these names
 * from a properties file or a system property.
 */
@ApplicationScoped
public class ProcessEnvironment {

    /** The value of the variable, or {@code null} when it is not set. */
    public String get(String variable) {
        return System.getenv(variable);
    }
}
