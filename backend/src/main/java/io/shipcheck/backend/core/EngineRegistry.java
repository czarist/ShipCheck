package io.shipcheck.backend.core;

import io.shipcheck.backend.module.Detection;
import io.shipcheck.backend.module.EngineAdapter;
import io.shipcheck.backend.module.EngineCapability;
import io.shipcheck.backend.module.EngineProfile;
import io.shipcheck.backend.module.InputFiles;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jboss.logging.Logger;

/**
 * The engine adapters and the choice among them (docs/module-interface.md, "Engine adapters"). The ids
 * are well formed and unique and exactly one is {@code generic}, which is chosen when no adapter
 * reaches the confidence threshold, so no engine is ever required.
 */
public final class EngineRegistry {

    public static final String GENERIC = "generic";

    /** The lowest confidence at which an adapter is chosen. */
    public static final int MIN_CONFIDENCE = 50;

    private static final Logger LOG = Logger.getLogger(EngineRegistry.class);

    /** The adapter chosen for an input and the detection that justified it. */
    public record Choice(EngineAdapter adapter, Detection detection) {

        public EngineProfile profile() {
            return new AdapterProfile(adapter);
        }
    }

    /** What a module sees of an adapter: its id and its capabilities. */
    record AdapterProfile(EngineAdapter adapter) implements EngineProfile {

        @Override
        public String id() {
            return adapter.id();
        }

        @Override
        public <T extends EngineCapability> Optional<T> capability(Class<T> type) {
            return adapter.capability(type);
        }
    }

    private final List<EngineAdapter> adapters;
    private final EngineAdapter generic;

    public EngineRegistry(Collection<? extends EngineAdapter> candidates) {
        List<EngineAdapter> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparing(EngineAdapter::id, Comparator.nullsFirst(Comparator.naturalOrder())));
        Set<String> ids = new HashSet<>();
        EngineAdapter found = null;
        for (EngineAdapter adapter : sorted) {
            String id = adapter.id();
            if (id == null || !ModuleRegistry.MODULE_ID.matcher(id).matches()) {
                throw new ModuleRegistrationException("E1", "an engine id is not ^[a-z][a-z0-9_]{0,39}$");
            }
            if (!ids.add(id)) {
                throw new ModuleRegistrationException("E2", "engine id '" + id + "' is used twice");
            }
            if (GENERIC.equals(id)) {
                found = adapter;
            }
        }
        if (found == null) {
            throw new ModuleRegistrationException("E3", "the 'generic' engine adapter is not registered");
        }
        this.adapters = List.copyOf(sorted);
        this.generic = found;
    }

    /** Every adapter, ordered by id. */
    public List<EngineAdapter> adapters() {
        return adapters;
    }

    /** The choice when no adapter was asked or none answered: {@code generic}, with no evidence. */
    public Choice fallback() {
        return new Choice(generic, Detection.none());
    }

    /**
     * Asks every adapter, ordered by id. The highest confidence of at least {@link #MIN_CONFIDENCE} wins and a
     * tie goes to the smallest id; none reaching it gives {@code generic}. An adapter that fails counts as 0:
     * a broken adapter never fails the run.
     */
    public Choice detect(InputFiles files) {
        EngineAdapter best = null;
        Detection bestDetection = null;
        for (EngineAdapter adapter : adapters) {
            Detection detection = ask(adapter, files);
            if (detection.confidence() >= MIN_CONFIDENCE
                    && (bestDetection == null || detection.confidence() > bestDetection.confidence())) {
                best = adapter;
                bestDetection = detection;
            }
        }
        return best == null ? new Choice(generic, Detection.none()) : new Choice(best, bestDetection);
    }

    private static Detection ask(EngineAdapter adapter, InputFiles files) {
        try {
            Detection detection = adapter.detect(files);
            if (detection == null) {
                return Detection.none();
            }
            if (detection.confidence() < 0 || detection.confidence() > 100) {
                // a defect of the adapter, like an exception: it counts as 0 (the value is not logged)
                LOG.warnf("Engine adapter %s answered a confidence outside 0 to 100", adapter.id());
                return Detection.none();
            }
            return detection;
        } catch (Exception | LinkageError | StackOverflowError e) {
            // An adapter that throws an exception (a checked one sneaked through included), whose class does not load
            // (a LinkageError) or that recurses without end counts as 0: its defect never fails the run. Any other
            // Error (out of memory, AssertionError, InternalError) is not caught and propagates.
            if (e instanceof InterruptedException) {
                // the interruption is not swallowed with the failure: whoever called detect still sees it
                Thread.currentThread().interrupt();
            }
            LOG.warnf("Engine adapter %s failed to detect: %s", adapter.id(), e.getClass().getSimpleName());
            return Detection.none();
        }
    }
}
