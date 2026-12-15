package io.shipcheck.backend.module;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One fact of a {@link ReportPrompt}: a {@code label} that the module chose ({@code [a-z][A-Za-z0-9_.]{0,39}}) and a
 * {@code value}, which may be text of a file and travels as data only.
 */
public record ReportFact(String label, String value) {

    private static final Pattern LABEL = Pattern.compile("[a-z][A-Za-z0-9_.]{0,39}");

    public ReportFact {
        Objects.requireNonNull(label);
        Objects.requireNonNull(value);
        if (!LABEL.matcher(label).matches()) {
            throw new IllegalArgumentException("a fact label is a name of up to 40 letters, digits, '_' and '.'");
        }
    }
}
