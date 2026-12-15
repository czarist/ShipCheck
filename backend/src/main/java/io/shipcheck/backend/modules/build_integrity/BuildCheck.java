package io.shipcheck.backend.modules.build_integrity;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.SkippedEntry;
import io.shipcheck.backend.modules.build_integrity.Manifest.ExpectedFile;
import io.shipcheck.backend.modules.build_integrity.Summary.Status;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Rules BI3 to BI5 and BI9 (docs/manifest.md, 4) for a manifest that was read and found valid: what each expected file is
 * (the first status of 4.2 that fits), the files that nothing explains, and the result document. Work is linear in the
 * entries and the expected files, with a check for cancellation every thousand of them.
 */
final class BuildCheck {

    private static final int CHECK_EVERY = 1000;

    private final AnalysisContext context;
    private final InputFiles files;
    private final String manifestPath;
    private final Manifest manifest;
    private final String prefix;
    private final Summary summary;

    /** The actual files: entries under the prefix, the manifest itself excluded (BI3). */
    private final Map<String, FileEntry> actual = new HashMap<>();
    /** The path of each expected file as the inventory spells it: prefix and path. */
    private final Set<String> listed = new HashSet<>();
    /** Entries that a {@code file_case_mismatch} named: they are not also unexpected. */
    private final Set<String> consumed = new HashSet<>();
    private Map<String, List<String>> byFold;
    private Map<String, String> skippedReason;
    private boolean notFound;
    private int visited;

    BuildCheck(AnalysisContext context, String manifestPath, Manifest manifest) {
        this.context = context;
        this.files = context.files();
        this.manifestPath = manifestPath;
        this.manifest = manifest;
        this.prefix = manifest.prefix();
        this.summary = Summary.ok(manifestPath, manifest);
    }

    void run() throws InterruptedException {
        for (FileEntry entry : files.entries()) {
            if (entry.path().startsWith(prefix) && !entry.path().equals(manifestPath)) {
                actual.put(entry.path(), entry);
            }
        }
        for (ExpectedFile expected : manifest.files()) {
            listed.add(prefix + expected.path());
        }
        for (ExpectedFile expected : manifest.files()) {
            tick();
            check(expected);
        }
        if (manifest.report()) {
            unexpected();
        }
        if (notFound && !files.skippedEntriesComplete()) {
            BuildIntegrityModule.truncated(context);
        }
        context.results().put(BuildIntegrityModule.SUMMARY_SCHEMA, summary.document());
    }

    private void tick() throws InterruptedException {
        if (++visited % CHECK_EVERY == 0) {
            context.cancellation().throwIfCancelled();
        }
    }

    // ---- BI4: the status of an expected file ---------------------------------------------------

    private void check(ExpectedFile expected) {
        String full = prefix + expected.path();
        FileEntry present = actual.get(full);
        if (present != null) {
            if (expected.size() != null && expected.size() != present.sizeBytes()) {
                Map<String, Object> params = group(expected);
                params.put("expectedBytes", expected.size());
                params.put("actualBytes", present.sizeBytes());
                emit(BuildIntegrityModule.FILE_SIZE_MISMATCH, severity(expected), params, full);
                summary.count(expected.group(), Status.SIZE_MISMATCH);
                return;
            }
            // a hash is compared by the next task (B8); until then the file is not called ok for what was not checked
            summary.count(expected.group(), expected.sha256() != null ? Status.UNVERIFIED : Status.OK);
            return;
        }
        String found = caseMismatch(full);
        if (found != null) {
            Map<String, Object> params = group(expected);
            params.put("foundPath", found);
            emit(BuildIntegrityModule.FILE_CASE_MISMATCH, severity(expected), params, full);
            consumed.add(found);
            summary.count(expected.group(), Status.CASE_MISMATCH);
            return;
        }
        String reason = skipped(full);
        if (reason != null) {
            Map<String, Object> params = group(expected);
            params.put("skipReason", reason);
            emit(BuildIntegrityModule.FILE_SKIPPED, severity(expected), params, full);
            summary.count(expected.group(), Status.SKIPPED);
            return;
        }
        if (expected.required()) {
            emit(BuildIntegrityModule.FILE_MISSING, severity(expected), group(expected), full);
            notFound = true;
            summary.count(expected.group(), Status.MISSING);
        } else {
            summary.count(expected.group(), Status.OPTIONAL_MISSING);
        }
    }

