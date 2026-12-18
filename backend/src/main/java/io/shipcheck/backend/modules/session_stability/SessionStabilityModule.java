package io.shipcheck.backend.modules.session_stability;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.InvalidFindingException;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.ReportEnricher;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.session_stability.SessionLog.Kind;
import io.shipcheck.backend.modules.session_stability.SessionLog.Resource;
import io.shipcheck.backend.modules.session_stability.SessionLog.Unit;
import io.shipcheck.backend.modules.session_stability.SessionLog.Window;
import io.shipcheck.backend.modules.session_stability.SessionReader.Problem;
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
 * Session Stability (docs/session-stability.md): reads the resource series files of the input of a run (files named
 * {@code *.session-stability.json}, at any depth, at most three judged), validates each with the strict reader and says what
 * is wrong with a file that cannot be used. It then judges every resource of a valid file with the exact integer rules of
 * section 4 (rules SS4 to SS7, two properties {@code shipcheck.session-stability.*}: the evidence, the gaps, the 32 bin medians,
 * the Theil-Sen rate, the step, the plateau and the recovery) and writes the findings and the result document; its AI summary
 * is the {@link ReportEnricher} (B29 delivered the format and the structure, B30 the rules and the summary).
 *
 * <p>The module reads names, integers and identifiers through {@link InputFiles}; it executes nothing, attaches to no
 * process, takes no sample itself and decides by rules only, so the same input always gives the same findings. It holds no
 * state: every run works on its own context.
 */
@Singleton
public class SessionStabilityModule implements AnalyzerModule, ReportEnricher {

    public static final String ID = "session_stability";
    public static final String VERSION = "0.1.0";
    public static final String MODULE_API = "0.1";
    public static final String SUMMARY_SCHEMA = "session_stability.summary/1";

    public static final String LOG_INVALID = "session_stability.log_invalid";
    public static final String LOG_EMPTY = "session_stability.log_empty";
    public static final String LOGS_NOT_ANALYZED = "session_stability.logs_not_analyzed";

    /** How many files a run judges (docs/session-stability.md, 1.1). */
    static final int MAX_LOGS = 3;

