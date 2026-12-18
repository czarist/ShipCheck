package io.shipcheck.backend.modules.session_stability;

import io.shipcheck.backend.modules.session_stability.SessionLog.Resource;
import io.shipcheck.backend.modules.session_stability.SessionLog.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The result document {@code session_stability.summary/1} (docs/session-stability.md, 5.2): the state of each file, its
 * labels, the sizes of the file and, per described resource, the counts of the window and the statistics of the rules SS4 to
 * SS7 (the limit in force, the trend, the levels, the rates, the step and the 32-slot series), with the two limits in force in
 * {@code thresholds}. A statistic is {@code null} only where section 4 says so (a resource that was not judged, no step): the
 * document never says 0 or "stable" for a statistic that was not computed. A file with no sample ({@code empty}) or that
 * could not be read ({@code invalid}) has no resource to describe: the lists are empty and the numbers final.
 * Nesting is exactly 6 levels at the deepest (document, {@code logs}, an entry, {@code resources}, a resource, {@code series}):
 * no member may be added below {@code series}.
 */
final class Summary {

    enum State {
        OK,
        EMPTY,
        INVALID;

        String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** How many resources of a file the document describes (docs/session-stability.md, 5.2). */
    static final int MAX_DESCRIBED = 12;

    private Summary() {}

    /** The whole document of a run: {@code entries} are the judged files, in the order of the path. */
    static Map<String, Object> document(int total, List<Map<String, Object>> entries, Map<String, Object> thresholds) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("logsTotal", (long) total);
        document.put("logsAnalyzed", (long) entries.size());
        document.put("thresholds", thresholds);
        document.put("logs", List.copyOf(entries));
        return document;
    }

    /** A file that has a problem, or that could not be read: no labels and every number 0 (5.2). */
    static Map<String, Object> invalid(String path) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", State.INVALID.wire());
        entry.put("session", null);
        entry.put("declaredResources", 0L);
        entry.put("samples", 0L);
        entry.put("durationMs", 0L);
        entry.put("warmupMs", 0L);
        entry.put("resources", List.of());
        entry.put("resourcesOmitted", 0L);
        return entry;
    }

    /**
     * A file that was read: {@code ok}, or {@code empty} when it has no sample at all ({@code analysis} is null then).
     * The described resources are at most {@value #MAX_DESCRIBED}: first those that have a finding in this file, then the
     * others, each group in the order of the file (5.2).
     */
    static Map<String, Object> of(String path, SessionLog log, Rules.Analysis analysis) {
        boolean empty = log.samplesTotal() == 0;
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", (empty ? State.EMPTY : State.OK).wire());
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("name", log.name());
        labels.put("engine", log.engine());
        labels.put("build", log.build());
        entry.put("session", labels);
        entry.put("declaredResources", (long) log.resources().size());
        entry.put("samples", log.samplesTotal());
        entry.put("durationMs", log.durationMs());
        entry.put("warmupMs", log.warmupMs());
        List<Map<String, Object>> described = new ArrayList<>();
        if (!empty) {
            List<Rules.Judgement> ordered = new ArrayList<>();
            for (Rules.Judgement judgement : analysis.resources()) {
                if (!judgement.findings().isEmpty()) {
                    ordered.add(judgement);
                }
            }
            for (Rules.Judgement judgement : analysis.resources()) {
                if (judgement.findings().isEmpty()) {
                    ordered.add(judgement);
                }
            }
            for (Rules.Judgement judgement : ordered) {
                if (described.size() >= MAX_DESCRIBED) {
                    break;
                }
                described.add(resource(judgement));
            }
        }
        entry.put("resources", List.copyOf(described));
        entry.put("resourcesOmitted", empty ? 0L : (long) (log.resources().size() - described.size()));
        return entry;
    }

    /**
     * One resource (5.2): the counts of the file, the limit in force, the trend and the statistics of the rules. A statistic
     * is {@code null} only where section 4 says so: a resource that was not judged has none, a resource without a step has
     * no {@code stepSize} and {@code stepMs}.
     */
    private static Map<String, Object> resource(Rules.Judgement judgement) {
        Resource resource = judgement.resource();
        Window window = judgement.window();
        Map<String, Object> described = new LinkedHashMap<>();
        described.put("id", resource.id());
        described.put("kind", resource.kind().wire());
        described.put("unit", resource.unit().wire());
        described.put("samples", (long) resource.samples());
        described.put("windowSamples", (long) window.windowSamples());
        described.put("analyzedMs", window.analyzedMs());
        described.put("binsFilled", (long) window.binsFilled());
        described.put("gaps", (long) window.gaps());
        described.put("longestGapMs", window.longestGapMs());
        described.put("maxGrowthPerMinute", judgement.limit());
        described.put("trend", judgement.trend().wire());
        described.put("startLevel", judgement.startLevel());
        described.put("endLevel", judgement.endLevel());
        described.put("peakLevel", judgement.peakLevel());
        described.put("ratePerMinute", judgement.ratePerMinute());
        described.put("tailRatePerMinute", judgement.tailRatePerMinute());
        described.put("stepSize", judgement.stepSize());
        described.put("stepMs", judgement.stepMs());
        described.put("series", judgement.series());
        return described;
    }
}
