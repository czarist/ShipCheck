package io.shipcheck.backend.modules.build_integrity;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.ReportEnricher;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.build_integrity.ManifestReader.Problem;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Build Integrity (docs/manifest.md): compares the input with the build manifest that it carries. It finds the
 * manifest ({@code shipcheck.manifest.json}, at the root of the input or one folder down), reads and validates it, and
 * says which expected files are missing, have another size, differ in letter case, were skipped by the ingestion, and
 * (when the manifest asks) which files nothing explains. Besides the findings it puts one small result document, with
 * the true counts that the capped findings cannot give (docs/manifest.md, 5.2).
 *
 * <p>The module reads names, sizes and the manifest through {@link InputFiles}; it never opens a path that the manifest
 * names, executes nothing and decides by rules only, so the same input always gives the same findings. It holds no
 * state: every run works on its own context.
 */
@Singleton
public class BuildIntegrityModule implements AnalyzerModule, ReportEnricher {

    public static final String ID = "build_integrity";
    public static final String VERSION = "0.1.0";
    public static final String MODULE_API = "0.1";
    public static final String SUMMARY_SCHEMA = "build_integrity.summary/1";

    public static final String MANIFEST_MISSING = "build_integrity.manifest_missing";
    public static final String MANIFEST_AMBIGUOUS = "build_integrity.manifest_ambiguous";
    public static final String MANIFEST_INVALID = "build_integrity.manifest_invalid";
    public static final String FILE_MISSING = "build_integrity.file_missing";
    public static final String FILE_SIZE_MISMATCH = "build_integrity.file_size_mismatch";
    public static final String FILE_CASE_MISMATCH = "build_integrity.file_case_mismatch";
    public static final String FILE_SKIPPED = "build_integrity.file_skipped";
    public static final String UNEXPECTED_FILE = "build_integrity.unexpected_file";
    public static final String FILE_HASH_MISMATCH = "build_integrity.file_hash_mismatch";
    public static final String BROKEN_REFERENCE = "build_integrity.broken_reference";
    public static final String HASH_NOT_CHECKED = "build_integrity.hash_not_checked";
    public static final String HASHING_LIMITED = "build_integrity.hashing_limited";
    public static final String SKIP_LIST_TRUNCATED = "build_integrity.skip_list_truncated";

    /** The values of {@code skipReason}: the list of the core and of {@code FindingParamSkipReason} (rule R6). */
    static final String[] SKIP_REASONS = {
        "path_traversal",
        "absolute_path",
        "invalid_name",
        "duplicate_name",
        "symlink",
        "special_file",
        "encrypted",
        "unsupported_compression",
        "path_too_long",
        "too_deep",
        "too_large",
        "ratio_exceeded",
        "unreadable"
    };

    private static final Set<Severity> BY_FLAGS = Set.of(Severity.CRITICAL, Severity.HIGH, Severity.MEDIUM);

    private static final ParamSpec FILE_GROUP = ParamSpec.required("fileGroup", ParamType.STRING);

