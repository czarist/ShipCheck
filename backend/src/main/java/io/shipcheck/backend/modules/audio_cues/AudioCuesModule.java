package io.shipcheck.backend.modules.audio_cues;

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
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.audio_cues.LogReader.Problem;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;
import java.util.function.Function;

/**
 * Audio Cues (docs/audio-cues.md): reads the audio cue logs of the input of a run (files named {@code *.audio-cues.json},
 * at any depth, at most six judged), validates each with the strict reader and says what is wrong with a log that cannot
 * be used. A1 (B20) delivers the discovery, the parse and the model of the catalogue, the events and the index: the
 * findings {@code log_invalid}, {@code log_empty} and {@code logs_not_analyzed}, and the members of the file in the
 * result document. The rules AC4 to AC7, their two properties and the AI summary come with a later task (B21).
 *
 * <p>The module reads names, sizes and the logs through {@link InputFiles}; it executes nothing, opens no audio file and
 * decides by rules only, so the same input always gives the same findings. It holds no state: every run works on its own
 * context.
 */
@Singleton
public class AudioCuesModule implements AnalyzerModule {

    public static final String ID = "audio_cues";
    public static final String VERSION = "0.1.0";
    public static final String MODULE_API = "0.1";
    public static final String SUMMARY_SCHEMA = "audio_cues.summary/1";

    public static final String LOG_INVALID = "audio_cues.log_invalid";
    public static final String LOG_EMPTY = "audio_cues.log_empty";
    public static final String LOGS_NOT_ANALYZED = "audio_cues.logs_not_analyzed";

    /** How many logs a run judges (docs/audio-cues.md, 1.1). */
    static final int MAX_LOGS = 6;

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
                                    ParamSpec.requiredEnum("logProblem", LogProblem.wireValues().toArray(String[]::new)),
                                    ParamSpec.required("logPointer", ParamType.STRING))),
                    new FindingCodeSpec(LOG_EMPTY, Set.of(Severity.MEDIUM), List.of()),
                    new FindingCodeSpec(
                            LOGS_NOT_ANALYZED,
                            Set.of(Severity.MEDIUM),
                            List.of(
                                    ParamSpec.required("maxLogs", ParamType.INTEGER),
                                    ParamSpec.required("logsTotal", ParamType.INTEGER)))));

    @Override
    public ModuleDescriptor descriptor() {
        return DESCRIPTOR;
    }

    /**
     * Reads a constant two-event log with the same reader as a real one, builds the model and its index, and compares what
     * it gets with constants: the sector distance and the window lookup. It reads nothing outside the program.
     */
    @Override
    public ModuleHealth selfCheck() {
        return check(LogReader::read);
    }

    /** {@link #selfCheck()} with its dependency as an argument, so that every way to be unavailable can be tested. */
    static ModuleHealth check(Function<byte[], LogReader.Result> reader) {
        byte[] document = ("{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":1,\n"
                        + "\"cues\":[{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"v\"],\"directional\":true}],\n"
                        + "\"visuals\":[\"v\"],\n"
                        + "\"audioEvents\":[[5000000,0,1]],\"visualEvents\":[[5200000,0,2]]}")
                .getBytes(StandardCharsets.UTF_8);
        LogReader.Result result = reader.apply(document);
        if (result == null
                || !result.valid()
                || result.log().cues().size() != 1
                || result.log().audio().size != 1
                || result.log().visual().size != 1
                || result.log().audio().time[0] != 5_000_000
                || result.log().visual().time[0] != 5_200_000) {
            return ModuleHealth.unavailable("the log reader does not read a constant log as expected");
        }
        Model model = Model.of(result.log());
        if (model.originUs() != 5_000_000
                || model.spanUs() != 200_000
                || model.occurrences(0) != 1
                || model.flavorOccurrences() != 0
                || Summary.milliseconds(1_500) != 2) {
            return ModuleHealth.unavailable("the log model does not read a constant log as expected");
        }
        if (Model.sectorDistance(7, 1) != 2
                || Model.sectorDistance(1, 8) != 1
                || Model.sectorDistance(3, 3) != 0
                || !model.visualInTime(0, 5_000_000, 200_000)
                || model.visualInTime(0, 5_000_000, 199_999)
                || !model.visualConveys(0, 5_000_000, 200_000, 1)
                || model.visualConveys(0, 5_000_000, 200_000, 4)) {
            return ModuleHealth.unavailable("the sector distance or the window lookup do not give the expected numbers on constants");
        }
        return ModuleHealth.READY;
    }

    /** A folder or a zip that has at least one log: otherwise there is nothing to say (docs/audio-cues.md, 1.2). */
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
            params.put("maxLogs", (long) MAX_LOGS);
            params.put("logsTotal", (long) total);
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
        context.results().put(SUMMARY_SCHEMA, Summary.document(total, entries, null));
    }

    /** One log: its findings and its entry of the result document. */
    private Map<String, Object> judge(AnalysisContext context, String path, FileEntry entry) throws InterruptedException {
        LogReader.Result result = read(context, entry);
        if (!result.valid()) {
            for (Problem problem : result.problems()) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("logProblem", problem.problem().wire());
                params.put("logPointer", problem.pointer());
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
                    // never the judgement of the other logs. Discovery already yields only storable paths.
                    context.cancellation().throwIfCancelled();
                }
            }
            return Summary.invalid(path);
        }
        AudioLog log = result.log();
        Model model = Model.of(log);
        if (log.audio().size == 0) {
            context.findings().emit(new FindingDraft(LOG_EMPTY, Severity.MEDIUM, Map.of(), path, null, null));
        }
        return Summary.of(path, log, model);
    }

    /**
     * Reads and parses one candidate. A failed read (the ingestion skipped the entry, an I/O error, a file that grew or
     * shrank, anything unchecked) is {@code unreadable}; only that log is lost. The stop of the run is never caught.
     */
    private static LogReader.Result read(AnalysisContext context, FileEntry entry) throws InterruptedException {
        if (entry == null) {
            return failure(LogProblem.UNREADABLE);
        }
        if (entry.sizeBytes() > LogReader.MAX_BYTES) {
            return failure(LogProblem.TOO_LARGE);
        }
        byte[] bytes;
        try {
            bytes = context.files().readUpTo(entry, LogReader.MAX_BYTES + 1);
        } catch (IOException | RuntimeException e) {
            context.cancellation().throwIfCancelled();
            return failure(LogProblem.UNREADABLE);
        }
        if (bytes.length > LogReader.MAX_BYTES) {
            return failure(LogProblem.TOO_LARGE);
        }
        if (bytes.length != entry.sizeBytes()) {
            return failure(LogProblem.UNREADABLE);
        }
        return LogReader.read(bytes, context.cancellation());
    }

    private static LogReader.Result failure(LogProblem problem) {
        return new LogReader.Result(null, List.of(new Problem(problem, "", 0)));
    }
}
