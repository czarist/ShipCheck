package io.shipcheck.backend.modules.session_stability;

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
 * The question of the AI summary of Session Stability (docs/session-stability.md, section 6): an instruction that is a
 * constant of this class, and at most 29 facts built from the stored result document and findings, never from a file, in the
 * order in which the renderer of the AI service drops them when it has to (the last ones first): {@code input},
 * {@code thresholds}, {@code omitted}, {@code resource1} to {@code resource10}, {@code finding1} to {@code finding16}. Each
 * value is cut at 360 characters here, so the worst case is 10440 characters of values, below the 12000 of the data block; the
 * renderer remains the guarantee and says when it had to drop facts.
 *
 * <p>No field of a fact is ever cut but the last one: every other value is bounded by the format (an id is at most 40
 * characters, a number has a fixed range), and the one long file-derived string, the path, is the last field of a resource
 * and of a finding, so a long path can never push a param out of its fact. In {@code input} the labels of the session are
 * last, each cut at 60 code points. Paths, labels and ids are file-derived text: fact values only, never part of the
 * instruction. No rate, level, time or projection is ever proposed: the facts hold only what the module measured. The class
 * is pure: the same input gives the same prompt, in no locale, clock or randomness.
 */
final class ReportFacts {

    static final String INSTRUCTION_ID = "session_stability.report/1";

    /** The text of docs/session-stability.md, section 6; {@code INSTRUCTION_ID} changes whenever it does. */
    static final String INSTRUCTION = "You are helping a game developer read the result of a stability check of a long play"
            + " session. The data block holds the facts of one check of resource series that the game exported (memory, GPU"
            + " memory, handles, threads, objects): for each resource, its kind, its trend (growing, step, recovered, plateau,"
            + " stable or not judged), its growth rate per minute after the warm-up and the limit in force (bytes per minute for"
            + " memory, units per minute for counts), the size and time of a step if there was one, and six points of its shape"
            + " over the analysed window; the counts of the check; and up to 16 findings, each with a severity, a code and a"
            + " path. A finding of suspected leak means the resource kept growing over the analysed window above the limit; a"
            + " step means it rose once and stayed; a plateau means it grew and then stopped; a gap means that samples were"
            + " missing. Write a short report in plain text, at most 250 words. First, one sentence on whether the session"
            + " shows resources that keep growing. Then, for each resource with a finding, describe in a line what the facts"
            + " show and why it matters in a long session, and say what kind of cause is worth checking (objects or listeners"
            + " that are never released, caches without a limit, handles opened and not closed, threads started and not ended,"
            + " a scene that is not unloaded). Mark every cause as a hypothesis to check in the game, not as a fact, and say"
            + " that growth over a window is evidence and not proof of a leak. You must not change what the facts say, make up"
            + " a rate or a time, estimate when the game would run out of memory, or give a command or code. Use only the facts"
            + " given. If they are not enough to judge something, say so. Do not invent resource names.";

    static final int MAX_VALUE_CHARS = 360;
    static final int MAX_RESOURCES = 10;
    static final int MAX_FINDINGS = 16;
    /** The labels of the first file, cut so that the two of them always fit before the end of the value. */
    static final int MAX_LABEL_CHARS = 60;

    /** The slots of the series that the {@code shape} of a resource shows (6.1, the fact table). */
    private static final int[] SHAPE_SLOTS = {0, 6, 12, 18, 24, 31};

    /** The order of the trends among the resource facts (6): the first four classes have their own order inside. */
    private static final List<String> TREND_ORDER = List.of("growing", "step", "recovered", "plateau", "not_judged", "stable");

    private ReportFacts() {}

