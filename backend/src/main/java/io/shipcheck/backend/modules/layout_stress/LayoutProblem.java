package io.shipcheck.backend.modules.layout_stress;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Why a layout export is not valid: the sixteen values of {@code layoutProblem} (docs/api.md, "FindingCode catalogue
 * (module layout_stress)"; docs/layout-stress.md, 2.8 and 5.1). The set is the one of {@code exportProblem} of UI Contrast
 * plus {@code invalid_reference} (a {@code parent} that names no earlier element); it is declared as its own param because
 * a param name has one meaning and one set of values. The wire value is the lower snake case of the name.
 */
enum LayoutProblem {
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
    UNSUPPORTED_VERSION,
    UNREADABLE,
    MORE_PROBLEMS;

    String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The closed set of the param, in the order of the contract. */
    static List<String> wireValues() {
        return Arrays.stream(values()).map(LayoutProblem::wire).toList();
    }
}
