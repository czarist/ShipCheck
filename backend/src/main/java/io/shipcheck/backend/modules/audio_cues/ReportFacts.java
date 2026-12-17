package io.shipcheck.backend.modules.audio_cues;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportFact;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.StoredFinding;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The question of the AI summary of Audio Cues (docs/audio-cues.md, section 6): an instruction that is a constant of this
 * class, and at most 30 facts built from the stored result document and findings, never from a file, in the order in
 * which the renderer of the AI service drops them when it has to (the last ones first): {@code input}, {@code thresholds},
 * {@code omitted}, {@code shape}, {@code cue1} to {@code cue10}, {@code finding1} to {@code finding16}. Each value is cut at
 * 360 characters here, so the worst case is about 10800 characters of JSON, below the 12000 of the data block; the
 * renderer remains the guarantee and says when it had to drop facts.
 *
 * <p>The last field of a fact is the one that loses characters when a value is cut: the path ({@code file},
 * {@code path}) or the labels of {@code input}. Every other field is bounded, so a long path can never push a param out of
 * its fact. Paths, labels and cue ids are file-derived text: fact values only, never part of the instruction. The class is
 * pure: the same input gives the same prompt, in no locale, clock or randomness.
 */
final class ReportFacts {

    static final String INSTRUCTION_ID = "audio_cues.report/1";

    /** The text of docs/audio-cues.md, section 6; {@code INSTRUCTION_ID} changes whenever it does. */
    static final String INSTRUCTION = "You are helping a game developer read the result of an accessibility check of audio"
            + " cues. The data block holds the facts of one check of a play session log: for each cue that the game declared"
            + " essential, how often it played and how often the game showed a visual alternative within a time window"
            + " (covered), showed one that did not say which direction the sound came from (lost), or showed none (missed);"
            + " the times, in milliseconds, of the first uncovered occurrences; the shape of the session in 16 slots; and up"
            + " to 16 findings, each with a severity, a code and a path. Write a short report in plain text, at most 250"
            + " words. First, one sentence on whether the essential cues reach a player who cannot hear them. Then, for each"
            + " cue with findings, describe in a line what the facts show (never covered, missed at times, missed from some"
            + " point on, direction lost) and why it matters to a deaf player or a player with the sound off, and say what"
            + " kind of visual alternative would suit (an icon, a screen-edge indicator, a caption, a flash). Mark any guess"
            + " about the cause as a hypothesis to check in the game, not as a fact. You must not decide which cues are"
            + " essential, suggest changing what the game declared, or give a command or code. Use only the facts given. If"
            + " they are not enough to judge something, say so. Do not invent cue names.";

    static final int MAX_VALUE_CHARS = 360;
    static final int MAX_CUES = 10;
    static final int MAX_FINDINGS = 16;
    /** The labels of the first log, cut so that the two of them always fit before the end of the value. */
    static final int MAX_LABEL_CHARS = 60;

    private static final List<String> THRESHOLDS = List.of("windowMs", "maxUncoveredPermille");

    private ReportFacts() {}

    static ReportPrompt prompt(EnrichmentInput input) {
        Map<String, Object> result = input.result();
        List<Map<?, ?>> logs = maps(result.get("logs"));
        List<ReportFact> facts = new ArrayList<>();
        facts.add(fact("input", inputLine(result, logs)));
        if (result.get("thresholds") instanceof Map<?, ?> thresholds) {
            facts.add(fact("thresholds", thresholdsLine(thresholds)));
        }
        List<StoredFinding> findings = input.findings().stream().sorted(BY_IMPORTANCE).toList();
        List<Described> cues = cues(logs, input.findings());
        facts.add(fact(
                "omitted",
                "findings=" + Math.max(0, findings.size() - MAX_FINDINGS) + " cues=" + Math.max(0, cues.size() - MAX_CUES)));
        String shape = shape(logs);
        if (shape != null) {
            facts.add(fact("shape", shape));
        }
        for (int i = 0; i < Math.min(MAX_CUES, cues.size()); i++) {
            facts.add(fact("cue" + (i + 1), cues.get(i).text()));
        }
        for (int i = 0; i < Math.min(MAX_FINDINGS, findings.size()); i++) {
            facts.add(fact("finding" + (i + 1), finding(findings.get(i))));
        }
        return new ReportPrompt(INSTRUCTION_ID, INSTRUCTION, facts);
    }

    // ---- the facts -------------------------------------------------------------------------------

