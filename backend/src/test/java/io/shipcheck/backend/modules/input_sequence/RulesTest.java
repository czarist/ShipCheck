package io.shipcheck.backend.modules.input_sequence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.input_sequence.Recording.Control;
import io.shipcheck.backend.modules.input_sequence.Recording.ControlType;
import io.shipcheck.backend.modules.input_sequence.Recording.Device;
import io.shipcheck.backend.modules.input_sequence.Recording.DeviceKind;
import io.shipcheck.backend.modules.input_sequence.Recording.Rows;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The rules of docs/input-sequence.md 4.2 to 4.7 at the edge of each threshold and of each evidence minimum: just
 * below, at and above, on recordings built row by row from the contract text (the reference model of
 * {@link RulesReferenceTest} covers the combinations; this class names each edge).
 */
class RulesTest {

    private static final Thresholds DEFAULTS = Thresholds.defaults();
    private static final int PAD = 0;
    private static final int MOUSE = 1;
    private static final int KEYBOARD = 2;
    private static final int LEFT_X = 0;
    private static final int LEFT_Y = 1;
    private static final int TRIGGER = 2;
    private static final int BUTTON = 3;
    private static final long HOLD = 250_000L;

    private static List<Device> devices() {
        return List.of(
                new Device(
                        "pad",
                        DeviceKind.GAMEPAD,
                        List.of(
                                new Control("left_x", ControlType.AXIS, "left"),
                                new Control("left_y", ControlType.AXIS, "left"),
                                new Control("trigger_r", ControlType.TRIGGER, null),
                                new Control("button_a", ControlType.BUTTON, null))),
                new Device(
                        "mouse",
                        DeviceKind.MOUSE,
                        List.of(new Control("left", ControlType.BUTTON, null), new Control("wheel", ControlType.AXIS, null))),
                new Device("keyboard", DeviceKind.KEYBOARD, List.of(new Control("space", ControlType.BUTTON, null))));
    }

    /** A recording built row by row; the rows are put in time order (stable) when it is run. */
    private static final class Script {
        private final List<long[]> events = new ArrayList<>();
        private final List<long[]> applied = new ArrayList<>();

        Script event(int d, int c, long t, long v) {
            events.add(new long[] {t, d, c, v});
            return this;
        }

        Script applied(int d, int c, long t, long v) {
            applied.add(new long[] {t, d, c, v});
            return this;
        }

        private static Rows rows(List<long[]> list) {
            List<long[]> sorted = new ArrayList<>(list);
            sorted.sort(Comparator.comparingLong(row -> row[0]));
            Rows rows = new Rows();
            for (long[] row : sorted) {
                rows.add(row[0], (int) row[1], (int) row[2], (int) row[3]);
            }
            return rows;
        }

        Recording recording() {
            return new Recording(null, null, devices(), rows(events), rows(applied));
        }

        Rules.Analysis run() throws InterruptedException {
            return run(DEFAULTS);
        }

        Rules.Analysis run(Thresholds thresholds) throws InterruptedException {
            return Rules.analyze(recording(), thresholds, () -> false);
        }
    }

    /**
     * Holds of {@code {raw, applied, samples}}: each starts where the one before ends and lasts {@code (samples + 1) * 250 ms},
     * so it gives exactly that many steady samples (4.2: at {@code k * 250 ms} from {@code k = 1}); a last row at the end keeps
     * the last hold that long.
     */
    private static Script holds(Script script, int d, int c, long[]... holds) {
        long t = 0;
        for (long[] hold : holds) {
            script.event(d, c, t, hold[0]).applied(d, c, t, hold[1]);
            t += (hold[2] + 1) * HOLD;
        }
        script.event(d, c, t - 1, holds[holds.length - 1][0]);
        return script;
    }

    /** Five holds of 4 samples (20 pairs with an input) with {@code ignored} the largest raw value the game answers with 0. */
    private static long[][] deadZoneHolds(long ignored, int lastSamples) {
        return new long[][] {
            {ignored, 0, 4},
            {ignored + 30_000, 100_000, 4},
            {500_000, 500_000, 4},
            {700_000, 700_000, 4},
            {900_000, 900_000, lastSamples}
        };
    }

    private static Rules.Finding only(Rules.Analysis analysis, String code) {
        List<Rules.Finding> found = analysis.findings().stream().filter(f -> f.code().equals(code)).toList();
        assertTrue(found.size() <= 1, "one finding per control: " + found);
        return found.isEmpty() ? null : found.get(0);
    }

    private static List<String> codes(Rules.Analysis analysis) {
        return analysis.findings().stream().map(Rules.Finding::code).toList();
    }

    /** {@code latencies.length} presses two seconds apart, each answered after its latency in microseconds (-1: never). */
    private static Script presses(int d, int c, long... latencies) {
        Script script = new Script();
        for (int i = 0; i < latencies.length; i++) {
            long t = i * 2_000_000L;
            script.event(d, c, t, 1_000_000).event(d, c, t + 1_000_000, 0);
            if (latencies[i] >= 0) {
                script.applied(d, c, t + latencies[i], 1_000_000);
            }
            script.applied(d, c, t + 1_500_000, 0);
        }
        return script;
    }

    private static long[] same(int count, long latency) {
        long[] latencies = new long[count];
        java.util.Arrays.fill(latencies, latency);
        return latencies;
    }

