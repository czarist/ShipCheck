package io.shipcheck.backend.startup;

import java.util.List;

/**
 * The four environment settings of DECISIONS.md #23 after validation. The token is a secret, so
 * {@link #toString()} never prints it.
 */
public record RuntimeSettings(String sessionToken, List<String> allowedOrigins, List<String> allowedHosts) {

    public RuntimeSettings {
        allowedOrigins = List.copyOf(allowedOrigins);
        allowedHosts = List.copyOf(allowedHosts);
    }

    @Override
    public String toString() {
        return "RuntimeSettings[sessionToken=[redacted], allowedOrigins=" + allowedOrigins
                + ", allowedHosts=" + allowedHosts + "]";
    }
}
