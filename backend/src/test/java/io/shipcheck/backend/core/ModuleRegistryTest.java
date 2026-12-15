package io.shipcheck.backend.core;

import static io.shipcheck.backend.support.Modules.code;
import static io.shipcheck.backend.support.Modules.descriptor;
import static io.shipcheck.backend.support.Modules.module;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.support.Modules;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The registration rules R1 to R9 of docs/module-interface.md, one test per rule, and the start-up self check. */
@Tag("unit")
class ModuleRegistryTest {

    private static ModuleRegistry registry(AnalyzerModule... others) {
        List<AnalyzerModule> all = new ArrayList<>(List.of(others));
        all.add(new CoreModule());
        return new ModuleRegistry(all);
    }

    private static String ruleOf(AnalyzerModule... others) {
        return assertThrows(ModuleRegistrationException.class, () -> registry(others)).rule();
    }

    private static ModuleDescriptor with(String id, String version, String api, Set<InputKind> kinds, FindingCodeSpec... codes) {
        return new ModuleDescriptor(id, version, api, kinds, List.of(codes));
    }

    // ---- the built-in module and the happy path ------------------------------------------------

    @Test
    void givenTheBuiltInModuleAlone_whenRegistered_thenItIsReadyWithItsSevenCodesOrderedByCode() {
        ModuleRegistry registry = registry();

        assertEquals(1, registry.modules().size());
        RegisteredModule core = registry.find("core").orElseThrow();
        assertEquals(ModuleState.READY, core.state());
        assertEquals("0.1.0", core.descriptor().version());
        assertEquals(
                List.of(
                        "core.bytes_limit_exceeded",
                        "core.entry_skipped",
                        "core.files_limit_exceeded",
                        "core.findings_truncated",
                        "core.input_empty",
                        "core.module_failed",
                        "core.run_failed"),
                registry.codes());
        assertEquals(registry.codes(), ModuleRegistry.codesOf(core.descriptor()));
        assertTrue(registry.find("other").isEmpty());
    }

    @Test
    void givenSeveralModules_whenRegistered_thenTheyAreOrderedByIdWhateverTheOrderGiven() {
        ModuleRegistry registry = registry(module("zeta", code("zeta.one")), module("alpha", code("alpha.one")));

        assertEquals(List.of("alpha", "core", "zeta"), registry.modules().stream().map(RegisteredModule::id).toList());
        assertEquals(registry.modules().get(0).module().descriptor(), registry.modules().get(0).descriptor());
    }

    @Test
    void givenTheBuiltInModule_whenItIsAskedToAnalyze_thenItNeverAppliesAndDoesNothing() {
        CoreModule core = new CoreModule();

        assertFalse(core.appliesTo(null));
        assertDoesNotThrow(() -> core.analyze(null));
        assertEquals(ModuleHealth.READY, core.selfCheck());
    }

    // ---- R1 ------------------------------------------------------------------------------------

    @Test
    void givenAnIdThatIsNotWellFormed_whenRegistered_thenR1() {
        for (String id : List.of("Alpha", "9lives", "has-dash", "a".repeat(41), "")) {
            assertEquals("R1", ruleOf(module(id)), id);
        }
        assertDoesNotThrow(() -> registry(module("a".repeat(40))));
    }

    @Test
    void givenTwoModulesWithTheSameId_whenRegistered_thenR1() {
        assertEquals("R1", ruleOf(module("alpha"), module("alpha")));
    }

    @Test
    void givenAModuleThatTakesTheIdOfTheBuiltInOne_whenRegistered_thenR1() {
        assertEquals("R1", ruleOf(module("core", code("core.extra"))));
    }

    @Test
    void givenNoBuiltInModule_whenRegistered_thenR1() {
        ModuleRegistrationException e =
                assertThrows(ModuleRegistrationException.class, () -> new ModuleRegistry(List.of(module("alpha"))));

        assertEquals("R1", e.rule());
    }

    // ---- R2 ------------------------------------------------------------------------------------

    @Test
    void givenAVersionThatIsNotMajorMinorPatch_whenRegistered_thenR2() {
        for (String version : List.of("1.0", "1.0.0.0", "v1.0.0", "", "1.a.0")) {
            assertEquals("R2", ruleOf(module(with("alpha", version, "0.1", Set.of(InputKind.FOLDER)))), version);
        }
    }

