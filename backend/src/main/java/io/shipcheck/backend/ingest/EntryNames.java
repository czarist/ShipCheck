package io.shipcheck.backend.ingest;

import io.shipcheck.backend.core.Text;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The rules of docs/api.md, "Entry names", for the name of a zip entry, in the order of the table, and the
 * spelling that decides whether two names are the same file (rule 4). Pure functions of text: no file system, so
 * every rule runs the same on every operating system.
 */
final class EntryNames {

    /** The verdict on the name: either a normalized relative path, or the reason it is skipped. */
    record Verdict(String path, SkipReason skip) {
        static Verdict accepted(String path) {
            return new Verdict(path, null);
        }

        static Verdict skipped(SkipReason reason) {
            return new Verdict(null, reason);
        }
    }

    private static final Set<String> RESERVED = reservedNames();

    private EntryNames() {}

    /**
     * The device names of Windows that the contract lists: {@code CON PRN AUX NUL}, {@code COM0} to {@code COM9} and
     * {@code LPT0} to {@code LPT9}, with the superscript digits ({@code ¹ ² ³}) that Windows reads as digits too. It is
     * a best effort for Windows, not the list of the system (which differs between versions): another name of a
     * device that a version reserves is not refused here.
     */
    private static Set<String> reservedNames() {
        List<String> names = new ArrayList<>(List.of("CON", "PRN", "AUX", "NUL"));
        for (int i = 0; i <= 9; i++) {
            names.add("COM" + i);
            names.add("LPT" + i);
        }
        for (char superscript : new char[] {'¹', '²', '³'}) {
            names.add("COM" + superscript);
            names.add("LPT" + superscript);
        }
        return Set.copyOf(names);
    }

    /** True when the entry is a directory by its name: one trailing {@code /}, or {@code \} (a zip made on Windows). */
    static boolean isDirectoryName(String decoded) {
        return decoded.endsWith("/") || decoded.endsWith("\\");
    }

    /**
     * Rules 1 to 3. Every {@code \} is replaced by {@code /} first; a segment {@code .} is dropped. The name that is
     * accepted is the normalized path the entry will have.
     */
    static Verdict check(String decoded, boolean undecodable) {
        String name = decoded.replace('\\', '/');
        if (name.startsWith("/") || hasDrivePrefix(name)) {
            return Verdict.skipped(SkipReason.ABSOLUTE_PATH);
        }
        String[] raw = name.split("/", -1);
        for (String segment : raw) {
            if (segment.equals("..")) {
                return Verdict.skipped(SkipReason.PATH_TRAVERSAL);
            }
        }
        List<String> segments = new ArrayList<>(raw.length);
        for (String segment : raw) {
            if (!segment.equals(".")) {
                segments.add(segment);
            }
        }
        if (undecodable || segments.isEmpty() || Text.hasControls(name)) {
            return Verdict.skipped(SkipReason.INVALID_NAME);
        }
        for (String segment : segments) {
            if (!validSegment(segment)) {
                return Verdict.skipped(SkipReason.INVALID_NAME);
            }
        }
        return Verdict.accepted(String.join("/", segments));
    }

    /** Rules 5 and 6 on a normalized path: code points of the path, then the directory levels above the entry. */
    static SkipReason tooLong(String path, IngestLimits limits) {
        if (Text.length(path) > limits.maxPathLength()) {
            return SkipReason.PATH_TOO_LONG;
        }
        if (levels(path) > limits.maxDepth()) {
            return SkipReason.TOO_DEEP;
        }
        return null;
    }

    /** The directory levels above a file: {@code a/b/c.txt} has 2. */
    static int levels(String path) {
        int levels = 0;
        for (int i = 0; i < path.length(); i++) {
            if (path.charAt(i) == '/') {
                levels++;
            }
        }
        return levels;
    }

    /** The spelling for rule 4: Unicode NFC, then lower case with the root locale. */
    static String foldedKey(String path) {
        return Normalizer.normalize(path, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    private static boolean hasDrivePrefix(String name) {
        return name.length() >= 2 && name.charAt(1) == ':' && isAsciiLetter(name.charAt(0));
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean validSegment(String segment) {
        if (segment.isEmpty()) {
            return false;
        }
        char last = segment.charAt(segment.length() - 1);
        if (last == ' ' || last == '.') {
            return false;
        }
        for (int i = 0; i < segment.length(); i++) {
            if (":<>\"|?*".indexOf(segment.charAt(i)) >= 0) {
                return false;
            }
        }
        int dot = segment.indexOf('.');
        String stem = dot < 0 ? segment : segment.substring(0, dot);
        // Windows drops the spaces between the stem and the dot: "CON .txt" is the device CON
        int end = stem.length();
        while (end > 0 && stem.charAt(end - 1) == ' ') {
            end--;
        }
        return !RESERVED.contains(stem.substring(0, end).toUpperCase(Locale.ROOT));
    }
}
