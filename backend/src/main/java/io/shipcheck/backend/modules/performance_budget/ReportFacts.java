package io.shipcheck.backend.modules.performance_budget;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportFact;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.StoredFinding;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The question of the AI summary of Performance Budget (docs/performance-budget.md, section 6): an instruction that is a
 * constant of this class, and at most 29 facts built from the stored result document and findings, never from a file, in
 * the order in which the renderer of the AI service drops them when it has to (the last ones first): {@code input},
 * {@code thresholds}, {@code omitted}, {@code scene1} to {@code scene10}, {@code finding1} to {@code finding16}. Each
 * value is cut at 360 characters here, so the worst case is about 11400 characters of JSON, below the 12000 of the data
 * block; the renderer remains the guarantee and says when it had to drop facts.
 *
 * <p>The last field of a fact is the one that loses characters when a value is cut: the path ({@code file},
 * {@code path}) or the labels of {@code input}. Every other field is bounded, so a long path can never push a param out of
 * its fact. Paths, labels and scene ids are file-derived text: fact values only, never part of the instruction. The class
 * is pure: the same input gives the same prompt, in no locale, clock or randomness.
 */
final class ReportFacts {

    static final String INSTRUCTION_ID = "performance_budget.report/1";

    /** The text of docs/performance-budget.md, section 6; {@code INSTRUCTION_ID} changes whenever it does. */
    static final String INSTRUCTION = "You are helping a game developer read the result of a performance budget check."
            + " The data block holds the facts of one check of frame time, draw calls and memory recorded during play"
            + " sessions: the thresholds in force, up to 10 scenes with their measurements and a 16-value shape of the"
            + " maximum frame time over the scene, and up to 16 findings, each with a severity, a code and a path."
            + " Write a short report in plain text, at most 250 words."
            + " First, one sentence on whether the scenes stay inside their budget."
            + " Then, for each scene that breaks its budget, describe the pattern you see (a steady drop, a slow rise, a few"
            + " isolated spikes, a drop that starts when draw calls or memory rise) in a line, and list at most three"
            + " possible causes, each clearly marked as a hypothesis to check with a profiler, not as a fact."
            + " Then suggest what to measure next."
            + " You may name a kind of change (batching, pooling, level of detail, streaming, texture size);"
            + " you must not give a command or code."
            + " Use only the facts given. If they are not enough to judge something, say so."
            + " Do not invent scene names.";

    static final int MAX_VALUE_CHARS = 360;
    static final int MAX_SCENES = 10;
    static final int MAX_FINDINGS = 16;
    /** The labels of the first capture, cut so that the two of them always fit before the end of the value. */
    static final int MAX_LABEL_CHARS = 60;

    private static final List<String> THRESHOLDS = List.of("minFps", "sustainMs", "spikeMs", "maxSpikes");

    private ReportFacts() {}

    static ReportPrompt prompt(EnrichmentInput input) {
        Map<String, Object> result = input.result();
        List<Map<?, ?>> captures = maps(result.get("captures"));
        List<ReportFact> facts = new ArrayList<>();
        facts.add(fact("input", inputLine(result, captures)));
        if (result.get("thresholds") instanceof Map<?, ?> thresholds) {
            facts.add(fact("thresholds", thresholdsLine(thresholds)));
        }
        List<StoredFinding> findings = input.findings().stream().sorted(BY_IMPORTANCE).toList();
        List<Described> scenes = scenes(captures, input.findings());
        facts.add(fact(
                "omitted",
                "findings=" + Math.max(0, findings.size() - MAX_FINDINGS) + " scenes="
                        + Math.max(0, scenes.size() - MAX_SCENES)));
        for (int i = 0; i < Math.min(MAX_SCENES, scenes.size()); i++) {
            facts.add(fact("scene" + (i + 1), scenes.get(i).text()));
        }
        for (int i = 0; i < Math.min(MAX_FINDINGS, findings.size()); i++) {
            facts.add(fact("finding" + (i + 1), finding(findings.get(i))));
        }
        return new ReportPrompt(INSTRUCTION_ID, INSTRUCTION, facts);
    }

    // ---- the facts -------------------------------------------------------------------------------

