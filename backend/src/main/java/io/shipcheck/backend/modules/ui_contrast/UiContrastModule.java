package io.shipcheck.backend.modules.ui_contrast;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.InvalidFindingException;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.ReportEnricher;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.ui_contrast.ExportReader.Problem;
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
 * UI Contrast (docs/ui-contrast.md): reads the UI exports of the input of a run (files named {@code *.ui-contrast.json}, at
 * any depth, at most four judged), validates each with the strict reader and says what is wrong with an export that cannot
 * be used. It then judges every {@code text} and {@code component} element of a valid export with the WCAG contrast
 * arithmetic on integers, looks for a pair that collapses under protanopia, deuteranopia or tritanopia, bounds the findings
 * (rules UC4 to UC6, one property {@code shipcheck.ui-contrast.level}) and writes the findings and the result document; its
 * AI summary is the {@link ReportEnricher} (B25 delivered the format and the structure, B26 the rules and the summary).
 *
 * <p>The module reads names, sizes and the exports through {@link InputFiles}; it executes nothing, opens no image and
 * decides by rules only, so the same input always gives the same findings. It holds no state: every run works on its own
 * context.
 */
@Singleton
public class UiContrastModule implements AnalyzerModule, ReportEnricher {

    public static final String ID = "ui_contrast";
    public static final String VERSION = "0.1.0";
    public static final String MODULE_API = "0.1";
    public static final String SUMMARY_SCHEMA = "ui_contrast.summary/1";

    public static final String EXPORT_INVALID = "ui_contrast.export_invalid";
    public static final String EXPORT_EMPTY = "ui_contrast.export_empty";
    public static final String EXPORTS_NOT_ANALYZED = "ui_contrast.exports_not_analyzed";

    /** How many exports a run judges (docs/ui-contrast.md, 1.1). */
    static final int MAX_EXPORTS = 4;

