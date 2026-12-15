package io.shipcheck.backend.modules.build_integrity;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.SkippedEntry;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * Rule BI1 (docs/manifest.md, 2): the candidates for the manifest. A candidate is an entry of the inventory, or an entry
 * that the ingestion skipped, whose path is {@code shipcheck.manifest.json} (depth 0) or
 * {@code <one folder>/shipcheck.manifest.json} (depth 1, the wrapper folder of a zip). A file of that name deeper than
 * that is an ordinary file.
 *
 * @param candidates the paths in ordinal order of code points, each with its inventory entry, or {@code null} for an
 *     entry that was skipped (a name, not a file that can be read)
 */
record Discovery(TreeMap<String, FileEntry> candidates) {

    /** Limits of {@code candidates} of {@code manifest_ambiguous}: items, and bytes of JSON in all (docs/manifest.md, 2). */
    static final int MAX_CANDIDATES = 100;

    static final int MAX_CANDIDATE_BYTES = 6000;

    /** The bytes of JSON that each item adds besides its text: two quotation marks and a comma. */
    private static final int ITEM_OVERHEAD = 3;

    private static final int CHECK_EVERY = 1000;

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
            if (isCandidate(path)) {
                found.putIfAbsent(path, null);
            }
        }
        return new Discovery(found);
    }

    /**
     * The name of a skipped entry spelt as the inventory spells an accepted one (docs/api.md, "Entry names": every
     * {@code \} is a {@code /} and a segment {@code .} is dropped), so that {@code Data\level0} of a zip made on Windows
     * is the folder {@code Data/level0} that a manifest names. The core records the name as the archive has it.
     */
    static String normalized(String name) {
        boolean plain = name.indexOf('\\') < 0 && !name.equals(".") && !name.startsWith("./") && !name.contains("/./")
                && !name.endsWith("/.");
        if (plain) {
            return name;
        }
        StringBuilder out = new StringBuilder(name.length());
        boolean first = true;
        int start = 0;
        while (start <= name.length()) {
            int end = start;
            while (end < name.length() && name.charAt(end) != '/' && name.charAt(end) != '\\') {
                end++;
            }
            if (end - start != 1 || name.charAt(start) != '.') {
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

    /** {@code shipcheck.manifest.json}, or one folder name, a {@code /} and that: nothing deeper. */
    static boolean isCandidate(String path) {
        String name = ManifestReader.FILE_NAME;
        if (path.equals(name)) {
            return true;
        }
        int slash = path.length() - name.length() - 1;
        if (slash < 1 || path.charAt(slash) != '/' || !path.endsWith(name) || path.indexOf('/') != slash) {
            return false;
        }
        String wrapper = path.substring(0, slash);
        return !wrapper.equals(".") && !wrapper.equals("..");
    }

    /**
     * The candidates that go into the finding: as many of the paths, in the order given, as fit in
     * {@value #MAX_CANDIDATES} items and {@value #MAX_CANDIDATE_BYTES} bytes of JSON in all. An item counts as its text
     * in UTF-8, as it will be written (control characters are replaced by U+FFFD, a quotation mark and a backslash
     * are escaped), and 3 bytes of overhead, so the params of the finding (at most 8192 bytes) always fit. The list is
     * a prefix of the paths: the first one that does not fit ends it.
     */
    static List<String> bounded(List<String> paths) {
        List<String> kept = new ArrayList<>();
        int bytes = 0;
        for (String path : paths) {
            String text = sanitized(path);
            int size = jsonBytes(text) + ITEM_OVERHEAD;
            if (kept.size() >= MAX_CANDIDATES || bytes + size > MAX_CANDIDATE_BYTES) {
                break;
            }
            kept.add(text);
            bytes += size;
        }
        return List.copyOf(kept);
    }

    private static int jsonBytes(String text) {
        int extra = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '"' || text.charAt(i) == '\\') {
                extra++;
            }
        }
        return text.getBytes(StandardCharsets.UTF_8).length + extra;
    }

    /** What the sink makes of a string: control characters and lone surrogates become U+FFFD. */
    static String sanitized(String text) {
        StringBuilder out = null;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            int width = Character.charCount(codePoint);
            int type = Character.getType(codePoint);
            if (type == Character.CONTROL || type == Character.SURROGATE) {
                if (out == null) {
                    out = new StringBuilder(text.length()).append(text, 0, i);
                }
                out.appendCodePoint(0xFFFD);
            } else if (out != null) {
                out.appendCodePoint(codePoint);
            }
            i += width;
        }
        return out == null ? text : out.toString();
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