    private static final ModuleDescriptor DESCRIPTOR = new ModuleDescriptor(
            ID,
            VERSION,
            MODULE_API,
            Set.of(InputKind.FOLDER, InputKind.ZIP),
            List.of(
                    new FindingCodeSpec(
                            LOG_INVALID,
                            Set.of(Severity.HIGH),
                            List.of(
                                    ParamSpec.requiredEnum(
                                            "sessionProblem", SessionProblem.wireValues().toArray(String[]::new)),
                                    ParamSpec.required("sessionPointer", ParamType.STRING))),
                    new FindingCodeSpec(LOG_EMPTY, Set.of(Severity.MEDIUM), List.of()),
                    new FindingCodeSpec(
                            LOGS_NOT_ANALYZED,
                            Set.of(Severity.MEDIUM),
                            List.of(
                                    ParamSpec.required("maxSessionLogs", ParamType.INTEGER),
                                    ParamSpec.required("sessionLogsTotal", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.RESOURCE_NOT_JUDGED,
                            Set.of(Severity.LOW),
                            List.of(
                                    ParamSpec.required("resourceId", ParamType.STRING),
                                    ParamSpec.requiredEnum("notJudgedReason", "too_short", "too_few_samples", "too_few_bins"),
                                    integer("analyzedMs"),
                                    integer("minAnalyzedMs"),
                                    integer("windowSamples"),
                                    integer("minSamples"),
                                    integer("binsFilled"),
                                    integer("minBins"))),
                    new FindingCodeSpec(
                            Rules.SERIES_GAP,
                            Set.of(Severity.LOW),
                            List.of(
                                    ParamSpec.required("resourceId", ParamType.STRING),
                                    integer("sampleGaps"),
                                    integer("longestSampleGapMs"),
                                    integer("firstGapMs"),
                                    integer("maxGapMs"))),
                    new FindingCodeSpec(
                            Rules.BYTES_STEP_UP,
                            Set.of(Severity.LOW),
                            List.of(
                                    ParamSpec.required("resourceId", ParamType.STRING),
                                    kind(),
                                    integer("stepBytes"),
                                    integer("minStepBytes"),
                                    integer("stepMs"))),
                    new FindingCodeSpec(
                            Rules.ITEMS_STEP_UP,
                            Set.of(Severity.LOW),
                            List.of(
                                    ParamSpec.required("resourceId", ParamType.STRING),
                                    kind(),
                                    integer("stepItems"),
                                    integer("minStepItems"),
                                    integer("stepMs"))),
                    new FindingCodeSpec(
                            Rules.BYTES_LEAK_SUSPECTED,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            List.of(
                                    ParamSpec.required("resourceId", ParamType.STRING),
                                    kind(),
                                    integer("trendBytesPerMinute"),
                                    integer("maxTrendBytesPerMinute"),
                                    integer("startBytes"),
                                    integer("endBytes"),
                                    integer("analyzedMs"))),
                    new FindingCodeSpec(
                            Rules.ITEMS_LEAK_SUSPECTED,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            List.of(
                                    ParamSpec.required("resourceId", ParamType.STRING),
                                    kind(),
                                    integer("trendItemsPerMinute"),
                                    integer("maxTrendItemsPerMinute"),
                                    integer("startItems"),
                                    integer("endItems"),
                                    integer("analyzedMs")))));

    private static ParamSpec integer(String name) {
        return ParamSpec.required(name, ParamType.INTEGER);
    }

    private static ParamSpec kind() {
        return ParamSpec.requiredEnum("resourceKind", "memory", "gpu_memory", "handles", "threads", "objects", "other");
    }

    private final Thresholds thresholds;

    /** The module with the defaults of the two properties (5 MiB and 10 units per minute). */
    public SessionStabilityModule() {
        this(Thresholds.defaults());
    }

    /**
     * @throws IllegalArgumentException for a value outside its range, naming the property, so a wrong property stops the
     *     start
     */
    @Inject
    public SessionStabilityModule(SessionStabilityConfig config) {
        this(Thresholds.of(config));
    }

    SessionStabilityModule(Thresholds thresholds) {
        this.thresholds = thresholds;
    }

    /** The thresholds in force. */
    Thresholds thresholds() {
        return thresholds;
    }

    /** The question of the AI summary of the result (docs/session-stability.md, 6): facts of the stored result, no file. */
    @Override
    public ReportPrompt prompt(EnrichmentInput input) {
        return ReportFacts.prompt(input);
    }

    @Override
    public ModuleDescriptor descriptor() {
        return DESCRIPTOR;
    }

    /**
     * Reads a constant two-resource file with the same reader as a real one and compares what it gets with constants: the
     * sizes, the origin, the duration and the window (the samples after the warm-up, the filled bins and the gaps). It reads
     * nothing outside the program.
     */
    @Override
    public ModuleHealth selfCheck() {
        return check(SessionReader::read);
    }

    /** {@link #selfCheck()} with its dependency as an argument, so that every way to be unavailable can be tested. */
    static ModuleHealth check(Function<byte[], SessionReader.Result> reader) {
        byte[] document = ("{\"format\":\"shipcheck.session-stability\",\"formatVersion\":1,\n"
                        + "\"session\":{\"warmupMs\":1000},\n"
                        + "\"resources\":[{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[[5000,7],[5500,9],[8000,11]]},\n"
                        + "{\"id\":\"threads\",\"kind\":\"threads\",\"unit\":\"count\",\"maxGrowthPerMinute\":3,\"samples\":[[5200,4],[70000,4]]}]}")
                .getBytes(StandardCharsets.UTF_8);
        SessionReader.Result result = reader.apply(document);
        if (result == null
                || !result.valid()
                || result.log().resources().size() != 2
                || result.log().samplesTotal() != 5
                || result.log().warmupMs() != 1000
                || result.log().origin() != 5000
                || result.log().durationMs() != 65000) {
            return ModuleHealth.unavailable("the series reader does not read a constant file as expected");
        }
        Resource first = result.log().resources().get(0);
        Resource second = result.log().resources().get(1);
        Window firstWindow = result.log().window(first);
        Window secondWindow = result.log().window(second);
        if (first.kind() != Kind.MEMORY
                || first.unit() != Unit.BYTES
                || first.maxGrowthPerMinute() != null
                || first.times()[2] != 8000
                || first.values()[1] != 9
                || !Long.valueOf(3).equals(second.maxGrowthPerMinute())
                // the first resource: x = 0, 500 and 3000 against a warm-up of 1000: only the last is in the window
                || firstWindow.windowSamples() != 1
                || firstWindow.analyzedMs() != 2000
                || firstWindow.binsFilled() != 1
                || firstWindow.gaps() != 0
                // the second: x = 200 and 65000: the last one alone, 64000 ms after the start of the window, in bin 31
                || secondWindow.windowSamples() != 1
                || secondWindow.analyzedMs() != 64000
                || secondWindow.binsFilled() != 1
                || secondWindow.longestGapMs() != 0) {
            return ModuleHealth.unavailable("the series model does not hold a constant file as expected");
        }
        return checkRules();
    }

    /**
     * The exact slope median on constant series whose answer is known (a rising line, a falling one and two that are not
     * whole), and the whole rule chain on two constant resources of one file: a ramp of 6 MiB a minute that must be a
     * suspected leak and a flat line that must be stable. No clock, no file.
     */
    private static ModuleHealth checkRules() {
        long[] c = new long[SessionLog.BINS];
        long[] rising = new long[SessionLog.BINS];
        long[] falling = new long[SessionLog.BINS];
        long[] slowRising = new long[SessionLog.BINS];
        long[] slowFalling = new long[SessionLog.BINS];
        long[] slowTimes = new long[SessionLog.BINS];
        for (int k = 0; k < SessionLog.BINS; k++) {
            c[k] = 1000L * (k + 1);
            rising[k] = 7 * c[k] + 3;
            falling[k] = 100_000 - 3 * c[k];
            slowTimes[k] = 7L * (k + 1);
            slowRising[k] = k + 1;
            slowFalling[k] = 1000 - (k + 1);
        }
        if (Rules.ratePerMinute(c, rising, 0, SessionLog.BINS) != 420_000
                || Rules.ratePerMinute(c, rising, SessionLog.BINS - Rules.TAIL_POINTS, SessionLog.BINS) != 420_000
                || Rules.ratePerMinute(c, falling, 0, SessionLog.BINS) != -180_000
                || Rules.ratePerMinute(slowTimes, slowRising, 0, SessionLog.BINS) != 8571
                || Rules.ratePerMinute(slowTimes, slowFalling, 0, SessionLog.BINS) != -8572) {
            return ModuleHealth.unavailable("the slope median does not give the exact rate of a constant series");
        }
        long[] times = new long[64];
        long[] ramp = new long[64];
        long[] flat = new long[64];
        for (int i = 0; i < 64; i++) {
            times[i] = 15_000L * i;
            ramp[i] = 1_572_864L * i;
            flat[i] = 4096;
        }
        SessionLog constant = new SessionLog(
                null,
                null,
                null,
                0,
                List.of(
                        new Resource("ramp", Kind.MEMORY, Unit.BYTES, null, times, ramp),
                        new Resource("flat", Kind.MEMORY, Unit.BYTES, null, times, flat)));
        try {
            Rules.Analysis analysis = Rules.analyze(constant, Thresholds.defaults(), () -> false);
            List<Rules.Finding> findings = analysis.findings();
            Rules.Judgement judged = analysis.resources().get(0);
            Rules.Judgement stable = analysis.resources().get(1);
            if (findings.size() != 1
                    || !findings.get(0).code().equals(Rules.BYTES_LEAK_SUSPECTED)
                    || findings.get(0).severity() != Severity.MEDIUM
                    || judged.trend() != Rules.Trend.GROWING
                    || judged.ratePerMinute() < 5_662_310
                    || judged.ratePerMinute() > 6_920_602
                    || judged.window().binsFilled() < Rules.MIN_BINS
                    || stable.trend() != Rules.Trend.STABLE
                    || stable.ratePerMinute() != 0
                    || stable.series().size() != SessionLog.BINS) {
                return ModuleHealth.unavailable("the rules do not judge a constant file as expected");
            }
        } catch (InterruptedException e) {
            return ModuleHealth.unavailable("the rules were interrupted on a constant file");
        }
        return ModuleHealth.READY;
    }

    /** A folder or a zip that has at least one file: otherwise there is nothing to say (docs/session-stability.md, 1.2). */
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
        if (total > MAX_LOGS) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("maxSessionLogs", (long) MAX_LOGS);
            params.put("sessionLogsTotal", (long) total);
            context.findings().emit(FindingDraft.about(LOGS_NOT_ANALYZED, Severity.MEDIUM, params));
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map.Entry<String, FileEntry> candidate : discovery.candidates().entrySet()) {
            if (entries.size() >= MAX_LOGS) {
                break;
            }
            context.cancellation().throwIfCancelled();
            entries.add(judge(context, candidate.getKey(), candidate.getValue()));
        }
        context.results().put(SUMMARY_SCHEMA, Summary.document(total, entries, thresholds.toDocument()));
    }

