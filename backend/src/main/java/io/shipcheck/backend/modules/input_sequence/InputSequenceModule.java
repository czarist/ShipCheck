package io.shipcheck.backend.modules.input_sequence;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.EnrichmentInput;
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
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.input_sequence.RecordingReader.Problem;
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
 * Input Sequence (docs/input-sequence.md): reads the recordings of the input of a run (files named
 * {@code *.input-sequence.json}, at any depth, at most six judged), validates each with the strict reader and says what
 * is wrong with a recording that cannot be used. B10 delivers the discovery, the parse and the structure: the findings
 * {@code sequence_invalid}, {@code sequence_empty} and {@code sequences_not_analyzed}, and the members of the file in
 * the result document. B11 adds the rules about the feel of the controls ({@link Rules}: dead zone, axis consistency,
 * response), the statistics of the document and the AI summary ({@link ReportEnricher}, {@link ReportFacts}).
 *
 * <p>The module reads names, sizes and the recordings through {@link InputFiles}; it executes nothing and decides by
 * rules only, so the same input and configuration always give the same findings. It holds no state: every run works on
 * its own context.
 */
@Singleton
public class InputSequenceModule implements AnalyzerModule, ReportEnricher {

    public static final String ID = "input_sequence";
    public static final String VERSION = "0.1.0";
    public static final String MODULE_API = "0.1";
    public static final String SUMMARY_SCHEMA = "input_sequence.summary/1";

    public static final String SEQUENCE_INVALID = "input_sequence.sequence_invalid";
    public static final String SEQUENCE_EMPTY = "input_sequence.sequence_empty";
    public static final String SEQUENCES_NOT_ANALYZED = "input_sequence.sequences_not_analyzed";

    /** How many recordings a run judges (docs/input-sequence.md, 2). */
    static final int MAX_SEQUENCES = 6;

