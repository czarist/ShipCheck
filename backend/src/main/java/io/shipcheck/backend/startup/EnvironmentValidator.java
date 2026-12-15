package io.shipcheck.backend.startup;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Validates the four settings of DECISIONS.md #23 (docs/api.md, docs/desktop.md section 2.8).
 *
 * <p>Pure function of an environment lookup and the active profiles, so it runs before Quarkus
 * starts (exit 78, nothing served) and again inside the application. Messages never echo a value.
 *
 * <p>Profiles: {@code dev} (Docker development) and {@code test} are lenient: the port defaults to
 * 8080 and the origin to {@code http://localhost:4200}. Every other profile ({@code desktop},
 * {@code prod}, none) is strict: port and origins are mandatory, and extra hosts are ignored.
 */
public final class EnvironmentValidator {

    public static final String SESSION_TOKEN = "SHIPCHECK_SESSION_TOKEN";
    public static final String PORT = "SHIPCHECK_PORT";
    public static final String ALLOWED_ORIGINS = "SHIPCHECK_ALLOWED_ORIGINS";
    public static final String ALLOWED_HOSTS = "SHIPCHECK_ALLOWED_HOSTS";

    /** Valid range of SHIPCHECK_PORT (docs/desktop.md: PORT_MIN, PORT_MAX). */
    public static final int PORT_MIN = 1024;

    public static final int PORT_MAX = 65535;
    public static final String DEFAULT_DEV_ORIGIN = "http://localhost:4200";

    /** 256 bits as base64url without padding (docs/api.md, Authentication). */
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43,}");

    private static final Pattern DECIMAL = Pattern.compile("0|[1-9][0-9]*");

    /** A serialized origin: lower-case scheme, host (or bracketed IPv6) and optional port. */
    private static final Pattern ORIGIN =
            Pattern.compile("[a-z][a-z0-9+.-]*://(\\[[0-9A-Fa-f:.]+\\]|[A-Za-z0-9.-]+)(:[0-9]{1,5})?");

    /** A DNS-style host name: labels of letters, digits and hyphens. No port, no wildcard. */
    private static final Pattern HOST_NAME =
            Pattern.compile("[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)*");

    private static final Set<String> LENIENT_PROFILES = Set.of("dev", "test");

    private EnvironmentValidator() {}

    /** Outcome: settings when there is no issue; warnings are informative only. */
    public record Result(RuntimeSettings settings, List<ConfigIssue> issues, List<String> warnings) {

        public Result {
            issues = List.copyOf(issues);
            warnings = List.copyOf(warnings);
        }

        public boolean valid() {
            return issues.isEmpty();
        }
    }

    /** True when the profile set allows development defaults (dev or test). */
    public static boolean lenient(Collection<String> profiles) {
        return profiles.stream().anyMatch(LENIENT_PROFILES::contains);
    }

    public static Result validate(Function<String, String> env, Collection<String> profiles) {
        boolean lenient = lenient(profiles);
        List<ConfigIssue> issues = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        String token = validateToken(env.apply(SESSION_TOKEN), issues);
        validatePort(env.apply(PORT), lenient, issues);
        List<String> origins = validateOrigins(env.apply(ALLOWED_ORIGINS), lenient, issues);
        List<String> hosts = validateHosts(env.apply(ALLOWED_HOSTS), lenient, issues, warnings);

        RuntimeSettings settings = issues.isEmpty() ? new RuntimeSettings(token, origins, hosts) : null;
        return new Result(settings, issues, warnings);
    }

    private static String validateToken(String raw, List<ConfigIssue> issues) {
        if (raw == null || raw.isEmpty()) {
            issues.add(new ConfigIssue(SESSION_TOKEN, "is required"));
            return null;
        }
        if (!TOKEN.matcher(raw).matches()) {
            issues.add(new ConfigIssue(
                    SESSION_TOKEN, "must be base64url (A-Z a-z 0-9 - _) with at least 43 characters (256 bits)"));
            return null;
        }
        return raw;
    }

    private static void validatePort(String raw, boolean lenient, List<ConfigIssue> issues) {
        if (raw == null || raw.isBlank()) {
            if (!lenient) {
                issues.add(new ConfigIssue(PORT, "is required"));
            }
            return;
        }
        boolean ok = false;
        if (DECIMAL.matcher(raw).matches() && raw.length() <= 5) {
            int port = Integer.parseInt(raw);
            ok = port >= PORT_MIN && port <= PORT_MAX;
        }
        if (!ok) {
            issues.add(new ConfigIssue(PORT, "must be an integer from " + PORT_MIN + " to " + PORT_MAX));
        }
    }

    private static List<String> validateOrigins(String raw, boolean lenient, List<ConfigIssue> issues) {
        if (raw == null || raw.isBlank()) {
            if (lenient) {
                return List.of(DEFAULT_DEV_ORIGIN);
            }
            issues.add(new ConfigIssue(ALLOWED_ORIGINS, "is required"));
            return List.of();
        }
        Set<String> origins = new LinkedHashSet<>();
        for (String entry : raw.split(",", -1)) {
            String origin = entry.trim();
            if (origin.isEmpty()) {
                issues.add(new ConfigIssue(ALLOWED_ORIGINS, "must not contain an empty entry"));
            } else if (origin.contains("*")) {
                issues.add(new ConfigIssue(ALLOWED_ORIGINS, "must not contain *"));
            } else if (origin.equals("null")) {
                issues.add(new ConfigIssue(ALLOWED_ORIGINS, "must not contain null"));
            } else if (!ORIGIN.matcher(origin).matches()) {
                issues.add(new ConfigIssue(
                        ALLOWED_ORIGINS, "every entry must be an origin: scheme://host[:port], no path"));
            } else {
                origins.add(origin);
            }
        }
        return new ArrayList<>(origins);
    }

    private static List<String> validateHosts(
            String raw, boolean lenient, List<ConfigIssue> issues, List<String> warnings) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        if (!lenient) {
            warnings.add(ALLOWED_HOSTS + " is ignored outside the dev profile");
            return List.of();
        }
        Set<String> hosts = new LinkedHashSet<>();
        for (String entry : raw.split(",", -1)) {
            String host = entry.trim();
            if (host.isEmpty()) {
                issues.add(new ConfigIssue(ALLOWED_HOSTS, "must not contain an empty entry"));
            } else if (!HOST_NAME.matcher(host).matches()) {
                issues.add(new ConfigIssue(ALLOWED_HOSTS, "every entry must be a host name without a port"));
            } else {
                hosts.add(host.toLowerCase(Locale.ROOT));
            }
        }
        return new ArrayList<>(hosts);
    }
}