    @Test
    void givenAModuleApiOtherThanTheCores_whenRegistered_thenR2() {
        for (String api : List.of("0.2", "1.0", "0.0", "0.1.0", "x", "")) {
            assertEquals("R2", ruleOf(module(with("alpha", "1.0.0", api, Set.of(InputKind.FOLDER)))), api);
        }
        assertEquals("R2", ruleOf(module(with("alpha", "1.0.0", null, Set.of(InputKind.FOLDER)))));
        assertEquals("R2", ruleOf(module(with("alpha", null, "0.1", Set.of(InputKind.FOLDER)))));
        assertDoesNotThrow(() -> registry(module(with("alpha", "1.0.0", "0.1", Set.of(InputKind.FOLDER)))));
    }

    // ---- R3 ------------------------------------------------------------------------------------

    @Test
    void givenACodeThatIsNotWellFormed_whenRegistered_thenR3() {
        for (String code : List.of("alpha", "Alpha.one", "alpha.One", "alpha.a.b.c", "alpha.", "alpha..x", "alpha.1x", "alpha.a-b", "alpha." + "x".repeat(100))) {
            assertEquals("R3", ruleOf(module("alpha", code(code))), code);
        }
        assertDoesNotThrow(() -> registry(module("alpha", code("alpha.group.name"))));
    }

    @Test
    void givenTheSameCodeTwice_whenRegistered_thenR3() {
        assertEquals("R3", ruleOf(module("alpha", code("alpha.one"), code("alpha.one"))));
    }

    @Test
    void givenACodeThatIsADotPrefixOfAnother_whenRegistered_thenR3() {
        assertEquals("R3", ruleOf(module("alpha", code("alpha.group"), code("alpha.group.name"))));
        assertDoesNotThrow(() -> registry(module("alpha", code("alpha.group"), code("alpha.group_two"))));
    }

    // ---- R4 ------------------------------------------------------------------------------------

    @Test
    void givenACodeWithoutASeverity_whenRegistered_thenR4() {
        FindingCodeSpec none = new FindingCodeSpec("alpha.one", Set.of(), List.of());

        assertEquals("R4", ruleOf(module(descriptor("alpha", none))));
    }

    // ---- R5 ------------------------------------------------------------------------------------

    @Test
    void givenAParamNameThatIsNotAllowed_whenRegistered_thenR5() {
        for (String name : List.of("Max", "_x", "a-b", "fileCount", "Count", "", "a b")) {
            assertEquals("R5", ruleOf(module("alpha", code("alpha.one", ParamSpec.required(name, ParamType.INTEGER)))), name);
        }
        assertDoesNotThrow(() -> registry(module("alpha", code("alpha.one", ParamSpec.required("maxFiles", ParamType.INTEGER)))));
    }

    @Test
    void givenAParamDeclaredTwiceInOneCode_whenRegistered_thenR5() {
        FindingCodeSpec twice = code("alpha.one", ParamSpec.required("x", ParamType.INTEGER), ParamSpec.required("x", ParamType.INTEGER));

        assertEquals("R5", ruleOf(module(descriptor("alpha", twice))));
    }

    // ---- R6 ------------------------------------------------------------------------------------

    @Test
    void givenAParamWithAnotherTypeInAnotherCode_whenRegistered_thenR6() {
        FindingCodeSpec first = code("alpha.one", ParamSpec.required("size", ParamType.INTEGER));
        FindingCodeSpec second = code("alpha.two", ParamSpec.required("size", ParamType.STRING));

        assertEquals("R6", ruleOf(module(descriptor("alpha", first, second))));
    }

    @Test
    void givenAParamWithAnotherSetOfValuesInAnotherModule_whenRegistered_thenR6() {
        FindingCodeSpec first = code("alpha.one", ParamSpec.requiredEnum("kind", "a", "b"));
        FindingCodeSpec second = code("beta.one", ParamSpec.requiredEnum("kind", "a", "c"));

        assertEquals("R6", ruleOf(module(descriptor("alpha", first)), module(descriptor("beta", second))));
    }

    @Test
    void givenAParamOfTheBuiltInModuleReusedWithTheSameShape_whenRegistered_thenItIsAccepted() {
        ParamSpec cause = ParamSpec.requiredEnum("cause", "interrupted", "input_unavailable", "internal", "timeout", "no_space");

        assertDoesNotThrow(() -> registry(module("alpha", code("alpha.one", cause))));
        assertEquals("R6", ruleOf(module("alpha", code("alpha.one", ParamSpec.requiredEnum("cause", "internal")))));
    }

    // ---- R7 ------------------------------------------------------------------------------------

