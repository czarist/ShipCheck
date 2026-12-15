package io.shipcheck.backend.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.support.Contract;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Rule R10 of docs/module-interface.md for any set of modules: the codes and params that modules declare are the
 * codes and params of the contract (the YAML) and of the catalogue of {@code docs/api.md}. Nothing here knows a
 * module by name: it takes the descriptors and the two documents, so the same checks run on the modules that are
 * registered (a test of the application), on the module of B3 only, and on made-up modules with every param type
 * against made-up documents (the checks are tested themselves, in both directions).
 */
final class CatalogueChecks {

    private static final Pattern HEADING =
            Pattern.compile("^### `FindingCode` catalogue \\(module `([a-z][a-z0-9_]*)`\\)\\s*$", Pattern.MULTILINE);
    private static final Pattern ROW =
            Pattern.compile("^\\| `([a-z][a-z0-9_.]*)` \\| (.*?) \\| (.*?) \\| (.*?) \\| (.*) \\|$", Pattern.MULTILINE);
    private static final Pattern PARAM = Pattern.compile("`([a-zA-Z][a-zA-Z0-9]*)` \\(");
    private static final Pattern TICKED = Pattern.compile("`([a-z_]+)`");
    private static final String SCHEMAS = "#/components/schemas/";

    /**
     * What the contract publishes before a task implements it (a wave publishes a contract whole and its tasks land
     * one by one): the finding codes that no registered module declares yet, with the severities and params that the
     * contract gives them. The checks hold them apart from what is declared (declared and pending codes are disjoint
     * and together they are the contract) and hold each pending code to its row of the catalogue and to the schemas
     * of its params exactly as a declared code is held; the pending params are those of the pending codes, so none
     * can be pending without a code.
     */
    record Pending(List<FindingCodeSpec> specs) {

        static final Pending NONE = new Pending(List.of());

        Pending {
            specs = List.copyOf(specs);
        }

        Set<String> codes() {
            Set<String> codes = new TreeSet<>();
            specs.forEach(spec -> codes.add(spec.code()));
            assertEquals(specs.size(), codes.size(), "a pending code is listed once");
            return codes;
        }

        List<FindingCodeSpec> of(String moduleId) {
            return specs.stream().filter(spec -> spec.code().startsWith(moduleId + ".")).toList();
        }
    }

    private final JsonNode openapi;
    private final String markdown;
    private final Pending pending;

    CatalogueChecks(JsonNode openapi, String markdown) {
        this(openapi, markdown, Pending.NONE);
    }

    CatalogueChecks(JsonNode openapi, String markdown, Pending pending) {
        this.openapi = openapi;
        this.markdown = markdown;
        this.pending = pending;
    }

    /** The contract, with the codes and params that no module implements yet. */
    static CatalogueChecks ofTheContract(Pending pending) {
        return new CatalogueChecks(Contract.openapi(), Contract.text("docs/api.md"), pending);
    }

    static CatalogueChecks ofTheContract() {
        return new CatalogueChecks(Contract.openapi(), Contract.text("docs/api.md"));
    }

    // ---- the schema ----------------------------------------------------------------------------

    JsonNode schema(String name) {
        JsonNode node = openapi.at("/components/schemas/" + name);
        assertFalse(node.isMissingNode(), "schema " + name);
        return node;
    }

    private JsonNode resolve(JsonNode node) {
        JsonNode current = node;
        while (current != null && current.has("$ref")) {
            String ref = current.get("$ref").asString();
            assertTrue(ref.startsWith(SCHEMAS), ref);
            current = schema(ref.substring(SCHEMAS.length()));
        }
        return current;
    }

    static Set<String> enumValues(JsonNode enumNode) {
        Set<String> values = new LinkedHashSet<>();
        enumNode.forEach(node -> values.add(node.asString()));
        return values;
    }

    // ---- the checks ----------------------------------------------------------------------------

