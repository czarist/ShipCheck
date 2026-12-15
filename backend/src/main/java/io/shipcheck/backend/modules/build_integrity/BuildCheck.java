package io.shipcheck.backend.modules.build_integrity;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.SkippedEntry;
import io.shipcheck.backend.modules.build_integrity.Manifest.ExpectedFile;
import io.shipcheck.backend.modules.build_integrity.Summary.Status;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HexFormat;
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
    /** The expected files by their inventory path (prefix and path). */
    private final Map<String, ExpectedFile> byPath = new HashMap<>();
    /** The present files that declare a hash and whose size is right: BI6 reads these. */
    private final List<HashJob> jobs = new ArrayList<>();
    private final long started;
    private long lastReading;
    private final long maxHashedBytes;
    private final long hashTimeLimitMillis;
    private Map<String, List<String>> byFold;
    private Map<String, String> skippedReason;
    private boolean notFound;
    private int visited;
    private long hashed;
    private long broken;

    private record HashJob(ExpectedFile expected, FileEntry entry, String full) {}

    /**
     * @param started the clock of the context, in milliseconds, when the module started
     * @param maxHashedBytes {@code shipcheck.build-integrity.max-hashed-bytes}
     * @param hashTimeLimitMillis {@code shipcheck.build-integrity.hash-time-limit}
     */
    BuildCheck(
            AnalysisContext context,
            String manifestPath,
            Manifest manifest,
            long started,
            long maxHashedBytes,
            long hashTimeLimitMillis) {
        this.context = context;
        this.files = context.files();
        this.manifestPath = manifestPath;
        this.manifest = manifest;
        this.prefix = manifest.prefix();
        this.summary = Summary.ok(manifestPath, manifest);
        this.started = started;
        this.lastReading = started;
        this.maxHashedBytes = maxHashedBytes;
        this.hashTimeLimitMillis = hashTimeLimitMillis;
    }

    void run() throws InterruptedException {
        for (FileEntry entry : files.entries()) {
            if (entry.path().startsWith(prefix) && !entry.path().equals(manifestPath)) {
                actual.put(entry.path(), entry);
            }
        }
        for (ExpectedFile expected : manifest.files()) {
            listed.add(prefix + expected.path());
            byPath.put(prefix + expected.path(), expected);
        }
        for (ExpectedFile expected : manifest.files()) {
            tick();
            check(expected);
        }
        // the cheap findings first: when the module's own time budget ends during the hashing, the findings that were
        // emitted stay (the result document does not: it is put at the end, docs/manifest.md 4.4)
        references();
        if (manifest.report()) {
            unexpected();
        }
        if (notFound && !files.skippedEntriesComplete()) {
            BuildIntegrityModule.truncated(context);
        }
        hash();
        summary.hashedBytes(hashed);
        summary.brokenReferences(broken);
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
            if (expected.sha256() == null) {
                summary.count(expected.group(), Status.OK);
            } else {
                // unverified until BI6 has compared the hash, and still when it could not or did not (4.4)
                summary.count(expected.group(), Status.UNVERIFIED);
                jobs.add(new HashJob(expected, present, full));
            }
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

    // ---- BI6: the hash of the files that declare one -----------------------------------------------

    private static final int BLOCK = 64 * 1024;
    private static final int CHECK_EVERY_BYTES = 1024 * 1024;

    /**
     * Reads each file of {@link #jobs} once, in blocks of 64 KiB, critical files first and then the others, each group in
     * the ordinal order of the path, and compares the SHA-256 with the declared one. A limit (bytes of the budget or
     * time since the start of the module) is looked at before each file: the file that would go past it and every
     * later one are not read, stay {@code unverified} and are counted in one {@code hashing_limited}.
     */
    private void hash() throws InterruptedException {
        if (jobs.isEmpty()) {
            return;
        }
        jobs.sort((a, b) -> {
            int byCritical = Boolean.compare(b.expected().critical(), a.expected().critical());
            return byCritical != 0 ? byCritical : Discovery.compare(a.full(), b.full());
        });
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        byte[] block = new byte[BLOCK];
        for (int i = 0; i < jobs.size(); i++) {
            context.cancellation().throwIfCancelled();
            HashJob job = jobs.get(i);
            String limitedBy = null;
            if (timeIsUp()) {
                limitedBy = "time";
            } else if (job.entry().sizeBytes() > maxHashedBytes - hashed) {
                limitedBy = "bytes";
            }
            if (limitedBy != null) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("limitedBy", limitedBy);
                params.put("maxHashedBytes", maxHashedBytes);
                params.put("notChecked", (long) (jobs.size() - i));
                context.findings().emit(FindingDraft.about(BuildIntegrityModule.HASHING_LIMITED, Severity.MEDIUM, params));
                return;
            }
            hashOne(job, digest, block);
        }
    }

    /**
     * The time bound (docs/manifest.md 4.4): the time since the start of the module has reached the limit. The clock is
     * the wall clock of the application, which can be set back; a reading that is earlier than the one before it (or
     * than the start) is taken as the limit reached, so that a clock that steps back can only stop the hashing sooner,
     * never keep it going.
     */
    private boolean timeIsUp() {
        long now = context.clock().millis();
        boolean steppedBack = now < lastReading;
        lastReading = now;
        return steppedBack || now - started >= hashTimeLimitMillis;
    }

    private void hashOne(HashJob job, MessageDigest digest, byte[] block) throws InterruptedException {
        ExpectedFile expected = job.expected();
        long size = job.entry().sizeBytes();
        long read = 0;
        long sinceCheck = 0;
        boolean failed = false;
        digest.reset();
        try (InputStream in = files.open(job.entry())) {
            // one byte more than the inventory says, to notice a file that grew since the walk
            while (read <= size) {
                int n = in.read(block, 0, (int) Math.min(BLOCK, size + 1 - read));
                if (n < 0) {
                    break;
                }
                digest.update(block, 0, n);
                read += n;
                sinceCheck += n;
                if (sinceCheck >= CHECK_EVERY_BYTES) {
                    sinceCheck = 0;
                    context.cancellation().throwIfCancelled();
                }
            }
        } catch (IOException | RuntimeException e) {
            // an I/O failure or anything the reader throws (an invalid path of the platform, say): no message is used
            failed = true;
        }
        hashed += Math.min(read, size);
        if (failed || read != size) {
            // gone, unreadable, grown (the reader says so, or more than the size comes) or shrunk since the walk:
            // nothing is said about its content
            emit(BuildIntegrityModule.HASH_NOT_CHECKED, Severity.MEDIUM, group(expected), job.full());
            return;
        }
        String actualHash = HexFormat.of().formatHex(digest.digest());
        if (actualHash.equals(expected.sha256())) {
            summary.recount(expected.group(), Status.UNVERIFIED, Status.OK);
            return;
        }
        Map<String, Object> params = group(expected);
        params.put("expectedSha256", expected.sha256());
        params.put("actualSha256", actualHash);
        emit(BuildIntegrityModule.FILE_HASH_MISMATCH, severity(expected), params, job.full());
        summary.recount(expected.group(), Status.UNVERIFIED, Status.HASH_MISMATCH);
    }

    // ---- BI7: references of the files that are present -----------------------------------------------

    /**
     * Each reference of a file that is in the inventory must be in it too (the manifest itself counts). A file that is
     * absent does not cascade. The severity comes from the target, as 4.2 says: {@code medium} when it is listed as
     * optional, else {@code high}, which a critical referrer raises to {@code critical}.
     */
    private void references() throws InterruptedException {
        for (ExpectedFile referrer : manifest.files()) {
            if (referrer.references().isEmpty() || !actual.containsKey(prefix + referrer.path())) {
                continue;
            }
            String from = prefix + referrer.path();
            for (String target : referrer.references()) {
                tick();
                String full = prefix + target;
                // a target that the ingestion skipped (or whose folder it skipped) exists: the finding about the target
                // says what is unverified, and a reference to it is not broken (docs/manifest.md 4.5, 0.1.3)
                if (actual.containsKey(full) || full.equals(manifestPath) || skipped(full) != null) {
                    continue;
                }
                ExpectedFile listedTarget = byPath.get(full);
                Severity severity = listedTarget != null && !listedTarget.required()
                        ? Severity.MEDIUM
                        : referrer.critical() ? Severity.CRITICAL : Severity.HIGH;
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("referenceTarget", full);
                emit(BuildIntegrityModule.BROKEN_REFERENCE, severity, params, from);
                broken++;
                notFound = true;
            }
        }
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
