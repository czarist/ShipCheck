package io.shipcheck.backend.modules.performance_budget;

import io.shipcheck.backend.modules.performance_budget.Capture.Frames;
import io.shipcheck.backend.modules.performance_budget.Capture.Markers;
import java.util.ArrayList;
import java.util.List;

/**
 * Rule PB3 (docs/performance-budget.md, 2.4 and 2.7): which scene and which visit each frame belongs to, the origin of
 * the clock and the frames that no marker governs. The scene of a frame is the one of the last marker whose time is not
 * after the start of the frame; a visit is a maximal run of consecutive frames governed by the same marker; a frame that
 * starts before the first marker is unscoped and judged by no rule. A capture of one scene that has no marker is that
 * scene from its first frame to its last, in one visit. One pass over the frames, in file order, no allocation per frame.
 *
 * @param originUs the smaller of the time of the first frame and of the first marker (0 when there is neither); every
 *     time of a finding or of the result is relative to it
 * @param spanUs from the origin to the end of the last frame ({@code t + ft} of the last row), 0 without a frame
 * @param unscopedFrames the frames that start before the first marker
 * @param scenes one entry per declared scene, in the order of {@code scenes}
 * @param visitList every visit in file order (the frames of a visit are consecutive)
 */
record Model(long originUs, long spanUs, long unscopedFrames, List<SceneStats> scenes, List<Visit> visitList) {

    /** A visit: the frames {@code from} (inclusive) to {@code to} (exclusive), all governed by one marker, of one scene. */
    record Visit(int scene, int from, int to) {}

    /**
     * @param visits how many visits the scene had (a second marker for the same scene is a new visit)
     * @param frames the frames of the scene over all its visits
     * @param sumFrameTimeUs the summed {@code ft} of those frames, in microseconds
     */
    record SceneStats(String id, int visits, long frames, long sumFrameTimeUs) {}

    static Model of(Capture capture) {
        Frames frames = capture.frames();
        Markers markers = capture.markers();
        int count = capture.scenes().size();
        int[] visits = new int[count];
        long[] frameCount = new long[count];
        long[] sums = new long[count];
        long unscoped = 0;
        int governing = -1;
        List<Visit> visitList = new ArrayList<>();
        int visitScene = -1;
        int visitFrom = 0;
        boolean none = markers.size == 0;
        for (int i = 0; i < frames.size; i++) {
            long t = frames.time[i];
            int marker = -1;
            if (!none) {
                int next = Math.max(governing, 0);
                while (next + 1 < markers.size && markers.time[next + 1] <= t) {
                    next++;
                }
                marker = markers.time[next] <= t ? next : -1;
            }
            int scene;
            if (none) {
                scene = 0;
                marker = 0;
            } else if (marker < 0) {
                unscoped++;
                continue;
            } else {
                scene = markers.scene[marker];
            }
            if (marker != governing) {
                if (visitScene >= 0) {
                    visitList.add(new Visit(visitScene, visitFrom, i));
                }
                governing = marker;
                visits[scene]++;
                visitScene = scene;
                visitFrom = i;
            }
            frameCount[scene]++;
            sums[scene] += frames.frameTime[i];
        }
        if (visitScene >= 0) {
            visitList.add(new Visit(visitScene, visitFrom, frames.size));
        }
        long origin = 0;
        if (frames.size > 0 && markers.size > 0) {
            origin = Math.min(frames.time[0], markers.time[0]);
        } else if (frames.size > 0) {
            origin = frames.time[0];
        } else if (markers.size > 0) {
            origin = markers.time[0];
        }
        long span = frames.size == 0 ? 0 : frames.time[frames.size - 1] + frames.frameTime[frames.size - 1] - origin;
        List<SceneStats> scenes = new ArrayList<>(count);
        for (int s = 0; s < count; s++) {
            scenes.add(new SceneStats(capture.scenes().get(s), visits[s], frameCount[s], sums[s]));
        }
        return new Model(origin, span, unscoped, List.copyOf(scenes), List.copyOf(visitList));
    }
}
