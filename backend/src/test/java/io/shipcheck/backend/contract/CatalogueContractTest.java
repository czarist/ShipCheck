package io.shipcheck.backend.contract;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.support.Contract;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;

/**
 * The checks of rule R10 ({@link CatalogueChecks}) tested themselves, and what is specific to the module
 * {@code core}. The checks run on the real contract and on every registered module in
 * {@code RegisteredModulesContractTest}; here a made-up module with every param type is checked against made-up
 * documents, and each deviation of the documents from the module must make a check fail, so a check that finds
 * nothing is told from one that checks nothing.
 */
@Tag("unit")
class CatalogueContractTest {

    private static final String YAML = """
            components:
              schemas:
                FindingCode: {type: string, enum: [probe.everything, probe.nothing]}
                Finding:
                  type: object
                  properties:
                    params:
                      type: object
                      properties:
                        text: {$ref: '#/components/schemas/FindingParamText'}
                        kind: {$ref: '#/components/schemas/FindingParamKind'}
                        size: {$ref: '#/components/schemas/FindingParamSize'}
                        ratio: {$ref: '#/components/schemas/FindingParamRatio'}
                        flag: {$ref: '#/components/schemas/FindingParamFlag'}
                        labels: {$ref: '#/components/schemas/FindingParamLabels'}
                        tags: {$ref: '#/components/schemas/FindingParamTags'}
                        sizes: {$ref: '#/components/schemas/FindingParamSizes'}
                        weights: {$ref: '#/components/schemas/FindingParamWeights'}
                FindingParamText: {type: string}
                FindingParamKind: {type: string, enum: [red, blue]}
                FindingParamSize: {type: integer}
                FindingParamRatio: {type: number}
                FindingParamFlag: {type: boolean}
                FindingParamLabels: {type: array, items: {type: string}}
                FindingParamTags: {type: array, items: {$ref: '#/components/schemas/FindingParamTag'}}
                FindingParamTag: {type: string, enum: [a, b]}
                FindingParamSizes: {type: array, items: {type: integer}}
                FindingParamWeights: {type: array, items: {type: number}}
            """;

    private static final String MARKDOWN = """
            ### `FindingCode` catalogue (module `probe`)

            | Code | Severity | Params | `location.path` | Emitted when |
            | --- | --- | --- | --- | --- |
            | `probe.everything` | `high` or `low` | `text` (string), `kind` (`red`, `blue`), `size` (integer), `ratio` (number), `flag` (boolean), `labels` (array), `tags` (`a`, `b`), `sizes` (array), `weights` (array) | `null` | Always. |
            | `probe.nothing` | `info` | none | `null` | Never. |

            ### `FindingCode` catalogue (module `second`)

            | Code | Severity | Params | `location.path` | Emitted when |
            | --- | --- | --- | --- | --- |
            | `second.other` | `low` | none | `null` | Sometimes. |

            ## Endpoints
            """;

    private static final ModuleDescriptor PROBE = new ModuleDescriptor(
            "probe",
            "1.0.0",
            "0.1",
            Set.of(io.shipcheck.backend.module.InputKind.FOLDER),
            List.of(
                    new FindingCodeSpec(
                            "probe.everything",
                            Set.of(Severity.HIGH, Severity.LOW),
                            List.of(
                                    new ParamSpec("text", ParamType.STRING, true, List.of()),
                                    new ParamSpec("kind", ParamType.STRING, true, List.of("red", "blue")),
                                    new ParamSpec("size", ParamType.INTEGER, true, List.of()),
                                    new ParamSpec("ratio", ParamType.NUMBER, true, List.of()),
                                    new ParamSpec("flag", ParamType.BOOLEAN, true, List.of()),
                                    new ParamSpec("labels", ParamType.STRING_LIST, true, List.of()),
                                    new ParamSpec("tags", ParamType.STRING_LIST, true, List.of("a", "b")),
                                    new ParamSpec("sizes", ParamType.INTEGER_LIST, true, List.of()),
                                    new ParamSpec("weights", ParamType.NUMBER_LIST, true, List.of()))),
                    new FindingCodeSpec("probe.nothing", Set.of(Severity.INFO), List.of())));

