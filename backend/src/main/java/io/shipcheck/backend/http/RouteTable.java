package io.shipcheck.backend.http;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.Path;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The operations of the API, read from the JAX-RS annotations of the resource classes, so that the
 * request gate can answer 404 and 405 itself and in the documented order (after the token check,
 * before any body rule). A path matches only when it equals a template literally: no trailing
 * slash, no matrix parameters, no percent-decoding. Whatever the gate lets through is therefore
 * something the resource layer will match exactly.
 *
 * <p>A resource method that reads a request body declares {@code @Consumes} on the method; its first
 * media type is the one that {@code 415} reports as expected.
 */
public final class RouteTable {

    /** Canonical order of methods in {@code Allow} and {@code params.allowed}. */
    private static final List<String> METHOD_ORDER = List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");

    private static final Set<String> BODYLESS_METHODS = Set.of("GET", "HEAD", "DELETE", "OPTIONS");

    /** One operation. {@code consumes} is empty for operations that read no body. */
    public record Route(String method, String template, Pattern pattern, List<String> consumes) {

        public boolean takesBody() {
            return !consumes.isEmpty();
        }
    }

    /** Result of {@link #match}. */
    public sealed interface Match {}

    /** The path and method exist. */
    public record Found(Route route) implements Match {}

    /** No operation has this path. */
    public record NotFound() implements Match {}

    /** The path exists for other methods only; {@code allowed} is in canonical order. */
    public record MethodNotAllowed(List<String> allowed) implements Match {}

    private final List<Route> routes;

    public RouteTable(List<Route> routes) {
        this.routes = List.copyOf(routes);
    }

    /** Reads the operations of the given resource classes (those annotated with {@code @Path}). */
    public static RouteTable of(Collection<Class<?>> resourceClasses) {
        List<Route> routes = new ArrayList<>();
        for (Class<?> type : resourceClasses) {
            Path classPath = type.getAnnotation(Path.class);
            if (classPath == null) {
                continue;
            }
            for (Method method : type.getMethods()) {
                String httpMethod = httpMethod(method);
                if (httpMethod == null) {
                    continue;
                }
                Path methodPath = method.getAnnotation(Path.class);
                String template = join(classPath.value(), methodPath == null ? "" : methodPath.value());
                routes.add(new Route(httpMethod, template, compile(template), consumes(method, httpMethod)));
            }
        }
        routes.sort(Comparator.comparing(Route::template).thenComparing(route -> METHOD_ORDER.indexOf(route.method())));
        return new RouteTable(routes);
    }

    public Match match(String method, String path) {
        Set<String> methodsOfPath = new LinkedHashSet<>();
        Route found = null;
        for (Route route : routes) {
            if (!route.pattern().matcher(path).matches()) {
                continue;
            }
            methodsOfPath.add(route.method());
            if (found == null && route.method().equals(method)) {
                found = route;
            }
        }
        if (found != null) {
            return new Found(found);
        }
        if (methodsOfPath.isEmpty()) {
            return new NotFound();
        }
        return new MethodNotAllowed(
                methodsOfPath.stream().sorted(Comparator.comparingInt(RouteTable::order)).toList());
    }

    public List<Route> routes() {
        return routes;
    }

    /** Position of a method in the canonical order of {@code Allow}; unknown methods sort last. */
    public static int order(String method) {
        int index = METHOD_ORDER.indexOf(method);
        return index < 0 ? METHOD_ORDER.size() : index;
    }

    private static String httpMethod(Method method) {
        for (Annotation annotation : method.getAnnotations()) {
            HttpMethod marker = annotation.annotationType().getAnnotation(HttpMethod.class);
            if (marker != null) {
                return marker.value().toUpperCase(Locale.ROOT);
            }
        }
        return null;
    }

    private static List<String> consumes(Method method, String httpMethod) {
        Consumes consumes = method.getAnnotation(Consumes.class);
        if (consumes == null || BODYLESS_METHODS.contains(httpMethod)) {
            return List.of();
        }
        return List.of(consumes.value()).stream()
                .map(value -> value.split(";", 2)[0].trim().toLowerCase(Locale.ROOT))
                .toList();
    }

    private static String join(String base, String suffix) {
        String joined = ("/" + base + "/" + suffix).replaceAll("/+", "/");
        return joined.length() > 1 && joined.endsWith("/") ? joined.substring(0, joined.length() - 1) : joined;
    }

    /** {@code {name}} matches one segment; {@code {name:regex}} matches the regex. */
    static Pattern compile(String template) {
        StringBuilder regex = new StringBuilder();
        int index = 0;
        while (index < template.length()) {
            int open = template.indexOf('{', index);
            if (open < 0) {
                regex.append(Pattern.quote(template.substring(index)));
                break;
            }
            regex.append(Pattern.quote(template.substring(index, open)));
            int close = closingBrace(template, open);
            String inner = template.substring(open + 1, close);
            int colon = inner.indexOf(':');
            regex.append(colon < 0 ? "[^/]+" : "(?:" + inner.substring(colon + 1).trim() + ")");
            index = close + 1;
        }
        return Pattern.compile(regex.toString());
    }

    private static int closingBrace(String template, int open) {
        int depth = 0;
        for (int i = open; i < template.length(); i++) {
            char c = template.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        throw new IllegalArgumentException("Unbalanced braces in path template: " + template);
    }
}
