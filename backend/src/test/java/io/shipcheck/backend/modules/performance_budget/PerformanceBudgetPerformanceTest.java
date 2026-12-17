package io.shipcheck.backend.modules.performance_budget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A capture at the frame cap is read and modelled in linear time; a quadratic implementation would not finish in the bound. */
@Tag("unit")
class PerformanceBudgetPerformanceTest {

    @Test
    void givenAFileOfTheMostFramesAllowed_whenReadAndModelled_thenItIsDoneWithinAGenerousBound() {
        StringBuilder text = new StringBuilder(
                "{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1,\"scenes\":[\"a\",\"b\"],\"markers\":[[0,0],[2000000,1]],\"frames\":[");
        for (int i = 0; i < CaptureReader.MAX_FRAMES; i++) {
            text.append(i == 0 ? "" : ",").append("[").append(i * 16L).append(",15]");
        }
        byte[] bytes = text.append("]}").toString().getBytes(StandardCharsets.UTF_8);

        Model model = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            CaptureReader.Result result = CaptureReader.read(bytes);
            assertTrue(result.valid(), result.problems().toString());
            return Model.of(result.capture());
        });

        assertEquals(CaptureReader.MAX_FRAMES, model.scenes().get(0).frames() + model.scenes().get(1).frames());
    }

    @Test
    void givenOneHundredThousandIdenticalFrameRows_whenRead_thenTheyAreRefusedAsTimeOrderInBoundedTime() {
        StringBuilder text = new StringBuilder(
                "{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1,\"scenes\":[\"a\"],\"frames\":[");
        for (int i = 0; i < 100_000; i++) {
            text.append(i == 0 ? "" : ",").append("[5,10]");
        }
        byte[] bytes = text.append("]}").toString().getBytes(StandardCharsets.UTF_8);

        CaptureReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> CaptureReader.read(bytes));

        assertEquals(21, result.problems().size());
        assertEquals("more_problems", result.problems().get(20).problem().wire());
    }
}
