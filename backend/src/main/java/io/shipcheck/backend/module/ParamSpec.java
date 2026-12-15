package io.shipcheck.backend.module;

import java.util.List;

/**
 * One param of a finding code. {@code values} is the closed set of an enum (lower snake case), or empty
 * when the string is open.
 */
public record ParamSpec(String name, ParamType type, boolean required, List<String> values) {

    public ParamSpec {
        values = values == null ? List.of() : List.copyOf(values);
    }

    /** A required param without a closed set. */
    public static ParamSpec required(String name, ParamType type) {
        return new ParamSpec(name, type, true, List.of());
    }

    /** A required string param with a closed set of values. */
    public static ParamSpec requiredEnum(String name, String... values) {
        return new ParamSpec(name, ParamType.STRING, true, List.of(values));
    }
}