    static ReportPrompt prompt(EnrichmentInput input) {
        Map<String, Object> result = input.result();
        List<Map<?, ?>> logs = maps(result.get("logs"));
        List<ReportFact> facts = new ArrayList<>();
        facts.add(fact("input", inputLine(logs, result)));
        if (result.get("thresholds") instanceof Map<?, ?> thresholds) {
            facts.add(fact("thresholds", thresholdsLine(thresholds)));
        }
        List<StoredFinding> findings = input.findings().stream().sorted(BY_IMPORTANCE).toList();
        List<Described> resources = resources(logs);
        facts.add(fact(
                "omitted",
                "findings=" + Math.max(0, findings.size() - MAX_FINDINGS) + " resources=" + Math.max(0, resources.size() - MAX_RESOURCES)));
        for (int i = 0; i < Math.min(MAX_RESOURCES, resources.size()); i++) {
            facts.add(fact("resource" + (i + 1), resources.get(i).text()));
        }
        for (int i = 0; i < Math.min(MAX_FINDINGS, findings.size()); i++) {
            facts.add(fact("finding" + (i + 1), finding(findings.get(i))));
        }
        return new ReportPrompt(INSTRUCTION_ID, INSTRUCTION, facts);
    }

    // ---- the facts -------------------------------------------------------------------------------

    /**
     * {@code logs=<analyzed>/<total> invalid=N empty=N resources=N judged=N growing=N step=N recovered=N plateau=N stable=N
     * not_judged=N samples=N durationMs=N engine=... build=...}: the resource counts are those of the described resources
     * (the trend of a resource that the document does not describe is not known), the labels of the first file that has one
     * are last (each cut), so they are what a cut removes.
     */
    private static String inputLine(List<Map<?, ?>> logs, Map<String, Object> result) {
        long invalid = 0;
        long empty = 0;
        long declared = 0;
        long samples = 0;
        long duration = 0;
        Map<String, Long> trends = new TreeMap<>();
        Map<?, ?> labels = null;
        for (Map<?, ?> log : logs) {
            String state = text(log.get("state"));
            invalid += state.equals("invalid") ? 1 : 0;
            empty += state.equals("empty") ? 1 : 0;
            declared += count(log.get("declaredResources"));
            samples += count(log.get("samples"));
            duration = Math.max(duration, count(log.get("durationMs")));
            for (Map<?, ?> resource : maps(log.get("resources"))) {
                trends.merge(text(resource.get("trend")), 1L, Long::sum);
            }
            if (labels == null
                    && log.get("session") instanceof Map<?, ?> found
                    && (found.get("engine") != null || found.get("build") != null)) {
                labels = found;
            }
        }
        long notJudged = trends.getOrDefault("not_judged", 0L);
        long described = trends.values().stream().mapToLong(Long::longValue).sum();
        StringBuilder line = new StringBuilder("logs=")
                .append(count(result.get("logsAnalyzed")))
                .append('/')
                .append(count(result.get("logsTotal")))
                .append(" invalid=")
                .append(invalid)
                .append(" empty=")
                .append(empty)
                .append(" resources=")
                .append(declared)
                .append(" judged=")
                .append(described - notJudged);
        for (String trend : List.of("growing", "step", "recovered", "plateau", "stable", "not_judged")) {
            line.append(' ').append(trend).append('=').append(trends.getOrDefault(trend, 0L));
        }
        line.append(" samples=").append(samples).append(" durationMs=").append(duration);
        if (labels != null) {
            for (String name : List.of("engine", "build")) {
                if (labels.get(name) != null) {
                    line.append(' ').append(name).append('=').append(limit(text(labels.get(name)), MAX_LABEL_CHARS));
                }
            }
        }
        return line.toString();
    }

    /** {@code maxGrowthBytesPerMinute=5242880 maxGrowthItemsPerMinute=10}: the two limits in force. */
    private static String thresholdsLine(Map<?, ?> thresholds) {
        StringBuilder line = new StringBuilder();
        for (String name : List.of("maxGrowthBytesPerMinute", "maxGrowthItemsPerMinute")) {
            if (thresholds.get(name) == null) {
                continue;
            }
            line.append(line.length() == 0 ? "" : " ").append(name).append('=').append(text(thresholds.get(name)));
        }
        return line.toString();
    }