    /** One file: its findings and its entry of the result document. */
    private Map<String, Object> judge(AnalysisContext context, String path, FileEntry entry) throws InterruptedException {
        SessionReader.Result result = read(context, entry);
        if (!result.valid()) {
            for (Problem problem : result.problems()) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("sessionProblem", problem.problem().wire());
                params.put("sessionPointer", problem.pointer());
                try {
                    context.findings()
                            .emit(new FindingDraft(
                                    LOG_INVALID,
                                    Severity.HIGH,
                                    params,
                                    path,
                                    problem.line() > 0 ? problem.line() : null,
                                    null));
                } catch (InvalidFindingException e) {
                    // Defence: a finding the run refuses (a path or a pointer it cannot store) loses that one finding,
                    // never the judgement of the other files. Discovery already yields only storable paths.
                    context.cancellation().throwIfCancelled();
                }
            }
            return Summary.invalid(path);
        }
        SessionLog log = result.log();
        if (log.samplesTotal() == 0) {
            context.findings().emit(new FindingDraft(LOG_EMPTY, Severity.MEDIUM, Map.of(), path, null, null));
            return Summary.of(path, log, null);
        }
        Rules.Analysis analysis = Rules.analyze(log, thresholds, context.cancellation());
        for (Rules.Finding finding : analysis.findings()) {
            context.findings().emit(new FindingDraft(finding.code(), finding.severity(), finding.params(), path, null, null));
        }
        return Summary.of(path, log, analysis);
    }

    /**
     * Reads and parses one candidate. A failed read (the ingestion skipped the entry, an I/O error, a file that grew or
     * shrank, anything unchecked) is {@code unreadable}; only that file is lost. The stop of the run is never caught.
     */
    private static SessionReader.Result read(AnalysisContext context, FileEntry entry) throws InterruptedException {
        if (entry == null) {
            return failure(SessionProblem.UNREADABLE);
        }
        if (entry.sizeBytes() > SessionReader.MAX_BYTES) {
            return failure(SessionProblem.TOO_LARGE);
        }
        byte[] bytes;
        try {
            bytes = context.files().readUpTo(entry, SessionReader.MAX_BYTES + 1);
        } catch (IOException | RuntimeException e) {
            context.cancellation().throwIfCancelled();
            return failure(SessionProblem.UNREADABLE);
        }
        if (bytes.length > SessionReader.MAX_BYTES) {
            return failure(SessionProblem.TOO_LARGE);
        }
        if (bytes.length != entry.sizeBytes()) {
            return failure(SessionProblem.UNREADABLE);
        }
        return SessionReader.read(bytes, context.cancellation());
    }

    private static SessionReader.Result failure(SessionProblem problem) {
        return new SessionReader.Result(null, List.of(new Problem(problem, "", 0)));
    }
}
