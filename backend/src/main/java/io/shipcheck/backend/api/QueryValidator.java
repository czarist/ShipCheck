package io.shipcheck.backend.api;

import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.core.Text;
import io.shipcheck.backend.model.ListQuery;
import io.shipcheck.backend.module.Severity;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Validates the query string of a list operation (docs/api.md, "Lists: paging, sorting, filters"). Every
 * violation is reported at once, in a fixed order (limit, offset, sort, severity, moduleId, code,
 * pathPrefix), at most one per parameter, with {@code field} {@code /query/<name>} and never the value.
 * Unknown parameters are ignored, and the stored state is never looked at: the same query gets the same
 * answer whatever the database holds.
 */
public final class QueryValidator {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;
    public static final int MAX_OFFSET = 1_000_000;
    public static final int MAX_PATH_PREFIX = 1024;

    private static final Pattern INTEGER = Pattern.compile("^-?[0-9]+$");

    /** What one operation accepts besides {@code limit} and {@code offset}. */
    public record Spec(
            List<String> sorts, String defaultSort, boolean severity, boolean moduleId, boolean code, boolean pathPrefix) {}

    public static final Spec PROJECTS =
            new Spec(List.of("name", "-name", "createdAt", "-createdAt"), "-createdAt", false, false, false, false);

    /** Runs have no sort parameter: newest first. */
    public static final Spec RUNS = new Spec(List.of(), null, false, false, false, false);

    public static final Spec FINDINGS = new Spec(
            List.of("-severity", "severity", "code", "-code", "path", "-path"), "-severity", true, true, true, true);

    public static final Spec ARTIFACTS =
            new Spec(List.of("path", "-path", "sizeBytes", "-sizeBytes"), "path", false, false, false, true);

    private QueryValidator() {}

    /** @throws ApiException {@code validation.failed} with every violation */
    public static ListQuery validate(Map<String, List<String>> params, Spec spec) {
        List<Violation> violations = new ArrayList<>();
        int limit = integer(params, "limit", 1, MAX_LIMIT, DEFAULT_LIMIT, violations);
        int offset = integer(params, "offset", 0, MAX_OFFSET, 0, violations);

        String sort = spec.defaultSort();
        if (!spec.sorts().isEmpty()) {
            String given = single(params, "sort", violations);
            if (given != null) {
                if (spec.sorts().contains(given)) {
                    sort = given;
                } else {
                    violations.add(Violation.of("/query/sort", ViolationCode.INVALID_VALUE));
                }
            }
        }

        List<String> severities = List.of();
        List<String> moduleIds = List.of();
        List<String> codes = List.of();
        if (spec.severity()) {
            severities = repeated(params, "severity", value -> Severity.fromWire(value).isPresent(), violations);
        }
        if (spec.moduleId()) {
            moduleIds = repeated(params, "moduleId", value -> ModuleRegistry.MODULE_ID.matcher(value).matches(), violations);
        }
        if (spec.code()) {
            codes = repeated(
                    params,
                    "code",
                    value -> value.length() <= 100 && ModuleRegistry.CODE.matcher(value).matches(),
                    violations);
        }
        String pathPrefix = null;
        if (spec.pathPrefix()) {
            pathPrefix = single(params, "pathPrefix", violations);
            if (pathPrefix != null) {
                if (pathPrefix.isEmpty()) {
                    violations.add(Violation.of("/query/pathPrefix", ViolationCode.EMPTY));
                    pathPrefix = null;
                } else if (Text.length(pathPrefix) > MAX_PATH_PREFIX) {
                    violations.add(Violation.tooLong("/query/pathPrefix", MAX_PATH_PREFIX));
                    pathPrefix = null;
                }
            }
        }
        if (!violations.isEmpty()) {
            throw Violation.failed(violations);
        }
        return new ListQuery(limit, offset, sort, severities, moduleIds, codes, pathPrefix);
    }

    /** The one value of a parameter that takes one; null when absent; a second one is a violation. */
    private static String single(Map<String, List<String>> params, String name, List<Violation> violations) {
        List<String> values = params.get(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        if (values.size() > 1) {
            violations.add(Violation.of("/query/" + name, ViolationCode.INVALID_VALUE));
            return null;
        }
        return values.get(0);
    }

    private static int integer(
            Map<String, List<String>> params, String name, int min, int max, int fallback, List<Violation> violations) {
        String value = single(params, name, violations);
        if (value == null) {
            return fallback;
        }
        String field = "/query/" + name;
        if (!INTEGER.matcher(value).matches()) {
            violations.add(Violation.expected(field, "integer"));
            return fallback;
        }
        BigInteger number = new BigInteger(value);
        if (number.compareTo(BigInteger.valueOf(min)) < 0 || number.compareTo(BigInteger.valueOf(max)) > 0) {
            violations.add(new Violation(field, ViolationCode.OUT_OF_RANGE.wire(), Map.of("min", min, "max", max)));
            return fallback;
        }
        return number.intValueExact();
    }

    /** A repeatable filter: every value must be well formed, the first that is not is the violation. */
    private static List<String> repeated(
            Map<String, List<String>> params,
            String name,
            Predicate<String> wellFormed,
            List<Violation> violations) {
        List<String> values = params.get(name);
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        for (String value : values) {
            if (!wellFormed.test(value)) {
                violations.add(Violation.of("/query/" + name, ViolationCode.INVALID_VALUE));
                return List.of();
            }
        }
        Set<String> distinct = new LinkedHashSet<>(values);
        return List.copyOf(distinct);
    }
}
