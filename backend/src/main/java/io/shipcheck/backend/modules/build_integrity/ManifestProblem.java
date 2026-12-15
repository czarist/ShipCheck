package io.shipcheck.backend.modules.build_integrity;

import java.util.Arrays;
import java.util.List;

/**
 * Why a manifest is not valid: the sixteen values of {@code manifestProblem} (docs/api.md, "FindingCode catalogue
 * (module build_integrity)"; docs/manifest.md, 3). The wire value is the lower snake case of the name.
 */
enum ManifestProblem {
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
    INVALID_PATH,
    DUPLICATE_PATH,
    UNSUPPORTED_VERSION,
    UNREADABLE,
    MORE_PROBLEMS;

    String wire() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    /** The closed set of the param, in the order of the contract. */
    static List<String> wireValues() {
        return Arrays.stream(values()).map(ManifestProblem::wire).toList();
    }
}
