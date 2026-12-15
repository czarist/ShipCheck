package io.shipcheck.backend.ai;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The rule for the base URL of the AI endpoint, applied where the key is about to be sent: the stored value of a
 * settings row is not proof that it passes today's rule. It is stricter than the text of {@code docs/api.md}
 * ({@code ai.baseUrl}, {@code validation.insecure_url}), and B6 applies it on write too.
 *
 * <p>Acceptable: an absolute {@code http} or {@code https} URL of at most 2048 characters, with
 * <ul>
 *   <li>ASCII only, no space or control character, no backslash, no {@code @} anywhere (so no userinfo and no trick
 *       with a second authority), no {@code ?} and no {@code #} even when empty (so no query and no fragment);
 *   <li>a host that {@code java.net.URI} reads as a server name: an underscore in a host name is therefore invalid;
 *   <li>a port from 1 to 65535;
 *   <li>{@code http} only for the hosts {@code 127.0.0.1}, {@code localhost} and {@code [::1]} (so the key is never sent in
 *       clear over a network);
 *   <li>a host that is not an address of the list of {@link #isUnsafe(InetAddress)} and not a metadata name
 *       ({@code metadata}, {@code metadata.google.internal}). A host that is made only of digits and dots, or has the
 *       hexadecimal prefix, is accepted only as a plain dotted quad of four decimal numbers without a leading zero
 *       ({@code 10.0.0.5}); {@code 127.1}, {@code 127}, {@code 2852039166}, {@code 0251.254.0251.254} and
 *       {@code 0xa9fea9fe} are refused as {@link Problem#UNSAFE}, by hand and without a lookup.
 * </ul>
 *
 * <p>The verdict {@link Problem#UNSAFE} is, for B6, {@code validation.invalid_url} on the wire: the contract text says
 * that {@code invalid_url} also covers these hosts and this stricter parse.
 *
 * <p>This is the whole of the SSRF defence that needs no network, and it is a defence against the one place that is
 * never a model server: the user's own endpoint is trusted by design, so loopback and the private ranges (10/8,
 * 172.16/12, 192.168/16, fc00::/7 other than the metadata address of {@link #isUnsafe}) are accepted on purpose. A host
 * name is also looked up just before the call and every address checked the same way ({@code HttpChatClient}); a name
 * that gives a safe address then and another one at the connection (DNS rebinding) is not defended.
 */
public final class AiBaseUrl {

    public enum Problem {
        NONE,
        /** Not an absolute http or https URL of the accepted shape: the {@code validation.invalid_url} of the API. */
        INVALID,
        /** {@code http} on a host that is not a loopback one: the {@code validation.insecure_url} of the API. */
        INSECURE,
        /** A host that is never the place of a model server (see the class comment): {@code validation.invalid_url}. */
        UNSAFE
    }

    /** The verdict; {@code uri} (scheme and host in lower case) is set only when {@code problem} is {@link Problem#NONE}. */
    public record Check(Problem problem, URI uri) {}

    static final int MAX_LENGTH = 2048;

    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "localhost", "[::1]");
    private static final Set<String> METADATA_NAMES = Set.of("metadata.google.internal", "metadata");
    private static final Pattern DOTTED_QUAD = Pattern.compile("(0|[1-9][0-9]{0,2})(\\.(0|[1-9][0-9]{0,2})){3}");
    /** The answer for a spelling that is not accepted: 0.0.0.0, which {@link #isUnsafe} refuses. */
    private static final InetAddress UNSPECIFIED = unspecified();

    private AiBaseUrl() {}

    /**
     * Dot-separated parts that are each decimal digits or {@code 0x} and hex digits (a spelling that the system's
     * resolver may read as a number): a linear scan, no backtracking, whatever the length.
     */
    static boolean isNumericHost(String host) {
        int start = 0;
        while (true) {
            int dot = host.indexOf('.', start);
            int end = dot < 0 ? host.length() : dot;
            if (!isNumericPart(host, start, end)) {
                return false;
            }
            if (dot < 0) {
                return true;
            }
            start = dot + 1;
        }
    }

    private static boolean isNumericPart(String host, int start, int end) {
        if (start >= end) {
            return false;
        }
        boolean hex = end - start >= 2 && host.charAt(start) == '0' && (host.charAt(start + 1) == 'x' || host.charAt(start + 1) == 'X');
        for (int i = hex ? start + 2 : start; i < end; i++) {
            char c = host.charAt(i);
            boolean digit = c >= '0' && c <= '9';
            if (!(digit || (hex && ((c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))))) {
                return false;
            }
        }
        return true;
    }

    public static Check check(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_LENGTH) {
            return invalid();
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c <= 0x20 || c >= 0x7F || c == '?' || c == '#' || c == '@' || c == '\\') {
                return invalid();
            }
        }
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException e) {
            return invalid();
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (!(scheme.equals("http") || scheme.equals("https"))
                || host == null
                || host.isEmpty()
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || uri.getPort() == 0
                || uri.getPort() > 65535) {
            return invalid();
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        // a host that is never a model server is refused whatever the scheme: docs/api.md puts the plain-http policy
        // last among the checks of a field, so http://169.254.169.254/ is invalid_url, not insecure_url
        if (isUnsafeName(lowerHost)) {
            return new Check(Problem.UNSAFE, null);
        }
        if (scheme.equals("http") && !LOOPBACK.contains(lowerHost)) {
            return new Check(Problem.INSECURE, null);
        }
        return new Check(Problem.NONE, normalise(uri));
    }

    /** The URL of the chat completions of a base URL: {@code <base>/chat/completions}, scheme and host in lower case. */
    static URI endpoint(URI base) {
        String text = normalise(base).toString();
        while (text.endsWith("/")) {
            text = text.substring(0, text.length() - 1);
        }
        return URI.create(text + "/chat/completions");
    }

    /** Scheme and host in lower case, as {@link #check} judged them; nothing else is changed. */
    private static URI normalise(URI uri) {
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        return URI.create(uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (uri.getPort() == -1 ? "" : ":" + uri.getPort()) + path);
    }

    /** Whether the host, as the text of the URL spells it, is a loopback one (the only hosts that may use plain http). */
    static boolean isLoopback(String host) {
        return LOOPBACK.contains(host.toLowerCase(Locale.ROOT));
    }

    /** Whether the host is the name {@code localhost}, which must resolve to loopback addresses only. */
    static boolean isLocalhostName(String host) {
        return host.equalsIgnoreCase("localhost");
    }

    private static boolean isUnsafeName(String host) {
        String bare = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        if (METADATA_NAMES.contains(bare)) {
            return true;
        }
        if (bare.startsWith("[")) {
            try {
                // an address that has a colon is parsed as a literal, without any lookup
                return isUnsafe(InetAddress.getByName(bare.substring(1, bare.length() - 1)));
            } catch (UnknownHostException | IllegalArgumentException e) {
                return true;
            }
        }
        if (isNumericHost(bare)) {
            return isUnsafe(numeric(bare));
        }
        return false;
    }

    /** Only the plain dotted quad is read, by hand and with no lookup; any other numeric spelling is the unspecified address. */
    private static InetAddress numeric(String host) {
        if (DOTTED_QUAD.matcher(host).matches()) {
            String[] parts = host.split("\\.");
            byte[] bytes = new byte[4];
            for (int i = 0; i < 4; i++) {
                int part = Integer.parseInt(parts[i]);
                if (part > 255) {
                    return UNSPECIFIED;
                }
                bytes[i] = (byte) part;
            }
            try {
                return InetAddress.getByAddress(bytes);
            } catch (UnknownHostException e) {
                return UNSPECIFIED;
            }
        }
        return UNSPECIFIED;
    }

    /**
     * What is refused, exactly: link-local (169.254.0.0/16, fe80::/10), unspecified (0.0.0.0, ::) and multicast addresses;
     * the whole of 0.0.0.0/8; the metadata addresses 100.100.100.200 (Alibaba), 168.63.129.16 (Azure) and
     * fd00:ec2::254 (AWS over IPv6); and an IPv6 address that carries an IPv4 one in its last four bytes (the
     * IPv4-compatible {@code ::a.b.c.d} and the NAT64 {@code 64:ff9b::a.b.c.d}) when that one is refused. IPv4-mapped
     * addresses ({@code ::ffff:a.b.c.d}) are read by the JDK as the IPv4 address. What is allowed: loopback and the
     * private ranges, on purpose.
     */
    static boolean isUnsafe(InetAddress address) {
        if (address.isLinkLocalAddress() || address.isAnyLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        if (address.isLoopbackAddress()) {
            return false;
        }
        byte[] b = address.getAddress();
        if (b.length == 4) {
            return unsafeV4(b[0] & 0xFF, b[1] & 0xFF, b[2] & 0xFF, b[3] & 0xFF);
        }
        if (embeddedV4(b)) {
            return unsafeV4(b[12] & 0xFF, b[13] & 0xFF, b[14] & 0xFF, b[15] & 0xFF);
        }
        // fd00:ec2::254
        return (b[0] & 0xFF) == 0xfd
                && b[1] == 0
                && (b[2] & 0xFF) == 0x0e
                && (b[3] & 0xFF) == 0xc2
                && zeros(b, 4, 14)
                && b[14] == 0x02
                && b[15] == 0x54;
    }

    private static boolean unsafeV4(int a, int b, int c, int d) {
        return a == 0
                || (a == 169 && b == 254)
                || (a == 100 && b == 100 && c == 100 && d == 200)
                || (a == 168 && b == 63 && c == 129 && d == 16);
    }

    /** {@code ::/96} (IPv4-compatible) or {@code 64:ff9b::/96} (NAT64): the last four bytes are an IPv4 address. */
    private static boolean embeddedV4(byte[] b) {
        return zeros(b, 0, 12) || (b[0] == 0x00 && b[1] == 0x64 && (b[2] & 0xFF) == 0xff && (b[3] & 0xFF) == 0x9b && zeros(b, 4, 12));
    }

    private static boolean zeros(byte[] b, int from, int to) {
        for (int i = from; i < to; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static InetAddress unspecified() {
        try {
            return InetAddress.getByAddress(new byte[4]);
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Check invalid() {
        return new Check(Problem.INVALID, null);
    }
}
