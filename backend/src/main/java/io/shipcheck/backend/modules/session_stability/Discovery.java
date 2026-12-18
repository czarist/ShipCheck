package io.shipcheck.backend.modules.session_stability;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.SkippedEntry;
import java.util.TreeMap;

/**
 * Rule LS1 (docs/session-stability.md, 1.1): the candidates for a resource series file. A candidate is an entry of the inventory, or an
 * entry that the ingestion skipped, whose last path segment ends with {@code .session-stability.json} and has a non-empty
 * stem, at any depth. The match is case-sensitive. A path with a segment {@code __MACOSX}, or whose last segment starts
 * with {@code ._}, is not a candidate.
 *
 * @param candidates the paths in the order of code points, each with its inventory entry, or {@code null} for an entry
 *     that was skipped (a name, not a file that can be read)
 */
record Discovery(TreeMap<String, FileEntry> candidates) {

    private static final int CHECK_EVERY = 1000;

    /** The path limit of the ingestion and of {@code location.path} (docs/api.md, "Entry names"). */
    static final int MAX_PATH_CODE_POINTS = 1024;

    static Discovery of(InputFiles files, Cancellation cancellation) throws InterruptedException {
        TreeMap<String, FileEntry> found = new TreeMap<>(Discovery::compare);
        int visited = 0;
        for (FileEntry entry : files.entries()) {
            if (++visited % CHECK_EVERY == 0) {
                cancellation.throwIfCancelled();
            }
            if (isCandidate(entry.path())) {
                found.put(entry.path(), entry);
            }
        }
        for (SkippedEntry skipped : files.skippedEntries()) {
            String path = normalized(skipped.path());
            if (path != null && isCandidate(path)) {
                found.putIfAbsent(path, null);
            }
        }
        return new Discovery(found);
    }

    /**
     * The name of a skipped entry spelt as the inventory spells an accepted one (docs/api.md, "Entry names": every
     * {@code \} is a {@code /} and a segment {@code .} is dropped); null for a name that matches nothing
     * (docs/session-stability.md, 1.1): absolute (a leading separator, a drive prefix), with a {@code ..} segment, with an empty
     * segment, or longer than {@link #MAX_PATH_CODE_POINTS}. Every path that comes out is a valid
     * {@code location.path}.
     */
    static String normalized(String name) {
        if (name.codePointCount(0, name.length()) > MAX_PATH_CODE_POINTS) {
            return null;
        }
        StringBuilder out = new StringBuilder(name.length());
        boolean first = true;
        int start = 0;
        while (start <= name.length()) {
            int end = start;
            while (end < name.length() && name.charAt(end) != '/' && name.charAt(end) != '\\') {
                end++;
            }
            int length = end - start;
            if (length == 2 && name.charAt(start) == '.' && name.charAt(start + 1) == '.') {
                return null;
            }
            if (length == 0) {
                return null; // a leading separator (absolute), a doubled separator, or a trailing one
            }
            if (start == 0 && length >= 2 && name.charAt(1) == ':' && Character.isLetter(name.charAt(0))) {
                return null; // a drive prefix: absolute
            }
            if (length != 1 || name.charAt(start) != '.') {
                if (!first) {
                    out.append('/');
                }
                out.append(name, start, end);
                first = false;
            }
            start = end + 1;
        }
        return out.toString();
    }

    /** The name rule of docs/session-stability.md 1.1. */
    static boolean isCandidate(String path) {
        int slash = path.lastIndexOf('/');
        String name = path.substring(slash + 1);
        if (name.length() <= SessionReader.FILE_SUFFIX.length() || !name.endsWith(SessionReader.FILE_SUFFIX)) {
            return false;
        }
        if (name.startsWith("._")) {
            return false;
        }
        for (String segment : path.split("/", -1)) {
            if (segment.equals("__MACOSX")) {
                return false;
            }
        }
        return true;
    }

    /** Order of code points, not of UTF-16 units (the order of the inventory and of the database). */
    static int compare(String a, String b) {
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
}
