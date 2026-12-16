package io.shipcheck.backend.api;

import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.core.Text;
import io.shipcheck.backend.ingest.InputPath;
import io.shipcheck.backend.module.InputKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import tools.jackson.databind.JsonNode;

/**
 * The body of {@code POST /projects/{projectId}/runs} (docs/api.md): {@code {"input": {"kind", "path"}}}. Every
 * violation is returned at once, in the order of the example of the contract: {@code /input/kind},
 * {@code /input/path}, the unknown members of {@code input}, then the unknown members of the body. A field yields at
 * most one violation: type, emptiness, length, format, set.
 */
final class StartRun {

    /** Longest {@code input.path}, in Unicode code points. */
    static final int MAX_PATH_CODE_POINTS = 4096;

    /** Most modules a request may name (docs/api.md 0.4.0, {@code moduleIds}). */
    static final int MAX_MODULE_IDS = 32;

    /**
     * A valid request: the kind and the path normalized by the grammar of docs/api.md ("Ingestion"), and the modules
     * that the run is for ({@code null}: every module).
     */
    record Input(InputKind kind, String path, List<String> moduleIds) {

        Input(InputKind kind, String path) {
            this(kind, path, null);
        }
    }

    private StartRun() {}

    /** The input of a valid body; otherwise {@code validation.failed} with every violation. Any module id is accepted. */
    static Input parse(JsonNode body, InputPath.Platform platform) {
        return parse(body, platform, id -> true);
    }

    /**
     * The input of a valid body; otherwise {@code validation.failed} with every violation.
     *
     * @param knownModule true for the id of a module that is compiled in and is not {@code core}
     */
    static Input parse(JsonNode body, InputPath.Platform platform, Predicate<String> knownModule) {
        if (body == null || !body.isObject()) {
            throw Violation.failed(List.of(Violation.expected("", "object")));
        }
        List<Violation> violations = new ArrayList<>();
        Input input = null;
        JsonNode submitted = body.get("input");
        if (submitted == null) {
            violations.add(Violation.of("/input", ViolationCode.REQUIRED));
        } else if (!submitted.isObject()) {
            violations.add(Violation.expected("/input", "object"));
        } else {
            input = parseInput(submitted, platform, violations);
        }
        List<String> moduleIds = null;
        if (body.has("moduleIds")) {
            moduleIds = parseModuleIds(body.get("moduleIds"), knownModule, violations);
        }
        for (Map.Entry<String, JsonNode> member : body.properties()) {
            if (!member.getKey().equals("input") && !member.getKey().equals("moduleIds")) {
                violations.add(Violation.unknownField("", member.getKey()));
            }
        }
        if (!violations.isEmpty()) {
            throw Violation.failed(violations);
        }
        return new Input(input.kind(), input.path(), moduleIds);
    }

    /**
     * The modules the run is for (docs/api.md 0.4.0): an array of 1 to 32 distinct ids of modules that are compiled in,
     * never {@code core}. A violation per item; a repeated id is reported at its second occurrence.
     */
    private static List<String> parseModuleIds(JsonNode submitted, Predicate<String> knownModule, List<Violation> violations) {
        if (!submitted.isArray()) {
            violations.add(Violation.expected("/moduleIds", "array"));
            return null;
        }
        if (submitted.isEmpty()) {
            violations.add(Violation.of("/moduleIds", ViolationCode.EMPTY));
            return null;
        }
        if (submitted.size() > MAX_MODULE_IDS) {
            violations.add(Violation.tooLong("/moduleIds", MAX_MODULE_IDS));
            return null;
        }
        List<String> ids = new ArrayList<>();
        int before = violations.size();
        for (int i = 0; i < submitted.size(); i++) {
            JsonNode item = submitted.get(i);
            String field = "/moduleIds/" + i;
            if (!item.isString()) {
                violations.add(Violation.expected(field, "string"));
            } else if (!ModuleRegistry.MODULE_ID.matcher(item.asString()).matches()
                    || !knownModule.test(item.asString())
                    || ids.contains(item.asString())) {
                violations.add(Violation.of(field, ViolationCode.INVALID_VALUE));
            } else {
                ids.add(item.asString());
            }
        }
        return violations.size() > before ? null : List.copyOf(ids);
    }

    private static Input parseInput(JsonNode submitted, InputPath.Platform platform, List<Violation> violations) {
        InputKind kind = null;
        JsonNode kindNode = submitted.get("kind");
        if (kindNode == null) {
            violations.add(Violation.of("/input/kind", ViolationCode.REQUIRED));
        } else if (!kindNode.isString()) {
            violations.add(Violation.expected("/input/kind", "string"));
        } else {
            Optional<InputKind> known = InputKind.fromWire(kindNode.asString());
            if (known.isPresent()) {
                kind = known.get();
            } else {
                violations.add(Violation.of("/input/kind", ViolationCode.INVALID_VALUE));
            }
        }
        String path = null;
        JsonNode pathNode = submitted.get("path");
        if (pathNode == null) {
            violations.add(Violation.of("/input/path", ViolationCode.REQUIRED));
        } else if (!pathNode.isString()) {
            violations.add(Violation.expected("/input/path", "string"));
        } else {
            path = checkPath(pathNode.asString(), platform, violations);
        }
        for (Map.Entry<String, JsonNode> member : submitted.properties()) {
            if (!member.getKey().equals("kind") && !member.getKey().equals("path")) {
                violations.add(Violation.unknownField("/input", member.getKey()));
            }
        }
        return kind == null || path == null ? null : new Input(kind, path);
    }

    /** The normalized path, or null after the one violation of the first failing check. */
    private static String checkPath(String submitted, InputPath.Platform platform, List<Violation> violations) {
        if (submitted.isEmpty()) {
            violations.add(Violation.of("/input/path", ViolationCode.EMPTY));
            return null;
        }
        if (Text.length(submitted) > MAX_PATH_CODE_POINTS) {
            violations.add(Violation.tooLong("/input/path", MAX_PATH_CODE_POINTS));
            return null;
        }
        Optional<String> normalized = InputPath.normalize(submitted, platform);
        if (normalized.isEmpty()) {
            violations.add(Violation.of("/input/path", ViolationCode.INVALID_PATH));
            return null;
        }
        return normalized.get();
    }
}