    /**
     * {@code captures=<analyzed>/<total> invalid=N empty=N frames=N maxDurationMs=N engine=... hardware=...}: the labels of
     * the first capture that has them are last (each cut), so they are what a cut removes.
     */
    private static String inputLine(Map<String, Object> result, List<Map<?, ?>> captures) {
        long invalid = 0;
        long empty = 0;
        long frames = 0;
        long longest = 0;
        Map<?, ?> labels = null;
        for (Map<?, ?> capture : captures) {
            String state = text(capture.get("state"));
            invalid += state.equals("invalid") ? 1 : 0;
            empty += state.equals("empty") ? 1 : 0;
            frames += count(capture.get("frames"));
            longest = Math.max(longest, count(capture.get("durationMs")));
            if (labels == null
                    && capture.get("capture") instanceof Map<?, ?> found
                    && (found.get("engine") != null || found.get("hardware") != null)) {
                labels = found;
            }
        }
        StringBuilder line = new StringBuilder("captures=")
                .append(count(result.get("capturesAnalyzed")))
                .append('/')
                .append(count(result.get("capturesTotal")))
                .append(" invalid=")
                .append(invalid)
                .append(" empty=")
                .append(empty)
                .append(" frames=")
                .append(frames)
                .append(" maxDurationMs=")
                .append(longest);
        if (labels != null) {
            for (String name : List.of("engine", "hardware")) {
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

    /** A scene of the document with its number of findings (the sort key) and the fact's value. */
    private record Described(long findings, String path, int order, String text) {}

    /** The described scenes: the ones with findings first (the most findings first), then the rest, in the order of the document. */
    private static List<Described> scenes(List<Map<?, ?>> captures, List<StoredFinding> findings) {
        Map<String, Long> perScene = new HashMap<>();
        for (StoredFinding finding : findings) {
            if (finding.path() != null && finding.params().get("sceneId") != null) {
                perScene.merge(key(finding.path(), text(finding.params().get("sceneId"))), 1L, Long::sum);
            }
        }
        List<Described> scenes = new ArrayList<>();
        int order = 0;
        for (Map<?, ?> capture : captures) {
            String path = text(capture.get("path"));
            for (Map<?, ?> scene : maps(capture.get("scenes"))) {
                String id = text(scene.get("id"));
                scenes.add(new Described(perScene.getOrDefault(key(path, id), 0L), path, order++, sceneLine(scene, path)));
            }
        }
        scenes.sort(Comparator.<Described>comparingLong(Described::findings)
                .reversed()
                .thenComparing(Described::path, Discovery::compare)
                .thenComparingInt(Described::order));
        return scenes;
    }

    private static String key(String path, String scene) {
        return path + '\u0000' + scene;
    }

    /**
     * {@code scene=... frames=... ftP95Ms=... ftMaxMs=...} then the statistics that are not null ({@code lowFpsRuns},
     * {@code longestLowFpsMs}, {@code lowestFps}, {@code spikes}, {@code dcP95}, {@code memPeakMiB},
     * {@code growthMiBPerMin}), then {@code ft16=} (the 16 maxima in whole milliseconds, {@code -} for an empty slot) and,
     * last, {@code file=}.
     */
    private static String sceneLine(Map<?, ?> scene, String path) {
        StringBuilder line = new StringBuilder("scene=").append(text(scene.get("id")));
        line.append(" frames=").append(text(scene.get("frames")));
        if (scene.get("frameTimeUs") instanceof Map<?, ?> times) {
            line.append(" ftP95Ms=").append(ms(times.get("p95"))).append(" ftMaxMs=").append(ms(times.get("max")));
        }
        if (scene.get("lowFps") instanceof Map<?, ?> low) {
            line.append(" lowFpsRuns=").append(text(low.get("runs")));
            line.append(" longestLowFpsMs=").append(text(low.get("longestMs")));
            line.append(" lowestFps=").append(text(low.get("lowestFps")));
        }
        if (scene.get("spikes") instanceof Map<?, ?> spikes && spikes.get("frames") != null) {
            line.append(" spikes=").append(text(spikes.get("frames")));
        }
        if (scene.get("drawCalls") instanceof Map<?, ?> draws && draws.get("p95") != null) {
            line.append(" dcP95=").append(text(draws.get("p95")));
        }
        if (scene.get("memory") instanceof Map<?, ?> memory) {
            if (memory.get("peakBytes") != null) {
                line.append(" memPeakMiB=").append(count(memory.get("peakBytes")) / Rules.MIB);
            }
            if (memory.get("growthBytesPerMinute") != null) {
                line.append(" growthMiBPerMin=").append(count(memory.get("growthBytesPerMinute")) / Rules.MIB);
            }
        }
        if (scene.get("strip") instanceof Map<?, ?> strip && strip.get("maxUs") instanceof List<?> maxima) {
            StringBuilder shape = new StringBuilder();
            for (Object slot : maxima) {
                shape.append(shape.length() == 0 ? "" : ",").append(slot == null ? "-" : ms(slot));
            }
            line.append(" ft16=").append(shape);
        }
        return line.append(" file=").append(path).toString();
    }

    /** Microseconds as whole milliseconds, rounded half up. */
    private static String ms(Object microseconds) {
        return String.valueOf(Summary.milliseconds(count(microseconds)));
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