    private static CatalogueChecks checks(String yaml, String markdown) {
        return new CatalogueChecks(Contract.YAML.readTree(yaml), markdown);
    }

    // ---- the checks tested themselves -----------------------------------------------------------

    @Test
    void givenAModuleWithEveryParamType_whenCheckedAgainstDocumentsThatDescribeItExactly_thenEveryCheckPasses() {
        assertEquals(EnumSet.allOf(ParamType.class), declaredTypes(PROBE), "the made-up module uses every param type");

        assertDoesNotThrow(() -> checks(YAML, MARKDOWN).all(List.of(PROBE)));
    }

    private static Set<ParamType> declaredTypes(ModuleDescriptor module) {
        Set<ParamType> types = EnumSet.noneOf(ParamType.class);
        module.findingCodes().forEach(code -> code.params().forEach(param -> types.add(param.type())));
        return types;
    }

    static Stream<Arguments> deviationsOfTheSchema() {
        return Stream.of(
                Arguments.of("FindingParamSize: {type: integer}", "FindingParamSize: {type: string}", "an integer described as a string"),
                Arguments.of("FindingParamRatio: {type: number}", "FindingParamRatio: {type: integer}", "a number described as an integer"),
                Arguments.of("FindingParamFlag: {type: boolean}", "FindingParamFlag: {type: string}", "a boolean described as a string"),
                Arguments.of("FindingParamText: {type: string}", "FindingParamText: {type: string, enum: [x]}", "an open string described as an enum"),
                Arguments.of("FindingParamKind: {type: string, enum: [red, blue]}", "FindingParamKind: {type: string}", "an enum described as an open string"),
                Arguments.of("enum: [red, blue]", "enum: [red, green]", "another set of values"),
                Arguments.of("FindingParamLabels: {type: array, items: {type: string}}", "FindingParamLabels: {type: string}", "a list described as a scalar"),
                Arguments.of("FindingParamLabels: {type: array, items: {type: string}}", "FindingParamLabels: {type: array}", "a list without its items"),
                Arguments.of("FindingParamLabels: {type: array, items: {type: string}}", "FindingParamLabels: {type: array, items: {type: integer}}", "a list of strings described as integers"),
                Arguments.of("FindingParamTag: {type: string, enum: [a, b]}", "FindingParamTag: {type: string, enum: [a, c]}", "a list of enum values with other values"),
                Arguments.of("FindingParamTag: {type: string, enum: [a, b]}", "FindingParamTag: {type: string}", "a closed list described as open"),
                Arguments.of("FindingParamSizes: {type: array, items: {type: integer}}", "FindingParamSizes: {type: array, items: {type: number}}", "integers described as numbers"),
                Arguments.of("FindingParamWeights: {type: array, items: {type: number}}", "FindingParamWeights: {type: array, items: {type: integer}}", "numbers described as integers"),
                Arguments.of("FindingParamWeights: {type: array, items: {type: number}}", "FindingParamWeights: {type: array, items: {type: number, enum: [1]}}", "numbers described as an enum"),
                Arguments.of("flag: {$ref: '#/components/schemas/FindingParamFlag'}", "", "a declared param that Finding.params does not describe"),
                Arguments.of("flag: {$ref: '#/components/schemas/FindingParamFlag'}", "flag: {$ref: '#/components/schemas/FindingParamText'}", "a param that points at another schema than its own"),
                Arguments.of(
                        "flag: {$ref: '#/components/schemas/FindingParamFlag'}",
                        "flag: {$ref: '#/components/schemas/FindingParamFlag'}\n" + " ".repeat(12) + "ghost: {$ref: '#/components/schemas/FindingParamText'}",
                        "a property that no module declares"),
                Arguments.of("enum: [probe.everything, probe.nothing]", "enum: [probe.everything, probe.nothing, probe.ghost]", "a code of the contract that no module declares"),
                Arguments.of("enum: [probe.everything, probe.nothing]", "enum: [probe.everything]", "a code of a module that the contract lacks"));
    }

