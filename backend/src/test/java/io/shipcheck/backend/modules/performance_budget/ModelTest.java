package io.shipcheck.backend.modules.performance_budget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.modules.performance_budget.Model.SceneStats;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Rule PB3 of docs/performance-budget.md (2.4 and 2.7): scenes, visits, unscoped frames, the origin and the span. */
@Tag("unit")
class ModelTest {

    private static final String H = "\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1";

    private static Model model(String members) {
        CaptureReader.Result result = CaptureReader.read(("{" + H + "," + members + "}").getBytes(StandardCharsets.UTF_8));
        assertTrue(result.valid(), result.problems().toString());
        return Model.of(result.capture());
    }

    @Test
    void givenOneSceneAndNoMarkers_whenModelled_thenTheWholeCaptureIsThatSceneInOneVisit() {
        Model model = model("\"scenes\":[\"session\"],\"frames\":[[100,20],[200,30],[300,40]]");

        assertEquals(0, model.unscopedFrames());
        assertEquals(100, model.originUs());
        assertEquals(240, model.spanUs());
        SceneStats session = model.scenes().get(0);
        assertEquals("session", session.id());
        assertEquals(1, session.visits());
        assertEquals(3, session.frames());
        assertEquals(90, session.sumFrameTimeUs());
    }

    @Test
    void givenTheSceneOfAFrameIsTheLastMarkerNotAfterIt_whenModelled_thenEqualTimesBelongToTheMarker() {
        Model model = model("\"scenes\":[\"a\",\"b\"],\"markers\":[[0,0],[300,1]],\"frames\":[[0,10],[100,10],[299,10],[300,10],[400,10]]");

        assertEquals(3, model.scenes().get(0).frames());
        assertEquals(2, model.scenes().get(1).frames());
        assertEquals(1, model.scenes().get(0).visits());
        assertEquals(1, model.scenes().get(1).visits());
    }

    @Test
    void givenFramesBeforeTheFirstMarker_whenModelled_thenTheyAreUnscopedAndInNoScene() {
        Model model = model("\"scenes\":[\"a\",\"b\"],\"markers\":[[250,1]],\"frames\":[[0,10],[100,10],[250,10]]");

        assertEquals(2, model.unscopedFrames());
        assertEquals(0, model.scenes().get(0).frames());
        assertEquals(1, model.scenes().get(1).frames());
        assertEquals(1, model.scenes().get(1).visits());
        assertEquals(0, model.originUs(), "the origin is the first frame, which is before the first marker");
    }

    @Test
    void givenASecondMarkerForTheSameScene_whenModelled_thenItStartsANewVisit() {
        Model model = model("\"scenes\":[\"a\",\"b\"],\"markers\":[[0,0],[100,1],[200,0],[300,0]],\"frames\":[[0,5],[100,5],[200,5],[300,5],[400,5]]");

        assertEquals(3, model.scenes().get(0).visits(), "markers 0, 2 and 3 each govern frames of a");
        assertEquals(4, model.scenes().get(0).frames());
        assertEquals(1, model.scenes().get(1).frames());
        assertEquals(1, model.scenes().get(1).visits());
    }

    @Test
    void givenMarkersAtTheSameTime_whenModelled_thenTheLaterOneWinsAndTheEarlierGovernsNothing() {
        Model model = model("\"scenes\":[\"a\",\"b\"],\"markers\":[[10,0],[10,1]],\"frames\":[[10,5],[20,5]]");

        assertEquals(0, model.scenes().get(0).frames());
        assertEquals(0, model.scenes().get(0).visits());
        assertEquals(2, model.scenes().get(1).frames());
        assertEquals(1, model.scenes().get(1).visits());
    }

    @Test
    void givenAMarkerWithNoFrameAfterIt_whenModelled_thenTheSceneHasNoFrameAndNoVisit() {
        Model model = model("\"scenes\":[\"a\",\"b\"],\"markers\":[[0,0],[1000,1]],\"frames\":[[0,5],[10,5]]");

        assertEquals(0, model.scenes().get(1).frames());
        assertEquals(0, model.scenes().get(1).visits());
    }

    @Test
    void givenTheOriginIsTheEarlierOfTheFirstFrameAndTheFirstMarker_whenModelled_thenTheSpanStartsThere() {
        Model markerFirst = model("\"scenes\":[\"a\"],\"markers\":[[50,0]],\"frames\":[[100,10]]");
        Model frameFirst = model("\"scenes\":[\"a\"],\"markers\":[[150,0]],\"frames\":[[100,10]]");

        assertEquals(50, markerFirst.originUs());
        assertEquals(60, markerFirst.spanUs());
        assertEquals(100, frameFirst.originUs());
        assertEquals(10, frameFirst.spanUs());
        assertEquals(1, frameFirst.unscopedFrames());
    }

    @Test
    void givenNoFrame_whenModelled_thenTheSpanAndTheCountsAreZero() {
        Model none = model("\"scenes\":[\"a\"],\"frames\":[]");
        Model markersOnly = model("\"scenes\":[\"a\"],\"markers\":[[70,0]],\"frames\":[]");

        assertEquals(0, none.spanUs());
        assertEquals(0, none.originUs());
        assertEquals(0, none.scenes().get(0).visits());
        assertEquals(70, markersOnly.originUs());
        assertEquals(0, markersOnly.spanUs());
    }

    @Test
    void givenOverlappingFrames_whenModelled_thenTheSpanIsTheEndOfTheLastRow() {
        Model model = model("\"scenes\":[\"a\"],\"frames\":[[0,1000],[10,5]]");

        assertEquals(15, model.spanUs());
        assertEquals(1005, model.scenes().get(0).sumFrameTimeUs());
    }
}
