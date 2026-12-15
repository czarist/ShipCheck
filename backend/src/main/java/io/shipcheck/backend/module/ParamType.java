package io.shipcheck.backend.module;

/** The type of a finding param (docs/api.md "Param naming rules", rule 3): scalars and lists of them. */
public enum ParamType {
    STRING,
    INTEGER,
    NUMBER,
    BOOLEAN,
    STRING_LIST,
    INTEGER_LIST,
    NUMBER_LIST;

    /** True for the types that can carry a closed set of values ({@code values} of {@link ParamSpec}). */
    public boolean allowsValues() {
        return this == STRING || this == STRING_LIST;
    }
}
