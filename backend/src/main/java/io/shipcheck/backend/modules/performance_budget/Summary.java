package io.shipcheck.backend.modules.performance_budget;

import io.shipcheck.backend.modules.performance_budget.Model.SceneStats;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The result document {@code performance_budget.summary/1} (docs/performance-budget.md, 5.2): the state of each capture,
 * its labels, the declared metrics, the counts, the span and up to three of its scenes with their visits, frames and
 * summed frame time. The members that the rules of PB4 to PB8 will fill (the budget in force, the frame-time
 * percentiles, the low-FPS stretches, the spikes, the draw calls, the memory, the gaps and the strip) and
 * {@code thresholds} are {@code null} until then: the document never says 0 or "fine" for a statistic that was not
 * computed.
 */
final class Summary {

    /** The scenes described per capture; the others that have frames are counted in {@code scenesOmitted}. */
    static final int MAX_SCENES = 3;

    enum State {
        OK,
        EMPTY,
        INVALID;

        String wire() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private Summary() {}

    /** The whole document of a run: {@code entries} are the judged captures, in the order of the path. */
    static Map<String, Object> document(int total, List<Map<String, Object>> entries, Map<String, Object> thresholds) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("capturesTotal", (long) total);
        document.put("capturesAnalyzed", (long) entries.size());
        document.put("thresholds", thresholds);
        document.put("captures", List.copyOf(entries));
        return document;
    }

    /** A capture that has a problem, or a file that could not be read: no labels, everything else empty or 0. */
    static Map<String, Object> invalid(String path) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", State.INVALID.wire());
        entry.put("capture", null);
        entry.put("metrics", List.of());
        entry.put("frames", 0L);
        entry.put("markers", 0L);
        entry.put("unscopedFrames", 0L);
        entry.put("durationMs", 0L);
        entry.put("scenes", List.of());
        entry.put("scenesOmitted", 0L);
        return entry;
    }

    /** A capture that was read: {@code ok}, or {@code empty} when it has no frame. */
    static Map<String, Object> of(String path, Capture capture, Model model) {
        return of(path, capture, model, null);
    }

    /**
     * As above with the statistics of the rules; without an {@code analysis} (a capture with no frame, or the file-level
     * document) the members of a scene that the rules fill are {@code null}. Scenes with a finding come first.
     */
    static Map<String, Object> of(String path, Capture capture, Model model, Rules.Analysis analysis) {
        boolean empty = capture.frames().size == 0;
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("state", (empty ? State.EMPTY : State.OK).wire());
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("name", capture.name());
        labels.put("engine", capture.engine());
        labels.put("hardware", capture.hardware());
        entry.put("capture", labels);
        List<Object> metrics = new ArrayList<>();
        capture.metrics().forEach(metric -> metrics.add(metric.wire()));
        entry.put("metrics", metrics);
        entry.put("frames", (long) capture.frames().size);
        entry.put("markers", (long) capture.markers().size);
        entry.put("unscopedFrames", model.unscopedFrames());
        entry.put("durationMs", milliseconds(model.spanUs()));
        List<Object> scenes = new ArrayList<>();
        long omitted = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (int s = 0; s < model.scenes().size(); s++) {
                SceneStats stats = model.scenes().get(s);
                boolean flagged = analysis != null && analysis.withFindings().contains(stats.id());
                if (stats.frames() == 0 || flagged != (pass == 0)) {
                    continue;
                }
                if (scenes.size() >= MAX_SCENES) {
                    omitted++;
                    continue;
                }
                scenes.add(analysis == null ? scene(stats) : analysis.scenes().get(s));
            }
        }
        entry.put("scenes", scenes);
        entry.put("scenesOmitted", omitted);
        return entry;
    }

    private static Map<String, Object> scene(SceneStats stats) {
        Map<String, Object> scene = new LinkedHashMap<>();
        scene.put("id", stats.id());
        scene.put("visits", (long) stats.visits());
        scene.put("frames", stats.frames());
        scene.put("durationMs", milliseconds(stats.sumFrameTimeUs()));
        scene.put("budget", null);
        scene.put("frameTimeUs", null);
        scene.put("lowFps", null);
        scene.put("spikes", null);
        scene.put("drawCalls", null);
        scene.put("memory", null);
        scene.put("gaps", null);
        scene.put("strip", null);
        return scene;
    }

    /** Whole milliseconds, rounded half up (docs/performance-budget.md, 2.7). */
    static long milliseconds(long microseconds) {
        return (microseconds + 500) / 1000;
    }
}
