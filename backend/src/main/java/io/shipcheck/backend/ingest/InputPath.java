package io.shipcheck.backend.ingest;

import java.util.Locale;
import java.util.Optional;

/**
 * The path grammar of docs/api.md ("Ingestion", {@code validation.invalid_path}): text only, the file system is
 * not touched. The platform is a parameter of the check, so that both branches run in the Linux test container; the
 * packaged app passes the real one ({@link Platform#current()}).
 *
 * <p>A path is rejected when any rule matches, in this order: (1) it contains a control character (Unicode
 * category Cc) or a lone surrogate (which is not text and cannot be stored); (2) its first two characters are each
 * {@code /} or {@code \} (a UNC or device path, on every platform); (3) on Linux it does not start with
 * {@code /}; (4) on Windows it does not start with a letter, {@code :} and then {@code \} or {@code /}; (5) a
 * segment is {@code ..}, where the segments are split on {@code /} and, on Windows, on {@code \} too.
 *
 * <p>A valid path is returned with its {@code .} segments and repeated separators removed and no trailing separator
 * (except the root), and with nothing else resolved: the separators that remain are the ones the user wrote.
 */
public final class InputPath {

    /** The branches of the grammar. */
    public enum Platform {
        LINUX,
        WINDOWS;

        /** The platform of this process, from {@code os.name} (anything that is not Windows is Linux). */
        public static Platform current() {
            return of(System.getProperty("os.name", ""));
        }

        /** The platform that an {@code os.name} names: Windows when the name says so, else Linux. */
        static Platform of(String osName) {
            return osName.toLowerCase(Locale.ROOT).contains("win") ? WINDOWS : LINUX;
        }
    }

    private InputPath() {}

    /** The normalized path, or empty when the grammar rejects it ({@code validation.invalid_path}). */
    public static Optional<String> normalize(String path, Platform platform) {
        if (hasControlOrLoneSurrogate(path) || path.length() >= 2 && isSeparator(path.charAt(0), true) && isSeparator(path.charAt(1), true)) {
            return Optional.empty();
        }
        boolean windows = platform == Platform.WINDOWS;
        String root;
        if (windows) {
            if (path.length() < 3 || !isAsciiLetter(path.charAt(0)) || path.charAt(1) != ':' || !isSeparator(path.charAt(2), true)) {
                return Optional.empty();
            }
            root = path.substring(0, 3);
        } else {
            if (path.isEmpty() || path.charAt(0) != '/') {
                return Optional.empty();
            }
            root = "/";
        }
        StringBuilder normalized = new StringBuilder(root);
        boolean first = true;
        char separator = 0;
        int i = root.length();
        while (i < path.length()) {
            char c = path.charAt(i);
            if (isSeparator(c, windows)) {
                if (separator == 0) {
                    separator = c;
                }
                i++;
                continue;
            }
            int end = i;
            while (end < path.length() && !isSeparator(path.charAt(end), windows)) {
                end++;
            }
            String segment = path.substring(i, end);
            if (segment.equals("..")) {
                return Optional.empty();
            }
            if (!segment.equals(".")) {
                if (!first) {
                    normalized.append(separator);
                }
                normalized.append(segment);
                first = false;
            }
            separator = 0;
            i = end;
        }
        return Optional.of(normalized.toString());
    }

    private static boolean isSeparator(char c, boolean backslashToo) {
        return c == '/' || backslashToo && c == '\\';
    }

    private static boolean isAsciiLetter(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    private static boolean hasControlOrLoneSurrogate(String path) {
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (Character.getType(c) == Character.CONTROL) {
                return true;
            }
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= path.length() || !Character.isLowSurrogate(path.charAt(i + 1))) {
                    return true;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return true;
            }
        }
        return false;
    }
}