    /** The union of the declared codes is the {@code FindingCode} enum. */
    void codesAreTheFindingCodeEnum(Collection<ModuleDescriptor> modules) {
        Set<String> declared = new TreeSet<>();
        modules.forEach(module -> declared.addAll(ModuleRegistry.codesOf(module)));

        Set<String> both = new TreeSet<>(declared);
        both.retainAll(pending.codes());
        assertTrue(both.isEmpty(), "a code that is declared is not pending any more, remove it from PendingContract.CODES: " + both);
        Set<String> all = new TreeSet<>(declared);
        all.addAll(pending.codes());
        assertEquals(new TreeSet<>(enumValues(schema("FindingCode").get("enum"))), all);
    }

    /** Every declared param is a property of {@code Finding.params} of its type, and no other property exists. */
    void paramsAreThoseOfTheSchema(Collection<ModuleDescriptor> modules) {
        JsonNode properties = schema("Finding").at("/properties/params/properties");
        Set<String> declared = new TreeSet<>();
        List<FindingCodeSpec> specs = new ArrayList<>();
        modules.forEach(module -> specs.addAll(module.findingCodes()));
        specs.addAll(pending.specs());
        for (FindingCodeSpec code : specs) {
            for (ParamSpec param : code.params()) {
                String where = code.code() + " " + param.name();
                JsonNode property = properties.get(param.name());
                assertNotNull(property, where + ": Finding.params does not describe it");
                assertEquals(
                        SCHEMAS + "FindingParam" + Character.toUpperCase(param.name().charAt(0)) + param.name().substring(1),
                        property.get("$ref") == null ? null : property.get("$ref").asString(),
                        where);
                assertTypeAndValues(where, param, resolve(property));
                declared.add(param.name());
            }
        }
        Set<String> all = new TreeSet<>(declared);
        Set<String> described = new TreeSet<>();
        properties.propertyNames().forEach(described::add);
        assertEquals(all, described, "Finding.params describes exactly the params the modules declare, and the pending ones");
    }

    private void assertTypeAndValues(String where, ParamSpec param, JsonNode schema) {
        switch (param.type()) {
            case STRING -> {
                assertEquals("string", schema.get("type").asString(), where);
                assertValues(where, param, schema);
            }
            case INTEGER -> {
                assertEquals("integer", schema.get("type").asString(), where);
                assertNull(schema.get("enum"), where + ": a number has no enum");
            }
            case NUMBER -> {
                assertEquals("number", schema.get("type").asString(), where);
                assertNull(schema.get("enum"), where + ": a number has no enum");
            }
            case BOOLEAN -> {
                assertEquals("boolean", schema.get("type").asString(), where);
                assertNull(schema.get("enum"), where + ": a boolean has no enum");
            }
            case STRING_LIST -> {
                JsonNode items = itemsOf(where, schema);
                assertEquals("string", items.get("type").asString(), where + " items");
                assertValues(where, param, items);
            }
            case INTEGER_LIST -> {
                JsonNode items = itemsOf(where, schema);
                assertEquals("integer", items.get("type").asString(), where + " items");
                assertNull(items.get("enum"), where);
            }
            case NUMBER_LIST -> {
                JsonNode items = itemsOf(where, schema);
                assertEquals("number", items.get("type").asString(), where + " items");
                assertNull(items.get("enum"), where);
            }
        }
    }

    private JsonNode itemsOf(String where, JsonNode schema) {
        assertEquals("array", schema.get("type").asString(), where);
        assertNotNull(schema.get("items"), where + ": an array has its items described");
        return resolve(schema.get("items"));
    }

    private static void assertValues(String where, ParamSpec param, JsonNode stringSchema) {
        if (param.values().isEmpty()) {
            assertNull(stringSchema.get("enum"), where + " is open in the module, so it is not an enum in the contract");
        } else {
            assertNotNull(stringSchema.get("enum"), where + " is closed in the module, so it is an enum in the contract");
            assertEquals(new TreeSet<>(param.values()), new TreeSet<>(enumValues(stringSchema.get("enum"))), where);
        }
    }

