package io.shipcheck.backend.http;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The {@code Host} rule of docs/api.md: {@code 127.0.0.1} or {@code localhost} on any port, or a
 * host name listed in {@code SHIPCHECK_ALLOWED_HOSTS}. Entries are host names without a port and
 * match the host part only. This is what stops DNS rebinding.
 */
public final class HostPolicy {

    private static final Pattern HOST_HEADER = Pattern.compile("([A-Za-z0-9.-]+)(?::([0-9]{1,5}))?");

    private final Set<String> allowed;

    /** @param extraHosts lower-case host names from the configuration (Docker development only) */
    public HostPolicy(List<String> extraHosts) {
        Set<String> hosts = new HashSet<>(extraHosts);
        hosts.add("127.0.0.1");
        hosts.add("localhost");
        this.allowed = Set.copyOf(hosts);
    }

    /** @param hostHeaders every {@code Host} header of the request; exactly one is accepted */
    public boolean allows(List<String> hostHeaders) {
        if (hostHeaders.size() != 1) {
            return false;
        }
        Matcher matcher = HOST_HEADER.matcher(hostHeaders.get(0));
        if (!matcher.matches()) {
            return false;
        }
        return allowed.contains(matcher.group(1).toLowerCase(Locale.ROOT));
    }
}