    /**
     * {@code logs=<analyzed>/<total> invalid=N empty=N audioEvents=N visualEvents=N flavorOccurrences=N maxDurationMs=N
     * engine=... build=...}: the labels of the first log that has one are last (each cut), so they are what a cut removes.
     */
    private static String inputLine(Map<String, Object> result, List<Map<?, ?>> logs) {
        long invalid = 0;
        long empty = 0;
        long audio = 0;
        long visual = 0;
        long flavor = 0;
        long longest = 0;
        Map<?, ?> labels = null;
        for (Map<?, ?> log : logs) {
            String state = text(log.get("state"));
            invalid += state.equals("invalid") ? 1 : 0;
            empty += state.equals("empty") ? 1 : 0;
            audio += count(log.get("audioEvents"));
            visual += count(log.get("visualEvents"));
            flavor += count(log.get("flavorOccurrences"));
            longest = Math.max(longest, count(log.get("durationMs")));
            if (labels == null
                    && log.get("log") instanceof Map<?, ?> found
                    && (found.get("engine") != null || found.get("build") != null)) {
                labels = found;
            }
        }
        StringBuilder line = new StringBuilder("logs=")
                .append(count(result.get("logsAnalyzed")))
                .append('/')
                .append(count(result.get("logsTotal")))
                .append(" invalid=")
                .append(invalid)
                .append(" empty=")
                .append(empty)
                .append(" audioEvents=")
                .append(audio)
                .append(" visualEvents=")
                .append(visual)
                .append(" flavorOccurrences=")
                .append(flavor)
                .append(" maxDurationMs=")
                .append(longest);
        if (labels != null) {
            for (String name : List.of("engine", "build")) {
                if (labels.get(name) != null) {
                    line.append(' ').append(name).append('=').append(limit(text(labels.get(name)), MAX_LABEL_CHARS));
                }
            }
        }
        return line.toString();
    }

    private static String thresholdsLine(Map<?, ?> thresholds) {
        StringBuilder line = new StringBuilder();
        for (String name : THRESHOLDS) {
            if (thresholds.get(name) == null) {
                continue;
            }
            line.append(line.length() == 0 ? "" : " ").append(name).append('=').append(text(thresholds.get(name)));
        }
        return line.toString();
    }

    /** {@code audio=a,b,...  uncovered=a,b,...}: the timeline of the log with the most uncovered occurrences (ties: the first). */
    private static String shape(List<Map<?, ?>> logs) {
        Map<?, ?> best = null;
        long bestUncovered = -1;
        for (Map<?, ?> log : logs) {
            if (!(log.get("timeline") instanceof Map<?, ?> timeline) || !(timeline.get("uncovered") instanceof List<?> list)) {
                continue;
            }
            long total = 0;
            for (Object slot : list) {
                total += count(slot);
            }
            if (total > bestUncovered) {
                best = timeline;
                bestUncovered = total;
            }
        }
        if (best == null) {
            return null;
        }
        return "audio=" + join(best.get("audio")) + " uncovered=" + join(best.get("uncovered"));
    }

    /** A cue of the document with its number of uncovered occurrences (the sort key) and the fact's value. */
    private record Described(long uncovered, boolean flagged, int order, String text) {}

    /**
     * The described cues across logs: the ones with the most uncovered occurrences first, then the ones that have a
     * finding, then the order of the document.
     */
    private static List<Described> cues(List<Map<?, ?>> logs, List<StoredFinding> findings) {
        Set<String> flagged = new HashSet<>();
        for (StoredFinding finding : findings) {
            if (finding.path() != null && finding.params().get("cueId") != null) {
                flagged.add(key(finding.path(), text(finding.params().get("cueId"))));
            }
        }
        List<Described> cues = new ArrayList<>();
        int order = 0;
        for (Map<?, ?> log : logs) {
            String path = text(log.get("path"));
            for (Map<?, ?> cue : maps(log.get("cues"))) {
                long uncovered = count(cue.get("directionLost")) + count(cue.get("missed"));
                cues.add(new Described(
                        uncovered, flagged.contains(key(path, text(cue.get("id")))), order++, cueLine(cue, path)));
            }
        }
        cues.sort(Comparator.comparingLong(Described::uncovered)
                .reversed()
                .thenComparing(Described::flagged, Comparator.reverseOrder())
                .thenComparingInt(Described::order));
        return cues;
    }

    private static String key(String path, String cue) {
        return path + '\u0000' + cue;
    }

    /**
     * {@code cue=... directional=... window=... alts=... occ=... covered=... lost=... missed=... uncoveredMs=...} and, last,
     * {@code file=}.
     */
    private static String cueLine(Map<?, ?> cue, String path) {
        StringBuilder line = new StringBuilder("cue=").append(text(cue.get("id")));
        line.append(" directional=").append(text(cue.get("directional")));
        line.append(" window=").append(text(cue.get("windowMs")));
        line.append(" alts=").append(text(cue.get("alternatives")));
        line.append(" occ=").append(text(cue.get("occurrences")));
        line.append(" covered=").append(text(cue.get("covered")));
        line.append(" lost=").append(text(cue.get("directionLost")));
        line.append(" missed=").append(text(cue.get("missed")));
        String times = join(cue.get("uncoveredMs"));
        line.append(" uncoveredMs=").append(times.isEmpty() ? "-" : times);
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

    private static String join(Object list) {
        StringBuilder out = new StringBuilder();
        if (list instanceof List<?> items) {
            for (Object item : items) {
                out.append(out.length() == 0 ? "" : ",").append(text(item));
            }
        }
        return out.toString();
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
