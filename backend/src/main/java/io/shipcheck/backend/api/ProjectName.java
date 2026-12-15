package io.shipcheck.backend.api;

import io.shipcheck.backend.core.Text;
import java.util.Optional;

/**
 * The rules of a project name (docs/api.md, "POST /projects"): surrounding Unicode {@code White_Space} is
 * removed, then 1 to 120 code points, none of the categories Cc, Zl, Zp, Cs or Co and no bidirectional
 * control. The zero width joiner and non-joiner and unassigned code points are accepted, so names in
 * Persian, Indic scripts or with emoji stay valid.
 */
final class ProjectName {

    static final int MAX_CODE_POINTS = 120;
    private static final String FIELD = "/name";

    private ProjectName() {}

    /** The name as stored (trimmed), or the one violation of the first failing check. */
    static Result check(String submitted) {
        String name = trim(submitted);
        if (name.isEmpty()) {
            return new Result(null, Violation.of(FIELD, ViolationCode.EMPTY));
        }
        if (Text.length(name) > MAX_CODE_POINTS) {
            return new Result(null, Violation.tooLong(FIELD, MAX_CODE_POINTS));
        }
        if (name.codePoints().anyMatch(ProjectName::isForbidden)) {
            return new Result(null, Violation.of(FIELD, ViolationCode.INVALID_CHARACTERS));
        }
        return new Result(name, null);
    }

    record Result(String name, Violation violation) {

        Optional<Violation> problem() {
            return Optional.ofNullable(violation);
        }
    }

    /** Removes the leading and trailing characters that have the Unicode property {@code White_Space}. */
    static String trim(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isWhiteSpace(text.codePointAt(start))) {
            start += Character.charCount(text.codePointAt(start));
        }
        while (end > start && isWhiteSpace(text.codePointBefore(end))) {
            end -= Character.charCount(text.codePointBefore(end));
        }
        return text.substring(start, end);
    }

    /** The {@code White_Space} property of Unicode, which {@link Character#isWhitespace} is not (it omits the no-break spaces). */
    static boolean isWhiteSpace(int codePoint) {
        return (codePoint >= 0x0009 && codePoint <= 0x000D)
                || codePoint == 0x0020
                || codePoint == 0x0085
                || codePoint == 0x00A0
                || codePoint == 0x1680
                || (codePoint >= 0x2000 && codePoint <= 0x200A)
                || codePoint == 0x2028
                || codePoint == 0x2029
                || codePoint == 0x202F
                || codePoint == 0x205F
                || codePoint == 0x3000;
    }

    /** Categories Cc, Zl, Zp, Cs, Co, and the bidirectional controls. */
    static boolean isForbidden(int codePoint) {
        return switch (Character.getType(codePoint)) {
            case Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE, Character.PRIVATE_USE -> true;
            default -> isBidiControl(codePoint);
        };
    }

    private static boolean isBidiControl(int codePoint) {
        return codePoint == 0x061C
                || codePoint == 0x200E
                || codePoint == 0x200F
                || (codePoint >= 0x202A && codePoint <= 0x202E)
                || (codePoint >= 0x2066 && codePoint <= 0x2069);
    }
}