    @ParameterizedTest(name = "{2}")
    @MethodSource("deviationsOfTheSchema")
    void givenASchemaThatDeviatesFromTheModule_whenChecked_thenTheChecksFail(String from, String to, String what) {
        assertTrue(YAML.contains(from), "the fixture contains what it mutates: " + from);

        assertThrows(AssertionError.class, () -> checks(YAML.replace(from, to), MARKDOWN).all(List.of(PROBE)), what);
    }

    static Stream<Arguments> deviationsOfTheTable() {
        return Stream.of(
                Arguments.of("`high` or `low`", "`high`", "a severity that the table lacks"),
                Arguments.of("`high` or `low`", "`high`, `low` or `critical`", "a severity that the module lacks"),
                Arguments.of("`size` (integer), `ratio` (number)", "`ratio` (number), `size` (integer)", "the params in another order"),
                Arguments.of("`flag` (boolean), ", "", "a param that the table lacks"),
                Arguments.of("`kind` (`red`, `blue`)", "`kind` (`red`, `blue`, `green`)", "a value that the module does not declare"),
                Arguments.of("| `probe.nothing` | `info` | none |", "| `probe.nothing` | `info` | `x` (string) |", "params for a code without params"),
                Arguments.of("| `probe.nothing` | `info` | none | `null` | Never. |\n", "", "a code without a row"),
                Arguments.of("(module `probe`)", "(module `nothing_like_it`)", "no section for the module"));
    }

    @ParameterizedTest(name = "{2}")
    @MethodSource("deviationsOfTheTable")
    void givenATableThatDeviatesFromTheModule_whenChecked_thenTheChecksFail(String from, String to, String what) {
        assertTrue(MARKDOWN.contains(from), "the fixture contains what it mutates: " + from);

        assertThrows(AssertionError.class, () -> checks(YAML, MARKDOWN.replace(from, to)).all(List.of(PROBE)), what);
    }

    @Test
    void givenSeveralModuleSections_whenTheTableIsRead_thenEachSectionHasOnlyItsOwnRowsAndTheNextHeadingEndsIt() {
        CatalogueChecks checks = checks(YAML, MARKDOWN);

        assertEquals(new TreeSet<>(Set.of("probe", "second")), new TreeSet<>(checks.sections().keySet()));
        assertEquals(new TreeSet<>(Set.of("probe.everything", "probe.nothing")), new TreeSet<>(checks.sections().get("probe").keySet()));
        assertEquals(Set.of("second.other"), checks.sections().get("second").keySet());
    }

    @Test
    void givenTheSameChecksAndAModuleThatTheDocumentsDoNotKnow_whenChecked_thenTheyFailInsteadOfPassingOnEmptyInput() {
        ModuleDescriptor stranger = new ModuleDescriptor(
                "stranger",
                "1.0.0",
                "0.1",
                Set.of(io.shipcheck.backend.module.InputKind.FOLDER),
                List.of(new FindingCodeSpec("stranger.thing", Set.of(Severity.LOW), List.of())));

        assertThrows(AssertionError.class, () -> checks(YAML, MARKDOWN).codesAreTheFindingCodeEnum(List.of(PROBE, stranger)));
        assertThrows(AssertionError.class, () -> checks(YAML, MARKDOWN).catalogueIsTheOneOfTheModules(List.of(PROBE, stranger)));
    }

    // ---- codes that the contract publishes before a module declares them ----------------------------------------

    private static final FindingCodeSpec LATER =
            new FindingCodeSpec("probe.later", Set.of(Severity.HIGH), List.of(ParamSpec.required("later", ParamType.INTEGER)));
    private static final FindingCodeSpec OTHER = new FindingCodeSpec("second.other", Set.of(Severity.LOW), List.of());