    private static final ModuleDescriptor DESCRIPTOR = new ModuleDescriptor(
            ID,
            VERSION,
            MODULE_API,
            Set.of(InputKind.FOLDER, InputKind.ZIP),
            List.of(
                    new FindingCodeSpec(MANIFEST_MISSING, Set.of(Severity.HIGH), List.of()),
                    new FindingCodeSpec(
                            MANIFEST_AMBIGUOUS,
                            Set.of(Severity.HIGH),
                            List.of(
                                    ParamSpec.required("candidates", ParamType.STRING_LIST),
                                    ParamSpec.required("candidatesTotal", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            MANIFEST_INVALID,
                            Set.of(Severity.HIGH),
                            List.of(
                                    ParamSpec.requiredEnum(
                                            "manifestProblem", ManifestProblem.wireValues().toArray(String[]::new)),
                                    ParamSpec.required("manifestPointer", ParamType.STRING))),
                    new FindingCodeSpec(FILE_MISSING, Set.of(Severity.CRITICAL, Severity.HIGH), List.of(FILE_GROUP)),
                    new FindingCodeSpec(
                            FILE_SIZE_MISMATCH,
                            BY_FLAGS,
                            List.of(
                                    FILE_GROUP,
                                    ParamSpec.required("expectedBytes", ParamType.INTEGER),
                                    ParamSpec.required("actualBytes", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            FILE_CASE_MISMATCH,
                            BY_FLAGS,
                            List.of(FILE_GROUP, ParamSpec.required("foundPath", ParamType.STRING))),
                    new FindingCodeSpec(
                            FILE_SKIPPED, BY_FLAGS, List.of(FILE_GROUP, ParamSpec.requiredEnum("skipReason", SKIP_REASONS))),
                    new FindingCodeSpec(UNEXPECTED_FILE, Set.of(Severity.LOW), List.of()),
                    new FindingCodeSpec(
                            FILE_HASH_MISMATCH,
                            BY_FLAGS,
                            List.of(
                                    FILE_GROUP,
                                    ParamSpec.required("expectedSha256", ParamType.STRING),
                                    ParamSpec.required("actualSha256", ParamType.STRING))),
                    new FindingCodeSpec(
                            BROKEN_REFERENCE, BY_FLAGS, List.of(ParamSpec.required("referenceTarget", ParamType.STRING))),
                    new FindingCodeSpec(HASH_NOT_CHECKED, Set.of(Severity.MEDIUM), List.of(FILE_GROUP)),
                    new FindingCodeSpec(
                            HASHING_LIMITED,
                            Set.of(Severity.MEDIUM),
                            List.of(
                                    ParamSpec.requiredEnum("limitedBy", "bytes", "time"),
                                    ParamSpec.required("maxHashedBytes", ParamType.INTEGER),
                                    ParamSpec.required("notChecked", ParamType.INTEGER))),
                    new FindingCodeSpec(SKIP_LIST_TRUNCATED, Set.of(Severity.MEDIUM), List.of())));

    /** The defaults of {@code shipcheck.build-integrity.*} (docs/manifest.md, 4.4): 8 GiB and 200 seconds. */
    static final long DEFAULT_MAX_HASHED_BYTES = 8L * 1024 * 1024 * 1024;

    static final Duration DEFAULT_HASH_TIME_LIMIT = Duration.ofSeconds(200);

    private final long maxHashedBytes;
    private final long hashTimeLimitMillis;

    /** The module with the defaults of the properties. */
    public BuildIntegrityModule() {
        this(DEFAULT_MAX_HASHED_BYTES, DEFAULT_HASH_TIME_LIMIT);
    }

    @Inject
    public BuildIntegrityModule(BuildIntegrityConfig config) {
        this(config.maxHashedBytes(), config.hashTimeLimit());
    }

    /**
     * @param maxHashedBytes at least 1: it is a param of {@code hashing_limited}
     * @param hashTimeLimit not negative
     * @throws IllegalArgumentException for a value that no run could use, so a wrong property stops the start
     */
    BuildIntegrityModule(long maxHashedBytes, Duration hashTimeLimit) {
        if (maxHashedBytes < 1) {
            throw new IllegalArgumentException("shipcheck.build-integrity.max-hashed-bytes must be at least 1");
        }
        if (hashTimeLimit == null || hashTimeLimit.isNegative()) {
            throw new IllegalArgumentException("shipcheck.build-integrity.hash-time-limit must not be negative");
        }
        this.maxHashedBytes = maxHashedBytes;
        long millis;
        try {
            millis = hashTimeLimit.toMillis();
        } catch (ArithmeticException e) {
            millis = Long.MAX_VALUE;
        }
        this.hashTimeLimitMillis = millis;
    }

    @Override
    public ModuleDescriptor descriptor() {
        return DESCRIPTOR;
    }

    /**
     * Reads a constant manifest with the same reader as a real one and hashes a constant with SHA-256, and compares both
     * results with constants. It reads nothing outside the program.
     */
    @Override
    public ModuleHealth selfCheck() {
        return check(ManifestReader::read, "SHA-256", SHA256_OF_ABC);
    }

    private static final String SHA256_OF_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    /** {@link #selfCheck()} with its three dependencies as arguments, so that every way to be unavailable can be tested. */
    static ModuleHealth check(BiFunction<byte[], String, ManifestReader.Result> reader, String algorithm, String knownHex) {
        byte[] document = ("{\"format\":\"shipcheck.manifest\",\"formatVersion\":1,\n"
                        + "\"files\":[{\"path\":\"a/b.bin\",\"size\":3,\"critical\":true}]}")
                .getBytes(StandardCharsets.UTF_8);
        ManifestReader.Result result = reader.apply(document, "");
        if (result == null
                || !result.valid()
                || result.manifest().files().size() != 1
                || !result.manifest().files().get(0).path().equals("a/b.bin")
                || !Long.valueOf(3).equals(result.manifest().files().get(0).size())
                || !result.manifest().files().get(0).critical()
                || !result.manifest().files().get(0).required()) {
            return ModuleHealth.unavailable("the manifest reader does not read a constant manifest as expected");
        }
        try {
            byte[] hash = MessageDigest.getInstance(algorithm).digest("abc".getBytes(StandardCharsets.UTF_8));
            byte[] known = HexFormat.of().parseHex(knownHex);
            if (!MessageDigest.isEqual(hash, known)) {
                return ModuleHealth.unavailable("SHA-256 of a constant is not the known value");
            }
        } catch (NoSuchAlgorithmException e) {
            return ModuleHealth.unavailable("SHA-256 is not available");
        }
        return ModuleHealth.READY;
    }

    /**
     * The question of the AI report (docs/manifest.md, section 6): a constant instruction and at most 33 facts built from
     * the stored result and findings. Pure, and nothing here knows an AI type.
     */
    @Override
    public ReportPrompt prompt(EnrichmentInput input) {
        return ReportFacts.prompt(input);
    }

    /** A folder or a zip with at least one file: an empty input already has {@code core.input_empty}. */
    @Override
    public boolean appliesTo(AnalysisContext context) {
        InputKind kind = context.run().inputKind();
        return (kind == InputKind.FOLDER || kind == InputKind.ZIP) && !context.files().entries().isEmpty();
    }

    @Override
    public void analyze(AnalysisContext context) throws InterruptedException {
        // the clock of the context is read for nothing but the time bound of hashing (docs/manifest.md, 4.4)
        long started = context.clock().millis();
        InputFiles files = context.files();
        Discovery discovery = Discovery.of(files, context.cancellation());
        switch (discovery.candidates().size()) {
            case 0 -> missing(context);
            case 1 -> single(context, discovery, started);
            default -> ambiguous(context, discovery);
        }
    }

    // ---- BI1: the manifest ---------------------------------------------------------------------

    private static void missing(AnalysisContext context) {
        context.findings().emit(FindingDraft.about(MANIFEST_MISSING, Severity.HIGH, Map.of()));
        if (!context.files().skippedEntriesComplete()) {
            truncated(context);
        }
        context.results().put(SUMMARY_SCHEMA, Summary.withoutManifest("missing").document());
    }

    private static void ambiguous(AnalysisContext context, Discovery discovery) {
        List<String> paths = new ArrayList<>(discovery.candidates().keySet());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("candidates", Discovery.bounded(paths));
        params.put("candidatesTotal", (long) paths.size());
        context.findings().emit(FindingDraft.about(MANIFEST_AMBIGUOUS, Severity.HIGH, params));
        context.results().put(SUMMARY_SCHEMA, Summary.withoutManifest("ambiguous").document());
    }

    private void single(AnalysisContext context, Discovery discovery, long started) throws InterruptedException {
        String path = discovery.candidates().keySet().iterator().next();
        InputFiles files = context.files();
        ManifestReader.Result result;
        FileEntry entry = discovery.candidates().get(path);
        if (entry == null) {
            // the ingestion did not read it
            result = new ManifestReader.Result(null, List.of(new Problem(ManifestProblem.UNREADABLE, "", 0)));
        } else if (entry.sizeBytes() > ManifestReader.MAX_BYTES) {
            result = new ManifestReader.Result(null, List.of(new Problem(ManifestProblem.TOO_LARGE, "", 0)));
        } else {
            result = read(files, entry, path.substring(0, path.length() - ManifestReader.FILE_NAME.length()));
        }
        context.cancellation().throwIfCancelled();
        if (!result.valid()) {
            for (Problem problem : result.problems()) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("manifestProblem", problem.problem().wire());
                params.put("manifestPointer", problem.pointer());
                context.findings()
                        .emit(new FindingDraft(
                                MANIFEST_INVALID,
                                Severity.HIGH,
                                params,
                                path,
                                problem.line() > 0 ? problem.line() : null,
                                null));
            }
            context.results().put(SUMMARY_SCHEMA, Summary.invalid(path).document());
            return;
        }
        new BuildCheck(context, path, result.manifest(), started, maxHashedBytes, hashTimeLimitMillis).run();
    }

    private static ManifestReader.Result read(InputFiles files, FileEntry entry, String prefix) {
        byte[] bytes;
        try {
            bytes = files.readUpTo(entry, ManifestReader.MAX_BYTES + 1);
        } catch (IOException e) {
            return new ManifestReader.Result(null, List.of(new Problem(ManifestProblem.UNREADABLE, "", 0)));
        }
        if (bytes.length > ManifestReader.MAX_BYTES) {
            return new ManifestReader.Result(null, List.of(new Problem(ManifestProblem.TOO_LARGE, "", 0)));
        }
        return ManifestReader.read(bytes, prefix);
    }

    /** One {@code skip_list_truncated}: the list of skipped entries is incomplete and a "not found" could be one of them. */
    static void truncated(AnalysisContext context) {
        context.findings().emit(FindingDraft.about(SKIP_LIST_TRUNCATED, Severity.MEDIUM, Map.of()));
    }
}
