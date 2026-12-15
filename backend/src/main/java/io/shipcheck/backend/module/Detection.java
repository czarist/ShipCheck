package io.shipcheck.backend.module;

import java.util.List;

/** An adapter's answer: {@code confidence} from 0 to 100 and the paths that justify it. */
public record Detection(int confidence, List<String> evidence) {

    public Detection {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    public static Detection none() {
        return new Detection(0, List.of());
    }
}
