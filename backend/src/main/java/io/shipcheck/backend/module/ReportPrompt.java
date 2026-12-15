package io.shipcheck.backend.module;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * What a module wants to ask: an instruction that the module wrote as a constant, and facts. {@code instructionId} names
 * the text of the instruction ({@code build_integrity.report/1}) and changes whenever the text does.
 */
public record ReportPrompt(String instructionId, String instruction, List<ReportFact> facts) {

    /** The longest instruction (the limit of {@code AiPrompt} and of {@code AiReportPreview.instruction}). */
    public static final int MAX_INSTRUCTION = 2000;

    private static final Pattern INSTRUCTION_ID = Pattern.compile("[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*/[1-9][0-9]*");

    public ReportPrompt {
        Objects.requireNonNull(instructionId);
        Objects.requireNonNull(instruction);
        if (instructionId.length() > 100 || !INSTRUCTION_ID.matcher(instructionId).matches()) {
            throw new IllegalArgumentException("an instruction id is <module>.<name>/<version>");
        }
        if (instruction.isBlank() || instruction.length() > MAX_INSTRUCTION) {
            throw new IllegalArgumentException("the instruction is empty or longer than " + MAX_INSTRUCTION);
        }
        facts = List.copyOf(facts);
    }
}
