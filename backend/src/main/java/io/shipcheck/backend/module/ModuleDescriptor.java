package io.shipcheck.backend.module;

import java.util.List;
import java.util.Set;

/**
 * Identity, versions and everything a module can emit. {@code moduleApi} is the {@code MAJOR.MINOR}
 * of docs/module-interface.md the module was written for.
 */
public record ModuleDescriptor(
        String id, String version, String moduleApi, Set<InputKind> inputKinds, List<FindingCodeSpec> findingCodes) {

    public ModuleDescriptor {
        inputKinds = inputKinds == null ? Set.of() : Set.copyOf(inputKinds);
        findingCodes = findingCodes == null ? List.of() : List.copyOf(findingCodes);
    }
}
