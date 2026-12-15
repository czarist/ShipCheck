package io.shipcheck.backend.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ai.AiAnalysisService;
import io.shipcheck.backend.ai.AiPreview;
import io.shipcheck.backend.ai.AiPrompt;
import io.shipcheck.backend.ai.AiTestKit;
import io.shipcheck.backend.ai.FakeWire;
import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.model.AiReportRepository;
import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.StoredFinding;
import io.shipcheck.backend.modules.build_integrity.BuildIntegrityModule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The core's half of the enrichment SPI: which modules can write a report, how the module's prompt becomes the
 * {@link AiPrompt}, and that the prompt of the worst case of Build Integrity fits the caps of the AI service or says it was
 * cut (docs/manifest.md, section 6, "A test builds the worst case").
 */
@Tag("unit")
class ReportPromptsTest {

    private static final UUID RUN = UUID.fromString("019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f");

    private Optional<EnrichmentInput> stored = Optional.empty();

    private final AiReportRepository repository = new AiReportRepository(null) {
        @Override
        public Optional<EnrichmentInput> load(UUID runId, String moduleId) {
            return stored;
        }
    };

    private final ReportPrompts prompts =
            new ReportPrompts(new ModuleRegistry(List.of(new CoreModule(), new BuildIntegrityModule())), repository);

    private static EnrichmentInput input(Map<String, Object> result, List<StoredFinding> findings) {
        return new EnrichmentInput(RUN.toString(), "build_integrity", "0.1.0", result, findings);
    }

    private static StoredFinding finding(String code, String path, Map<String, Object> params) {
        return new StoredFinding(code, Severity.HIGH, path, null, params, null);
    }

    private static Map<String, Object> group(String id, long missing) {
        Map<String, Object> group = new LinkedHashMap<>();
        group.put("id", id);
        group.put("expected", missing);
        group.put("statuses", Map.of("missing", missing));
        return group;
    }

    /** The worst case of the format: 10 groups, 20 findings, every value at its longest. */
    private static EnrichmentInput worstCase(String filler) {
        List<Object> groups = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            groups.add(group(filler.repeat(40) + i, 1_000_000 + i));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("manifestState", "ok");
        result.put("manifest", Map.of("build", Map.of("name", filler.repeat(100), "version", filler.repeat(100), "platform", filler.repeat(100))));
        result.put("expected", 100_000L);
        result.put("statuses", Map.of("missing", 9_999L, "hash_mismatch", 9_999L, "size_mismatch", 9_999L));
        result.put("unexpectedChecked", true);
        result.put("unexpected", 1000L);
        result.put("brokenReferences", 1000L);
        result.put("groups", groups);
        List<StoredFinding> findings = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("expectedSha256", "a".repeat(64));
            params.put("actualSha256", "b".repeat(64));
            params.put("fileGroup", filler.repeat(40));
            findings.add(finding("build_integrity.file_hash_mismatch", filler.repeat(400) + i, params));
        }
        return input(result, findings);
    }

    // ---- which modules can write a report ---------------------------------------------------------------

    @Test
    void givenTheRegisteredModules_whenTheEnricherIsAsked_thenOnlyBuildIntegrityHasOne() {
        assertTrue(prompts.enricher("build_integrity").isPresent());
        assertTrue(prompts.enricher("core").isEmpty());
        assertTrue(prompts.enricher("nope").isEmpty());
        assertTrue(prompts.enricher(null).isEmpty());
    }

    @Test
    void givenNothingToAskAbout_whenAPromptIsBuilt_thenThereIsNone() {
        stored = Optional.of(input(Map.of(), List.of()));

        assertTrue(prompts.build(RUN, "core").isEmpty(), "a module without an enrichment asks nothing");
        assertTrue(prompts.build(RUN, null).isEmpty());
        stored = Optional.empty();
        assertTrue(prompts.build(RUN, "build_integrity").isEmpty(), "a module that did not complete asks nothing");
    }

    @Test
    void givenAStoredRun_whenAPromptIsBuilt_thenItIsTheModulesInstructionAndFactsField_byField() {
        stored = Optional.of(input(Map.of("manifestState", "missing"), List.of(finding("build_integrity.manifest_missing", null, Map.of()))));

        PromptSource.Built built = prompts.build(RUN, "build_integrity").orElseThrow();

        assertEquals("build_integrity.report/1", built.instructionId());
        AiPrompt prompt = built.prompt();
        assertTrue(prompt.instruction().contains("at most 250 words"));
        assertEquals(
                List.of(
                        new AiPrompt.Fact("build", "manifestState=missing"),
                        new AiPrompt.Fact("totals", prompt.facts().get(1).value()),
                        new AiPrompt.Fact("omitted", "findings=0 groups=0"),
                        new AiPrompt.Fact("finding1", "severity=high code=build_integrity.manifest_missing")),
                prompt.facts());
    }

    // ---- the worst case ---------------------------------------------------------------------------------

    @Test
    void givenTheWorstCaseOfTheFormat_whenItIsRendered_thenItFitsTheCapsOrItSaysItWasCut() {
        stored = Optional.of(worstCase("x"));
        AiPrompt prompt = prompts.build(RUN, "build_integrity").orElseThrow().prompt();
        AiAnalysisService service = AiTestKit.service(new FakeWire(), AiTestKit.working("en"));

        AiPreview preview = service.preview(prompt);

        assertEquals(33, prompt.facts().size(), "3 + 10 + 20: the most the module ever asks");
        assertTrue(preview.facts().size() == prompt.facts().size() || preview.truncated(), "it fits, or truncated is true");
        assertEquals(prompt.facts().subList(0, preview.facts().size()).stream().map(AiPrompt.Fact::label).toList(),
                preview.facts().stream().map(AiPrompt.Fact::label).toList(), "when facts are dropped they are the last ones");
        assertTrue(prompt.facts().stream().allMatch(fact -> fact.value().codePointCount(0, fact.value().length()) <= 360));
    }

    @Test
    void givenTheWorstCaseWithEveryCharacterQuoted_whenItIsRendered_thenTheLastFactsAreDroppedAndTruncatedIsTrue() {
        stored = Optional.of(worstCase("\""));
        AiPrompt prompt = prompts.build(RUN, "build_integrity").orElseThrow().prompt();

        AiPreview preview = AiTestKit.service(new FakeWire(), AiTestKit.working("en")).preview(prompt);

        assertTrue(preview.truncated(), "a document of quotes doubles in JSON and cannot fit");
        assertTrue(preview.facts().size() < prompt.facts().size());
        assertFalse(preview.facts().isEmpty());
        assertEquals("build", preview.facts().get(0).label(), "the most important facts are the ones that stay");
    }
}