    /** The documents of the made-up contract with a pending code of a registered module and one of a module that is not. */
    private static final String PENDING_YAML = YAML
            .replace("enum: [probe.everything, probe.nothing]", "enum: [probe.everything, probe.nothing, probe.later, second.other]")
            .replace(
                    "weights: {$ref: '#/components/schemas/FindingParamWeights'}",
                    "weights: {$ref: '#/components/schemas/FindingParamWeights'}\n" + " ".repeat(12)
                            + "later: {$ref: '#/components/schemas/FindingParamLater'}")
            .replace("FindingParamText: {type: string}", "FindingParamText: {type: string}\n" + " ".repeat(4) + "FindingParamLater: {type: integer}");

    private static final String PENDING_MARKDOWN = MARKDOWN.replace(
            "| `probe.nothing` | `info` | none | `null` | Never. |",
            "| `probe.nothing` | `info` | none | `null` | Never. |\n| `probe.later` | `high` | `later` (integer) | `null` | Later. |");

    private static void checkPending(String yaml, String markdown, List<FindingCodeSpec> pending) {
        new CatalogueChecks(Contract.YAML.readTree(yaml), markdown, new CatalogueChecks.Pending(pending)).all(List.of(PROBE));
    }

    @Test
    void givenPendingCodesThatTheDocumentsDescribe_whenChecked_thenEveryCheckPasses() {
        assertTrue(PENDING_YAML.contains("later:") && PENDING_YAML.contains("FindingParamLater"));

        assertDoesNotThrow(() -> checkPending(PENDING_YAML, PENDING_MARKDOWN, List.of(LATER, OTHER)));
    }

