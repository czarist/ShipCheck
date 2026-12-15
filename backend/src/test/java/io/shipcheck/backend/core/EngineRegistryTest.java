package io.shipcheck.backend.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.engine.generic.GenericEngineAdapter;
import io.shipcheck.backend.module.Detection;
import io.shipcheck.backend.module.EngineAdapter;
import io.shipcheck.backend.module.EngineCapability;
import io.shipcheck.backend.module.EngineProfile;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.support.LogCapture;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The engine registry rules and the choice of docs/module-interface.md ("Engine adapters"). */
@Tag("unit")
class EngineRegistryTest {

    /** A capability a module could define, to show that it reaches the module through the profile. */
    interface SceneReader extends EngineCapability {}

    private static final class Fake implements EngineAdapter {
        private final String id;
        private final Supplier<Detection> detection;
        private final SceneReader capability;

        Fake(String id, Supplier<Detection> detection, SceneReader capability) {
            this.id = id;
            this.detection = detection;
            this.capability = capability;
        }

        static Fake confident(String id, int confidence) {
            return new Fake(id, () -> new Detection(confidence, List.of(id + ".marker")), null);
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public Detection detect(InputFiles files) {
            return detection.get();
        }

        @Override
        public <T extends EngineCapability> Optional<T> capability(Class<T> type) {
            return type.isInstance(capability) ? Optional.of(type.cast(capability)) : Optional.empty();
        }
    }

    private static EngineRegistry registry(EngineAdapter... adapters) {
        List<EngineAdapter> all = new ArrayList<>(List.of(adapters));
        all.add(new GenericEngineAdapter());
        return new EngineRegistry(all);
    }

    @Test
    void givenOnlyTheGenericAdapter_whenAnInputIsDetected_thenGenericIsChosenWithConfidenceZero() {
        EngineRegistry registry = registry();

        EngineRegistry.Choice choice = registry.detect(null);

        assertEquals("generic", choice.adapter().id());
        assertEquals(0, choice.detection().confidence());
        assertEquals("generic", choice.profile().id());
        assertTrue(choice.profile().capability(SceneReader.class).isEmpty());
        assertEquals(List.of("generic"), registry.adapters().stream().map(EngineAdapter::id).toList());
    }

    @Test
    void givenSeveralAdapters_whenTheHighestConfidenceIsAtLeastFifty_thenItWins() {
        EngineRegistry registry = registry(Fake.confident("godot", 70), Fake.confident("unity", 90), Fake.confident("unreal", 49));

        assertEquals("unity", registry.detect(null).adapter().id());
        assertEquals(List.of("unity.marker"), registry.detect(null).detection().evidence());
    }

    @Test
    void givenATieOnTheHighestConfidence_whenDetected_thenTheSmallestIdWins() {
        EngineRegistry registry = registry(Fake.confident("unity", 80), Fake.confident("godot", 80), Fake.confident("unreal", 80));

        assertEquals("godot", registry.detect(null).adapter().id());
    }

    @Test
    void givenNoAdapterReachingFifty_whenDetected_thenGenericIsChosen() {
        EngineRegistry registry = registry(Fake.confident("godot", 49), Fake.confident("unity", 10));

        assertEquals("generic", registry.detect(null).adapter().id());
        assertEquals(50, EngineRegistry.MIN_CONFIDENCE);
    }

    @Test
    void givenAnAdapterThatFailsOrAnswersNothing_whenDetected_thenItCountsAsZeroAndTheRunGoesOn() {
        Fake throwing = new Fake("godot", () -> {
            throw new IllegalStateException("broken marker table");
        }, null);
        Fake silent = new Fake("unreal", () -> null, null);

        EngineRegistry registry = registry(throwing, silent, Fake.confident("unity", 60));

        assertEquals("unity", registry.detect(null).adapter().id());
        assertEquals("generic", registry(throwing, silent).detect(null).adapter().id());
    }

    @Test
    void givenAnAdapterWithAConfidenceOutsideZeroToOneHundred_whenDetected_thenItIsADefectCountsAsZeroAndIsLoggedWithoutTheValue() {
        for (int outOfRange : new int[] {101, 1000, Integer.MAX_VALUE, -1, Integer.MIN_VALUE}) {
            try (LogCapture log = new LogCapture()) {
                // 101 would beat the honest 60 if it were believed; a negative one must not win the tie of zeros either
                EngineRegistry registry = registry(Fake.confident("unity", 60), Fake.confident("godot", outOfRange));

                assertEquals("unity", registry.detect(null).adapter().id(), "confidence " + outOfRange);
                assertTrue(log.contains("Engine adapter godot answered a confidence outside 0 to 100"), log.lines().toString());
                assertTrue(!log.contains(Integer.toString(outOfRange)), "the value is not logged: " + log.linesWith(Integer.toString(outOfRange)));
            }
        }
        assertEquals("generic", registry(Fake.confident("godot", 101)).detect(null).adapter().id());
        // the ends of the range are valid
        assertEquals("godot", registry(Fake.confident("godot", 100)).detect(null).adapter().id());
        assertEquals("generic", registry(Fake.confident("godot", 0)).detect(null).adapter().id());
    }

    @Test
    void givenTheChosenAdapter_whenAModuleAsksForACapability_thenItGetsTheOneTheAdapterImplements() {
        SceneReader reader = new SceneReader() {};
        EngineRegistry registry = registry(new Fake("unity", () -> new Detection(95, List.of()), reader));

        EngineProfile profile = registry.detect(null).profile();

        assertEquals("unity", profile.id());
        assertSame(reader, profile.capability(SceneReader.class).orElseThrow());
        assertTrue(profile.capability(EngineCapability.class).isPresent());
    }

    @Test
    void givenAnEngineIdThatIsNotWellFormedOrUsedTwice_whenRegistered_thenItIsRefused() {
        for (String id : new String[] {"Unity", "9x", "a-b", ""}) {
            assertEquals("E1", assertThrows(ModuleRegistrationException.class, () -> registry(Fake.confident(id, 1))).rule(), id);
        }
        assertEquals("E2", assertThrows(ModuleRegistrationException.class, () -> registry(Fake.confident("unity", 1), Fake.confident("unity", 2))).rule());
    }

    @Test
    void givenNoGenericAdapter_whenRegistered_thenItIsRefused() {
        ModuleRegistrationException e =
                assertThrows(ModuleRegistrationException.class, () -> new EngineRegistry(List.of(Fake.confident("unity", 1))));

        assertEquals("E3", e.rule());
        assertEquals("E2", assertThrows(ModuleRegistrationException.class, () -> new EngineRegistry(List.of(new GenericEngineAdapter(), new GenericEngineAdapter()))).rule());
    }

    @Test
    void givenTheGenericAdapter_whenItIsAsked_thenItNeverDetectsAndHasNoCapability() {
        GenericEngineAdapter generic = new GenericEngineAdapter();

        assertEquals(Detection.none(), generic.detect(null));
        assertTrue(generic.capability(SceneReader.class).isEmpty());
        assertEquals("generic", GenericEngineAdapter.ID);
        assertEquals(List.of(), new Detection(1, null).evidence());
    }
}
