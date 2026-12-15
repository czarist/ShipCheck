package io.shipcheck.backend.ai;

/**
 * Text that crosses the boundary of the AI call in either direction is cleaned here: what goes in is text of an
 * analyzed file (untrusted), what comes out is the model's (untrusted too). Neither may carry a control character,
 * an unpaired surrogate or a character that reorders the text around it into a place where it is shown.
 */
final class AiText {

    private AiText() {}

    /**
     * File-derived text as data of a prompt: line breaks and tabs kept, every other control character, bidirectional
     * control and unpaired surrogate replaced by U+FFFD, cut at {@code max} code points.
     */
    static String forPrompt(String text, int max) {
        return clean(text, max, true);
    }

    /**
     * The model's answer as plain text to store and show: the same cleaning, except that what is dropped is dropped,
     * not replaced (nothing marks where a control character was), and the paragraph separators become line breaks.
     */
    static String forOutput(String text, int max) {
        return clean(text, max, false).strip();
    }

    private static String clean(String text, int max, boolean replace) {
        StringBuilder out = new StringBuilder(Math.min(text.length(), max));
        int count = 0;
        int i = 0;
        while (i < text.length() && count < max) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r') {
                if (i < text.length() && text.charAt(i) == '\n') {
                    i++;
                }
                cp = '\n';
            } else if (cp == 0x2028 || cp == 0x2029 || cp == 0x85) {
                cp = '\n';
            }
            if (cp == '\n' || cp == '\t') {
                out.append((char) cp);
            } else if (isBad(cp)) {
                if (!replace) {
                    continue;
                }
                out.append('�');
            } else {
                out.appendCodePoint(cp);
            }
            count++;
        }
        return out.toString();
    }

    /**
     * A control character, an unpaired surrogate, a non-character, a bidirectional control, an invisible
     * zero-width character (U+200B to U+200D, U+2060, U+FEFF) or a Unicode tag character (U+E0000 to U+E007F, which
     * can hide a whole instruction in text that shows nothing). Line breaks and tabs are decided by the callers.
     */
    static boolean isBad(int cp) {
        return Character.getType(cp) == Character.CONTROL
                || (cp >= 0xD800 && cp <= 0xDFFF)
                || cp == 0xFFFE
                || cp == 0xFFFF
                || (cp >= 0x202A && cp <= 0x202E)
                || (cp >= 0x2066 && cp <= 0x2069)
                || cp == 0x200E
                || cp == 0x200F
                || cp == 0x061C
                || (cp >= 0x200B && cp <= 0x200D)
                || cp == 0x2060
                || cp == 0xFEFF
                || (cp >= 0xE0000 && cp <= 0xE007F);
    }
}
