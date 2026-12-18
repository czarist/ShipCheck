package io.shipcheck.backend.modules.ui_contrast;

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
 * The question of the AI summary of UI Contrast (docs/ui-contrast.md, section 6): an instruction that is a constant of
 * this class, and at most 29 facts built from the stored result document and findings, never from a file, in the order in
 * which the renderer of the AI service drops them when it has to (the last ones first): {@code input},
 * {@code thresholds}, {@code omitted}, {@code item1} to {@code item10}, {@code finding1} to {@code finding16}. Each value
 * is cut at 360 characters here, so the worst case is about 10400 characters of JSON, below the 12000 of the data block;
 * the renderer remains the guarantee and says when it had to drop facts.
 *
 * <p>The last field of a fact is the one that loses characters when a value is cut: the path ({@code file},
 * {@code path}) or the labels of {@code input}. Every other field is bounded, so a long path can never push a param out of
 * its fact. Paths, labels and ids are file-derived text: fact values only, never part of the instruction; the colours in
 * a fact are the {@code #rrggbb} that the module wrote, and none is ever proposed. The class is pure: the same input gives
 * the same prompt, in no locale, clock or randomness.
 */
final class ReportFacts {

    static final String INSTRUCTION_ID = "ui_contrast.report/1";

    /** The text of docs/ui-contrast.md, section 6; {@code INSTRUCTION_ID} changes whenever it does. */
    static final String INSTRUCTION = "You are helping a game developer read the result of an accessibility check of user"
            + " interface colours. The data block holds the facts of one check of exported UI data: for each text or"
            + " component element that has a finding, the screen and element ids, whether it is normal or large text, its"
            + " foreground and background colours, its contrast ratio and the required ratio (both in hundredths: 447 means"
            + " 4.47 to 1), and its ratio as simulated for protanopia, deuteranopia and tritanopia; the counts of the check;"
            + " and up to 16 findings, each with a severity, a code and a path. A finding of low contrast means the pair is"
            + " below the requirement; a finding of collapse means the pair passes in normal vision and falls below the"
            + " requirement for someone with that colour-vision deficiency. Write a short report in plain text, at most 250"
            + " words. First, one sentence on whether the interface is readable for players with low vision or a"
            + " colour-vision deficiency. Then describe the pattern the facts show (which screens, which colours, which kind"
            + " of element) and why it matters to those players, and say what kind of change would help (a lighter or darker"
            + " foreground, a stronger boundary, a second cue that is not colour, such as a shape, an icon or a label). Mark"
            + " any guess about the cause as a hypothesis to check in the game, not as a fact. You must not propose specific"
            + " colours or hex codes, decide which elements are exempt, suggest changing what the game declared, or give a"
            + " command or code. Use only the facts given. If they are not enough to judge something, say so. Do not invent"
            + " element or screen names.";

    static final int MAX_VALUE_CHARS = 360;
    static final int MAX_ITEMS = 10;
    static final int MAX_FINDINGS = 16;
    /** The labels of the first export, cut so that the two of them always fit before the end of the value. */
    static final int MAX_LABEL_CHARS = 60;

    private ReportFacts() {}

    static ReportPrompt prompt(EnrichmentInput input) {
        Map<String, Object> result = input.result();
        List<Map<?, ?>> exports = maps(result.get("exports"));
        List<ReportFact> facts = new ArrayList<>();
        facts.add(fact("input", inputLine(result, exports)));
        if (result.get("thresholds") instanceof Map<?, ?> thresholds) {
            facts.add(fact("thresholds", thresholdsLine(thresholds)));
        }
        List<StoredFinding> findings = input.findings().stream().sorted(BY_IMPORTANCE).toList();
        List<Described> items = items(exports);
        facts.add(fact(
                "omitted",
                "findings=" + Math.max(0, findings.size() - MAX_FINDINGS) + " items=" + Math.max(0, items.size() - MAX_ITEMS)));
        for (int i = 0; i < Math.min(MAX_ITEMS, items.size()); i++) {
            facts.add(fact("item" + (i + 1), items.get(i).text()));
        }
        for (int i = 0; i < Math.min(MAX_FINDINGS, findings.size()); i++) {
            facts.add(fact("finding" + (i + 1), finding(findings.get(i))));
        }
        return new ReportPrompt(INSTRUCTION_ID, INSTRUCTION, facts);
    }

    // ---- the facts -------------------------------------------------------------------------------

    /**
     * {@code exports=<analyzed>/<total> invalid=N empty=N screens=N textElements=N componentElements=N exemptElements=N
     * failing=N collapsing=N level=AA worstRatioHundredths=N engine=... build=...}: the labels of the first export that
     * has one are last (each cut), so they are what a cut removes. {@code collapsing} counts the elements that collapse
     * under at least one mode in the screens that the result describes (all of them for an export of at most 8 screens).
     */
    private static String inputLine(Map<String, Object> result, List<Map<?, ?>> exports) {
        long invalid = 0;
        long empty = 0;
        long screens = 0;
        long text = 0;
        long component = 0;
        long exempt = 0;
        long failing = 0;
        long collapsing = 0;
        Long worst = null;
        Map<?, ?> labels = null;
        for (Map<?, ?> export : exports) {
            String state = text(export.get("state"));
            invalid += state.equals("invalid") ? 1 : 0;
            empty += state.equals("empty") ? 1 : 0;
            screens += count(export.get("screens"));
            text += count(export.get("textElements"));
            component += count(export.get("componentElements"));
            exempt += count(export.get("exemptElements"));
            failing += count(export.get("failingText")) + count(export.get("failingComponent"));
            for (Map<?, ?> screen : maps(export.get("screenList"))) {
                collapsing += count(screen.get("collapsing"));
            }
            if (export.get("worstRatioHundredths") instanceof Number number) {
                worst = worst == null ? number.longValue() : Math.min(worst, number.longValue());
            }
            if (labels == null
                    && export.get("export") instanceof Map<?, ?> found
                    && (found.get("engine") != null || found.get("build") != null)) {
                labels = found;
            }
        }
        String level = result.get("thresholds") instanceof Map<?, ?> thresholds ? text(thresholds.get("level")) : "";
        StringBuilder line = new StringBuilder("exports=")
                .append(count(result.get("exportsAnalyzed")))
                .append('/')
                .append(count(result.get("exportsTotal")))
                .append(" invalid=")
                .append(invalid)
                .append(" empty=")
                .append(empty)
                .append(" screens=")
                .append(screens)
                .append(" textElements=")
                .append(text)
                .append(" componentElements=")
                .append(component)
                .append(" exemptElements=")
                .append(exempt)
                .append(" failing=")
                .append(failing)
                .append(" collapsing=")
                .append(collapsing)
                .append(" level=")
                .append(level)
                .append(" worstRatioHundredths=")
                .append(worst == null ? "-" : worst);
        if (labels != null) {
            for (String name : List.of("engine", "build")) {
                if (labels.get(name) != null) {
                    line.append(' ').append(name).append('=').append(limit(text(labels.get(name)), MAX_LABEL_CHARS));
                }
            }
        }
        return line.toString();
    }

    /** {@code text=450 largeText=300 component=300}: the three requirements in force. */
    private static String thresholdsLine(Map<?, ?> thresholds) {
        StringBuilder line = new StringBuilder();
        for (String[] name : new String[][] {
            {"textHundredths", "text"}, {"largeTextHundredths", "largeText"}, {"componentHundredths", "component"}
        }) {
            if (thresholds.get(name[0]) == null) {
                continue;
            }
            line.append(line.length() == 0 ? "" : " ").append(name[1]).append('=').append(text(thresholds.get(name[0])));
        }
        return line.toString();
    }

    /** A described element of the document with the ratio that orders it, its place and the fact's value. */
    private record Described(long relevant, int order, String text) {}

    /**
     * The described elements that have a finding, across exports: the lowest relevant ratio first (its ratio if it fails,
     * else its lowest simulated ratio among the modes that collapse), ties by the order of the document.
     */
    private static List<Described> items(List<Map<?, ?>> exports) {
        List<Described> items = new ArrayList<>();
        int order = 0;
        for (Map<?, ?> export : exports) {
            String path = text(export.get("path"));
            for (Map<?, ?> item : maps(export.get("items"))) {
                boolean passes = Boolean.TRUE.equals(item.get("passes"));
                Map<?, ?> simulated = item.get("simulated") instanceof Map<?, ?> found ? found : Map.of();
                long lowest = Long.MAX_VALUE;
                for (String mode : MODES) {
                    if (simulated.get(mode) instanceof Map<?, ?> found && Boolean.TRUE.equals(found.get("collapses"))) {
                        lowest = Math.min(lowest, count(found.get("ratioHundredths")));
                    }
                }
                if (passes && lowest == Long.MAX_VALUE) {
                    continue;
                }
                long relevant = passes ? lowest : count(item.get("ratioHundredths"));
                items.add(new Described(relevant, order++, itemLine(item, simulated, path)));
            }
        }
        items.sort(Comparator.comparingLong(Described::relevant).thenComparingInt(Described::order));
        return items;
    }

    private static final String[] MODES = {"protanopia", "deuteranopia", "tritanopia"};

    /**
     * {@code screen=... id=... kind=... size=... fg=... bg=... ratio=... req=... prot=... deut=... trit=...} and, last,
     * {@code file=}.
     */
    private static String itemLine(Map<?, ?> item, Map<?, ?> simulated, String path) {
        StringBuilder line = new StringBuilder("screen=").append(text(item.get("screenId")));
        line.append(" id=").append(text(item.get("id")));
        line.append(" kind=").append(text(item.get("kind")));
        line.append(" size=").append(item.get("sizeClass") == null ? "-" : text(item.get("sizeClass")));
        line.append(" fg=").append(text(item.get("fg")));
        line.append(" bg=").append(text(item.get("bg")));
        line.append(" ratio=").append(text(item.get("ratioHundredths")));
        line.append(" req=").append(text(item.get("requiredHundredths")));
        String[] keys = {"prot", "deut", "trit"};
        for (int m = 0; m < MODES.length; m++) {
            Object mode = simulated.get(MODES[m]);
            line.append(' ').append(keys[m]).append('=')
                    .append(mode instanceof Map<?, ?> found ? text(found.get("ratioHundredths")) : "-");
        }
        return line.append(" file=").append(path).toString();
    }

    /** The most severe first, then code, path (none first), line (none first) and the params as text: a total order. */
    private static final Comparator<StoredFinding> BY_IMPORTANCE = Comparator.<StoredFinding>comparingInt(
                    finding -> -finding.severity().rank())
            .thenComparing(StoredFinding::code)
            .thenComparing(StoredFinding::path, Comparator.nullsFirst(Discovery::compare))
            .thenComparing(StoredFinding::line, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(ReportFacts::params);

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
