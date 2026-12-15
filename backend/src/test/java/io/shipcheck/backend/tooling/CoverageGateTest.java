package io.shipcheck.backend.tooling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class CoverageGateTest {

    private static CoverageGate.Result evaluate(String body) throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<!DOCTYPE report PUBLIC \"-//JACOCO//DTD Report 1.1//EN\" \"report.dtd\">"
                + "<report name=\"t\"><package name=\"p\">" + body + "</package></report>";
        return CoverageGate.evaluate(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    /** A method with the given covered and missed lines; it ran when any line is covered. */
    private static String method(int coveredLines, int missedLines) {
        return "<method name=\"m\" desc=\"()V\" line=\"1\">"
                + "<counter type=\"LINE\" missed=\"" + missedLines + "\" covered=\"" + coveredLines + "\"/>"
                + "<counter type=\"METHOD\" missed=\"" + (coveredLines > 0 ? 0 : 1) + "\" covered=\"" + (coveredLines > 0 ? 1 : 0) + "\"/>"
                + "</method>";
    }

    private static String type(String name, int coveredLines, int missedLines, String methods) {
        return "<class name=\"p/" + name + "\">" + methods
                + "<counter type=\"LINE\" missed=\"" + missedLines + "\" covered=\"" + coveredLines + "\"/></class>";
    }

    @Test
    void givenEverythingCovered_whenEvaluated_thenAllMeasuresAreFullAndTheGatePasses() throws Exception {
        CoverageGate.Result result = evaluate(type("A", 10, 0, method(5, 0) + method(5, 0)));

        assertEquals(1.0, result.lines().ratio());
        assertEquals(1.0, result.methods().ratio());
        assertEquals(1.0, result.classes().ratio());
        assertTrue(result.passes());
        assertTrue(result.uncoveredClasses().isEmpty());
    }

    @Test
    void givenLinesJustBelowTheThreshold_whenEvaluated_thenTheGateFails() throws Exception {
        CoverageGate.Result result = evaluate(type("A", 79, 21, method(79, 0) + method(0, 21)));

        assertEquals(0.79, result.lines().ratio(), 1e-9);
        assertFalse(result.lines().passes());
        assertFalse(result.passes());
    }

    @Test
    void givenLinesExactlyAtTheThreshold_whenEvaluated_thenTheLineMeasurePasses() throws Exception {
        CoverageGate.Result result = evaluate(type("A", 80, 20, method(80, 0)));

        assertTrue(result.lines().passes());
    }

    @Test
    void givenAMethodWithOneMissedLine_whenEvaluated_thenItIsNotFullyCovered() throws Exception {
        CoverageGate.Result result = evaluate(type("A", 9, 1, method(9, 1)));

        assertEquals(0, result.methods().covered());
        assertEquals(1, result.methods().total());
        assertFalse(result.methods().passes());
        assertTrue(result.lines().passes());
    }

    @Test
    void givenAClassWhereOnlyOneMethodOfFourIsFullyCovered_whenEvaluated_thenTheClassIsNotCovered() throws Exception {
        CoverageGate.Result result =
                evaluate(type("Weak", 4, 6, method(4, 0) + method(0, 2) + method(0, 2) + method(0, 2)));

        assertEquals(0, result.classes().covered());
        assertEquals(1, result.classes().total());
        assertEquals(1, result.uncoveredClasses().size());
        assertTrue(result.uncoveredClasses().get(0).startsWith("p.Weak"));
    }

    @Test
    void givenAClassWhoseMethodsNeverRan_whenEvaluated_thenTheClassIsNotCoveredEvenWithoutLines() throws Exception {
        String noLines = "<method name=\"m\" desc=\"()V\" line=\"1\">"
                + "<counter type=\"METHOD\" missed=\"1\" covered=\"0\"/></method>";

        CoverageGate.Result result = evaluate(type("Idle", 0, 0, noLines));

        assertEquals(0, result.classes().covered());
        assertEquals(0, result.methods().covered());
    }

    @Test
    void givenAMethodWithoutLinesThatRan_whenEvaluated_thenItCountsAsCovered() throws Exception {
        String noLines = "<method name=\"m\" desc=\"()V\" line=\"1\">"
                + "<counter type=\"METHOD\" missed=\"0\" covered=\"1\"/></method>";

        CoverageGate.Result result = evaluate(type("Marker", 0, 0, noLines));

        assertEquals(1, result.methods().covered());
        assertEquals(1, result.classes().covered());
    }

    @Test
    void givenAnInterfaceWithoutCode_whenEvaluated_thenItIsNotCountedAsAClass() throws Exception {
        CoverageGate.Result result = evaluate(type("Contract", 0, 0, "") + type("Real", 4, 0, method(4, 0)));

        assertEquals(1, result.classes().total());
        assertEquals(1, result.classes().covered());
        assertTrue(result.uncoveredClasses().isEmpty());
    }

    @Test
    void givenAReportWithNoClasses_whenEvaluated_thenNothingFails() throws Exception {
        assertTrue(evaluate("").passes());
    }

    @Test
    void givenAResult_whenReported_thenEveryMeasureAndTheVerdictAreShown() throws Exception {
        String text = CoverageGate.report(evaluate(type("A", 70, 30, method(70, 30))));

        assertTrue(text.contains("lines"));
        assertTrue(text.contains("methods"));
        assertTrue(text.contains("classes"));
        assertTrue(text.contains("BELOW THE GATE"));
        assertTrue(text.contains("coverage gate: FAILED"));
        assertTrue(text.contains("p.A"));
        assertTrue(CoverageGate.report(evaluate(type("B", 10, 0, method(10, 0)))).contains("coverage gate: passed"));
    }
}
