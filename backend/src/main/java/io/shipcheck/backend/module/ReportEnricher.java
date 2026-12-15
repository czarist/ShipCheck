package io.shipcheck.backend.module;

/**
 * The optional second step of a module (docs/module-interface.md, "The enrichment SPI", 0.1.4): what the module wants to
 * ask an AI about its own stored result. A module bean implements it besides {@link AnalyzerModule}; a module that does
 * not is unaffected, and {@code GET /modules} lists {@code aiReport: true} for the ones that do.
 *
 * <p>The module sees no AI type, no key, no answer and no setting. {@link #prompt} runs after the module's rows are
 * stored, on the stored data, so what is sent is what the user can read in the run. It is pure: the same input gives the
 * same prompt, it reads no clock, no file and no environment, and it never puts text from a file in the instruction (a
 * path, a group or a build name is only ever the value of a {@link ReportFact}).
 */
public interface ReportEnricher {

    /** The question for this run; the core builds the AI request from it and stores the outcome. */
    ReportPrompt prompt(EnrichmentInput input);
}