    /** A described resource of the document: its place in the order of the trend and the fact's value. */
    private record Described(int trendRank, long measure, int order, String text) {}

    /**
     * The described resources across files, in the order of the trend: {@code growing} by rate (largest first), then
     * {@code step} by size (largest first), then {@code recovered}, {@code plateau}, {@code not_judged} and {@code stable};
     * on a tie the order of the document (the logs, then the resources as the result lists them).
     */
    private static List<Described> resources(List<Map<?, ?>> logs) {
        List<Described> described = new ArrayList<>();
        int order = 0;
        for (Map<?, ?> log : logs) {
            String path = text(log.get("path"));
            for (Map<?, ?> resource : maps(log.get("resources"))) {
                String trend = text(resource.get("trend"));
                int rank = TREND_ORDER.indexOf(trend);
                rank = rank < 0 ? TREND_ORDER.size() : rank;
                long measure = trend.equals("growing")
                        ? count(resource.get("ratePerMinute"))
                        : trend.equals("step") ? count(resource.get("stepSize")) : 0;
                described.add(new Described(rank, measure, order++, resourceLine(resource, path)));
            }
        }
        described.sort(Comparator.comparingInt(Described::trendRank)
                .thenComparing(Comparator.comparingLong(Described::measure).reversed())
                .thenComparingInt(Described::order));
        return described;
    }

    /** {@code res=... kind=... trend=... rate=... limit=... step=size@ms|- shape=a,b,c,d,e,f file=<path>}. */
    private static String resourceLine(Map<?, ?> resource, String path) {
        return "res=" + text(resource.get("id"))
                + " kind=" + text(resource.get("kind"))
                + " trend=" + text(resource.get("trend"))
                + " rate=" + orDash(resource.get("ratePerMinute"))
                + " limit=" + orDash(resource.get("maxGrowthPerMinute"))
                + " step=" + (resource.get("stepSize") == null ? "-" : text(resource.get("stepSize")) + "@" + text(resource.get("stepMs")))
                + " shape=" + shape(resource.get("series"))
                + " file=" + path;
    }

    /** The series at the slots 0, 6, 12, 18, 24 and 31, comma separated; {@code -} for an empty slot or without a series. */
    private static String shape(Object series) {
        if (!(series instanceof List<?> list)) {
            return "-";
        }
        StringBuilder shape = new StringBuilder();
        for (int slot : SHAPE_SLOTS) {
            shape.append(shape.length() == 0 ? "" : ",").append(slot < list.size() ? orDash(list.get(slot)) : "-");
        }
        return shape.toString();
    }

    /**
     * The most severe first, then the code (as text), path (none first), line (none first), and last, inside one file, the
     * resource in natural order (digit runs by value, so {@code r2} comes before {@code r10}) and the params as text: a
     * total order. A finding keeps no position in the file, and a resource has none in the stored findings, so the order of
     * the resources of the file cannot be recovered from them: the natural order of their ids is the rule, not a promise of
     * the order of the file.
     */
    private static final Comparator<StoredFinding> BY_IMPORTANCE = Comparator.<StoredFinding>comparingInt(
                    finding -> -finding.severity().rank())
            .thenComparing(StoredFinding::code)
            .thenComparing(StoredFinding::path, Comparator.nullsFirst(Discovery::compare))
            .thenComparing(StoredFinding::line, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(finding -> String.valueOf(finding.params().getOrDefault("resourceId", "")), ReportFacts::natural)
            .thenComparing(ReportFacts::params);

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

    /** {@code severity=high code=... name=value ... path=...}: the params in the alphabetical order of their names, the path last. */
    private static String finding(StoredFinding finding) {
        StringBuilder line = new StringBuilder("severity=")
                .append(finding.severity().wire())
                .append(" code=")
                .append(finding.code());
        String params = params(finding);
        if (!params.isEmpty()) {
            line.append(' ').append(params);
        }
        if (finding.path() != null) {
            line.append(" path=").append(finding.path());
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

    private static String orDash(Object value) {
        return value == null ? "-" : String.valueOf(value);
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
