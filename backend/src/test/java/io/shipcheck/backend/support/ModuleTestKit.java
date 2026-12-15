package io.shipcheck.backend.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunFindingSink;
import io.shipcheck.backend.core.RunResultSink;
import io.shipcheck.backend.core.Text;
import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.EngineCapability;
import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.StoredFinding;
import io.shipcheck.backend.module.EngineProfile;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.FindingSink;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ResultSink;
import io.shipcheck.backend.module.RunInfo;
import io.shipcheck.backend.module.SkippedEntry;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a module brings to its tests (docs/module-interface.md, "Tests every module brings"): an input built
 * from a map of path to bytes, a context with a fixed clock, the {@code generic} engine and no cancellation,
 * the sink of the core with the validation of the descriptor, and the findings as the JSON of a golden file.
 * It reads nothing from the disk and starts no application, so a module's golden test is a plain unit test.
 */
public final class ModuleTestKit {

    public static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
    public static final UUID RUN_ID = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    public static final UUID PROJECT_ID = UUID.fromString("018f0000-0000-7000-8000-000000000002");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ModuleTestKit() {}

    /**
     * What a run of a module produced: whether it applied, what the finding sink kept and the result document it put,
     * if any.
     */
    public record Outcome(boolean applied, RunFindingSink.Result result, Optional<RunResultSink.Stored> document) {

        public Outcome(boolean applied, RunFindingSink.Result result) {
            this(applied, result, Optional.empty());
        }

        /** The document the module put, as the canonical JSON the core would store (member names sorted). */
        public String documentJson() {
            return document.orElseThrow(() -> new AssertionError("the module put no result document")).json();
        }

        public List<RunFindingSink.Stored> findings() {
            return result.findings();
        }

        /** Findings and document together: what determinism compares. */
        public String signature() {
            return json() + document.map(RunResultSink.Stored::json).orElse("");
        }

        /** The codes produced, once each, in canonical order. */
        public Set<String> codes() {
            Set<String> codes = new TreeSet<>(Text::compareCodePoints);
            findings().forEach(finding -> codes.add(finding.code()));
            return codes;
        }

        /** The findings as the JSON of a golden file: one object per finding, members and params sorted, pretty printed, LF. */
        public String json() {
            List<Map<String, Object>> list = new ArrayList<>();
            for (RunFindingSink.Stored finding : findings()) {
                Map<String, Object> member = new LinkedHashMap<>();
                member.put("code", finding.code());
                member.put("severity", finding.severity().wire());
                member.put("params", finding.params());
                member.put("path", finding.path());
                member.put("line", finding.line());
                member.put("excerpt", finding.excerpt());
                list.add(member);
            }
            return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(list).replace("\r\n", "\n") + "\n";
        }
    }

    /**
     * What the core hands the module's enrichment (B9) for a run that ended like {@code outcome}: the stored result document
     * and the findings, in the canonical order in which the core stores them.
     */
    public static EnrichmentInput enrichment(String moduleId, String version, Outcome outcome) {
        Map<String, Object> result =
                outcome.document().isPresent() ? JSON.readValue(outcome.documentJson(), new TypeReference<Map<String, Object>>() {}) : Map.of();
        List<StoredFinding> findings = new ArrayList<>();
        for (RunFindingSink.Stored stored : outcome.findings()) {
            findings.add(new StoredFinding(
                    stored.code(), stored.severity(), stored.path(), stored.line(), stored.params(), stored.excerpt()));
        }
        return new EnrichmentInput(RUN_ID.toString(), moduleId, version, result, findings);
    }

    // ---- the input -----------------------------------------------------------------------------

    /** An input of in-memory files; the inventory is in the ordinal order of the path. */
    public static InputFiles files(Map<String, byte[]> contents) {
        return new MemoryFiles(contents, List.of(), true);
    }

