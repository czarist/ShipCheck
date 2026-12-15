package io.shipcheck.backend.module;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The types of the enrichment SPI (docs/module-interface.md, "The enrichment SPI"): what they accept and what they refuse. */
@Tag("unit")
class ReportEnricherTypesTest {

    // ---- ReportFact ------------------------------------------------------------------------------

    @Test
    void aFactLabelIsANameOfUpToFortyLettersDigitsUnderscoresAndDots() {
        for (String label : List.of("build", "group1", "finding20", "a", "a.b_c", "aB9", "a".repeat(40))) {
            assertDoesNotThrow(() -> new ReportFact(label, "value"), label);
        }
        for (String label : List.of("", "Build", "1abc", "_a", ".a", "a-b", "a b", "a".repeat(41), "é")) {
            assertThrows(IllegalArgumentException.class, () -> new ReportFact(label, "value"), label);
        }
        assertThrows(NullPointerException.class, () -> new ReportFact(null, "value"));
        assertThrows(NullPointerException.class, () -> new ReportFact("label", null));
    }

    @Test
    void aFactValueMayBeAnyTextOfAFile() {
        assertEquals("", new ReportFact("path", "").value());
        assertEquals("a\u0007b ‮", new ReportFact("path", "a\u0007b ‮").value());
    }

    // ---- ReportPrompt ----------------------------------------------------------------------------

    @Test
    void anInstructionIdNamesTheModuleTheReportAndTheVersionOfTheText() {
        for (String id : List.of("build_integrity.report/1", "a.b/9", "input_sequence.summary/12")) {
            assertDoesNotThrow(() -> new ReportPrompt(id, "Explain.", List.of()), id);
        }
        for (String id : List.of("", "build_integrity.report", "build_integrity.report/0", "Build.report/1", "x/1", ".report/1",
                "build_integrity.report/01", "build_integrity.report/1\n", "a.".repeat(60) + "b/1")) {
            assertThrows(IllegalArgumentException.class, () -> new ReportPrompt(id, "Explain.", List.of()), id);
        }
        assertThrows(NullPointerException.class, () -> new ReportPrompt(null, "Explain.", List.of()));
    }

    @Test
    void anInstructionIsNotEmptyAndAtMostTwoThousandCharacters() {
        assertDoesNotThrow(() -> new ReportPrompt("a.b/1", "x".repeat(2000), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ReportPrompt("a.b/1", "x".repeat(2001), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ReportPrompt("a.b/1", "", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ReportPrompt("a.b/1", " \n\t", List.of()));
        assertThrows(NullPointerException.class, () -> new ReportPrompt("a.b/1", null, List.of()));
    }

    @Test
    void theFactsOfAPromptAreACopyThatCannotChange() {
        List<ReportFact> facts = new ArrayList<>(List.of(new ReportFact("build", "x")));
        ReportPrompt prompt = new ReportPrompt("a.b/1", "Explain.", facts);

        facts.add(new ReportFact("totals", "y"));

        assertEquals(1, prompt.facts().size());
        assertThrows(UnsupportedOperationException.class, () -> prompt.facts().add(new ReportFact("z", "z")));
    }

    // ---- EnrichmentInput and StoredFinding -------------------------------------------------------

    @Test
    void aResultMayHoldANullMemberAndIsACopyThatCannotChange() {
        Map<String, Object> result = new HashMap<>();
        result.put("manifest", null);
        result.put("expected", 7L);
        EnrichmentInput input = new EnrichmentInput("run", "build_integrity", "0.1.0", result, List.of());

        result.put("expected", 8L);

        assertEquals(7L, input.result().get("expected"));
        assertNull(input.result().get("manifest"));
        assertTrue(input.result().containsKey("manifest"));
        assertThrows(UnsupportedOperationException.class, () -> input.result().put("x", 1));
    }

    @Test
    void anInputWithoutAResultOrFindingsHasEmptyOnes() {
        EnrichmentInput input = new EnrichmentInput("run", "build_integrity", "0.1.0", null, null);

        assertEquals(Map.of(), input.result());
        assertEquals(List.of(), input.findings());
        assertThrows(NullPointerException.class, () -> new EnrichmentInput(null, "m", "0.1.0", null, null));
        assertThrows(NullPointerException.class, () -> new EnrichmentInput("run", null, "0.1.0", null, null));
        assertThrows(NullPointerException.class, () -> new EnrichmentInput("run", "m", null, null, null));
    }

    @Test
    void aStoredFindingMayHaveNoPathLineOrExcerptAndItsParamsAreACopy() {
        Map<String, Object> params = new HashMap<>();
        params.put("fileGroup", "audio");
        StoredFinding finding = new StoredFinding("build_integrity.file_missing", Severity.HIGH, null, null, params, null);

        params.put("fileGroup", "other");

        assertEquals("audio", finding.params().get("fileGroup"));
        assertNull(finding.path());
        assertNull(finding.line());
        assertNull(finding.excerpt());
        assertEquals(Map.of(), new StoredFinding("a.b", Severity.LOW, "p", 3, null, "e").params());
        assertThrows(UnsupportedOperationException.class, () -> finding.params().put("x", 1));
        assertThrows(NullPointerException.class, () -> new StoredFinding(null, Severity.LOW, null, null, null, null));
        assertThrows(NullPointerException.class, () -> new StoredFinding("a.b", null, null, null, null, null));
    }
}
