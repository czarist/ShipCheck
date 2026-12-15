package io.shipcheck.backend.report;

import io.shipcheck.backend.ai.AiPrompt;
import java.util.Optional;
import java.util.UUID;

/**
 * Where the worker gets the question of a report from: the module's own prompt, built from the stored run. A seam, so that
 * the worker is tested without a module and a database; {@link ReportPrompts} is the implementation.
 */
public interface PromptSource {

    /** The prompt, and the id of the instruction that it carries. */
    record Built(String instructionId, AiPrompt prompt) {}

    /** The prompt of the module for the run; empty when the run is gone, the module did not complete or it asks nothing. */
    Optional<Built> build(UUID runId, String moduleId);
}