    private static Map<String, Object> group(ExpectedFile expected) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("fileGroup", expected.group());
        return params;
    }

    /** {@code critical} by the flag; else {@code high} for a required file and {@code medium} for an optional one. */
    private static Severity severity(ExpectedFile expected) {
        if (expected.critical()) {
            return Severity.CRITICAL;
        }
        return expected.required() ? Severity.HIGH : Severity.MEDIUM;
    }

    private void emit(String code, Severity severity, Map<String, Object> params, String path) {
        context.findings().emit(new FindingDraft(code, severity, params, path, null, null));
    }

    /**
     * Rule 4: exactly one actual file that is not listed has the same name once the letter case and the Unicode
     * normalisation form are ignored (a zip made on macOS, a file renamed by a tool).
     */
    private String caseMismatch(String full) {
        if (byFold == null) {
            byFold = new HashMap<>();
            for (String path : actual.keySet()) {
                byFold.computeIfAbsent(fold(path), key -> new ArrayList<>(1)).add(path);
            }
        }
        List<String> same = byFold.get(fold(full));
        if (same == null || same.size() != 1 || listed.contains(same.get(0))) {
            return null;
        }
        return same.get(0);
    }

    private static String fold(String path) {
        return Normalizer.normalize(path, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    /**
     * Rule 5: the ingestion skipped the file, or a folder above it. The exact entry wins, then the longest ancestor on a
     * segment boundary below the build root, then the smallest reason (two names that are one path once normalised, as
     * {@code Data\level0} and {@code Data/level0} of a zip, give the smallest of their reasons).
     */
    private String skipped(String full) {
        if (skippedReason == null) {
            skippedReason = new HashMap<>();
            for (SkippedEntry entry : files.skippedEntries()) {
                skippedReason.merge(Discovery.normalized(entry.path()), entry.reason(), (a, b) -> a.compareTo(b) <= 0 ? a : b);
            }
        }
        String exact = skippedReason.get(full);
        if (exact != null) {
            return exact;
        }
        for (int slash = full.lastIndexOf('/'); slash > prefix.length(); slash = full.lastIndexOf('/', slash - 1)) {
            String reason = skippedReason.get(full.substring(0, slash));
            if (reason != null) {
                return reason;
            }
        }
        return null;
    }

    // ---- BI5: files that nothing explains --------------------------------------------------------

    private void unexpected() throws InterruptedException {
        IgnoreTrie ignored = new IgnoreTrie(manifest.ignore());
        long count = 0;
        for (FileEntry entry : files.entries()) {
            tick();
            String path = entry.path();
            if (!actual.containsKey(path) || listed.contains(path) || consumed.contains(path)
                    || ignored.covers(path, prefix.length())) {
                continue;
            }
            count++;
            emit(BuildIntegrityModule.UNEXPECTED_FILE, Severity.LOW, Map.of(), path);
        }
        summary.unexpected(count);
    }

    /**
     * The paths of {@code ignore} as a tree of their segments: a path equals an ignored path or lies below one when the
     * walk down its segments meets the end of an ignored path. The cost of a question is the length of the path, not
     * the number of its ancestors times that length, whatever the number of ignored paths (docs/manifest.md, 9).
     */
    static final class IgnoreTrie {
        private final Map<String, IgnoreTrie> children = new HashMap<>();
        private boolean end;

        IgnoreTrie(Iterable<String> paths) {
            for (String path : paths) {
                IgnoreTrie node = this;
                for (int start = 0, stop; start <= path.length(); start = stop + 1) {
                    stop = path.indexOf('/', start);
                    if (stop < 0) {
                        stop = path.length();
                    }
                    node = node.children.computeIfAbsent(path.substring(start, stop), key -> new IgnoreTrie(List.of()));
                }
                node.end = true;
            }
        }

        /** The part of {@code path} from {@code from} on equals an ignored path or lies below one. */
        boolean covers(String path, int from) {
            if (children.isEmpty()) {
                return false;
            }
            IgnoreTrie node = this;
            for (int start = from, stop; start <= path.length(); start = stop + 1) {
                stop = path.indexOf('/', start);
                if (stop < 0) {
                    stop = path.length();
                }
                node = node.children.get(path.substring(start, stop));
                if (node == null) {
                    return false;
                }
                if (node.end) {
                    return true;
                }
            }
            return false;
        }
    }
}
