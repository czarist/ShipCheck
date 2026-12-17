package io.shipcheck.backend.modules.performance_budget;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.InvalidFindingException;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.ReportEnricher;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.performance_budget.CaptureReader.Problem;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Performance Budget (docs/performance-budget.md): reads the captures of the input of a run (files named
 * {@code *.perf-capture.json}, at any depth, at most six judged), validates each with the strict reader and says what is
 * wrong with a capture that cannot be used. P1 (B14) delivers the discovery, the parse and the model of scenes and
 * visits: the findings {@code capture_invalid}, {@code capture_empty}, {@code captures_not_analyzed} and
 * {@code frames_without_scene}, and the members of the file in the result document. The rules PB4 to PB8, their four
 * properties and the AI summary come with later tasks.
 *
 * <p>The module reads names, sizes and the captures through {@link InputFiles}; it executes nothing and decides by rules
 * only, so the same input always gives the same findings. It holds no state: every run works on its own context.
 */
@Singleton
public class PerformanceBudgetModule implements AnalyzerModule, ReportEnricher {

    public static final String ID = "performance_budget";
    public static final String VERSION = "0.1.0";
    public static final String MODULE_API = "0.1";
    public static final String SUMMARY_SCHEMA = "performance_budget.summary/1";

    public static final String CAPTURE_INVALID = "performance_budget.capture_invalid";
    public static final String CAPTURE_EMPTY = "performance_budget.capture_empty";
    public static final String CAPTURES_NOT_ANALYZED = "performance_budget.captures_not_analyzed";
    public static final String FRAMES_WITHOUT_SCENE = "performance_budget.frames_without_scene";

    /** How many captures a run judges (docs/performance-budget.md, 1.1). */
    static final int MAX_CAPTURES = 6;