    // ---- the response (4.5) ----------------------------------------------------------------------------

    static Stream<Arguments> slowResponses() {
        return Stream.of(
                Arguments.of(100_000L, null, 100L),
                Arguments.of(100_499L, null, 100L),
                Arguments.of(100_500L, Severity.MEDIUM, 101L),
                Arguments.of(200_000L, Severity.MEDIUM, 200L),
                Arguments.of(200_499L, Severity.MEDIUM, 200L),
                Arguments.of(200_500L, Severity.HIGH, 201L),
                Arguments.of(500_000L, Severity.HIGH, 500L));
    }

    @ParameterizedTest
    @MethodSource("slowResponses")
    void givenTwentyAnswersOfTheSameLatency_whenJudged_thenResponseSlowIsAboveTheRoundedMaximumAndHighAboveTwiceIt(
            long latency, Severity severity, long p95) throws Exception {
        Rules.Analysis analysis = presses(PAD, BUTTON, same(20, latency)).run();

        Rules.Stats stats = analysis.stats(PAD, BUTTON);
        assertEquals(new Rules.Response(20, 0, p95, p95), stats.response);
        Rules.Finding finding = only(analysis, Rules.RESPONSE_SLOW);
        if (severity == null) {
            assertNull(finding);
        } else {
            assertEquals(severity, finding.severity());
            assertEquals(
                    Map.of("deviceId", "pad", "controlName", "button_a", "responseP95Ms", p95, "maxResponseMs", 100L), finding.params());
        }
    }

    @Test
    void givenTwentyAnswersWhoseNineteenthIsTheSlowestButOne_whenJudged_thenTheNearestRankIsTheNineteenth() throws Exception {
        long[] latencies = same(20, 10_000);
        latencies[18] = 100_000;
        latencies[19] = 400_000;
        Rules.Analysis within = presses(PAD, BUTTON, latencies).run();
        assertEquals(10L, within.stats(PAD, BUTTON).response.p50Ms());
        assertEquals(100L, within.stats(PAD, BUTTON).response.p95Ms());
        assertNull(only(within, Rules.RESPONSE_SLOW));

        latencies[18] = 101_000;
        Rules.Finding finding = only(presses(PAD, BUTTON, latencies).run(), Rules.RESPONSE_SLOW);
        assertEquals(101L, finding.params().get("responseP95Ms"));
    }

    @Test
    void givenTheSortedLatenciesOfANineteenAndOfAFive_whenJudged_thenTheRankIsTheCeilingOfThePercentile() throws Exception {
        long[] nineteen = new long[19];
        for (int i = 0; i < nineteen.length; i++) {
            nineteen[i] = (i + 1) * 10_000L;
        }
        Rules.Response response = presses(PAD, BUTTON, nineteen).run().stats(PAD, BUTTON).response;
        assertEquals(100L, response.p50Ms(), "ceil(50 * 19 / 100) = 10th of 19");
        assertEquals(190L, response.p95Ms(), "ceil(95 * 19 / 100) = 19th of 19");

        Rules.Response five = presses(PAD, BUTTON, 50_000, 10_000, 40_000, 20_000, 30_000).run().stats(PAD, BUTTON).response;
        assertEquals(30L, five.p50Ms());
        assertEquals(50L, five.p95Ms());
    }

    @Test
    void givenFourAndFiveAnsweredOnsets_whenJudged_thenThePercentilesNeedFive() throws Exception {
        Rules.Response four = presses(PAD, BUTTON, same(4, 50_000)).run().stats(PAD, BUTTON).response;
        assertEquals(new Rules.Response(4, 0, null, null), four);

        Rules.Response five = presses(PAD, BUTTON, same(5, 50_000)).run().stats(PAD, BUTTON).response;
        assertEquals(new Rules.Response(5, 0, 50L, 50L), five);
    }

    @Test
    void givenALatencyOfExactlyHalfASecondAndOneMicrosecondMore_whenJudged_thenTheFirstIsAnsweredAndTheSecondIsNot() throws Exception {
        Rules.Response at = presses(PAD, BUTTON, same(6, 500_000)).run().stats(PAD, BUTTON).response;
        assertEquals(new Rules.Response(6, 0, 500L, 500L), at);

        Rules.Response over = presses(PAD, BUTTON, same(6, 500_001)).run().stats(PAD, BUTTON).response;
        assertEquals(new Rules.Response(6, 6, null, null), over);
    }

    static Stream<Arguments> unansweredMixes() {
        // answered, unanswered, expected finding
        return Stream.of(
                Arguments.of(8, 2, true),
                Arguments.of(9, 1, false),
                Arguments.of(17, 3, false),
                Arguments.of(16, 4, true),
                Arguments.of(0, 5, true),
                Arguments.of(0, 4, false),
                Arguments.of(3, 2, true),
                Arguments.of(4, 1, true),
                Arguments.of(5, 0, false));
    }

