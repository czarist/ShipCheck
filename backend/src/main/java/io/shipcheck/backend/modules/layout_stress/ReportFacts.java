package io.shipcheck.backend.modules.layout_stress;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportFact;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.StoredFinding;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The question of the AI summary of Layout Stress (docs/layout-stress.md, section 6): an instruction that is a constant of
 * this class, and at most 30 facts built from the stored result document and findings, never from a file, in the order in
 * which the renderer of the AI service drops them when it has to (the last ones first): {@code input}, {@code files},
 * {@code thresholds}, {@code omitted}, {@code item1} to {@code item10}, {@code finding1} to {@code finding16}. Each value is
 * cut at 360 characters here, so the worst case is about 10400 characters of JSON, below the 12000 of the data block; the
 * renderer remains the guarantee and says when it had to drop facts.
 *
 * <p>No field of a fact is ever cut but the last one of {@code input} (the labels) and each path in {@code files}: every
 * other value is bounded by the format (an id is at most 64 characters, a number has a fixed range), and the one long
 * and file-derived string, the path, is only in the {@code files} fact, so a long path can never push a param out of a
 * fact. Paths, labels and ids are file-derived text: fact values only, never part of the instruction. No coordinate, size
 * or pixel value is ever proposed: the facts hold only what the module measured. The class is pure: the same input gives the
 * same prompt, in no locale, clock or randomness.
 */
final class ReportFacts {

    static final String INSTRUCTION_ID = "layout_stress.report/1";

    /** The text of docs/layout-stress.md, section 6; {@code INSTRUCTION_ID} changes whenever it does. */
    static final String INSTRUCTION = "You are helping a game developer read the result of a layout check of user interface"
            + " boxes at several screen resolutions and aspect ratios. The data block holds the facts of one check of exported"
            + " layout data: the minimum target size, the exported files, for each element that has a finding the screen and"
            + " resolution (`layout`, as screen at width x height in pixels), the element id and kind, whether the player can"
            + " interact with it, its box (x, y, width, height in pixels), and the problems found (offscreen, outsideViewport,"
            + " outsideSafeArea, clipped, overlap, covered, tooSmall, textOverflow), the counts of the check, and up to 16"
            + " findings, each with a severity, a code and its numbers (a permille is a part of a thousand: 777 means 77.7"
            + " percent). Offscreen means the element is wholly outside the screen, clipped means a parent container hides it,"
            + " covered means another interactive element lies over it, tooSmall means the target is smaller than the"
            + " minimum, and textOverflow means the game itself reported that the text did not fit. Write a short report in"
            + " plain text, at most 250 words. First, one sentence on whether the interface holds at the resolutions given."
            + " Then describe the pattern the facts show (which resolutions, which screens, which kind of element) and why it"
            + " matters to players, and say what kind of change would help (anchoring to the nearest screen edge, letting a"
            + " container scale or grow, giving a minimum size, a scrolling list, a larger target). Mark any guess about the"
            + " cause as a hypothesis to check in the game, not as a fact. You must not propose specific coordinates, sizes or"
            + " pixel values, decide which elements are decoration or interactive, suggest changing what the game declared, or"
            + " give a command or code. Use only the facts given. If they are not enough to judge something, say so. Do not"
            + " invent element or screen names.";

    static final int MAX_VALUE_CHARS = 360;
    static final int MAX_ITEMS = 10;
    static final int MAX_FINDINGS = 16;
    /** The labels of the first export, cut so that the two of them always fit before the end of the value. */
    static final int MAX_LABEL_CHARS = 60;
    /** A path in the {@code files} fact. */
    static final int MAX_PATH_CHARS = 80;

    /** The names of the bits of {@code issueBits}, in the order of the bit table (5.2). */
    private static final List<String> ISSUES = Summary.RULES;

    private ReportFacts() {}

