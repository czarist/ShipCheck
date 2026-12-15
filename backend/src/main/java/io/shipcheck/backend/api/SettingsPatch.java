package io.shipcheck.backend.api;

import io.shipcheck.backend.ai.AiBaseUrl;
import io.shipcheck.backend.ai.AiSecret;
import io.shipcheck.backend.settings.SettingsChange;
import io.shipcheck.backend.settings.SettingsChange.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * The body of {@code PATCH /settings} (docs/api.md): every rule that needs only the body. A field yields at most one
 * violation (type, emptiness, length, then format, then the {@code http} policy), all violations are returned at
 * once, and none carries the submitted value. The rules that need the stored state (the merge, the key that a new
 * address clears, {@code settings.ai_incomplete}) are the settings service's.
 */
final class SettingsPatch {

    static final int MAX_LANGUAGE = 35;
    static final int MAX_BASE_URL = 2048;
    static final int MAX_MODEL = 200;
    static final int MAX_API_KEY = 4096;
    /** At most this many {@code validation.unknown_field} violations are reported for one body. */
    static final int MAX_UNKNOWN = 20;

    /** A lowercase language subtag of 2 or 3 letters, then hyphen-separated subtags of 2 to 8 ASCII letters or digits. */
    private static final Pattern LANGUAGE = Pattern.compile("^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$");

    private SettingsPatch() {}

    /** The change of a valid body; otherwise {@code validation.failed} with every violation. */
    static SettingsChange parse(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw Violation.failed(List.of(Violation.expected("", "object")));
        }
        List<Violation> violations = new ArrayList<>();
        Field<String> language = Field.absent();
        Field<Boolean> enabled = Field.absent();
        Field<String> baseUrl = Field.absent();
        Field<String> model = Field.absent();
        Field<String> apiKey = Field.absent();
        int unknown = 0;

        for (Map.Entry<String, JsonNode> member : body.properties()) {
            if (member.getKey().equals("language")) {
                language = language(member.getValue(), violations);
            } else if (member.getKey().equals("ai")) {
                JsonNode ai = member.getValue();
                if (!ai.isObject()) {
                    violations.add(Violation.expected("/ai", "object"));
                    continue;
                }
                for (Map.Entry<String, JsonNode> aiMember : ai.properties()) {
                    JsonNode value = aiMember.getValue();
                    switch (aiMember.getKey()) {
                        case "enabled" -> enabled = enabled(value, violations);
                        case "baseUrl" -> baseUrl = baseUrl(value, violations);
                        case "model" -> model = text(value, "/ai/model", MAX_MODEL, violations);
                        case "apiKey" -> apiKey = apiKey(value, violations);
                        default -> unknown = unknown(violations, unknown, "/ai", aiMember.getKey());
                    }
                }
            } else {
                unknown = unknown(violations, unknown, "", member.getKey());
            }
        }
        if (!violations.isEmpty()) {
            throw Violation.failed(violations);
        }
        return new SettingsChange(language, enabled, baseUrl, model, apiKey);
    }

    /**
     * One {@code validation.unknown_field} for a member the contract does not define, up to {@link #MAX_UNKNOWN} for the
     * whole body: a body of 64 KiB can name thousands of members, and the answer must not grow with it. The violations
     * after the limit are not reported (the code says what is wrong; the other violations still are). Returns the count.
     */
    private static int unknown(List<Violation> violations, int reported, String parent, String member) {
        if (reported < MAX_UNKNOWN) {
            violations.add(Violation.unknownField(parent, member));
        }
        return reported + 1;
    }

    private static Field<String> language(JsonNode value, List<Violation> violations) {
        if (!value.isString()) {
            violations.add(Violation.expected("/language", "string"));
        } else if (length(value) > MAX_LANGUAGE) {
            violations.add(Violation.tooLong("/language", MAX_LANGUAGE));
        } else if (!LANGUAGE.matcher(value.asString()).matches()) {
            violations.add(Violation.of("/language", ViolationCode.INVALID_LANGUAGE));
        } else {
            return Field.of(value.asString());
        }
        return Field.absent();
    }

    private static Field<Boolean> enabled(JsonNode value, List<Violation> violations) {
        if (!value.isBoolean()) {
            violations.add(Violation.expected("/ai/enabled", "boolean"));
            return Field.absent();
        }
        return Field.of(value.asBoolean());
    }

    private static Field<String> baseUrl(JsonNode value, List<Violation> violations) {
        Field<String> text = text(value, "/ai/baseUrl", MAX_BASE_URL, violations);
        if (text.value() == null) {
            return text;
        }
        // the one rule of the service: what the contract calls invalid and what the AI service refuses to call
        switch (AiBaseUrl.check(text.value()).problem()) {
            case NONE -> {
                return text;
            }
            case INSECURE -> violations.add(Violation.of("/ai/baseUrl", ViolationCode.INSECURE_URL));
            case INVALID, UNSAFE -> violations.add(Violation.of("/ai/baseUrl", ViolationCode.INVALID_URL));
        }
        return Field.absent();
    }

    private static Field<String> apiKey(JsonNode value, List<Violation> violations) {
        Field<String> text = text(value, "/ai/apiKey", MAX_API_KEY, violations);
        if (text.value() == null) {
            return text;
        }
        try {
            AiSecret.of(text.value());
        } catch (IllegalArgumentException e) {
            // only a character outside printable ASCII is left: emptiness and length were checked, and the message of
            // the exception names the rule, so nothing of the value goes anywhere
            violations.add(Violation.of("/ai/apiKey", ViolationCode.INVALID_CHARACTERS));
            return Field.absent();
        }
        return text;
    }

    /** A string or null (to clear): not empty, within the limit. */
    private static Field<String> text(JsonNode value, String pointer, int max, List<Violation> violations) {
        if (value.isNull()) {
            return Field.of(null);
        }
        if (!value.isString()) {
            violations.add(Violation.expected(pointer, "string"));
        } else if (value.asString().isEmpty()) {
            violations.add(Violation.of(pointer, ViolationCode.EMPTY));
        } else if (length(value) > max) {
            violations.add(Violation.tooLong(pointer, max));
        } else {
            return Field.of(value.asString());
        }
        return Field.absent();
    }

    private static int length(JsonNode value) {
        String text = value.asString();
        return text.codePointCount(0, text.length());
    }
}