    static Stream<Arguments> deviationsOfAPendingCode() {
        FindingCodeSpec otherSeverity = new FindingCodeSpec("probe.later", Set.of(Severity.LOW), LATER.params());
        FindingCodeSpec otherParam = new FindingCodeSpec("probe.later", Set.of(Severity.HIGH), List.of(ParamSpec.required("size", ParamType.INTEGER)));
        FindingCodeSpec noParams = new FindingCodeSpec("probe.later", Set.of(Severity.HIGH), List.of());
        FindingCodeSpec otherType = new FindingCodeSpec("probe.later", Set.of(Severity.HIGH), List.of(ParamSpec.required("later", ParamType.STRING)));
        FindingCodeSpec closed = new FindingCodeSpec("probe.later", Set.of(Severity.HIGH), List.of(ParamSpec.requiredEnum("later", "x")));
        FindingCodeSpec ghostParam = new FindingCodeSpec(
                "probe.later", Set.of(Severity.HIGH), List.of(ParamSpec.required("later", ParamType.INTEGER), ParamSpec.required("ghost", ParamType.STRING)));
        FindingCodeSpec otherOwnerSeverity = new FindingCodeSpec("second.other", Set.of(Severity.HIGH), List.of());
        FindingCodeSpec otherOwnerParam = new FindingCodeSpec("second.other", Set.of(Severity.LOW), List.of(ParamSpec.required("size", ParamType.INTEGER)));
        FindingCodeSpec declaredToo = new FindingCodeSpec("probe.nothing", Set.of(Severity.INFO), List.of());
        return Stream.of(
                Arguments.of(List.of(otherSeverity, OTHER), "a pending severity that the row does not have"),
                Arguments.of(List.of(otherParam, OTHER), "a pending param that the row does not list"),
                Arguments.of(List.of(noParams, OTHER), "a pending code without the params of its row"),
                Arguments.of(List.of(otherType, OTHER), "a pending param of another type than its schema"),
                Arguments.of(List.of(closed, OTHER), "a pending enum param where the schema is an integer"),
                Arguments.of(List.of(ghostParam, OTHER), "a pending param that Finding.params does not describe"),
                Arguments.of(List.of(LATER, otherOwnerSeverity), "a severity of a module that is not registered, that the row does not have"),
                Arguments.of(List.of(LATER, otherOwnerParam), "a param of a module that is not registered, that the row does not list"),
                Arguments.of(List.of(LATER, OTHER, declaredToo), "a code that is declared and pending"),
                Arguments.of(List.of(LATER), "a code of the contract that nothing declares or lists as pending"),
                Arguments.of(List.of(LATER, OTHER, LATER), "a pending code listed twice"));
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource("deviationsOfAPendingCode")
    void givenAPendingCodeThatDeviatesFromTheDocuments_whenChecked_thenTheChecksFail(List<FindingCodeSpec> pending, String what) {
        assertThrows(AssertionError.class, () -> checkPending(PENDING_YAML, PENDING_MARKDOWN, pending), what);
    }

    @Test
    void givenThePendingCodesOfTheApplication_whenListed_thenTheNamesAreDerivedFromTheSpecifications() {
        // The names are derived from the specifications, whatever they are: when a task declares the pending codes it
        // empties PendingContract.CODES and this test needs no edit. What the pending specifications must match in the
        // documents is checked by CatalogueChecks (all the checks above and in ContractExamplesTest).
        assertEquals(
                io.shipcheck.backend.support.PendingContract.CODES.stream().map(FindingCodeSpec::code).collect(java.util.stream.Collectors.toSet()),
                io.shipcheck.backend.support.PendingContract.FINDING_CODES);
        assertEquals(
                io.shipcheck.backend.support.PendingContract.FINDING_CODES,
                new CatalogueChecks.Pending(io.shipcheck.backend.support.PendingContract.CODES).codes());
        assertEquals(
                new TreeSet<>(Set.of("probe.later", "second.other")),
                new CatalogueChecks.Pending(List.of(LATER, OTHER)).codes());
    }

    // ---- what is specific to core ---------------------------------------------------------------

    private static final Pattern TICKED = Pattern.compile("`([a-z_]+)`");
    private static final ModuleRegistry REGISTRY = new ModuleRegistry(List.of(new CoreModule()));
    private static final ModuleDescriptor CORE = REGISTRY.find("core").orElseThrow().descriptor();

    @Test
    void givenTheSkipReasons_whenTheTableSortsThemBySeverity_thenEveryReasonIsInTheSchemaAndTheModule() {
        CatalogueChecks checks = CatalogueChecks.ofTheContract();
        ParamSpec skipReason = CORE.findingCodes().stream()
                .filter(code -> code.code().equals(CoreModule.ENTRY_SKIPPED))
                .findFirst()
                .orElseThrow()
                .params()
                .get(0);
        Set<String> inSchema = CatalogueChecks.enumValues(checks.schema("FindingParamSkipReason").get("enum"));
        Set<String> inTable = new LinkedHashSet<>();
        Matcher ticked = TICKED.matcher(checks.sections().get("core").get(CoreModule.ENTRY_SKIPPED).get(0));
        while (ticked.find()) {
            if (Severity.fromWire(ticked.group(1)).isEmpty()) {
                inTable.add(ticked.group(1));
            }
        }

        assertEquals(new TreeSet<>(inSchema), new TreeSet<>(skipReason.values()));
        assertEquals(new TreeSet<>(inSchema), new TreeSet<>(inTable));
    }

    @Test
    void givenTheModuleIdAndCodePatterns_whenComparedWithTheSchemas_thenTheyAreTheSame() {
        CatalogueChecks checks = CatalogueChecks.ofTheContract();
        JsonNode moduleId = checks.schema("ModuleId");

        assertEquals(moduleId.get("pattern").asString(), ModuleRegistry.MODULE_ID.pattern());
        assertEquals(checks.schema("FindingParamModule").get("pattern").asString(), ModuleRegistry.MODULE_ID.pattern());
        assertEquals(checks.schema("FindingParamFindingCode").get("pattern").asString(), ModuleRegistry.CODE.pattern());
        assertEquals(100, checks.schema("FindingParamFindingCode").get("maxLength").asInt());
    }
}
