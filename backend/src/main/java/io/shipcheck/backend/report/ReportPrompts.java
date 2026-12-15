package io.shipcheck.backend.report;

import io.shipcheck.backend.ai.AiPrompt;
import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.core.RegisteredModule;
import io.shipcheck.backend.model.AiReportRepository;
import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportEnricher;
import io.shipcheck.backend.module.ReportPrompt;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Optional;
import java.util.UUID;

/**
 * The core's half of the enrichment SPI (docs/module-interface.md, "The enrichment SPI"): finds the module's
 * {@link ReportEnricher}, reads the stored result and findings of the run, asks the module for its
 * {@link ReportPrompt} and builds the {@link AiPrompt} from it field by field. The module sees no AI type, no key, no
 * answer and no setting; the preview and the request are built from this one function, so they cannot differ.
 */
@ApplicationScoped
public class ReportPrompts implements PromptSource {

    private final ModuleRegistry modules;
    private final AiReportRepository reports;

    @Inject
    public ReportPrompts(ModuleRegistry modules, AiReportRepository reports) {
        this.modules = modules;
        this.reports = reports;
    }

    /** The enrichment of a module, if the module has one: {@code Module.aiReport} of {@code GET /modules}. */
    public Optional<ReportEnricher> enricher(String moduleId) {
        if (moduleId == null) {
            return Optional.empty();
        }
        return modules.find(moduleId)
                .map(RegisteredModule::module)
                .filter(ReportEnricher.class::isInstance)
                .map(ReportEnricher.class::cast);
    }

    @Override
    public Optional<Built> build(UUID runId, String moduleId) {
        Optional<ReportEnricher> enricher = enricher(moduleId);
        if (enricher.isEmpty()) {
            return Optional.empty();
        }
        Optional<EnrichmentInput> input = reports.load(runId, moduleId);
        if (input.isEmpty()) {
            return Optional.empty();
        }
        ReportPrompt prompt = enricher.get().prompt(input.get());
        AiPrompt ai = new AiPrompt(
                prompt.instruction(),
                prompt.facts().stream().map(fact -> new AiPrompt.Fact(fact.label(), fact.value())).toList());
        return Optional.of(new Built(prompt.instructionId(), ai));
    }
}