    private static final ModuleDescriptor DESCRIPTOR = new ModuleDescriptor(
            ID,
            VERSION,
            MODULE_API,
            Set.of(InputKind.FOLDER, InputKind.ZIP),
            List.of(
                    new FindingCodeSpec(
                            EXPORT_INVALID,
                            Set.of(Severity.HIGH),
                            List.of(
                                    ParamSpec.requiredEnum("exportProblem", ExportProblem.wireValues().toArray(String[]::new)),
                                    ParamSpec.required("exportPointer", ParamType.STRING))),
                    new FindingCodeSpec(EXPORT_EMPTY, Set.of(Severity.MEDIUM), List.of()),
                    new FindingCodeSpec(
                            EXPORTS_NOT_ANALYZED,
                            Set.of(Severity.MEDIUM),
                            List.of(
                                    ParamSpec.required("maxExports", ParamType.INTEGER),
                                    ParamSpec.required("exportsTotal", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.TEXT_LOW,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            List.of(
                                    ParamSpec.required("screenId", ParamType.STRING),
                                    ParamSpec.required("elementId", ParamType.STRING),
                                    ParamSpec.required("ratioHundredths", ParamType.INTEGER),
                                    ParamSpec.required("requiredHundredths", ParamType.INTEGER),
                                    ParamSpec.requiredEnum("sizeClass", "normal", "large"))),
                    new FindingCodeSpec(
                            Rules.COMPONENT_LOW,
                            Set.of(Severity.HIGH),
                            List.of(
                                    ParamSpec.required("screenId", ParamType.STRING),
                                    ParamSpec.required("elementId", ParamType.STRING),
                                    ParamSpec.required("ratioHundredths", ParamType.INTEGER),
                                    ParamSpec.required("requiredHundredths", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.COLLAPSE,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            List.of(
                                    ParamSpec.required("screenId", ParamType.STRING),
                                    ParamSpec.required("elementId", ParamType.STRING),
                                    ParamSpec.requiredEnum("visionMode", "protanopia", "deuteranopia", "tritanopia"),
                                    ParamSpec.required("ratioHundredths", ParamType.INTEGER),
                                    ParamSpec.required("simulatedRatioHundredths", ParamType.INTEGER),
                                    ParamSpec.required("requiredHundredths", ParamType.INTEGER))),
                    new FindingCodeSpec(
                            Rules.TRUNCATED,
                            Set.of(Severity.MEDIUM),
                            List.of(
                                    ParamSpec.required("maxFindings", ParamType.INTEGER),
                                    ParamSpec.required("findingsTotal", ParamType.INTEGER)))));

    private final Thresholds thresholds;

    /** The module with the default of the property ({@code AA}). */
    public UiContrastModule() {
        this(Thresholds.defaults());
    }

    /**
     * @throws IllegalArgumentException for a level that is neither {@code AA} nor {@code AAA}, naming the property, so a
     *     wrong property stops the start
     */
    @Inject
    public UiContrastModule(UiContrastConfig config) {
        this(Thresholds.of(config));
    }

    UiContrastModule(Thresholds thresholds) {
        this.thresholds = thresholds;
    }

    /** The thresholds in force. */
    Thresholds thresholds() {
        return thresholds;
    }

    /** The question of the AI summary of the result (docs/ui-contrast.md, 6): facts of the stored result, no file. */
    @Override
    public ReportPrompt prompt(EnrichmentInput input) {
        return ReportFacts.prompt(input);
    }

    @Override
    public ModuleDescriptor descriptor() {
        return DESCRIPTOR;
    }

    /**
     * Reads a constant two-element export with the same reader as a real one and compares what it gets with constants: the
     * sizes, the packed colours and the size classes. It reads nothing outside the program.
     */
    @Override
    public ModuleHealth selfCheck() {
        return check(ExportReader::read);
    }

    /** {@link #selfCheck()} with its dependency as an argument, so that every way to be unavailable can be tested. */
    static ModuleHealth check(Function<byte[], ExportReader.Result> reader) {
        byte[] document = ("{\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":1,\n"
                        + "\"screens\":[{\"id\":\"s\",\"elements\":[\n"
                        + "{\"id\":\"t\",\"kind\":\"text\",\"fg\":\"#ffffff80\",\"bg\":\"#000000\",\"sizePx\":19,\"weight\":700},\n"
                        + "{\"id\":\"c\",\"kind\":\"component\",\"fg\":\"#FF0000\",\"bg\":\"#00ff00\"}]}]}")
                .getBytes(StandardCharsets.UTF_8);
        ExportReader.Result result = reader.apply(document);
        if (result == null
                || !result.valid()
                || result.export().screens().size() != 1
                || result.export().textElements() != 1
                || result.export().componentElements() != 1
                || result.export().exemptElements() != 0
                || result.export().screens().get(0).elements().size() != 2) {
            return ModuleHealth.unavailable("the export reader does not read a constant export as expected");
        }
        UiExport.Element text = result.export().screens().get(0).elements().get(0);
        UiExport.Element component = result.export().screens().get(0).elements().get(1);
        if (text.fg() != 0xFFFFFF
                || text.fgAlpha() != 0x80
                || text.bg() != 0
                || text.sizePx() != 19
                || text.weight() != 700
                || !text.large()
                || component.fg() != 0xFF0000
                || component.fgAlpha() != 255
                || component.bg() != 0x00FF00
                || component.large()) {
            return ModuleHealth.unavailable("the export model does not hold a constant export as expected");
        }
        if (!Colors.LIN_SHA256.equals(Colors.listingSha256())) {
            return ModuleHealth.unavailable("the table of linear channel values is not the pinned one");
        }
        if (Colors.ratio(0xFFFFFF, 0x000000) != 2100
                || Colors.ratio(0x777777, 0xFFFFFF) != 447
                || Colors.ratio(0x767676, 0xFFFFFF) != 454
                || Colors.composite(0xFFFFFF, 0xCC, 0x202020) != 0xD2D2D2) {
            return ModuleHealth.unavailable("the contrast arithmetic does not give the expected numbers on constants");
        }
        return checkRules();
    }

    /** One red-on-black text of 18 px must pass at 525 and collapse for protanopia only (328): the whole rule chain on constants. */
    private static ModuleHealth checkRules() {
        UiExport.Element red = new UiExport.Element("t", UiExport.Kind.TEXT, 0xFF0000, 255, 0x000000, 18, 400);
        UiExport constant = new UiExport(
                null, null, null, List.of(new UiExport.Screen("s", List.of(red))), 1, 0, 0);
        try {
            Rules.Analysis analysis = Rules.analyze(constant, Thresholds.defaults(), () -> false);
            Rules.Judged judged = analysis.judged().get(0);
            if (analysis.findings().size() != 1
                    || !analysis.findings().get(0).code().equals(Rules.COLLAPSE)
                    || analysis.findings().get(0).severity() != Severity.MEDIUM
                    || judged.ratio() != 525
                    || !judged.passes()
                    || judged.simulated()[0] != 328
                    || judged.simulated()[1] != 656
                    || !Colors.hex(Colors.toRgb(VisionMode.PROTANOPIA.simulate(0xFF0000))).equals("#6d5f00")) {
                return ModuleHealth.unavailable("the rules do not judge a constant export as expected");
            }
        } catch (InterruptedException e) {
            return ModuleHealth.unavailable("the rules were interrupted on a constant export");
        }
        return ModuleHealth.READY;
    }

    /** A folder or a zip that has at least one export: otherwise there is nothing to say (docs/ui-contrast.md, 1.2). */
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
        if (total > MAX_EXPORTS) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("maxExports", (long) MAX_EXPORTS);
            params.put("exportsTotal", (long) total);
            context.findings().emit(FindingDraft.about(EXPORTS_NOT_ANALYZED, Severity.MEDIUM, params));
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map.Entry<String, FileEntry> candidate : discovery.candidates().entrySet()) {
            if (entries.size() >= MAX_EXPORTS) {
                break;
            }
            context.cancellation().throwIfCancelled();
            entries.add(judge(context, candidate.getKey(), candidate.getValue()));
        }
        context.results().put(SUMMARY_SCHEMA, Summary.document(total, entries, thresholds.toDocument()));
    }

    /** One export: its findings and its entry of the result document. */
    private Map<String, Object> judge(AnalysisContext context, String path, FileEntry entry) throws InterruptedException {
        ExportReader.Result result = read(context, entry);
        if (!result.valid()) {
            for (Problem problem : result.problems()) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("exportProblem", problem.problem().wire());
                params.put("exportPointer", problem.pointer());
                try {
                    context.findings()
                            .emit(new FindingDraft(
                                    EXPORT_INVALID,
                                    Severity.HIGH,
                                    params,
                                    path,
                                    problem.line() > 0 ? problem.line() : null,
                                    null));
                } catch (InvalidFindingException e) {
                    // Defence: a finding the run refuses (a path or a pointer it cannot store) loses that one finding,
                    // never the judgement of the other exports. Discovery already yields only storable paths.
                    context.cancellation().throwIfCancelled();
                }
            }
            return Summary.invalid(path);
        }
        UiExport export = result.export();
        if (export.judged() == 0) {
            context.findings().emit(new FindingDraft(EXPORT_EMPTY, Severity.MEDIUM, Map.of(), path, null, null));
            return Summary.of(path, export, Rules.none());
        }
        Rules.Analysis analysis = Rules.analyze(export, thresholds, context.cancellation());
        for (Rules.Finding finding : analysis.findings()) {
            context.findings().emit(new FindingDraft(finding.code(), finding.severity(), finding.params(), path, null, null));
        }
        return Summary.of(path, export, analysis);
    }

    /**
     * Reads and parses one candidate. A failed read (the ingestion skipped the entry, an I/O error, a file that grew or
     * shrank, anything unchecked) is {@code unreadable}; only that export is lost. The stop of the run is never caught.
     */
    private static ExportReader.Result read(AnalysisContext context, FileEntry entry) throws InterruptedException {
        if (entry == null) {
            return failure(ExportProblem.UNREADABLE);
        }
        if (entry.sizeBytes() > ExportReader.MAX_BYTES) {
            return failure(ExportProblem.TOO_LARGE);
        }
        byte[] bytes;
        try {
            bytes = context.files().readUpTo(entry, ExportReader.MAX_BYTES + 1);
        } catch (IOException | RuntimeException e) {
            context.cancellation().throwIfCancelled();
            return failure(ExportProblem.UNREADABLE);
        }
        if (bytes.length > ExportReader.MAX_BYTES) {
            return failure(ExportProblem.TOO_LARGE);
        }
        if (bytes.length != entry.sizeBytes()) {
            return failure(ExportProblem.UNREADABLE);
        }
        return ExportReader.read(bytes, context.cancellation());
    }

    private static ExportReader.Result failure(ExportProblem problem) {
        return new ExportReader.Result(null, List.of(new Problem(problem, "", 0)));
    }
}
