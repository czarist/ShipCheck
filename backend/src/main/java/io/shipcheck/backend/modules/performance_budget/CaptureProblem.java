package io.shipcheck.backend.modules.performance_budget;

import java.util.Arrays;
import java.util.List;

/**
 * Why a capture is not valid: the seventeen values of {@code captureProblem} (docs/api.md, "FindingCode catalogue
 * (module performance_budget)"; docs/performance-budget.md, 2.9 and 5.1). The set is the one of {@code sequenceProblem}
 * of Input Sequence, declared as its own param because a param name has one meaning and one set of values. The wire
 * value is the lower snake case of the name.
 */
enum CaptureProblem {
    SYNTAX,
    ENCODING,
    TOO_LARGE,
    TOO_DEEP,
    TOO_MANY_ITEMS,
    TOO_LONG,
    DUPLICATE_KEY,
    UNKNOWN_MEMBER,
    MISSING_MEMBER,
    WRONG_TYPE,
    INVALID_VALUE,
    DUPLICATE_NAME,
    INVALID_REFERENCE,
    TIME_ORDER,
    UNSUPPORTED_VERSION,
    UNREADABLE,
    MORE_PROBLEMS;

    String wire() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    /** The closed set of the param, in the order of the contract. */
    static List<String> wireValues() {
        return Arrays.stream(values()).map(CaptureProblem::wire).toList();
    }
}
