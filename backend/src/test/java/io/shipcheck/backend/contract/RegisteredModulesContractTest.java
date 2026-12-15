package io.shipcheck.backend.contract;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.core.RegisteredModule;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.support.PendingContract;
import jakarta.inject.Inject;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Rule R10 of docs/module-interface.md on the modules the application registers (the beans CDI finds), not on a
 * list written in a test: a module that B7 or B10 adds is checked here without a change to this class. The union
 * of their codes is the {@code FindingCode} enum of {@code docs/api.openapi.yaml}, every param they declare is a
 * property of {@code Finding.params} of the same type and values (every {@code ParamType}), no other property
 * exists, and {@code docs/api.md} has a catalogue section per module with the same codes, severities and params.
 */
@QuarkusTest
@Tag("functional")
class RegisteredModulesContractTest {

    @Inject
    ModuleRegistry registry;

    private List<ModuleDescriptor> descriptors() {
        return registry.modules().stream().map(RegisteredModule::descriptor).toList();
    }

    @Test
    void givenEveryRegisteredModule_whenTheirCodesAndParamsAreComparedWithTheContract_thenTheyAreTheCodesAndParamsOfTheContract() {
        assertFalse(descriptors().isEmpty());
        assertTrue(registry.find("core").isPresent(), "core is registered like any module");

        CatalogueChecks.ofTheContract(new CatalogueChecks.Pending(PendingContract.CODES)).all(descriptors());
    }
}