    /**
     * Same, with the entries that the ingestion skipped ({@code InputFiles.skippedEntries()}, which the caller gives in
     * any order: they are sorted by path and then reason like the core's) and whether that list is complete.
     */
    public static InputFiles files(Map<String, byte[]> contents, List<SkippedEntry> skipped, boolean skippedComplete) {
        return new MemoryFiles(contents, skipped, skippedComplete);
    }

    /** Pairs of path and UTF-8 text, in the order given. */
    public static Map<String, byte[]> text(String... pathAndContent) {
        if (pathAndContent.length % 2 != 0) {
            throw new IllegalArgumentException("pairs of path and content");
        }
        Map<String, byte[]> contents = new LinkedHashMap<>();
        for (int i = 0; i < pathAndContent.length; i += 2) {
            contents.put(pathAndContent[i], pathAndContent[i + 1].getBytes(StandardCharsets.UTF_8));
        }
        return contents;
    }

    /** The {@code generic} engine: no capability. */
    public static EngineProfile genericEngine() {
        return new EngineProfile() {
            @Override
            public String id() {
                return "generic";
            }

            @Override
            public <T extends EngineCapability> Optional<T> capability(Class<T> type) {
                return Optional.empty();
            }
        };
    }

    public static Cancellation neverCancelled() {
        return () -> false;
    }

    // ---- running -------------------------------------------------------------------------------

    public static Outcome run(AnalyzerModule module, Map<String, byte[]> contents) throws InterruptedException {
        return run(module, files(contents), genericEngine(), neverCancelled(), CLOCK);
    }

    public static Outcome run(
            AnalyzerModule module, InputFiles files, EngineProfile engine, Cancellation cancellation, Clock clock)
            throws InterruptedException {
        return run(module, files, engine, cancellation, clock, InputKind.FOLDER);
    }

    /** Same, for an input of the given kind (a zip is the same inventory; the kind only reaches {@code run().inputKind()}). */
    public static Outcome run(
            AnalyzerModule module,
            InputFiles files,
            EngineProfile engine,
            Cancellation cancellation,
            Clock clock,
            InputKind kind)
            throws InterruptedException {
        ModuleDescriptor descriptor = module.descriptor();
        RunFindingSink sink = new RunFindingSink(descriptor);
        RunResultSink results = new RunResultSink(descriptor.id());
        Context context =
                new Context(new RunInfo(RUN_ID, PROJECT_ID, kind), files, engine, sink, results, clock, cancellation);
        if (!module.appliesTo(context)) {
            return new Outcome(false, sink.result());
        }
        module.analyze(context);
        sink.close();
        results.close();
        return new Outcome(true, sink.result(), results.result());
    }

    // ---- the tests every module brings ---------------------------------------------------------

    /**
     * Golden: the findings are exactly the JSON file {@code /golden/<name>} of the test resources. Compared
     * as JSON, so the file may be formatted by hand; the order of the array is the canonical order of the sink.
     */
    public static void assertGolden(String name, Outcome outcome) throws IOException {
        try (InputStream golden = ModuleTestKit.class.getResourceAsStream("/golden/" + name)) {
            assertTrue(golden != null, "the golden file /golden/" + name + " is in the test resources");
            assertEquals(
                    JSON.readTree(new String(golden.readAllBytes(), StandardCharsets.UTF_8)),
                    JSON.readTree(outcome.json()),
                    outcome.json());
        }
    }

