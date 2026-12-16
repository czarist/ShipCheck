package io.shipcheck.backend.modules.input_sequence;

import java.util.Arrays;
import java.util.List;

/**
 * Why a recording is not valid: the seventeen values of {@code sequenceProblem} (docs/api.md, "FindingCode catalogue
 * (module input_sequence)"; docs/input-sequence.md, 3.8). The wire value is the lower snake case of the name.
 */
enum SequenceProblem {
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
        return Arrays.stream(values()).map(SequenceProblem::wire).toList();
    }
}