    @ParameterizedTest
    @MethodSource("unansweredMixes")
    void givenAnsweredAndUnansweredOnsets_whenJudged_thenInputIgnoredNeedsFiveOnsetsAndTwoHundredPermille(
            int answered, int unanswered, boolean finding) throws Exception {
        long[] latencies = new long[answered + unanswered];
        for (int i = 0; i < latencies.length; i++) {
            latencies[i] = i < unanswered ? -1 : 20_000;
        }
        Rules.Analysis analysis = presses(PAD, TRIGGER, latencies).run();

        assertEquals(answered + unanswered, analysis.stats(PAD, TRIGGER).response.onsets());
        assertEquals(unanswered, analysis.stats(PAD, TRIGGER).response.unanswered());
        Rules.Finding found = only(analysis, Rules.INPUT_IGNORED);
        if (finding) {
            assertEquals(Severity.HIGH, found.severity());
            assertEquals(
                    Map.of("deviceId", "pad", "controlName", "trigger_r", "onsets", (long) (answered + unanswered), "unansweredOnsets",
                            (long) unanswered, "maxUnansweredPermille", 200L),
                    found.params());
        } else {
            assertNull(found);
        }
    }

    @Test
    void givenAValueJustBelowTheOnsetAndAPredecessorAtTheRestLimit_whenJudged_thenOnlyAStepFromRestIsAnOnset() throws Exception {
        // 499999 is not a step; 500000 after 99999 is; 500000 after 100000 is not (the control was not at rest)
        Script below = new Script().event(PAD, BUTTON, 0, 0).event(PAD, BUTTON, 1_000_000, 499_999).applied(PAD, BUTTON, 0, 0);
        assertNull(below.run().stats(PAD, BUTTON).response);

        Script atRest = new Script().event(PAD, BUTTON, 0, 99_999).event(PAD, BUTTON, 1_000_000, 500_000).applied(PAD, BUTTON, 0, 0);
        assertEquals(new Rules.Response(1, 1, null, null), atRest.run().stats(PAD, BUTTON).response);

        Script moving = new Script().event(PAD, BUTTON, 0, 100_000).event(PAD, BUTTON, 1_000_000, 500_000).applied(PAD, BUTTON, 0, 0);
        assertNull(moving.run().stats(PAD, BUTTON).response);

        Script first = new Script().event(PAD, BUTTON, 0, 500_000).applied(PAD, BUTTON, 0, 0);
        assertEquals(new Rules.Response(1, 1, null, null), first.run().stats(PAD, BUTTON).response, "a first row is an onset");
    }

    @Test
    void givenAnAnswerAlreadyUpAtTheOnset_whenJudged_thenTheOnsetIsNotMeasured() throws Exception {
        Script up = new Script().event(PAD, BUTTON, 1_000_000, 1_000_000).applied(PAD, BUTTON, 0, 100_000);
        assertNull(up.run().stats(PAD, BUTTON).response, "an applied row in force with 100000 or more: unmeasured");

        Script almost = new Script().event(PAD, BUTTON, 1_000_000, 1_000_000).applied(PAD, BUTTON, 0, 99_999);
        assertEquals(new Rules.Response(1, 1, null, null), almost.run().stats(PAD, BUTTON).response);

        // the row in force at t is the last one at or before t: a row at the instant of the onset is already up
        Script atTheSameTime = new Script().event(PAD, BUTTON, 1_000_000, 1_000_000).applied(PAD, BUTTON, 1_000_000, 100_000);
        assertNull(atTheSameTime.run().stats(PAD, BUTTON).response);

        Script aMicrosecondLater = new Script().event(PAD, BUTTON, 1_000_000, 1_000_000).applied(PAD, BUTTON, 1_000_001, 100_000);
        assertEquals(new Rules.Response(1, 0, null, null), aMicrosecondLater.run().stats(PAD, BUTTON).response);
    }

    @Test
    void givenAnAnswerBelowTheActiveLimit_whenJudged_thenOnlyAnAnswerFromTenPercentCounts() throws Exception {
        Script script = new Script().event(PAD, BUTTON, 0, 1_000_000)
                .applied(PAD, BUTTON, 10_000, 99_999)
                .applied(PAD, BUTTON, 30_000, -100_000);

        assertEquals(new Rules.Response(1, 0, null, null), script.run().stats(PAD, BUTTON).response);
        // answered at 30 ms, by the magnitude of a negative value
        Script late = new Script().event(PAD, BUTTON, 0, 1_000_000)
                .applied(PAD, BUTTON, 10_000, 99_999)
                .applied(PAD, BUTTON, 600_000, 100_000);
        assertEquals(new Rules.Response(1, 1, null, null), late.run().stats(PAD, BUTTON).response);
    }

    @Test
    void givenNoAppliedRowsForTheControl_whenJudged_thenThereIsNoResponseAndNoFinding() throws Exception {
        Script script = presses(PAD, BUTTON, same(10, 20_000));
        script.applied.removeIf(row -> true);
        script.applied(PAD, TRIGGER, 0, 0);

        Rules.Analysis analysis = script.run();

        assertNull(analysis.stats(PAD, BUTTON).response);
        assertEquals(List.of(), analysis.findings());
    }

