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

    /** Replaces every control character (Unicode category Cc) by U+FFFD. Bidi controls are left alone. */
    public static String replaceControls(String text) {
        StringBuilder out = null;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            int width = Character.charCount(codePoint);
            if (Character.getType(codePoint) == Character.CONTROL) {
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

    public static boolean hasControls(String text) {
        return text.codePoints().anyMatch(codePoint -> Character.getType(codePoint) == Character.CONTROL);
    }
}
