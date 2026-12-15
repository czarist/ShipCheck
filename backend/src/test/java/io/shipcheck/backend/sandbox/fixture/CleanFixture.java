package io.shipcheck.backend.sandbox.fixture;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.Severity;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * A class that follows the rules and uses what is allowed: the SPI, the standard library and the string
 * helpers of {@code java.net} ({@code URI}, {@code URLEncoder}, {@code URLDecoder}), lambdas, records and
 * string switches. The scanner must say nothing about it, or it would flag every module.
 */
@SuppressWarnings("unused")
public final class CleanFixture {

    record Pair(String name, int size) {}

    enum Kind {
        A,
        B
    }

    Map<String, Integer> sizes(AnalysisContext context) {
        Map<String, Integer> sorted = new TreeMap<>();
        context.files().entries().forEach(entry -> sorted.put(entry.path().toLowerCase(Locale.ROOT), (int) entry.sizeBytes()));
        URI.create("a/b").getPath();
        URLEncoder.encode("a b", StandardCharsets.UTF_8);
        URLDecoder.decode("a+b", StandardCharsets.UTF_8);
        List<Severity> severities = List.of(Severity.HIGH);
        return switch (Kind.A) {
            case A -> sorted;
            case B -> Map.of();
        };
    }
}