    private static final ModuleDescriptor DESCRIPTOR = new ModuleDescriptor(
            ID,
            VERSION,
            MODULE_API,
            Set.of(InputKind.FOLDER, InputKind.ZIP),
            List.of(
                    new FindingCodeSpec(
                            SEQUENCE_INVALID,
                            Set.of(Severity.HIGH),
                            List.of(
                                    ParamSpec.requiredEnum(
                                            "sequenceProblem", SequenceProblem.wireValues().toArray(String[]::new)),
                                    ParamSpec.required("sequencePointer", ParamType.STRING))),
                    new FindingCodeSpec(SEQUENCE_EMPTY, Set.of(Severity.MEDIUM), List.of()),
                    new FindingCodeSpec(
                            SEQUENCES_NOT_ANALYZED,
                            Set.of(Severity.MEDIUM),
                            List.of(
                                    ParamSpec.required("maxSequences", ParamType.INTEGER),
                                    ParamSpec.required("sequencesTotal", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.DEAD_ZONE_LARGE,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            List.of(
                                    ParamSpec.required("deviceId", ParamType.STRING),
                                    ParamSpec.required("controlName", ParamType.STRING),
                                    ParamSpec.required("deadZonePermille", ParamType.INTEGER),
                                    ParamSpec.required("maxDeadZonePermille", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.DEAD_ZONE_SMALL,
                            Set.of(Severity.MEDIUM),
                            List.of(
                                    ParamSpec.required("deviceId", ParamType.STRING),
                                    ParamSpec.required("controlName", ParamType.STRING),
                                    ParamSpec.required("leakPermille", ParamType.INTEGER),
                                    ParamSpec.required("restNoisePermille", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.AXES_DEAD_ZONE_MISMATCH,
                            Set.of(Severity.MEDIUM),
                            List.of(
                                    ParamSpec.required("deviceId", ParamType.STRING),
                                    ParamSpec.required("stickName", ParamType.STRING),
                                    ParamSpec.required("xDeadZonePermille", ParamType.INTEGER),
                                    ParamSpec.required("yDeadZonePermille", ParamType.INTEGER),
                                    ParamSpec.required("maxDeadZoneGapPermille", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.AXIS_ASYMMETRIC,
                            Set.of(Severity.LOW),
                            List.of(
                                    ParamSpec.required("deviceId", ParamType.STRING),
                                    ParamSpec.required("controlName", ParamType.STRING),
                                    ParamSpec.required("reachPositivePermille", ParamType.INTEGER),
                                    ParamSpec.required("reachNegativePermille", ParamType.INTEGER),
                                    ParamSpec.required("maxAsymmetryPermille", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.AXES_RANGE_MISMATCH,
                            Set.of(Severity.LOW),
                            List.of(
                                    ParamSpec.required("deviceId", ParamType.STRING),
                                    ParamSpec.required("stickName", ParamType.STRING),
                                    ParamSpec.required("xReachPermille", ParamType.INTEGER),
                                    ParamSpec.required("yReachPermille", ParamType.INTEGER),
                                    ParamSpec.required("maxAxisGapPermille", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.RESPONSE_SLOW,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            List.of(
                                    ParamSpec.required("deviceId", ParamType.STRING),
                                    ParamSpec.required("controlName", ParamType.STRING),
                                    ParamSpec.required("responseP95Ms", ParamType.INTEGER),
                                    ParamSpec.required("maxResponseMs", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.INPUT_IGNORED,
                            Set.of(Severity.HIGH),
                            List.of(
                                    ParamSpec.required("deviceId", ParamType.STRING),
                                    ParamSpec.required("controlName", ParamType.STRING),
                                    ParamSpec.required("onsets", ParamType.INTEGER),
                                    ParamSpec.required("unansweredOnsets", ParamType.INTEGER),
                                    ParamSpec.required("maxUnansweredPermille", ParamType.INTEGER)))));

    private final Thresholds thresholds;

    /** The module with the defaults of the properties. */
    public InputSequenceModule() {
        this(Thresholds.defaults());
    }

    /**
     * @throws IllegalArgumentException for a value that no run could use, naming the property, so a wrong property stops
     *     the start
     */
    @Inject
    public InputSequenceModule(InputSequenceConfig config) {
        this(Thresholds.of(config));
    }

    InputSequenceModule(Thresholds thresholds) {
        this.thresholds = thresholds;
    }

    /** The thresholds in force (applied by {@link Rules}, and written in the result document). */
    Thresholds thresholds() {
        return thresholds;
    }

    @Override
    public ModuleDescriptor descriptor() {
        return DESCRIPTOR;
    }

    /**
     * Reads a constant recording with the same reader as a real one, converts a decimal exactly and builds a document of
     * the result, and compares what it gets with constants. It reads nothing outside the program.
     */
    @Override
    public ModuleHealth selfCheck() {
        return check(RecordingReader::read);
    }

    /** {@link #selfCheck()} with its dependency as an argument, so that every way to be unavailable can be tested. */
    static ModuleHealth check(Function<byte[], RecordingReader.Result> reader) {
        byte[] document = ("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,\n"
                        + "\"devices\":[{\"id\":\"kb\",\"kind\":\"keyboard\",\"controls\":[{\"name\":\"space\",\"type\":\"button\"}]}],\n"
                        + "\"events\":[[1000000,0,0,1]]}")
                .getBytes(StandardCharsets.UTF_8);
        RecordingReader.Result result = reader.apply(document);
        if (result == null
                || !result.valid()
                || result.recording().devices().size() != 1
                || !"kb".equals(result.recording().devices().get(0).id())
                || result.recording().events().size != 1
                || result.recording().events().value[0] != 1_000_000
                || result.recording().applied().size != 0) {
            return ModuleHealth.unavailable("the recording reader does not read a constant recording as expected");
        }
        if (!Integer.valueOf(123_456).equals(RecordingReader.decimal("0.123456"))
                || !Integer.valueOf(-1_000_000).equals(RecordingReader.decimal("-1"))
                || RecordingReader.decimal("0.1234567") != null) {
            return ModuleHealth.unavailable("the decimal reader does not convert constants as expected");
        }
        return ModuleHealth.READY;
    }

    /** A folder or a zip that has at least one recording: otherwise there is nothing to say (docs/input-sequence.md, 2.1). */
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
        if (total > MAX_SEQUENCES) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("maxSequences", (long) MAX_SEQUENCES);
            params.put("sequencesTotal", (long) total);
            context.findings().emit(FindingDraft.about(SEQUENCES_NOT_ANALYZED, Severity.MEDIUM, params));
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map.Entry<String, FileEntry> candidate : discovery.candidates().entrySet()) {
            if (entries.size() >= MAX_SEQUENCES) {
                break;
            }
            context.cancellation().throwIfCancelled();
            entries.add(judge(context, candidate.getKey(), candidate.getValue()));
        }
        context.results().put(SUMMARY_SCHEMA, Summary.document(total, entries, thresholds.toDocument()));
    }

    /** The question of the AI summary of the result (docs/input-sequence.md, 6): facts of the stored result, no file. */
    @Override
    public ReportPrompt prompt(EnrichmentInput input) {
        return ReportFacts.prompt(input);
    }

    /** One recording: its findings and its entry of the result document. */
    private Map<String, Object> judge(AnalysisContext context, String path, FileEntry entry)
            throws InterruptedException {
        RecordingReader.Result result = read(context, entry);
        if (!result.valid()) {
            for (Problem problem : result.problems()) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("sequenceProblem", problem.problem().wire());
                params.put("sequencePointer", problem.pointer());
                try {
                    context.findings()
                            .emit(new FindingDraft(
                                    SEQUENCE_INVALID,
                                    Severity.HIGH,
                                    params,
                                    path,
                                    problem.line() > 0 ? problem.line() : null,
                                    null));
                } catch (InvalidFindingException e) {
                    // Defence: a finding the run refuses (a path or a pointer it cannot store) loses that one finding,
                    // never the judgement of the other recordings. Discovery already yields only storable paths.
                    context.cancellation().throwIfCancelled();
                }
            }
            return Summary.invalid(path);
        }
        Recording recording = result.recording();
        if (recording.events().size == 0 && recording.applied().size == 0) {
            context.findings().emit(new FindingDraft(SEQUENCE_EMPTY, Severity.MEDIUM, Map.of(), path, null, null));
            return Summary.of(path, recording, Rules.Analysis.NONE);
        }
        Rules.Analysis analysis = Rules.analyze(recording, thresholds, context.cancellation());
        for (Rules.Finding finding : analysis.findings()) {
            context.findings()
                    .emit(new FindingDraft(finding.code(), finding.severity(), finding.params(), path, null, null));
        }
        return Summary.of(path, recording, analysis);
    }

    /**
     * Reads and parses one candidate. A failed read (the ingestion skipped the entry, an I/O error, a file that grew or
     * shrank, anything unchecked) is {@code unreadable}; only that recording is lost. The stop of the run is never
     * caught.
     */
    private static RecordingReader.Result read(AnalysisContext context, FileEntry entry) throws InterruptedException {
        if (entry == null) {
            return unreadable();
        }
        if (entry.sizeBytes() > RecordingReader.MAX_BYTES) {
            return tooLarge();
        }
        byte[] bytes;
        try {
            bytes = context.files().readUpTo(entry, RecordingReader.MAX_BYTES + 1);
        } catch (IOException | RuntimeException e) {
            context.cancellation().throwIfCancelled();
            return unreadable();
        }
        if (bytes.length > RecordingReader.MAX_BYTES) {
            return tooLarge();
        }
        if (bytes.length != entry.sizeBytes()) {
            return unreadable();
        }
        return RecordingReader.read(bytes, context.cancellation());
    }

    private static RecordingReader.Result unreadable() {
        return new RecordingReader.Result(null, List.of(new Problem(SequenceProblem.UNREADABLE, "", 0)));
    }

    private static RecordingReader.Result tooLarge() {
        return new RecordingReader.Result(null, List.of(new Problem(SequenceProblem.TOO_LARGE, "", 0)));
    }
}
