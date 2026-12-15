package io.shipcheck.backend.settings;

/**
 * A validated {@code PATCH /settings} body (RFC 7396): for each member, whether the request carried it and with what.
 * A present member whose value is null means "clear" (only {@code baseUrl}, {@code model} and {@code apiKey} can be);
 * the type, length and format rules were checked before this value exists.
 *
 * @param apiKey the new key, null to clear it; write-only, so this record is never serialized or logged (its
 *     {@code toString} prints no value)
 */
public record SettingsChange(
        Field<String> language, Field<Boolean> enabled, Field<String> baseUrl, Field<String> model, Field<String> apiKey) {

    /** One member of the patch. */
    public record Field<T>(boolean present, T value) {

        private static final Field<?> ABSENT = new Field<>(false, null);

        @SuppressWarnings("unchecked")
        public static <T> Field<T> absent() {
            return (Field<T>) ABSENT;
        }

        /** The request carried the member; {@code value} null is a clear. */
        public static <T> Field<T> of(T value) {
            return new Field<>(true, value);
        }

        /** Never the value: the key passes through here. */
        @Override
        public String toString() {
            return present ? "Field[present]" : "Field[absent]";
        }
    }

    /** The empty patch, which changes nothing. */
    public static SettingsChange none() {
        return new SettingsChange(Field.absent(), Field.absent(), Field.absent(), Field.absent(), Field.absent());
    }

    @Override
    public String toString() {
        return "SettingsChange[redacted]";
    }
}
