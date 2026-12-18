package io.shipcheck.backend.modules.ui_contrast;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Why a UI export is not valid: the fifteen values of {@code exportProblem} (docs/api.md, "FindingCode catalogue (module
 * ui_contrast)"; docs/ui-contrast.md, 2.9 and 5.1). The set is the one of {@code logProblem} of Audio Cues without
 * {@code invalid_reference} and {@code time_order}, which this format has no use for; it is declared as its own param
 * because a param name has one meaning and one set of values. The wire value is the lower snake case of the name.
 */
enum ExportProblem {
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
    UNSUPPORTED_VERSION,
    UNREADABLE,
    MORE_PROBLEMS;

    String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The closed set of the param, in the order of the contract. */
    static List<String> wireValues() {
        return Arrays.stream(values()).map(ExportProblem::wire).toList();
    }
}
