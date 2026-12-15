package io.shipcheck.backend.modules.build_integrity;

import io.shipcheck.backend.modules.build_integrity.Manifest.Build;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The result document {@code build_integrity.summary/1} (docs/manifest.md, 5.2): the true counts by status and by group,
 * which the findings (capped at 1000 per code) cannot give. Every member is always present; when the manifest was not
 * read the counts are zero and the lists empty.
 */
final class Summary {

    /** The eight statuses of an expected file (docs/manifest.md, 4.2). */
    enum Status {
        OK("ok"),
        MISSING("missing"),
        OPTIONAL_MISSING("optional_missing"),
        SIZE_MISMATCH("size_mismatch"),
        HASH_MISMATCH("hash_mismatch"),
        CASE_MISMATCH("case_mismatch"),
        SKIPPED("skipped"),
        UNVERIFIED("unverified");

        private final String wire;

        Status(String wire) {
            this.wire = wire;
        }

        String wire() {
            return wire;
        }
    }

    private final String state;
    private final String manifestPath;
    private final boolean manifestRead;
    private final Build build;
    private final EnumMap<Status, Long> statuses = zero();
    private final TreeMap<String, EnumMap<Status, Long>> groups = new TreeMap<>(Discovery::compare);
    private long expected;
    private boolean unexpectedChecked;
    private long unexpected;
    private long brokenReferences;
    private long hashedBytes;

    private Summary(String state, String manifestPath, boolean manifestRead, Build build) {
        this.state = state;
        this.manifestPath = manifestPath;
        this.manifestRead = manifestRead;
        this.build = build;
    }

    /** No manifest was found, or there were two or more: {@code missing} or {@code ambiguous}. */
    static Summary withoutManifest(String state) {
        return new Summary(state, null, false, null);
    }

    /** A manifest was found and is not valid, or could not be read. */
    static Summary invalid(String manifestPath) {
        return new Summary("invalid", manifestPath, false, null);
    }

    /** A manifest that was read and is valid; every group of it is listed, with zeros until files are counted. */
    static Summary ok(String manifestPath, Manifest manifest) {
        Summary summary = new Summary("ok", manifestPath, true, manifest.build());
        summary.unexpectedChecked = manifest.report();
        manifest.groups().forEach(group -> summary.groups.put(group, zero()));
        return summary;
    }

    private static EnumMap<Status, Long> zero() {
        EnumMap<Status, Long> counts = new EnumMap<>(Status.class);
        for (Status status : Status.values()) {
            counts.put(status, 0L);
        }
        return counts;
    }

    void count(String group, Status status) {
        expected++;
        statuses.merge(status, 1L, Long::sum);
        groups.computeIfAbsent(group, id -> zero()).merge(status, 1L, Long::sum);
    }

    /** A file that was counted {@code from} is {@code to} after all (hashing decides what was {@code unverified}). */
    void recount(String group, Status from, Status to) {
        statuses.merge(from, -1L, Long::sum);
        statuses.merge(to, 1L, Long::sum);
        EnumMap<Status, Long> counts = groups.get(group);
        counts.merge(from, -1L, Long::sum);
        counts.merge(to, 1L, Long::sum);
    }

    void unexpected(long count) {
        unexpected = count;
    }

    /** The true count of {@code broken_reference}. */
    void brokenReferences(long count) {
        brokenReferences = count;
    }

    /** The bytes that BI6 read and hashed. */
    void hashedBytes(long bytes) {
        hashedBytes = bytes;
    }

    Map<String, Object> document() {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("manifestState", state);
        document.put("manifest", manifest());
        document.put("expected", expected);
        document.put("statuses", counts(statuses));
        document.put("unexpectedChecked", unexpectedChecked);
        document.put("unexpected", unexpected);
        document.put("brokenReferences", brokenReferences);
        document.put("hashedBytes", hashedBytes);
        List<Object> list = new ArrayList<>();
        groups.forEach((id, counts) -> {
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("id", id);
            group.put("expected", counts.values().stream().mapToLong(Long::longValue).sum());
            group.put("statuses", counts(counts));
            list.add(group);
        });
        document.put("groups", list);
        return document;
    }

    private Map<String, Object> manifest() {
        if (manifestPath == null) {
            return null;
        }
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("path", manifestPath);
        manifest.put("formatVersion", manifestRead ? (Object) 1L : null);
        if (manifestRead) {
            Map<String, Object> labels = new LinkedHashMap<>();
            labels.put("name", build.name());
            labels.put("version", build.version());
            labels.put("platform", build.platform());
            manifest.put("build", labels);
        } else {
            manifest.put("build", null);
        }
        return manifest;
    }

    private static Map<String, Object> counts(EnumMap<Status, Long> counts) {
        Map<String, Object> wire = new LinkedHashMap<>();
        counts.forEach((status, count) -> wire.put(status.wire(), count));
        return wire;
    }
}