    @Test
    void givenAMouseAndAKeyboard_whenJudged_thenTheResponseRuleRunsOnThemAndNothingElseDoes() throws Exception {
        Script script = presses(MOUSE, 0, same(10, 300_000));
        Script keyboard = presses(KEYBOARD, 0, -1, -1, -1, -1, -1, 10_000);
        script.events.addAll(keyboard.events);
        script.applied.addAll(keyboard.applied);
        // a mouse axis with plenty of rows and a game that ignores the small ones: no reach, no dead zone
        for (int i = 0; i < 60; i++) {
            long v = (i % 2 == 0 ? 1 : -1) * (i * 15_000L % 1_000_000);
            script.event(MOUSE, 1, i * HOLD, v).applied(MOUSE, 1, i * HOLD, Math.abs(v) < 400_000 ? 0 : v);
        }

        Rules.Analysis analysis = script.run();

        assertEquals(List.of(Rules.RESPONSE_SLOW, Rules.INPUT_IGNORED), codes(analysis));
        Rules.Finding slow = only(analysis, Rules.RESPONSE_SLOW);
        assertEquals("mouse", slow.params().get("deviceId"));
        assertEquals("left", slow.params().get("controlName"));
        assertEquals(300L, slow.params().get("responseP95Ms"));
        assertEquals(Severity.HIGH, slow.severity());
        Rules.Finding ignored = only(analysis, Rules.INPUT_IGNORED);
        assertEquals("keyboard", ignored.params().get("deviceId"));
        assertEquals(6L, ignored.params().get("onsets"));
        assertEquals(5L, ignored.params().get("unansweredOnsets"));

        Rules.Stats wheel = analysis.stats(MOUSE, 1);
        assertNull(wheel.reachPositive);
        assertNull(wheel.reachNegative);
        assertNull(wheel.steadySamples);
        assertNull(wheel.deadZone);
        assertNull(wheel.curve);
    }

    // ---- axis consistency (4.3) --------------------------------------------------------------------------

    /** {@code positive} rows of {@code positiveValue}'s magnitude and {@code negative} of the negative side, 1 ms apart. */
    private static Script axis(Script script, int c, int positive, long positiveMax, int negative, long negativeMax, long active) {
        long t = script.events.size() * 1_000L;
        for (int i = 0; i < positive; i++) {
            script.event(PAD, c, t++ * 1_000, i == 0 ? positiveMax : active);
        }
        for (int i = 0; i < negative; i++) {
            script.event(PAD, c, t++ * 1_000, i == 0 ? -negativeMax : -active);
        }
        return script;
    }

    static Stream<Arguments> asymmetries() {
        // positive reach, negative reach, expected finding
        return Stream.of(
                Arguments.of(900_000L, 800_000L, false),
                Arguments.of(900_999L, 800_000L, false),
                Arguments.of(901_000L, 800_000L, true),
                Arguments.of(800_000L, 901_000L, true),
                Arguments.of(1_000_000L, 1_000_000L, false));
    }

    @ParameterizedTest
    @MethodSource("asymmetries")
    void givenTwoReaches_whenJudged_thenAsymmetryIsTheDifferenceOfTheTruncatedPermilleAboveTheMaximum(long positive, long negative, boolean finding)
            throws Exception {
        Rules.Analysis analysis = axis(new Script(), LEFT_X, 20, positive, 20, negative, 500_000).run();

        Rules.Stats stats = analysis.stats(PAD, LEFT_X);
        assertEquals(positive / 1000, stats.reachPositive);
        assertEquals(negative / 1000, stats.reachNegative);
        Rules.Finding found = only(analysis, Rules.AXIS_ASYMMETRIC);
        if (finding) {
            assertEquals(Severity.LOW, found.severity());
            assertEquals(
                    Map.of("deviceId", "pad", "controlName", "left_x", "reachPositivePermille", positive / 1000,
                            "reachNegativePermille", negative / 1000, "maxAsymmetryPermille", 100L),
                    found.params());
        } else {
            assertNull(found);
        }
    }

    @Test
    void givenNineteenAndTwentyActiveRowsInADirection_whenJudged_thenTwentyIsTheEvidence() throws Exception {
        Rules.Analysis nineteen = axis(new Script(), LEFT_X, 20, 1_000_000, 19, 500_000, 500_000).run();
        assertNull(only(nineteen, Rules.AXIS_ASYMMETRIC));
        assertEquals(500L, nineteen.stats(PAD, LEFT_X).reachNegative, "the reach is still reported");

        Rules.Analysis twenty = axis(new Script(), LEFT_X, 20, 1_000_000, 20, 500_000, 500_000).run();
        assertNotNull(only(twenty, Rules.AXIS_ASYMMETRIC));
    }

    @Test
    void givenRowsJustBelowTheActiveLimit_whenJudged_thenTheyAreNotEvidence() throws Exception {
        // the first row of each side is the maximum (active); the other 19 are 99999: only 1 + 0 active rows
        Rules.Analysis analysis = axis(new Script(), LEFT_X, 20, 1_000_000, 20, 500_000, 99_999).run();

        assertNull(only(analysis, Rules.AXIS_ASYMMETRIC));
        assertEquals(1000L, analysis.stats(PAD, LEFT_X).reachPositive, "the reach is still reported");
        assertEquals(500L, analysis.stats(PAD, LEFT_X).reachNegative);
    }

    @Test
    void givenATriggerAndAButton_whenJudged_thenOnlyTheTriggerHasAReachAndNeitherHasAnAsymmetry() throws Exception {
        Script script = new Script();
        for (int i = 0; i < 40; i++) {
            script.event(PAD, TRIGGER, i * 1_000L, i % 2 == 0 ? 1_000_000 : 300_000).event(PAD, BUTTON, i * 1_000L, i % 2);
        }

        Rules.Analysis analysis = script.run();

        assertEquals(1000L, analysis.stats(PAD, TRIGGER).reachPositive);
        assertNull(analysis.stats(PAD, TRIGGER).reachNegative);
        assertNull(analysis.stats(PAD, BUTTON).reachPositive);
        assertNull(analysis.stats(PAD, BUTTON).reachNegative);
        assertNull(analysis.stats(PAD, BUTTON).curve);
        assertEquals(List.of(), analysis.findings());
    }