    static ReportPrompt prompt(EnrichmentInput input) {
        Map<String, Object> result = input.result();
        List<Map<?, ?>> exports = maps(result.get("exports"));
        List<ReportFact> facts = new ArrayList<>();
        facts.add(fact("input", inputLine(result, exports)));
        if (!exports.isEmpty()) {
            facts.add(fact("files", filesLine(exports)));
        }
        if (result.get("thresholds") instanceof Map<?, ?> thresholds) {
            facts.add(fact("thresholds", thresholdsLine(thresholds)));
        }
        List<StoredFinding> findings = input.findings().stream().sorted(BY_IMPORTANCE).toList();
        List<Described> items = items(exports, findings);
        facts.add(fact(
                "omitted",
                "findings=" + Math.max(0, findings.size() - MAX_FINDINGS) + " items=" + Math.max(0, items.size() - MAX_ITEMS)));
        for (int i = 0; i < Math.min(MAX_ITEMS, items.size()); i++) {
            facts.add(fact("item" + (i + 1), items.get(i).text()));
        }
        List<String> paths = paths(exports);
        for (int i = 0; i < Math.min(MAX_FINDINGS, findings.size()); i++) {
            facts.add(fact("finding" + (i + 1), finding(findings.get(i), paths)));
        }
        return new ReportPrompt(INSTRUCTION_ID, INSTRUCTION, facts);
    }

    // ---- the facts -------------------------------------------------------------------------------

    /**
     * {@code exports=<analyzed>/<total> invalid=N empty=N layouts=N elements=N judged=N interactive=N failing=N level=AA
     * minTargetPx=24 engine=... build=...}: the labels of the first export that has one are last (each cut), so they are what
     * a cut removes.
     */
    private static String inputLine(Map<String, Object> result, List<Map<?, ?>> exports) {
        long invalid = 0;
        long empty = 0;
        long layouts = 0;
        long elements = 0;
        long judged = 0;
        long interactive = 0;
        long failing = 0;
        Map<?, ?> labels = null;
        for (Map<?, ?> export : exports) {
            String state = text(export.get("state"));
            invalid += state.equals("invalid") ? 1 : 0;
            empty += state.equals("empty") ? 1 : 0;
            layouts += count(export.get("layoutsTotal"));
            elements += count(export.get("elementsTotal"));
            judged += count(export.get("judgedElements"));
            interactive += count(export.get("interactiveElements"));
            failing += count(export.get("failingElements"));
            if (labels == null
                    && export.get("export") instanceof Map<?, ?> found
                    && (found.get("engine") != null || found.get("build") != null)) {
                labels = found;
            }
        }
        Map<?, ?> thresholds = result.get("thresholds") instanceof Map<?, ?> found ? found : Map.of();
        StringBuilder line = new StringBuilder("exports=")
                .append(count(result.get("exportsAnalyzed")))
                .append('/')
                .append(count(result.get("exportsTotal")))
                .append(" invalid=")
                .append(invalid)
                .append(" empty=")
                .append(empty)
                .append(" layouts=")
                .append(layouts)
                .append(" elements=")
                .append(elements)
                .append(" judged=")
                .append(judged)
                .append(" interactive=")
                .append(interactive)
                .append(" failing=")
                .append(failing)
                .append(" level=")
                .append(text(thresholds.get("level")))
                .append(" minTargetPx=")
                .append(text(thresholds.get("minTargetPx")));
        if (labels != null) {
            for (String name : List.of("engine", "build")) {
                if (labels.get(name) != null) {
                    line.append(' ').append(name).append('=').append(limit(text(labels.get(name)), MAX_LABEL_CHARS));
                }
            }
        }
        return line.toString();
    }

