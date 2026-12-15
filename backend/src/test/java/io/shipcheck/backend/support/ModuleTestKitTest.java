package io.shipcheck.backend.support;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InvalidFindingException;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.support.ModuleTestKit.Outcome;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The kit that every module's tests use (docs/module-interface.md, "Tests every module brings"), proved with a
 * small module of its own: golden, determinism and declaration checks pass for a good module and fail for a bad one.
 */
@Tag("unit")
class ModuleTestKitTest {

    private static final ModuleDescriptor SAMPLE = Modules.descriptor(
            "sample",
            new FindingCodeSpec("sample.large_file", Set.of(Severity.HIGH), List.of(ParamSpec.required("sizeBytes", ParamType.INTEGER))),
            new FindingCodeSpec("sample.marker", Set.of(Severity.LOW), List.of(ParamSpec.required("word", ParamType.STRING))));

    /** Reports a file over 10 bytes and each line with TODO; reads through InputFiles only. */
    private static AnalyzerModule sample() {
        return Modules.analyzing(SAMPLE, context -> {
            try {
                for (FileEntry entry : context.files().entries()) {
                    context.cancellation().throwIfCancelled();
                    if (entry.sizeBytes() > 10) {
                        context.findings().emit(new FindingDraft(
                                "sample.large_file", Severity.HIGH, Map.of("sizeBytes", entry.sizeBytes()), entry.path(), null, null));
                    }
                    String[] lines = new String(context.files().readUpTo(entry, 64), StandardCharsets.UTF_8).split("\n");
                    for (int i = 0; i < lines.length; i++) {
                        if (lines[i].contains("TODO")) {
                            context.findings().emit(new FindingDraft(
                                    "sample.marker", Severity.LOW, Map.of("word", "TODO"), entry.path(), i + 1, lines[i]));
                        }
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        });
    }

    private static Map<String, byte[]> input() {
        return ModuleTestKit.text("b/small.txt", "ok", "a.txt", "hello\nTODO fix\nworld\n", "b/Zed.txt", "TODO");
    }

    // ---- golden --------------------------------------------------------------------------------

    @Test
    void givenAFixtureInput_whenTheModuleRuns_thenTheFindingsAreTheGoldenFile() throws Exception {
        Outcome outcome = ModuleTestKit.run(sample(), input());

        assertTrue(outcome.applied());
        ModuleTestKit.assertGolden("sample-module.json", outcome);
        assertEquals(Set.of("sample.large_file", "sample.marker"), outcome.codes());
        assertTrue(outcome.json().endsWith("]\n"));
        assertFalse(outcome.json().contains("\r"));
    }

    @Test
    void givenAFindingThatDiffersFromTheGoldenFile_whenCompared_thenTheAssertionFails() throws Exception {
        Outcome outcome = ModuleTestKit.run(sample(), ModuleTestKit.text("a.txt", "TODO"));

        assertThrows(AssertionError.class, () -> ModuleTestKit.assertGolden("sample-module.json", outcome));
        assertThrows(AssertionError.class, () -> ModuleTestKit.assertGolden("no-such-file.json", outcome));
    }

    // ---- the input -----------------------------------------------------------------------------

    @Test
    void givenFiles_whenTheInventoryIsRead_thenItIsInOrdinalOrderAndReadOnly() throws IOException {
        Map<String, byte[]> contents = input();
        InputFiles files = ModuleTestKit.files(contents);

        assertEquals(List.of("a.txt", "b/Zed.txt", "b/small.txt"), files.entries().stream().map(FileEntry::path).toList());
        assertEquals(new FileEntry("a.txt", 21), files.find("a.txt").orElseThrow());
        assertTrue(files.find("A.txt").isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> files.entries().add(new FileEntry("x", 1)));

        FileEntry entry = files.find("a.txt").orElseThrow();
        assertArrayEquals("hello\nTODO fix\nworld\n".getBytes(StandardCharsets.UTF_8), files.open(entry).readAllBytes());
        assertArrayEquals("hel".getBytes(StandardCharsets.UTF_8), files.readUpTo(entry, 3));
        assertEquals(21, files.readUpTo(entry, 1000).length);
        assertEquals(0, files.readUpTo(entry, -5).length);

        contents.get("a.txt")[0] = 'X';
        assertEquals('h', files.readUpTo(entry, 1)[0], "the kit keeps its own copy");
    }

    @Test
    void givenAnEntryOfAnotherInput_whenOpened_thenItIsAnIoError() {
        InputFiles files = ModuleTestKit.files(input());

        assertThrows(FileNotFoundException.class, () -> files.open(new FileEntry("nope.txt", 1)));
        assertThrows(FileNotFoundException.class, () -> files.readUpTo(new FileEntry("nope.txt", 1), 1));
    }

    @Test
    void givenPathsWithUppercaseAndNonAscii_whenListed_thenTheOrderIsByCodePoint() {
        InputFiles files = ModuleTestKit.files(ModuleTestKit.text("z", "", "é", "", "Z", "", "a", "", "🎮", ""));

        assertEquals(List.of("Z", "a", "z", "é", "🎮"), files.entries().stream().map(FileEntry::path).toList());
    }

    @Test
    void givenPathAndContentPairsThatAreNotPairs_whenBuilt_thenItIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> ModuleTestKit.text("only-a-path"));
        assertEquals(0, ModuleTestKit.text().size());
    }

    @Test
    void givenTheContext_whenAModuleReadsIt_thenItIsTheKitsOwn() throws Exception {
        List<Object> seen = new ArrayList<>();
        AnalyzerModule module = Modules.analyzing(SAMPLE, (AnalysisContext context) -> {
            seen.add(context.engine().id());
            seen.add(context.engine().capability(io.shipcheck.backend.module.EngineCapability.class));
            seen.add(context.clock());
            seen.add(context.run().runId());
            seen.add(context.run().projectId());
            seen.add(context.run().inputKind());
            seen.add(context.cancellation().isCancelled());
        });

        ModuleTestKit.run(module, input());

        assertEquals(
                List.of(
                        "generic",
                        java.util.Optional.empty(),
                        ModuleTestKit.CLOCK,
                        ModuleTestKit.RUN_ID,
                        ModuleTestKit.PROJECT_ID,
                        io.shipcheck.backend.module.InputKind.FOLDER,
                        false),
                seen);
    }

    // ---- applicability, cancellation, declaration ----------------------------------------------

    @Test
    void givenAModuleThatDoesNotApply_whenRun_thenItNeitherAnalyzesNorFinds() throws Exception {
        AnalyzerModule none = new AnalyzerModule() {
            @Override
            public ModuleDescriptor descriptor() {
                return SAMPLE;
            }

            @Override
            public boolean appliesTo(AnalysisContext context) {
                return !context.files().entries().isEmpty();
            }

            @Override
            public void analyze(AnalysisContext context) {
                throw new AssertionError("must not analyze");
            }
        };

        Outcome outcome = ModuleTestKit.run(none, Map.of());

        assertFalse(outcome.applied());
        assertEquals(List.of(), outcome.findings());
        assertEquals("[ ]\n", outcome.json());
    }

    @Test
    void givenACancelledRun_whenTheModuleChecks_thenItStopsWithAnInterruption() {
        IllegalStateException stopped = assertThrows(
                IllegalStateException.class,
                () -> ModuleTestKit.run(sample(), ModuleTestKit.files(input()), ModuleTestKit.genericEngine(), () -> true, ModuleTestKit.CLOCK));

        assertTrue(stopped.getCause() instanceof InterruptedException);
        assertTrue(Thread.interrupted(), "the module restored the interrupt flag; clear it for the next test");
    }

    @Test
    void givenAnUndeclaredFinding_whenTheModuleEmitsIt_thenTheSinkRefusesIt() {
        AnalyzerModule bad = Modules.analyzing(
                SAMPLE, context -> context.findings().emit(FindingDraft.about("sample.not_declared", Severity.HIGH, Map.of())));

        assertThrows(InvalidFindingException.class, () -> ModuleTestKit.run(bad, input()));
    }

    @Test
    void givenEveryDeclaredCodeProduced_whenChecked_thenItPassesAndAMissingCodeFails() throws Exception {
        Outcome both = ModuleTestKit.run(sample(), input());
        Outcome onlyMarker = ModuleTestKit.run(sample(), ModuleTestKit.text("a.txt", "TODO"));

        ModuleTestKit.assertEveryDeclaredCodeIsProduced(SAMPLE, List.of(both));
        ModuleTestKit.assertEveryDeclaredCodeIsProduced(SAMPLE, List.of(onlyMarker, both));
        assertThrows(AssertionError.class, () -> ModuleTestKit.assertEveryDeclaredCodeIsProduced(SAMPLE, List.of(onlyMarker)));
    }

    @Test
    void givenTheRegistryRules_whenTheSampleModuleIsRegistered_thenItPassesThemBesideCore() {
        ModuleRegistry registry = new ModuleRegistry(List.of(new CoreModule(), sample()));

        assertEquals(List.of("core", "sample"), registry.modules().stream().map(module -> module.id()).toList());
    }

    // ---- the result channel, the skipped entries and the kind of the input -----------------------

    @Test
    void givenAModuleThatPutsADocument_whenRun_thenTheOutcomeHasItAsCanonicalJsonAndInTheSignature() throws Exception {
        AnalyzerModule module = Modules.analyzing(
                SAMPLE, context -> context.results().put("sample.summary/1", Map.of("b", 2L, "a", List.of("x"))));

        Outcome outcome = ModuleTestKit.run(module, input());

        assertEquals("sample.summary/1", outcome.document().orElseThrow().schema());
        assertEquals("{\"a\":[\"x\"],\"b\":2}", outcome.documentJson());
        assertTrue(outcome.signature().endsWith("{\"a\":[\"x\"],\"b\":2}"));
    }

    @Test
    void givenAModuleThatPutsNoDocument_whenRun_thenAskingForTheDocumentFails() throws Exception {
        Outcome outcome = ModuleTestKit.run(sample(), input());

        assertTrue(outcome.document().isEmpty());
        assertThrows(AssertionError.class, outcome::documentJson);
    }

    @Test
    void givenAnInvalidDocument_whenTheModuleWrites_thenTheSinkRefusesItLikeTheCoreDoes() {
        AnalyzerModule bad = Modules.analyzing(SAMPLE, context -> context.results().put("other.summary/1", Map.of()));

        assertThrows(io.shipcheck.backend.module.InvalidResultException.class, () -> ModuleTestKit.run(bad, input()));
    }

    @Test
    void givenSkippedEntries_whenTheModuleAsksForThem_thenTheyAreSortedByPathAndReasonAndTheCompletenessIsTheCallers() throws Exception {
        List<io.shipcheck.backend.module.SkippedEntry> given = List.of(
                new io.shipcheck.backend.module.SkippedEntry("b", "symlink"),
                new io.shipcheck.backend.module.SkippedEntry("a", "unreadable"),
                new io.shipcheck.backend.module.SkippedEntry("a", "encrypted"),
                new io.shipcheck.backend.module.SkippedEntry("Z", "too_large"));
        InputFiles files = ModuleTestKit.files(input(), given, false);

        assertEquals(
                List.of(
                        new io.shipcheck.backend.module.SkippedEntry("Z", "too_large"),
                        new io.shipcheck.backend.module.SkippedEntry("a", "encrypted"),
                        new io.shipcheck.backend.module.SkippedEntry("a", "unreadable"),
                        new io.shipcheck.backend.module.SkippedEntry("b", "symlink")),
                files.skippedEntries());
        assertFalse(files.skippedEntriesComplete());
        assertThrows(UnsupportedOperationException.class, () -> files.skippedEntries().clear());
        assertEquals(List.of(), ModuleTestKit.files(input()).skippedEntries());
        assertTrue(ModuleTestKit.files(input()).skippedEntriesComplete());
    }

    @Test
    void givenAZipKind_whenTheModuleRuns_thenTheRunInfoSaysZip() throws Exception {
        List<io.shipcheck.backend.module.InputKind> kinds = new ArrayList<>();
        AnalyzerModule module = Modules.analyzing(SAMPLE, context -> kinds.add(context.run().inputKind()));

        ModuleTestKit.run(
                module,
                ModuleTestKit.files(input()),
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                io.shipcheck.backend.module.InputKind.ZIP);

        assertEquals(List.of(io.shipcheck.backend.module.InputKind.ZIP), kinds);
    }

    @Test
    void givenAModuleWhoseDocumentChangesBetweenRuns_whenCheckedForDeterminism_thenItFailsEvenWithEqualFindings() {
        int[] calls = {0};
        AnalyzerModule unstable = Modules.analyzing(
                SAMPLE, context -> context.results().put("sample.summary/1", Map.of("n", (long) ++calls[0])));

        assertThrows(AssertionError.class, () -> ModuleTestKit.assertDeterministic(unstable, input()));
    }

    // ---- determinism ---------------------------------------------------------------------------

    @Test
    void givenADeterministicModule_whenCheckedUnderOtherDefaults_thenItPassesAndTheDefaultsAreRestored() throws Exception {
        Locale locale = Locale.getDefault();
        TimeZone zone = TimeZone.getDefault();

        ModuleTestKit.assertDeterministic(sample(), input());

        assertEquals(locale, Locale.getDefault());
        assertEquals(zone, TimeZone.getDefault());
    }

    @Test
    void givenAModuleThatDependsOnTheDefaultLocale_whenCheckedForDeterminism_thenItFailsAndTheDefaultsAreRestored() {
        ModuleDescriptor descriptor = Modules.descriptor(
                "locale", new FindingCodeSpec("locale.word", Set.of(Severity.HIGH), List.of(ParamSpec.required("word", ParamType.STRING))));
        AnalyzerModule dependent = Modules.analyzing(
                descriptor,
                context -> context.findings().emit(FindingDraft.about("locale.word", Severity.HIGH, Map.of("word", "TITLE".toLowerCase()))));
        Locale locale = Locale.getDefault();
        TimeZone zone = TimeZone.getDefault();

        assertThrows(AssertionError.class, () -> ModuleTestKit.assertDeterministic(dependent, input()));

        assertEquals(locale, Locale.getDefault());
        assertEquals(zone, TimeZone.getDefault());
    }

    @Test
    void givenAModuleThatReadsTheClock_whenCheckedForDeterminism_thenItFails() {
        ModuleDescriptor descriptor = Modules.descriptor(
                "clocked", new FindingCodeSpec("clocked.year", Set.of(Severity.HIGH), List.of(ParamSpec.required("year", ParamType.INTEGER))));
        AnalyzerModule dependent = Modules.analyzing(
                descriptor,
                context -> context.findings().emit(
                        FindingDraft.about("clocked.year", Severity.HIGH, Map.of("year", context.clock().instant().atZone(java.time.ZoneOffset.UTC).getYear()))));

        assertThrows(AssertionError.class, () -> ModuleTestKit.assertDeterministic(dependent, input()));
    }
}
