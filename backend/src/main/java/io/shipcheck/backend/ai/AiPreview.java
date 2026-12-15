package io.shipcheck.backend.ai;

import java.util.List;

/**
 * What a request to the AI would send, as it would be sent (SECURITY.md, "The user can see what will be sent"): the
 * system message, the instruction and the facts that remain after the cleaning and the caps of the service. It is
 * produced by the function that builds the request itself, so a preview and a request cannot differ.
 *
 * @param language the tag the system message asks the answer in: {@code en} or {@code pt-BR}
 * @param systemMessage the fixed system message; the random marker of the data block is shown as {@link
 *     AiAnalysisService#NONCE_MARK}, because it is chosen again for every request
 * @param instruction the task, after the cleaning that the request applies (a constant of the module: no change)
 * @param facts the facts that fit in the data block, their values cleaned and cut
 * @param truncated true when the caps removed some facts
 */
public record AiPreview(
        String language, String systemMessage, String instruction, List<AiPrompt.Fact> facts, boolean truncated) {

    public AiPreview {
        facts = List.copyOf(facts);
    }
}