    /** {@code 1=<path>|2=<path>}: the analyzed exports in the order of the result, each path cut at 80 code points. */
    private static String filesLine(List<Map<?, ?>> exports) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < exports.size(); i++) {
            line.append(i == 0 ? "" : "|").append(i + 1).append('=').append(limit(text(exports.get(i).get("path")), MAX_PATH_CHARS));
        }
        return line.toString();
    }

    /** {@code minTargetPx=24 overlapMinPercent=10}: the two constants in force. */
    private static String thresholdsLine(Map<?, ?> thresholds) {
        StringBuilder line = new StringBuilder();
        for (String name : List.of("minTargetPx", "overlapMinPercent")) {
            if (thresholds.get(name) == null) {
                continue;
            }
            line.append(line.length() == 0 ? "" : " ").append(name).append('=').append(text(thresholds.get(name)));
        }
        return line.toString();
    }

    /** A described element of the document: whether a high finding names it (it goes first) and the fact's value. */
    private record Described(boolean high, int order, String text) {}

    /**
     * The described elements, across exports: those named by a {@code high} finding first, then the order of the document
     * (exports, the layouts as the result lists them, the items). Every described element has a finding.
     */
    private static List<Described> items(List<Map<?, ?>> exports, List<StoredFinding> findings) {
        Set<String> high = new HashSet<>();
        for (StoredFinding finding : findings) {
            if (finding.severity() != Severity.HIGH || finding.path() == null) {
                continue;
            }
            for (String name : List.of("elementId", "otherElementId", "coveringElementId")) {
                if (finding.params().get(name) != null) {
                    high.add(key(
                            finding.path(),
                            text(finding.params().get("screenId")),
                            text(finding.params().get("viewportWidthPx")),
                            text(finding.params().get("viewportHeightPx")),
                            text(finding.params().get(name))));
                }
            }
        }
        List<Described> items = new ArrayList<>();
        int order = 0;
        for (int e = 0; e < exports.size(); e++) {
            Map<?, ?> export = exports.get(e);
            String path = text(export.get("path"));
            for (Map<?, ?> layout : maps(export.get("layouts"))) {
                String screen = text(layout.get("screenId"));
                String width = text(layout.get("width"));
                String height = text(layout.get("height"));
                for (Map<?, ?> item : maps(layout.get("items"))) {
                    boolean named = high.contains(key(path, screen, width, height, text(item.get("id"))));
                    items.add(new Described(named, order++, itemLine(e + 1, screen + "@" + width + "x" + height, item)));
                }
            }
        }
        items.sort(Comparator.comparing((Described described) -> !described.high()).thenComparingInt(Described::order));
        return items;
    }

    private static String key(String path, String screen, String width, String height, String id) {
        return path + '\u0000' + screen + '\u0000' + width + '\u0000' + height + '\u0000' + id;
    }

    /** {@code export=N layout=screen@WxH id=... kind=... interactive=yes|no box=x,y,w,h issues=offscreen+clipped}. */
    private static String itemLine(int export, String layout, Map<?, ?> item) {
        long bits = count(item.get("issueBits"));
        StringBuilder issues = new StringBuilder();
        for (int bit = 0; bit < ISSUES.size(); bit++) {
            if ((bits & (1L << bit)) != 0) {
                issues.append(issues.length() == 0 ? "" : "+").append(ISSUES.get(bit));
            }
        }
        return "export=" + export
                + " layout=" + layout
                + " id=" + text(item.get("id"))
                + " kind=" + text(item.get("kind"))
                + " interactive=" + (Boolean.TRUE.equals(item.get("interactive")) ? "yes" : "no")
                + " box=" + text(item.get("x")) + "," + text(item.get("y")) + "," + text(item.get("w")) + "," + text(item.get("h"))
                + " issues=" + (issues.length() == 0 ? "-" : issues);
    }

    /**
     * The most severe first, then the code in the order of 4.9 (offscreen, outside viewport, clipped, safe area, covered,
     * overlap, too small, text overflow, and {@code findings_truncated} after them), then the code text for the codes that 4.9 does not list, path (none first) and line (none
     * first). True document order (layout index, element position) is not stored with a finding, so inside one export the
     * rest is recovered from the params: screen, element and other element, each compared in natural order (digit runs by
     * value, so {@code b2} comes before {@code b10}), and last the params as text: a total order, not a promise of the
     * order of the file.
     */
    private static final Comparator<StoredFinding> BY_IMPORTANCE = Comparator.<StoredFinding>comparingInt(
                    finding -> -finding.severity().rank())
            .thenComparingInt(finding -> codeRank(finding.code()))
            .thenComparing(StoredFinding::code)
            .thenComparing(StoredFinding::path, Comparator.nullsFirst(Discovery::compare))
            .thenComparing(StoredFinding::line, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(finding -> param(finding, "screenId"), ReportFacts::natural)
            .thenComparing(finding -> param(finding, "elementId"), ReportFacts::natural)
            .thenComparing(finding -> param(finding, "otherElementId", "coveringElementId"), ReportFacts::natural)
            .thenComparing(ReportFacts::params);

    private static final List<String> CODE_ORDER = List.of(
            Rules.OFFSCREEN,
            Rules.OUTSIDE_VIEWPORT,
            Rules.CLIPPED,
            Rules.OUTSIDE_SAFE_AREA,
            Rules.COVERED,
            Rules.OVERLAP,
            Rules.TARGET_TOO_SMALL,
            Rules.TEXT_OVERFLOW,
            Rules.TRUNCATED);

    private static int codeRank(String code) {
        int rank = CODE_ORDER.indexOf(code);
        return rank < 0 ? CODE_ORDER.size() : rank;
    }

    private static String param(StoredFinding finding, String... names) {
        for (String name : names) {
            Object value = finding.params().get(name);
            if (value != null) {
                return String.valueOf(value);
            }
        }
        return "";
    }

    /** Natural order: runs of ASCII digits compare by numeric value (then by length), everything else by code point. */
    static int natural(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char x = a.charAt(i);
            char y = b.charAt(j);
            if (isDigit(x) && isDigit(y)) {
                int si = i;
                int sj = j;
                while (i < a.length() && isDigit(a.charAt(i))) {
                    i++;
                }
                while (j < b.length() && isDigit(b.charAt(j))) {
                    j++;
                }
                String da = a.substring(si, i).replaceFirst("^0+(?=.)", "");
                String db = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
                int byLength = Integer.compare(da.length(), db.length());
                int byValue = byLength != 0 ? byLength : da.compareTo(db);
                if (byValue != 0) {
                    return byValue;
                }
            } else {
                if (x != y) {
                    return Character.compare(x, y);
                }
                i++;
                j++;
            }
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static List<String> paths(List<Map<?, ?>> exports) {
        List<String> paths = new ArrayList<>();
        for (Map<?, ?> export : exports) {
            paths.add(text(export.get("path")));
        }
        return paths;
    }

    /** {@code severity=high code=... export=N name=value ...}: the number of the export in {@code files}, then the params in the alphabetical order of their names. */
    private static String finding(StoredFinding finding, List<String> paths) {
        StringBuilder line = new StringBuilder("severity=")
                .append(finding.severity().wire())
                .append(" code=")
                .append(finding.code());
        int export = finding.path() == null ? -1 : paths.indexOf(finding.path());
        if (export >= 0) {
            line.append(" export=").append(export + 1);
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
            if (param.getValue() == null) {
                continue;
            }
            line.append(line.length() == 0 ? "" : " ").append(param.getKey()).append('=').append(text(param.getValue()));
        }
        return line.toString();
    }

    // ---- small helpers -----------------------------------------------------------------------------

    private static ReportFact fact(String label, String value) {
        return new ReportFact(label, cut(value));
    }

    /** At most {@link #MAX_VALUE_CHARS} characters (code points), never half of a surrogate pair. */
    static String cut(String value) {
        return limit(value, MAX_VALUE_CHARS);
    }

    private static String limit(String value, int codePoints) {
        if (value.codePointCount(0, value.length()) <= codePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, codePoints));
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /** A count of the document: a whole number, and 0 for anything else. */
    private static long count(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    private static List<Map<?, ?>> maps(Object value) {
        List<Map<?, ?>> maps = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    maps.add(map);
                }
            }
        }
        return maps;
    }
}
