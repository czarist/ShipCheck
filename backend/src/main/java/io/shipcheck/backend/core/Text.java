package io.shipcheck.backend.core;

/** Text rules shared by the sink and the API: code point order, length in code points, control characters. */
public final class Text {

    /** The replacement character that stands for a control character in file-derived text. */
    public static final int REPLACEMENT = 0xFFFD;

    private Text() {}

    /**
     * Compares by code point, not by UTF-16 unit: {@link String#compareTo} would order a supplementary
     * character (a surrogate pair) before U+E000 to U+FFFF, which is not the order of the database.
     */
    public static int compareCodePoints(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i);
            int y = b.codePointAt(j);
            if (x != y) {
                return Integer.compare(x, y);
            }
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    public static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    /**
     * Replaces every control character (Unicode category Cc) and every unpaired surrogate (Cs, which UTF-8 cannot
     * encode and the database would refuse) by U+FFFD. Bidi controls are left alone.
     */
    public static String replaceControls(String text) {
        StringBuilder out = null;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            int width = Character.charCount(codePoint);
            int type = Character.getType(codePoint);
            if (type == Character.CONTROL || type == Character.SURROGATE) {
                if (out == null) {
                    out = new StringBuilder(text.length()).append(text, 0, i);
                }
                out.appendCodePoint(REPLACEMENT);
            } else if (out != null) {
                out.appendCodePoint(codePoint);
            }
            i += width;
        }
        return out == null ? text : out.toString();
    }

    /** The first {@code maxCodePoints} code points of the text (never a surrogate pair cut in two). */
    public static String truncate(String text, int maxCodePoints) {
        if (text.codePointCount(0, text.length()) <= maxCodePoints) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, maxCodePoints));
    }

    /** True when every surrogate of the text is half of a pair, so it can be written as UTF-8. */
    public static boolean isWellFormed(String text) {
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            if (Character.getType(codePoint) == Character.SURROGATE) {
                return false;
            }
            i += Character.charCount(codePoint);
        }
        return true;
    }

    public static boolean hasControls(String text) {
        return text.codePoints().anyMatch(codePoint -> Character.getType(codePoint) == Character.CONTROL);
    }
}
