package io.shipcheck.backend.core;

import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.jboss.logging.Logger;

/**
 * The modules of the application: validated against the rules R1 to R9 of docs/module-interface.md
 * ("Registration and validation") and self-checked once. A rule violation throws
 * {@link ModuleRegistrationException}, so the application does not start; a failed self check only
 * makes that module {@link ModuleState#UNAVAILABLE}, and the reason goes to the local log.
 *
 * <p>The list is immutable and ordered by id, {@code core} included.
 */
public final class ModuleRegistry {

    private static final Logger LOG = Logger.getLogger(ModuleRegistry.class);

    /** A module id or an engine id. */
    public static final Pattern MODULE_ID = Pattern.compile("^[a-z][a-z0-9_]{0,39}$");
    private static final Pattern SEMVER = Pattern.compile("^[0-9]+\\.[0-9]+\\.[0-9]+$");
    private static final Pattern MODULE_API = Pattern.compile("^([0-9]+)\\.([0-9]+)$");
    /** A well-formed finding code (R3); the length limit of 100 is checked beside it. */
    public static final Pattern CODE = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*){1,2}$");
    private static final Pattern PARAM_NAME = Pattern.compile("^[a-z][A-Za-z0-9]*$");
    private static final Pattern ENUM_VALUE = Pattern.compile("^[a-z][a-z0-9_]*$");

    private final List<RegisteredModule> modules;

    public ModuleRegistry(Collection<? extends AnalyzerModule> candidates) {
        List<AnalyzerModule> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparing(module -> module.descriptor().id() == null ? "" : module.descriptor().id()));
        validate(sorted);
        List<RegisteredModule> registered = new ArrayList<>();
        for (AnalyzerModule module : sorted) {
            registered.add(new RegisteredModule(module, module.descriptor(), selfCheck(module)));
        }
        this.modules = List.copyOf(registered);
    }

    public List<RegisteredModule> modules() {
        return modules;
    }

    public Optional<RegisteredModule> find(String id) {
        return modules.stream().filter(module -> module.id().equals(id)).findFirst();
    }

    /** The codes of one module, ordered by code (ordinal). */
    public static List<String> codesOf(ModuleDescriptor descriptor) {
        return descriptor.findingCodes().stream()
                .map(FindingCodeSpec::code)
                .sorted(Text::compareCodePoints)
                .toList();
    }

    /** Every declared code of every module, ordered by code. */
    public List<String> codes() {
        return modules.stream()
                .flatMap(module -> codesOf(module.descriptor()).stream())
                .sorted(Text::compareCodePoints)
                .toList();
    }

    private static ModuleState selfCheck(AnalyzerModule module) {
        String id = module.descriptor().id();
        try {
            ModuleHealth health = module.selfCheck();
            if (health == null || health.ready()) {
                return ModuleState.READY;
            }
            LOG.warnf("Module %s is unavailable: %s", id, health.reason());
        } catch (RuntimeException e) {
            LOG.warnf("Module %s is unavailable: its self check failed with %s", id, e.getClass().getSimpleName());
        }
        return ModuleState.UNAVAILABLE;
    }

    // ---- R1 to R9 --------------------------------------------------------------------------

    private static void validate(List<AnalyzerModule> sorted) {
        Set<String> ids = new HashSet<>();
        Set<String> allCodes = new HashSet<>();
        Map<String, ParamShape> shapes = new HashMap<>();
        boolean hasCore = false;
        for (AnalyzerModule module : sorted) {
            ModuleDescriptor descriptor = module.descriptor();
            String id = descriptor.id();
            // R1
            if (id == null || !MODULE_ID.matcher(id).matches()) {
                throw new ModuleRegistrationException("R1", "a module id is not ^[a-z][a-z0-9_]{0,39}$");
            }
            if (!ids.add(id)) {
                throw new ModuleRegistrationException("R1", "module id '" + id + "' is used twice");
            }
            boolean builtIn = module instanceof CoreModule;
            if (CoreModule.ID.equals(id) != builtIn) {
                throw new ModuleRegistrationException("R1", "the id 'core' belongs to the built-in module only");
            }
            hasCore |= builtIn;
            // R2
            if (descriptor.version() == null || !SEMVER.matcher(descriptor.version()).matches()) {
                throw new ModuleRegistrationException("R2", "module '" + id + "' version is not MAJOR.MINOR.PATCH");
            }
            if (!acceptsModuleApi(descriptor.moduleApi())) {
                throw new ModuleRegistrationException(
                        "R2", "module '" + id + "' was written for another moduleApi than " + CoreModule.MODULE_API);
            }
            // R8
            if (descriptor.inputKinds().isEmpty()) {
                throw new ModuleRegistrationException("R8", "module '" + id + "' declares no input kind");
            }
            Set<String> ownCodes = new HashSet<>();
            for (FindingCodeSpec spec : descriptor.findingCodes()) {
                validateCode(id, spec, ownCodes, allCodes);
                validateParams(id, spec, shapes);
            }
        }
        if (!hasCore) {
            throw new ModuleRegistrationException("R1", "the built-in module 'core' is not registered");
        }
        validateNoPrefixes(allCodes);
    }

    private static boolean acceptsModuleApi(String moduleApi) {
        if (moduleApi == null) {
            return false;
        }
        var wanted = MODULE_API.matcher(moduleApi);
        var core = MODULE_API.matcher(CoreModule.MODULE_API);
        if (!wanted.matches() || !core.matches()) {
            return false;
        }
        boolean sameMajor = wanted.group(1).equals(core.group(1));
        // While the document is 0.x a minor change may break modules, so MAJOR.MINOR must be equal.
        return "0".equals(core.group(1)) ? sameMajor && wanted.group(2).equals(core.group(2)) : sameMajor;
    }

    private static void validateCode(String id, FindingCodeSpec spec, Set<String> ownCodes, Set<String> allCodes) {
        String code = spec.code();
        // R3: format, then R9: the namespace, then uniqueness across all modules
        if (code == null || code.length() > 100 || !CODE.matcher(code).matches()) {
            throw new ModuleRegistrationException("R3", "module '" + id + "' has a code that is not well formed");
        }
        if (!code.startsWith(id + ".")) {
            throw new ModuleRegistrationException(
                    "R9", "module '" + id + "' declares the code '" + code + "' outside its namespace");
        }
        if (!ownCodes.add(code) || !allCodes.add(code)) {
            throw new ModuleRegistrationException("R3", "the code '" + code + "' is declared twice");
        }
        // R4
        if (spec.severities().isEmpty()) {
            throw new ModuleRegistrationException("R4", "the code '" + code + "' has no severity");
        }
    }

    private static void validateNoPrefixes(Set<String> allCodes) {
        for (String code : allCodes) {
            for (String other : allCodes) {
                if (other.startsWith(code + ".")) {
                    throw new ModuleRegistrationException(
                            "R3", "the code '" + code + "' is a dot-prefix of the code '" + other + "'");
                }
            }
        }
    }

    private record ParamShape(ParamType type, Set<String> values) {}

    private static void validateParams(String id, FindingCodeSpec spec, Map<String, ParamShape> shapes) {
        Set<String> names = new HashSet<>();
        for (ParamSpec param : spec.params()) {
            String name = param.name();
            // R5
            if (name == null || !PARAM_NAME.matcher(name).matches() || name.endsWith("Count")) {
                throw new ModuleRegistrationException(
                        "R5", "the code '" + spec.code() + "' has a param name that is not allowed");
            }
            if (!names.add(name)) {
                throw new ModuleRegistrationException(
                        "R5", "the code '" + spec.code() + "' declares the param '" + name + "' twice");
            }
            // R7
            if (param.type() == null) {
                throw new ModuleRegistrationException("R7", "the param '" + name + "' has no type");
            }
            if (!param.values().isEmpty()) {
                if (!param.type().allowsValues()) {
                    throw new ModuleRegistrationException(
                            "R7", "the param '" + name + "' has values but is not a string or a list of strings");
                }
                for (String value : param.values()) {
                    if (value == null || !ENUM_VALUE.matcher(value).matches()) {
                        throw new ModuleRegistrationException(
                                "R7", "the param '" + name + "' has a value that is not lower snake case");
                    }
                }
            }
            // R6
            ParamShape shape = new ParamShape(param.type(), new TreeSet<>(param.values()));
            ParamShape known = shapes.putIfAbsent(name, shape);
            if (known != null && !known.equals(shape)) {
                throw new ModuleRegistrationException(
                        "R6",
                        "the param '" + name + "' of module '" + id + "' differs in type or values from its other uses");
            }
        }
    }
}
