package io.shipcheck.backend.modules.build_integrity;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportFact;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.StoredFinding;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The question of the AI report of Build Integrity (docs/manifest.md, section 6): an instruction that is a constant of
 * this class, and at most 33 facts built from the stored result document and findings, never from a file. The facts are
 * in the order in which the renderer of the AI service should drop them when it has to (the last ones first):
 * {@code build}, {@code totals}, {@code omitted}, {@code group1} to {@code group10}, {@code finding1} to {@code finding20}.
 * Each value is cut at 360 characters here, so that the worst case is about 11000 characters of JSON, below the 12000
 * of the service's data block; the renderer remains the guarantee and says when it had to drop facts.
 *
 * <p>Paths, groups and the build name are file-derived text. They are fact values only, which the service cleans and
 * quotes as data between random delimiters; none is ever part of the instruction. The class is pure: the same input gives
 * the same prompt, in no locale, clock or randomness.
 */
final class ReportFacts {

    static final String INSTRUCTION_ID = "build_integrity.report/1";

    /** The text of docs/manifest.md, section 6; {@code INSTRUCTION_ID} changes whenever it does. */
    static final String INSTRUCTION = "You are helping a game developer read the result of a build integrity check."
            + " The data block holds the facts of one check: the state of the build manifest, totals by status, groups of"
            + " files and up to 20 findings, each with a severity, a code and a path."
            + " Write a short report in plain text, at most 250 words."
            + " First, one sentence on whether the build looks ready to ship."
            + " Then, for each group of problems, an estimate of the impact on players (high, medium or low) with a one-line reason."
            + " Then, for each kind of problem, a suggested fix; you may suggest a shell command, but it will only be shown,"
            + " never run."
            + " Use only the facts given. If they are not enough to judge something, say so. Do not invent file names.";

    static final int MAX_VALUE_CHARS = 360;
    static final int MAX_GROUPS = 10;
    static final int MAX_FINDINGS = 20;

    private static final String OK = "ok";

    private ReportFacts() {}

    static ReportPrompt prompt(EnrichmentInput input) {
        Map<String, Object> result = input.result();
        List<ReportFact> facts = new ArrayList<>();
        facts.add(fact("build", build(result)));
        if (!result.isEmpty()) {
            facts.add(fact("totals", totals(result)));
        }
        List<Group> groups = groups(result);
        List<StoredFinding> findings = input.findings().stream().sorted(BY_IMPORTANCE).toList();
        facts.add(fact(
                "omitted",
                "findings=" + Math.max(0, findings.size() - MAX_FINDINGS) + " groups=" + Math.max(0, groups.size() - MAX_GROUPS)));
        for (int i = 0; i < Math.min(MAX_GROUPS, groups.size()); i++) {
            facts.add(fact("group" + (i + 1), groups.get(i).text()));
        }
        for (int i = 0; i < Math.min(MAX_FINDINGS, findings.size()); i++) {
            facts.add(fact("finding" + (i + 1), finding(findings.get(i))));
        }
        return new ReportPrompt(INSTRUCTION_ID, INSTRUCTION, facts);
    }

    // ---- the facts -------------------------------------------------------------------------------

    /** {@code name=... version=... platform=... manifestState=...}; the build's labels only when a manifest was read. */
    private static String build(Map<String, Object> result) {
        StringBuilder line = new StringBuilder();
        if (result.get("manifest") instanceof Map<?, ?> manifest && manifest.get("build") instanceof Map<?, ?> build) {
            for (String key : List.of("name", "version", "platform")) {
                line.append(key).append('=').append(text(build.get(key))).append(' ');
            }
        }
        Object state = result.get("manifestState");
        return line.append("manifestState=").append(state == null ? "unknown" : text(state)).toString();
    }

    /** {@code expected=... ok=... (the eight statuses) unexpected=... brokenReferences=...} as one line. */
    private static String totals(Map<String, Object> result) {
        StringBuilder line = new StringBuilder("expected=").append(count(result.get("expected")));
        Map<?, ?> statuses = result.get("statuses") instanceof Map<?, ?> map ? map : Map.of();
        for (Summary.Status status : Summary.Status.values()) {
            line.append(' ').append(status.wire()).append('=').append(count(statuses.get(status.wire())));
        }
        if (Boolean.FALSE.equals(result.get("unexpectedChecked"))) {
            line.append(" unexpectedChecked=false");
        } else {
            line.append(" unexpected=").append(count(result.get("unexpected")));
        }
        return line.append(" brokenReferences=").append(count(result.get("brokenReferences"))).toString();
    }

    /** One group: its id, its count of files that are not {@code ok} (the sort key) and the fact's value. */
    private record Group(String id, long problems, String text) {}

    /** The groups of the document, those with the most files that are not {@code ok} first, ties by id. */
    private static List<Group> groups(Map<String, Object> result) {
        List<Group> groups = new ArrayList<>();
        if (result.get("groups") instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> group)) {
                    continue;
                }
                String id = text(group.get("id"));
                Map<?, ?> statuses = group.get("statuses") instanceof Map<?, ?> map ? map : Map.of();
                StringBuilder line = new StringBuilder("id=").append(id);
                long problems = 0;
                for (Summary.Status status : Summary.Status.values()) {
                    long n = count(statuses.get(status.wire()));
                    if (n != 0) {
                        line.append(' ').append(status.wire()).append('=').append(n);
                        problems += status.wire().equals(OK) ? 0 : n;
                    }
                }
                groups.add(new Group(id, problems, line.toString()));
            }
        }
        groups.sort(Comparator.<Group>comparingLong(Group::problems).reversed().thenComparing(Group::id));
        return groups;
    }

    /** The most severe first, then code, path (none first), line (none first) and the params as text: a total order. */
    private static final Comparator<StoredFinding> BY_IMPORTANCE = Comparator.<StoredFinding>comparingInt(
                    finding -> -finding.severity().rank())
            .thenComparing(StoredFinding::code)
            .thenComparing(StoredFinding::path, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(StoredFinding::line, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(ReportFacts::params);

    /** {@code severity=high code=... path=... name=value ...}: the params by name, a list joined by commas. */
    private static String finding(StoredFinding finding) {
        StringBuilder line = new StringBuilder("severity=")
                .append(finding.severity().wire())
                .append(" code=")
                .append(finding.code());
        if (finding.path() != null) {
            line.append(" path=").append(finding.path());
        }
        String params = params(finding);
        if (!params.isEmpty()) {
            line.append(' ').append(params);
        }
        return line.toString();
    }

    private static String params(StoredFinding finding) {
        StringBuilder line = new StringBuilder();
        for (Map.Entry<String, Object> param : new TreeMap<>(finding.params()).entrySet()) {
            Object value = param.getValue();
            if (value == null) {
                continue;
            }
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(param.getKey()).append('=');
            if (value instanceof List<?> list) {
                for (int i = 0; i < list.size(); i++) {
                    line.append(i == 0 ? "" : ",").append(text(list.get(i)));
                }
            } else {
                line.append(text(value));
            }
        }
        return line.toString();
    }

    // ---- small helpers -----------------------------------------------------------------------------

    private static ReportFact fact(String label, String value) {
        return new ReportFact(label, cut(value));
    }

    /** At most {@link #MAX_VALUE_CHARS} characters (code points), never half of a surrogate pair. */
    static String cut(String value) {
        if (value.codePointCount(0, value.length()) <= MAX_VALUE_CHARS) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, MAX_VALUE_CHARS));
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /** A count of the document: a whole number, and 0 for anything else. */
    private static long count(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }
}