    static Stream<Arguments> axisGaps() {
        // reach of x, reach of y in millionths, expected finding
        return Stream.of(
                Arguments.of(1_000_000L, 850_000L, false),
                Arguments.of(1_000_000L, 849_999L, true),
                Arguments.of(849_999L, 1_000_000L, true),
                Arguments.of(600_000L, 600_000L, false));
    }

    @ParameterizedTest
    @MethodSource("axisGaps")
    void givenTwoAxesOfAStick_whenJudged_thenTheGapOfTheirReachesIsBoundedBy150(long x, long y, boolean finding) throws Exception {
        Script script = new Script();
        axis(script, LEFT_X, 20, x, 0, 0, 500_000);
        axis(script, LEFT_Y, 20, y, 0, 0, 500_000);

        Rules.Finding found = only(script.run(), Rules.AXES_RANGE_MISMATCH);

        if (finding) {
            assertEquals(Severity.LOW, found.severity());
            assertEquals(
                    Map.of("deviceId", "pad", "stickName", "left", "xReachPermille", x / 1000, "yReachPermille", y / 1000,
                            "maxAxisGapPermille", 150L),
                    found.params());
        } else {
            assertNull(found);
        }
    }

    @Test
    void givenAStickWhoseAxisHasFewerThanTwentyActiveRows_whenJudged_thenThereIsNoGapFinding() throws Exception {
        Script script = new Script();
        axis(script, LEFT_X, 20, 1_000_000, 0, 0, 500_000);
        axis(script, LEFT_Y, 19, 300_000, 0, 0, 500_000);
        assertNull(only(script.run(), Rules.AXES_RANGE_MISMATCH));

        axis(script, LEFT_Y, 1, 300_000, 0, 0, 500_000);
        assertNotNull(only(script.run(), Rules.AXES_RANGE_MISMATCH));
    }

    @Test
    void givenAStickWhoseReachIsOnTheNegativeSide_whenJudged_thenTheReachIsTheLargerOfTheTwoDirections() throws Exception {
        Script script = new Script();
        axis(script, LEFT_X, 10, 500_000, 10, 1_000_000, 500_000);
        axis(script, LEFT_Y, 10, 700_000, 10, 500_000, 500_000);

        Rules.Finding found = only(script.run(), Rules.AXES_RANGE_MISMATCH);

        assertEquals(1000L, found.params().get("xReachPermille"));
        assertEquals(700L, found.params().get("yReachPermille"));
    }

    // ---- the dead zone (4.4) ---------------------------------------------------------------------------------

    static Stream<Arguments> deadZones() {
        // the largest raw value the game ignores (millionths), the finding
        return Stream.of(
                Arguments.of(50_000L, null, 50L),
                Arguments.of(150_999L, null, 150L),
                Arguments.of(151_000L, Severity.MEDIUM, 151L),
                Arguments.of(250_999L, Severity.MEDIUM, 250L),
                Arguments.of(251_000L, Severity.HIGH, 251L),
                Arguments.of(600_000L, Severity.HIGH, 600L));
    }

    @ParameterizedTest
    @MethodSource("deadZones")
    void givenAnIgnoredInput_whenJudged_thenTheDeadZoneIsTheTruncatedPermilleAndLargeAboveTheMaximum(long ignored, Severity severity, long permille)
            throws Exception {
        Rules.Analysis analysis = holds(new Script(), PAD, LEFT_X, deadZoneHoldsWithRoom(ignored)).run();

        assertEquals(permille, analysis.stats(PAD, LEFT_X).deadZone);
        Rules.Finding found = only(analysis, Rules.DEAD_ZONE_LARGE);
        if (severity == null) {
            assertNull(found);
        } else {
            assertEquals(severity, found.severity());
            assertEquals(
                    Map.of("deviceId", "pad", "controlName", "left_x", "deadZonePermille", permille, "maxDeadZonePermille", 150L),
                    found.params());
        }
    }

    /** As {@link #deadZoneHolds} but with the next answered value 30 percent points above, whatever the ignored one. */
    private static long[][] deadZoneHoldsWithRoom(long ignored) {
        return ignored > 500_000
                ? new long[][] {{ignored, 0, 4}, {ignored + 30_000, 100_000, 4}, {900_000, 900_000, 4}, {970_000, 970_000, 4}, {1_000_000, 1_000_000, 4}}
                : deadZoneHolds(ignored, 4);
    }

    @Test
    void givenCustomThresholds_whenJudged_thenTheyAreTheOnesApplied() throws Exception {
        Thresholds thresholds = new Thresholds(100, 120, 50, 100, 150, 50, 100, 200);
        Script script = holds(new Script(), PAD, LEFT_X, deadZoneHolds(100_999, 4));
        assertNull(only(script.run(thresholds), Rules.DEAD_ZONE_LARGE));

        Script over = holds(new Script(), PAD, LEFT_X, deadZoneHolds(101_000, 4));
        Rules.Finding medium = only(over.run(thresholds), Rules.DEAD_ZONE_LARGE);
        assertEquals(Severity.MEDIUM, medium.severity());
        assertEquals(100L, medium.params().get("maxDeadZonePermille"));

        Script severe = holds(new Script(), PAD, LEFT_X, deadZoneHolds(121_000, 4));
        assertEquals(Severity.HIGH, only(severe.run(thresholds), Rules.DEAD_ZONE_LARGE).severity());
    }

