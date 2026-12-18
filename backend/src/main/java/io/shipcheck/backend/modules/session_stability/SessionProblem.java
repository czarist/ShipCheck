package io.shipcheck.backend.modules.session_stability;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Why a resource series file is not valid: the sixteen values of {@code sessionProblem} (docs/api.md, "FindingCode
 * catalogue (module session_stability)"; docs/session-stability.md, 2.9 and 5.1). The set is the one of {@code logProblem} of
 * Audio Cues without {@code invalid_reference} (this format has no reference between members); it is declared as its own
 * param because a param name has one meaning and one set of values. The wire value is the lower snake case of the name.
 */
enum SessionProblem {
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
    TIME_ORDER,
    UNSUPPORTED_VERSION,
    UNREADABLE,
    MORE_PROBLEMS;

    String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The closed set of the param, in the order of the contract. */
    static List<String> wireValues() {
        return Arrays.stream(values()).map(SessionProblem::wire).toList();
    }
}
