package io.shipcheck.backend.modules.session_stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.LongUnaryOperator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A log at the sample caps is read in linear time; a quadratic implementation would not finish in the bound. */
@Tag("unit")
class SessionStabilityPerformanceTest {

    private static final String HEAD = "{\"format\":\"shipcheck.session-stability\",\"formatVersion\":1,"
            + "\"session\":{\"warmupMs\":0},\"resources\":[";

    /** {@code resources} resources of {@code each} samples, one every {@code step} ms, with the value given by {@code value}. */
    private static byte[] log(int resources, int each, long step, LongUnaryOperator value) {
        StringBuilder text = new StringBuilder(HEAD);
        for (int r = 0; r < resources; r++) {
            text.append(r == 0 ? "" : ",")
                    .append("{\"id\":\"r")
                    .append(r)
                    .append("\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[");
            for (int i = 0; i < each; i++) {
                text.append(i == 0 ? "" : ",")
                        .append('[')
                        .append(i * step)
                        .append(',')
                        .append(value.applyAsLong(i))
                        .append(']');
            }
            text.append("]}");
        }
        return text.append("]}").toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void givenALogOfTheMostSamplesAllowed_whenRead_thenItIsDoneWithinAGenerousBound() {
        byte[] bytes = log(4, SessionReader.MAX_RESOURCE_SAMPLES, 1000, i -> i);

        SessionReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> SessionReader.read(bytes));

        assertTrue(result.valid(), result.problems().toString());
        assertEquals(SessionReader.MAX_FILE_SAMPLES, result.log().samplesTotal());
    }

    @Test
    void givenValuesAlternatingBetweenTheExtremes_whenReadAndWindowed_thenItIsDoneWithinAGenerousBound() {
        byte[] bytes = log(1, SessionReader.MAX_RESOURCE_SAMPLES, 1000, i -> i % 2 == 0 ? 0 : SessionReader.MAX_VALUE);

        SessionLog.Window window = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            SessionReader.Result result = SessionReader.read(bytes);
            assertTrue(result.valid(), result.problems().toString());
            return result.log().window(result.log().resources().get(0));
        });

        assertEquals(SessionReader.MAX_RESOURCE_SAMPLES, window.windowSamples());
        assertEquals(32, window.binsFilled());
        assertEquals(0, window.gaps());
    }

    @Test
    void givenOneValueRepeatedAtTheCap_whenRead_thenItIsDoneWithinAGenerousBound() {
        byte[] bytes = log(4, SessionReader.MAX_RESOURCE_SAMPLES, 1, i -> 7);

        SessionReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> SessionReader.read(bytes));

        assertTrue(result.valid(), result.problems().toString());
    }

    @Test
    void givenMoreSamplesThanTheFileCap_whenRead_thenTheyAreRefusedInBoundedTime() {
        byte[] bytes = log(5, SessionReader.MAX_RESOURCE_SAMPLES, 1000, i -> i);

        SessionReader.Result result = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> SessionReader.read(bytes));

        assertEquals(1, result.problems().size());
        assertEquals(SessionProblem.TOO_MANY_ITEMS, result.problems().get(0).problem());
    }
}