    @Test
    void givenNegativeValues_whenJudged_thenTheDeadZoneIsOfTheMagnitudes() throws Exception {
        long[][] holds = deadZoneHolds(200_000, 4);
        for (long[] hold : holds) {
            hold[0] = -hold[0];
            hold[1] = -hold[1];
        }
        Rules.Analysis analysis = holds(new Script(), PAD, LEFT_X, holds).run();

        assertEquals(200L, analysis.stats(PAD, LEFT_X).deadZone);
        assertEquals(Severity.MEDIUM, only(analysis, Rules.DEAD_ZONE_LARGE).severity());
    }

    @Test
    void givenNineteenAndTwentyPairsWithAnInput_whenJudged_thenTwentyIsTheEvidence() throws Exception {
        Rules.Analysis nineteen = holds(new Script(), PAD, LEFT_X, deadZoneHolds(200_000, 3)).run();
        Rules.Stats few = nineteen.stats(PAD, LEFT_X);
        assertEquals(19L, few.steadySamples);
        assertNull(few.deadZone);
        assertNull(few.curve);
        assertEquals(List.of(), nineteen.findings());

        Rules.Analysis twenty = holds(new Script(), PAD, LEFT_X, deadZoneHolds(200_000, 4)).run();
        assertEquals(20L, twenty.stats(PAD, LEFT_X).steadySamples);
        assertEquals(200L, twenty.stats(PAD, LEFT_X).deadZone);
        assertEquals(16, twenty.stats(PAD, LEFT_X).curve.size());
    }

    @Test
    void givenPairsAtRest_whenCounted_thenTheyAreNotEvidenceOfAnInput() throws Exception {
        // the ten rows at rest are one hold (40 samples, the cap) and three holds of 4 samples have an input: 12 pairs
        Script script = new Script();
        long t = 0;
        for (int i = 0; i < 13; i++) {
            long raw = i < 10 ? 0 : 400_000 + (i - 10) * 100_000L;
            script.event(PAD, LEFT_X, t, raw).applied(PAD, LEFT_X, t, raw);
            t += 5 * HOLD;
        }
        script.event(PAD, LEFT_X, t - 1, 600_000);

        Rules.Stats stats = script.run().stats(PAD, LEFT_X);

        assertEquals(52L, stats.steadySamples);
        assertNull(stats.curve, "12 pairs with an input are not 20");
        assertNull(stats.deadZone);
    }

    @Test
    void givenTheGameNeverAnswersASteadyInput_whenJudged_thenTheCurveIsKnownAndTheDeadZoneIsNot() throws Exception {
        long[][] holds = {{200_000, 0, 5}, {400_000, 0, 5}, {600_000, 0, 5}, {800_000, 0, 5}};
        Rules.Stats stats = holds(new Script(), PAD, LEFT_X, holds).run().stats(PAD, LEFT_X);

        assertNull(stats.deadZone, "there is no lowest answered value to bound the dead zone from above");
        assertNotNull(stats.curve);
        assertEquals(Long.valueOf(0), stats.curve.get(3));
        assertNull(stats.curve.get(0), "no pair in the first bucket");
    }

    static Stream<Arguments> leaks() {
        // the third value, the samples of the three holds, expected leak
        return Stream.of(
                Arguments.of(50_000L, 4, 3, 3, 50L),
                Arguments.of(50_000L, 4, 3, 2, -1L),
                Arguments.of(50_001L, 4, 3, 3, -1L),
                Arguments.of(49_999L, 4, 3, 3, 49L),
                Arguments.of(50_000L, 10, 0, 0, 5L));
    }

    @ParameterizedTest
    @MethodSource("leaks")
    void givenAnswersToInputAtRestNoise_whenJudged_thenDeadZoneSmallNeedsTenOfThem(long third, int s1, int s2, int s3, long leak) throws Exception {
        long[][] holds = {
            {5_000, 2_500, s1}, {27_000, 13_500, s2}, {third, third / 2, s3}, {500_000, 500_000, 4}, {700_000, 700_000, 4}, {900_000, 900_000, 4},
            {1_000_000, 1_000_000, 4}
        };
        long[][] used = java.util.Arrays.stream(holds).filter(hold -> hold[2] > 0).toArray(long[][]::new);

        Rules.Analysis analysis = holds(new Script(), PAD, LEFT_X, used).run();

        Rules.Finding found = only(analysis, Rules.DEAD_ZONE_SMALL);
        if (leak < 0) {
            assertNull(found);
        } else {
            assertEquals(Severity.MEDIUM, found.severity());
            assertEquals(
                    Map.of("deviceId", "pad", "controlName", "left_x", "leakPermille", leak, "restNoisePermille", 50L), found.params());
        }
        assertEquals(0L, analysis.stats(PAD, LEFT_X).deadZone, "the game answers from the smallest input: no dead zone");
    }