    /** Every module has a catalogue section of {@code docs/api.md} that lists its codes, severities and params. */
    void catalogueIsTheOneOfTheModules(Collection<ModuleDescriptor> modules) {
        Map<String, Map<String, List<String>>> sections = sections();
        for (ModuleDescriptor module : modules) {
            Map<String, List<String>> rows = sections.get(module.id());
            assertNotNull(rows, "docs/api.md has no \"FindingCode catalogue (module `" + module.id() + "`)\" section");
            Set<String> expected = new TreeSet<>(ModuleRegistry.codesOf(module));
            pending.codes().stream().filter(code -> code.startsWith(module.id() + ".")).forEach(expected::add);
            assertEquals(expected, new TreeSet<>(rows.keySet()), module.id() + " rows");
            for (FindingCodeSpec code : module.findingCodes()) {
                assertRow(code, rows.get(code.code()));
            }
            for (FindingCodeSpec code : pending.of(module.id())) {
                assertRow(code, rows.get(code.code()));
            }
        }
        // a module that is not registered yet still has its section, with the rows of its pending codes
        Set<String> registered = new TreeSet<>();
        modules.forEach(module -> registered.add(module.id()));
        Map<String, List<FindingCodeSpec>> unregistered = new HashMap<>();
        for (FindingCodeSpec code : pending.specs()) {
            String owner = code.code().substring(0, code.code().indexOf('.'));
            if (!registered.contains(owner)) {
                unregistered.computeIfAbsent(owner, id -> new ArrayList<>()).add(code);
            }
        }
        unregistered.forEach((owner, codes) -> {
            Map<String, List<String>> rows = sections.get(owner);
            assertNotNull(rows, "docs/api.md has no \"FindingCode catalogue (module `" + owner + "`)\" section");
            assertEquals(
                    new TreeSet<>(codes.stream().map(FindingCodeSpec::code).toList()), new TreeSet<>(rows.keySet()), owner + " rows");
            codes.forEach(code -> assertRow(code, rows.get(code.code())));
        });
    }

    private static void assertRow(FindingCodeSpec code, List<String> row) {
        Set<Severity> severities = new TreeSet<>();
        Matcher ticked = TICKED.matcher(row.get(0));
        while (ticked.find()) {
            Severity.fromWire(ticked.group(1)).ifPresent(severities::add);
        }
        assertEquals(new TreeSet<>(code.severities()), severities, code.code() + " severities");

        List<String> names = new ArrayList<>();
        Matcher params = PARAM.matcher(row.get(1));
        while (params.find()) {
            names.add(params.group(1));
        }
        assertEquals(code.params().stream().map(ParamSpec::name).toList(), names, code.code() + " params");
        assertEquals(code.params().isEmpty(), row.get(1).equals("none"), code.code());

        // a closed set that the row lists in the parentheses of the param is a subset of what the module declares
        for (ParamSpec param : code.params()) {
            if (param.values().isEmpty()) {
                continue;
            }
            Matcher listing = Pattern.compile("`" + param.name() + "` \\(([^)]*)\\)").matcher(row.get(1));
            assertTrue(listing.find(), code.code() + " " + param.name());
            Matcher listed = TICKED.matcher(listing.group(1));
            while (listed.find()) {
                assertTrue(param.values().contains(listed.group(1)), code.code() + " " + listed.group(1));
            }
        }
    }

    /** The catalogue tables of the document: module id, then code, then the cells severity, params and path. */
    Map<String, Map<String, List<String>>> sections() {
        Map<String, Map<String, List<String>>> sections = new HashMap<>();
        Matcher headings = HEADING.matcher(markdown);
        while (headings.find()) {
            int start = headings.end();
            Matcher next = Pattern.compile("^#", Pattern.MULTILINE).matcher(markdown);
            int end = next.find(start) ? next.start() : markdown.length();
            Matcher rows = ROW.matcher(markdown.substring(start, end));
            Map<String, List<String>> table = new HashMap<>();
            while (rows.find()) {
                table.put(rows.group(1), List.of(rows.group(2), rows.group(3), rows.group(4)));
            }
            sections.put(headings.group(1), table);
        }
        return sections;
    }

    /** All three checks. */
    void all(Collection<ModuleDescriptor> modules) {
        codesAreTheFindingCodeEnum(modules);
        paramsAreThoseOfTheSchema(modules);
        catalogueIsTheOneOfTheModules(modules);
    }
}