    @Test
    void givenValuesOnAParamThatIsNotAString_whenRegistered_thenR7() {
        ParamSpec numberWithValues = new ParamSpec("size", ParamType.INTEGER, true, List.of("a"));

        assertEquals("R7", ruleOf(module("alpha", code("alpha.one", numberWithValues))));
    }

    @Test
    void givenAValueThatIsNotLowerSnakeCase_whenRegistered_thenR7() {
        for (String value : List.of("Upper", "1x", "has-dash", "")) {
            assertEquals("R7", ruleOf(module("alpha", code("alpha.one", ParamSpec.requiredEnum("kind", value)))), value);
        }
    }

    @Test
    void givenAParamWithoutAType_whenRegistered_thenR7() {
        ParamSpec untyped = new ParamSpec("size", null, true, List.of());

        assertEquals("R7", ruleOf(module("alpha", code("alpha.one", untyped))));
    }

    @Test
    void givenAListOfStringsWithValuesOrAnOpenString_whenRegistered_thenBothAreAccepted() {
        ParamSpec list = new ParamSpec("kinds", ParamType.STRING_LIST, true, List.of("a", "b"));
        ParamSpec open = new ParamSpec("name", ParamType.STRING, false, List.of());

        assertDoesNotThrow(() -> registry(module("alpha", code("alpha.one", list, open))));
    }

    // ---- R8 ------------------------------------------------------------------------------------

    @Test
    void givenNoInputKind_whenRegistered_thenR8() {
        assertEquals("R8", ruleOf(module(with("alpha", "1.0.0", "0.1", Set.of()))));
        assertEquals("R8", ruleOf(module(with("alpha", "1.0.0", "0.1", null))));
    }

    // ---- R9 ------------------------------------------------------------------------------------

    @Test
    void givenACodeOutsideTheNamespaceOfTheModule_whenRegistered_thenR9() {
        assertEquals("R9", ruleOf(module("alpha", code("beta.one"))));
        assertEquals("R9", ruleOf(module("alpha", code("alphabet.one"))), "the prefix is the id and a dot");
        assertEquals("R9", ruleOf(module("alpha", code("core.entry_skipped"))));
    }

    // ---- self check ----------------------------------------------------------------------------

    @Test
    void givenAModuleWhoseSelfCheckSaysUnavailable_whenRegistered_thenItIsUnavailableAndTheOthersAreReady() {
        AnalyzerModule unavailable = Modules.withHealth(descriptor("alpha", code("alpha.one")), ModuleHealth.unavailable("data file missing"));

        ModuleRegistry registry = registry(unavailable, module("beta"));

        assertEquals(ModuleState.UNAVAILABLE, registry.find("alpha").orElseThrow().state());
        assertEquals(ModuleState.READY, registry.find("beta").orElseThrow().state());
        assertEquals(ModuleState.READY, registry.find("core").orElseThrow().state());
        assertEquals("unavailable", registry.find("alpha").orElseThrow().state().wire());
        assertEquals(List.of("alpha.one", "core.bytes_limit_exceeded"), registry.codes().subList(0, 2), "an unavailable module still declares its codes");
    }

    @Test
    void givenAModuleWhoseSelfCheckThrows_whenRegistered_thenItIsUnavailableAndTheApplicationStarts() {
        ModuleRegistry registry = registry(Modules.brokenSelfCheck(descriptor("alpha", code("alpha.one"))));

        assertEquals(ModuleState.UNAVAILABLE, registry.find("alpha").orElseThrow().state());
    }

    @Test
    void givenAModuleThatReturnsNoHealth_whenRegistered_thenItIsReady() {
        AnalyzerModule silent = Modules.withHealth(descriptor("alpha"), null);

        assertEquals(ModuleState.READY, registry(silent).find("alpha").orElseThrow().state());
    }

    @Test
    void givenTheSeverityEnum_whenReadByWire_thenItRoundTripsAndRanksFromCriticalDownToInfo() {
        for (Severity severity : Severity.values()) {
            assertEquals(severity, Severity.fromWire(severity.wire()).orElseThrow());
        }
        assertEquals(4, Severity.CRITICAL.rank());
        assertEquals(0, Severity.INFO.rank());
        assertTrue(Severity.fromWire("urgent").isEmpty());
        assertEquals(InputKind.ZIP, InputKind.fromWire("zip").orElseThrow());
        assertTrue(InputKind.fromWire("tar").isEmpty());
        assertEquals("folder", InputKind.FOLDER.wire());
    }
}