    static Stream<Arguments> restNoises() {
        // the property, the second resting value (millionths), the leak that is reported (-1: no finding)
        return Stream.of(
                Arguments.of(30, 29_999L, 29L),
                Arguments.of(30, 30_000L, 30L),
                Arguments.of(30, 30_001L, -1L),
                Arguments.of(30, 49_999L, -1L), // under the default of 50 it would be a leak
                Arguments.of(80, 79_999L, 79L),
                Arguments.of(80, 80_000L, 80L),
                Arguments.of(80, 80_001L, -1L),
                Arguments.of(80, 50_001L, 50L)); // over the default of 50 it would not be a leak
    }

    @ParameterizedTest
    @MethodSource("restNoises")
    void givenANonDefaultRestNoise_whenJudged_thenTheLeakIsJudgedAgainstItAndTheFindingNamesIt(int noise, long second, long leak) throws Exception {
        // two resting values with 5 samples each, so that the leaked pairs are 10 when both are within the noise
        long[][] holds = {
            {5_000, 2_500, 5}, {second, second / 2, 5}, {500_000, 500_000, 4}, {700_000, 700_000, 4}, {900_000, 900_000, 4}
        };
        Thresholds thresholds = new Thresholds(150, 250, noise, 100, 150, 50, 100, 200);

        Rules.Finding found = only(holds(new Script(), PAD, LEFT_X, holds).run(thresholds), Rules.DEAD_ZONE_SMALL);

        if (leak < 0) {
            assertNull(found);
        } else {
            assertEquals(Map.of("deviceId", "pad", "controlName", "left_x", "leakPermille", leak, "restNoisePermille", (long) noise), found.params());
        }
    }

    @Test
    void givenAStick_whenTheTwoDeadZonesDifferByTheMaximumAndByOneMore_whenJudged_thenOnlyTheSecondIsAMismatch() throws Exception {
        Script equalToTheMaximum = holds(new Script(), PAD, LEFT_X, deadZoneHolds(100_000, 4));
        holds(equalToTheMaximum, PAD, LEFT_Y, deadZoneHolds(150_000, 4));
        Rules.Analysis within = equalToTheMaximum.run();
        assertNull(only(within, Rules.AXES_DEAD_ZONE_MISMATCH));

        Script over = holds(new Script(), PAD, LEFT_X, deadZoneHolds(100_000, 4));
        holds(over, PAD, LEFT_Y, deadZoneHolds(151_000, 4));
        Rules.Finding found = only(over.run(), Rules.AXES_DEAD_ZONE_MISMATCH);
        assertEquals(Severity.MEDIUM, found.severity());
        assertEquals(
                Map.of("deviceId", "pad", "stickName", "left", "xDeadZonePermille", 100L, "yDeadZonePermille", 151L, "maxDeadZoneGapPermille", 50L),
                found.params());
    }

    @Test
    void givenAStickWithOneUnknownDeadZone_whenJudged_thenThereIsNoMismatch() throws Exception {
        Script script = holds(new Script(), PAD, LEFT_X, deadZoneHolds(100_000, 4));
        holds(script, PAD, LEFT_Y, deadZoneHolds(400_000, 4));
        script.applied.removeIf(row -> row[2] == LEFT_Y); // the game's answer for this axis was not recorded: no pair

        Rules.Analysis analysis = script.run();

        assertNull(analysis.stats(PAD, LEFT_Y).deadZone);
        assertNull(only(analysis, Rules.AXES_DEAD_ZONE_MISMATCH));
    }

    @Test
    void givenATriggerWithADeadZone_whenJudged_thenItIsReportedAsForAnAxis() throws Exception {
        Rules.Analysis analysis = holds(new Script(), PAD, TRIGGER, deadZoneHolds(200_000, 4)).run();

        assertEquals(200L, analysis.stats(PAD, TRIGGER).deadZone);
        assertEquals("trigger_r", only(analysis, Rules.DEAD_ZONE_LARGE).params().get("controlName"));
    }

    @Test
    void givenAButtonAndAKeyboardKey_whenJudged_thenTheyHaveNoDeadZoneNoCurveAndNoReach() throws Exception {
        Script script = holds(new Script(), PAD, BUTTON, deadZoneHolds(200_000, 4));
        holds(script, KEYBOARD, 0, deadZoneHolds(200_000, 4));

        Rules.Analysis analysis = script.run();

        for (Rules.Stats stats : List.of(analysis.stats(PAD, BUTTON), analysis.stats(KEYBOARD, 0))) {
            assertNull(stats.deadZone);
            assertNull(stats.curve);
            assertNull(stats.steadySamples);
            assertNull(stats.reachPositive);
        }
        assertEquals(List.of(), analysis.findings());
    }

    // ---- the holds and the steady samples (4.2) ------------------------------------------------------------

    @Test
    void givenAHoldOfOneHundredSeconds_whenSampled_thenItGivesAtMostFortySamples() throws Exception {
        Script script = new Script().event(PAD, LEFT_X, 0, 500_000).applied(PAD, LEFT_X, 0, 500_000).event(PAD, LEFT_X, 100_000_000, 500_000);

        assertEquals(40L, script.run().stats(PAD, LEFT_X).steadySamples);
    }