    /**
     * Determinism (D1 to D7): the same input gives equal findings twice, under another default locale and
     * time zone, with another clock and from several threads at once. The defaults are restored.
     */
    public static void assertDeterministic(AnalyzerModule module, Map<String, byte[]> contents) throws Exception {
        String baseline = run(module, contents).signature();
        assertEquals(baseline, run(module, contents).signature(), "the second run");

        Locale locale = Locale.getDefault();
        TimeZone zone = TimeZone.getDefault();
        try {
            for (String tag : List.of("tr-TR", "ar-EG", "de-DE")) {
                Locale.setDefault(Locale.forLanguageTag(tag));
                TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"));
                assertEquals(baseline, run(module, contents).signature(), "under " + tag);
            }
        } finally {
            Locale.setDefault(locale);
            TimeZone.setDefault(zone);
        }

        Clock later = Clock.fixed(Instant.parse("2031-07-04T23:59:59Z"), ZoneOffset.ofHours(14));
        assertEquals(
                baseline,
                run(module, files(contents), genericEngine(), neverCancelled(), later).signature(),
                "with another clock");

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> run(module, contents).signature()));
            }
            for (Future<String> future : futures) {
                assertEquals(baseline, future.get(), "from several threads");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** Declaration: every code the outcomes contain is declared (the sink already refused anything else) and every declared code is produced. */
    public static void assertEveryDeclaredCodeIsProduced(ModuleDescriptor descriptor, List<Outcome> outcomes) {
        Set<String> produced = new TreeSet<>(Text::compareCodePoints);
        outcomes.forEach(outcome -> produced.addAll(outcome.codes()));
        Set<String> declared = new TreeSet<>(Text::compareCodePoints);
        descriptor.findingCodes().forEach(code -> declared.add(code.code()));

        assertTrue(declared.containsAll(produced), "produced codes that are not declared: " + produced);
        assertEquals(declared, produced, "declared codes that no test produces");
    }

    // ---- in-memory input -----------------------------------------------------------------------

    private record Context(
            RunInfo run,
            InputFiles files,
            EngineProfile engine,
            FindingSink findings,
            ResultSink results,
            Clock clock,
            Cancellation cancellation)
            implements AnalysisContext {}

    private static final class MemoryFiles implements InputFiles {

        private final Map<String, byte[]> contents = new LinkedHashMap<>();
        private final List<FileEntry> entries;
        private final List<SkippedEntry> skipped;
        private final boolean skippedComplete;

        MemoryFiles(Map<String, byte[]> given, List<SkippedEntry> skipped, boolean skippedComplete) {
            List<SkippedEntry> ordered = new ArrayList<>(skipped);
            ordered.sort(Comparator.comparing(SkippedEntry::path, Text::compareCodePoints)
                    .thenComparing(SkippedEntry::reason, Text::compareCodePoints));
            this.skipped = List.copyOf(ordered);
            this.skippedComplete = skippedComplete;
            List<String> paths = new ArrayList<>(given.keySet());
            paths.sort(Comparator.comparing(path -> path, Text::compareCodePoints));
            List<FileEntry> inventory = new ArrayList<>();
            for (String path : paths) {
                byte[] bytes = given.get(path).clone();
                contents.put(path, bytes);
                inventory.add(new FileEntry(path, bytes.length));
            }
            this.entries = List.copyOf(inventory);
        }

        @Override
        public List<FileEntry> entries() {
            return entries;
        }

        @Override
        public List<SkippedEntry> skippedEntries() {
            return skipped;
        }

        @Override
        public boolean skippedEntriesComplete() {
            return skippedComplete;
        }

        @Override
        public Optional<FileEntry> find(String path) {
            return entries.stream().filter(entry -> entry.path().equals(path)).findFirst();
        }

        @Override
        public InputStream open(FileEntry entry) throws IOException {
            return new ByteArrayInputStream(bytes(entry));
        }

        @Override
        public byte[] readUpTo(FileEntry entry, int maxBytes) throws IOException {
            byte[] bytes = bytes(entry);
            return Arrays.copyOf(bytes, Math.min(bytes.length, Math.max(0, maxBytes)));
        }

        private byte[] bytes(FileEntry entry) throws IOException {
            byte[] bytes = contents.get(entry.path());
            if (bytes == null) {
                throw new FileNotFoundException("not in the inventory");
            }
            return bytes;
        }
    }
}
