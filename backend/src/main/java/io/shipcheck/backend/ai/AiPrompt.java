package io.shipcheck.backend.ai;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * What a module (B9) asks the AI: an instruction that the module's own code wrote, and facts, which are data. The
 * split is the defence against prompt injection (SECURITY.md, "AI"): text of an analyzed file, a file name or an
 * excerpt is only ever a {@link Fact#value() value}, which the renderer cleans, cuts and quotes as data; it is never
 * part of the instruction. A module must therefore write the instruction as a constant and put everything it read
 * from the input in facts.
 *
 * @param instruction the task, in the module's own words (at most 2000 characters); never built from file text
 * @param facts the structured facts of the finding: a label that the module chose and a value that may be file text
 */
public record AiPrompt(String instruction, List<Fact> facts) {

    static final int MAX_INSTRUCTION = 2000;
    private static final Pattern LABEL = Pattern.compile("[a-z][A-Za-z0-9_.]{0,39}");

    /** One fact: {@code label} is a name from the module's code (checked), {@code value} is untrusted text. */
    public record Fact(String label, String value) {
        public Fact {
            Objects.requireNonNull(label);
            Objects.requireNonNull(value);
            if (!LABEL.matcher(label).matches()) {
                throw new IllegalArgumentException("a fact label is a name of up to 40 letters, digits, '_' and '.'");
            }
        }
    }

    public AiPrompt {
        Objects.requireNonNull(instruction);
        if (instruction.isBlank() || instruction.length() > MAX_INSTRUCTION) {
            throw new IllegalArgumentException("the instruction is empty or longer than " + MAX_INSTRUCTION);
        }
        facts = List.copyOf(facts);
    }

    public static AiPrompt of(String instruction, Fact... facts) {
        return new AiPrompt(instruction, List.of(facts));
    }
}