    private static final ModuleDescriptor DESCRIPTOR = new ModuleDescriptor(
            ID,
            VERSION,
            MODULE_API,
            Set.of(InputKind.FOLDER, InputKind.ZIP),
            List.of(
                    new FindingCodeSpec(
                            CAPTURE_INVALID,
                            Set.of(Severity.HIGH),
                            List.of(
                                    ParamSpec.requiredEnum(
                                            "captureProblem", CaptureProblem.wireValues().toArray(String[]::new)),
                                    ParamSpec.required("capturePointer", ParamType.STRING))),
                    new FindingCodeSpec(CAPTURE_EMPTY, Set.of(Severity.MEDIUM), List.of()),
                    new FindingCodeSpec(
                            CAPTURES_NOT_ANALYZED,
                            Set.of(Severity.MEDIUM),
                            List.of(
                                    ParamSpec.required("maxCaptures", ParamType.INTEGER),
                                    ParamSpec.required("capturesTotal", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            FRAMES_WITHOUT_SCENE,
                            Set.of(Severity.LOW),
                            List.of(ParamSpec.required("unscopedFrames", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.LOW_FPS_SUSTAINED,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            required("sceneId", "minFps", "sustainMs", "lowFpsRuns", "longestLowFpsMs", "lowestFps",
                                    "firstFrameIndex", "startMs")),
                    new FindingCodeSpec(
                            Rules.FRAME_SPIKES,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            required("sceneId", "spikeMs", "maxSpikes", "spikeFrames", "worstFrameMs", "firstFrameIndex",
                                    "startMs")),
                    new FindingCodeSpec(
                            Rules.DRAW_CALLS_OVER,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            required("sceneId", "maxDrawCalls", "drawCallsP95", "peakDrawCalls", "firstFrameIndex", "startMs")),
                    new FindingCodeSpec(
                            Rules.MEMORY_OVER,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            required("sceneId", "maxMemoryBytes", "peakMemoryBytes", "firstFrameIndex", "startMs")),
                    new FindingCodeSpec(
                            Rules.MEMORY_GROWTH,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            required("sceneId", "maxGrowthBytesPerMinute", "growthBytesPerMinute", "memoryStartBytes",
                                    "memoryEndBytes", "firstFrameIndex", "startMs")),
                    new FindingCodeSpec(
                            Rules.CAPTURE_GAP,
                            Set.of(Severity.MEDIUM),
                            required("sceneId", "gaps", "longestGapMs", "firstFrameIndex", "startMs")),
                    new FindingCodeSpec(Rules.SCENE_NOT_CAPTURED, Set.of(Severity.MEDIUM), required("sceneId"))));

    /** Required params: {@code sceneId} is a string, every other one an integer (docs/performance-budget.md, 5.1). */
    private static List<ParamSpec> required(String... names) {
        List<ParamSpec> specs = new ArrayList<>();
        for (String name : names) {
            specs.add(ParamSpec.required(name, name.equals("sceneId") ? ParamType.STRING : ParamType.INTEGER));
        }
        return List.copyOf(specs);
    }

    private final Thresholds thresholds;

    /** The module with the defaults of the properties. */
    public PerformanceBudgetModule() {
        this(Thresholds.defaults());
    }

    /**
     * @throws IllegalArgumentException for a value that no run could use, naming the property, so a wrong property stops
     *     the start
     */
    @Inject
    public PerformanceBudgetModule(PerformanceBudgetConfig config) {
        this(Thresholds.of(config));
    }

    PerformanceBudgetModule(Thresholds thresholds) {
        this.thresholds = thresholds;
    }

    /** The thresholds in force. */
    Thresholds thresholds() {
        return thresholds;
    }

    /** The question of the AI summary of the result (docs/performance-budget.md, 6): facts of the stored result, no file. */
    @Override
    public ReportPrompt prompt(EnrichmentInput input) {
        return ReportFacts.prompt(input);
    }

    @Override
    public ModuleDescriptor descriptor() {
        return DESCRIPTOR;
    }

    /**
     * Reads a constant two-frame capture with the same reader as a real one, assigns its frames to scenes and builds the
     * entry of the result document, and compares what it gets with constants. It reads nothing outside the program.
     */
    @Override
    public ModuleHealth selfCheck() {
        return check(CaptureReader::read);
    }

    /** {@link #selfCheck()} with its dependency as an argument, so that every way to be unavailable can be tested. */
    static ModuleHealth check(Function<byte[], CaptureReader.Result> reader) {
        byte[] document = ("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1,\n"
                        + "\"scenes\":[\"a\",\"b\"],\"markers\":[[0,0],[20000,1]],\n"
                        + "\"frames\":[[0,20000],[20000,20000]]}")
                .getBytes(StandardCharsets.UTF_8);
        CaptureReader.Result result = reader.apply(document);
        if (result == null
                || !result.valid()
                || result.capture().scenes().size() != 2
                || result.capture().frames().size != 2
                || result.capture().frames().time[1] != 20_000
                || result.capture().markers().size != 2) {
            return ModuleHealth.unavailable("the capture reader does not read a constant capture as expected");
        }
        Model model = Model.of(result.capture());
        if (model.unscopedFrames() != 0
                || model.originUs() != 0
                || model.spanUs() != 40_000
                || model.scenes().get(0).visits() != 1
                || model.scenes().get(1).frames() != 1
                || Summary.milliseconds(1_500) != 2) {
            return ModuleHealth.unavailable("the capture model does not assign a constant capture as expected");
        }
        StringBuilder slow = new StringBuilder("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1,"
                + "\"scenes\":[\"a\"],\"frames\":[");
        for (int i = 0; i < 20; i++) {
            slow.append(i == 0 ? "" : ",").append('[').append(i * 40_000).append(",40000]");
        }
        CaptureReader.Result twenty = reader.apply(slow.append("]}").toString().getBytes(StandardCharsets.UTF_8));
        boolean numbers;
        try {
            numbers = twenty != null
                    && twenty.valid()
                    && Rules.selfTest(twenty.capture(), Model.of(twenty.capture()), () -> false);
        } catch (InterruptedException | RuntimeException e) {
            numbers = false;
        }
        if (!numbers) {
            return ModuleHealth.unavailable("the percentile, window or rate rules do not give the expected numbers on constants");
        }
        return ModuleHealth.READY;
    }

    /** A folder or a zip that has at least one capture: otherwise there is nothing to say (docs/performance-budget.md, 1.2). */
    @Override
    public boolean appliesTo(AnalysisContext context) {
        InputKind kind = context.run().inputKind();
        if (kind != InputKind.FOLDER && kind != InputKind.ZIP) {
            return false;
        }
        try {
            return !Discovery.of(context.files(), () -> false).candidates().isEmpty();
        } catch (InterruptedException e) {
            throw new IllegalStateException("a discovery that cannot be cancelled was interrupted", e);
        }
    }

    @Override
    public void analyze(AnalysisContext context) throws InterruptedException {
        InputFiles files = context.files();
        Discovery discovery = Discovery.of(files, context.cancellation());
        int total = discovery.candidates().size();
        if (total > MAX_CAPTURES) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("maxCaptures", (long) MAX_CAPTURES);
            params.put("capturesTotal", (long) total);
            context.findings().emit(FindingDraft.about(CAPTURES_NOT_ANALYZED, Severity.MEDIUM, params));
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map.Entry<String, FileEntry> candidate : discovery.candidates().entrySet()) {
            if (entries.size() >= MAX_CAPTURES) {
                break;
            }
            context.cancellation().throwIfCancelled();
            entries.add(judge(context, candidate.getKey(), candidate.getValue()));
        }
        context.results().put(SUMMARY_SCHEMA, Summary.document(total, entries, thresholds.toDocument()));
    }

    /** One capture: its findings and its entry of the result document. */
    private Map<String, Object> judge(AnalysisContext context, String path, FileEntry entry) throws InterruptedException {
        CaptureReader.Result result = read(context, entry);
        if (!result.valid()) {
            for (Problem problem : result.problems()) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("captureProblem", problem.problem().wire());
                params.put("capturePointer", problem.pointer());
                try {
                    context.findings()
                            .emit(new FindingDraft(
                                    CAPTURE_INVALID,
                                    Severity.HIGH,
                                    params,
                                    path,
                                    problem.line() > 0 ? problem.line() : null,
                                    null));
                } catch (InvalidFindingException e) {
                    // Defence: a finding the run refuses (a path or a pointer it cannot store) loses that one finding,
                    // never the judgement of the other captures. Discovery already yields only storable paths.
                    context.cancellation().throwIfCancelled();
                }
            }
            return Summary.invalid(path);
        }
        Capture capture = result.capture();
        Model model = Model.of(capture);
        if (capture.frames().size == 0) {
            context.findings().emit(new FindingDraft(CAPTURE_EMPTY, Severity.MEDIUM, Map.of(), path, null, null));
            return Summary.of(path, capture, model);
        }
        if (model.unscopedFrames() > 0) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("unscopedFrames", model.unscopedFrames());
            context.findings().emit(new FindingDraft(FRAMES_WITHOUT_SCENE, Severity.LOW, params, path, null, null));
        }
        Rules.Analysis analysis = Rules.analyze(capture, model, thresholds, context.cancellation());
        for (Rules.Finding finding : analysis.findings()) {
            context.findings()
                    .emit(new FindingDraft(finding.code(), finding.severity(), finding.params(), path, null, null));
        }
        return Summary.of(path, capture, model, analysis);
    }

    /**
     * Reads and parses one candidate. A failed read (the ingestion skipped the entry, an I/O error, a file that grew or
     * shrank, anything unchecked) is {@code unreadable}; only that capture is lost. The stop of the run is never caught.
     */
    private static CaptureReader.Result read(AnalysisContext context, FileEntry entry) throws InterruptedException {
        if (entry == null) {
            return failure(CaptureProblem.UNREADABLE);
        }
        if (entry.sizeBytes() > CaptureReader.MAX_BYTES) {
            return failure(CaptureProblem.TOO_LARGE);
        }
        byte[] bytes;
        try {
            bytes = context.files().readUpTo(entry, CaptureReader.MAX_BYTES + 1);
        } catch (IOException | RuntimeException e) {
            context.cancellation().throwIfCancelled();
            return failure(CaptureProblem.UNREADABLE);
        }
        if (bytes.length > CaptureReader.MAX_BYTES) {
            return failure(CaptureProblem.TOO_LARGE);
        }
        if (bytes.length != entry.sizeBytes()) {
            return failure(CaptureProblem.UNREADABLE);
        }
        return CaptureReader.read(bytes, context.cancellation());
    }

    private static CaptureReader.Result failure(CaptureProblem problem) {
        return new CaptureReader.Result(null, List.of(new Problem(problem, "", 0)));
    }
}