    @Test
    void givenAHoldOfNinePointTwoQuadrillionMicroseconds_whenSampled_thenItIsCappedWithoutOverflow() throws Exception {
        long end = 1L << 53;
        Script script = new Script().event(PAD, LEFT_X, 0, 500_000).applied(PAD, LEFT_X, 0, 400_000).event(PAD, LEFT_X, end, 500_000);

        Rules.Stats stats = script.run().stats(PAD, LEFT_X);

        assertEquals(40L, stats.steadySamples);
        assertEquals(0L, stats.deadZone, "40 pairs of one value are evidence, and nothing was ignored");
    }

    @Test
    void givenHoldsOfZeroDuration_whenSampled_thenTheyGiveNoSample() throws Exception {
        // rows at one instant are each a hold of no duration, except the last, which lasts one microsecond: no sample
        Script script = new Script();
        for (int i = 0; i < 30; i++) {
            script.event(PAD, LEFT_X, 1_000, 100_000L * (i % 9 + 1) + (i % 2) * 40_000).applied(PAD, LEFT_X, 0, 300_000);
        }

        assertEquals(0L, script.run().stats(PAD, LEFT_X).steadySamples);
    }

    @Test
    void givenSamplesBeforeTheFirstAppliedRow_whenPaired_thenThoseSamplesHaveNoPair() throws Exception {
        // a hold of 8 samples, the game's first row arrives with the 5th sample (1 s): 4 pairs
        Script script = new Script().event(PAD, LEFT_X, 0, 500_000).event(PAD, LEFT_X, 8 * HOLD - 1, 500_000).applied(PAD, LEFT_X, 4 * HOLD, 500_000);

        assertEquals(4L, script.run().stats(PAD, LEFT_X).steadySamples);
    }

    @Test
    void givenValuesWithinTheSteadyBandOfTheFirstRow_whenPartitioned_thenTheyAreOneHold() throws Exception {
        // the band is measured from the first row of the hold: 120000 and 140000 are 20000 apart, so the three rows are one
        // hold of 500 ms (one sample, at 250 ms); 140001 is 20001 apart, so they are two holds of 250 ms (no sample, the
        // sample is taken only while k * 250 ms is under the duration)
        Script joined = new Script().event(PAD, LEFT_X, 0, 120_000).event(PAD, LEFT_X, 250_000, 140_000).event(PAD, LEFT_X, 499_999, 120_000)
                .applied(PAD, LEFT_X, 0, 100_000);
        assertEquals(1L, joined.run().stats(PAD, LEFT_X).steadySamples);

        Script split = new Script().event(PAD, LEFT_X, 0, 120_000).event(PAD, LEFT_X, 250_000, 140_001).event(PAD, LEFT_X, 499_999, 140_001)
                .applied(PAD, LEFT_X, 0, 100_000);
        assertEquals(0L, split.run().stats(PAD, LEFT_X).steadySamples);
    }

    // ---- the work is bounded and can be stopped ------------------------------------------------------------

    @Test
    void givenARunAskedToStop_whenTheRulesRunOnManyRows_thenTheyStopWithAnInterruption() {
        Script script = new Script();
        for (int i = 0; i < 40_000; i++) {
            script.event(PAD, BUTTON, i * 1_000L, i % 2 * 1_000_000L).applied(PAD, BUTTON, i * 1_000L + 10, i % 2 * 1_000_000L);
        }

        assertThrows(InterruptedException.class, () -> Rules.analyze(script.recording(), DEFAULTS, () -> true));
    }

    @Test
    void givenAStopRequestThatIsNeverMade_whenTheRulesRun_thenItWasLookedAtOftenEnough() throws Exception {
        Script script = new Script();
        for (int i = 0; i < 100_000; i++) {
            script.event(PAD, LEFT_X, i * 1_000L, i % 2 * 1_000_000L).applied(PAD, LEFT_X, i * 1_000L + 10, i % 2 * 1_000_000L);
        }
        AtomicInteger looks = new AtomicInteger();

        Rules.analyze(script.recording(), DEFAULTS, () -> {
            looks.incrementAndGet();
            return false;
        });

        assertTrue(looks.get() >= 200_000 / Rules.CHECK_EVERY, "looked at " + looks.get() + " times for 200000 rows");
    }

    @Test
    void givenNoRows_whenJudged_thenThereAreNoStatisticsAndNoFindings() throws Exception {
        Rules.Analysis analysis = new Script().run();

        assertEquals(List.of(), analysis.findings());
        assertNull(analysis.stats(PAD, LEFT_X));
        assertNull(Rules.Analysis.NONE.stats(PAD, LEFT_X));
        assertEquals(List.of(), Rules.Analysis.NONE.findings());
    }

    @Test
    void givenTheSameRecordingTwice_whenJudged_thenTheFindingsAreIdenticalAndInTheSameOrder() throws Exception {
        Script script = holds(new Script(), PAD, LEFT_X, deadZoneHolds(300_000, 4));
        holds(script, PAD, LEFT_Y, deadZoneHolds(100_000, 4));
        script.applied.addAll(presses(PAD, BUTTON, same(10, 300_000)).applied);
        script.events.addAll(presses(PAD, BUTTON, same(10, 300_000)).events);

        List<Rules.Finding> first = script.run().findings();
        List<Rules.Finding> second = script.run().findings();

        assertEquals(first, second);
        assertTrue(first.size() >= 3, first.toString());
    }
}
