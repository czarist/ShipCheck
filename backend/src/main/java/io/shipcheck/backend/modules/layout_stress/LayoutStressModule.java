package io.shipcheck.backend.modules.layout_stress;

import io.shipcheck.backend.module.AnalysisContext;
import io.shipcheck.backend.module.AnalyzerModule;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.InvalidFindingException;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ModuleHealth;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.ReportEnricher;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.modules.layout_stress.ExportReader.Problem;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Element;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Kind;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Layout;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Rect;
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
 * Layout Stress (docs/layout-stress.md): reads the layout exports of the input of a run (files named
 * {@code *.layout-stress.json}, at any depth, at most four judged), validates each with the strict reader and says what is
 * wrong with an export that cannot be used. It then judges every element of a valid export with the integer geometry of
 * section 3: the position against the viewport, the safe area and the clips of its ancestors, the hit target, the overlap and
 * covering of the interactive elements and the text-overflow report of the engine (rules LS4 to LS7, one property
 * {@code shipcheck.layout-stress.level}), and writes the findings and the result document; its AI summary is the
 * {@link ReportEnricher} (B27 delivered the format and the structure, B28 the rules and the summary).
 *
 * <p>The module reads names, integers and booleans through {@link InputFiles}; it executes nothing, lays nothing out, opens
 * no image and decides by rules only, so the same input always gives the same findings. It holds no state: every run works
 * on its own context.
 */
@Singleton
public class LayoutStressModule implements AnalyzerModule, ReportEnricher {

    public static final String ID = "layout_stress";
    public static final String VERSION = "0.1.0";
    public static final String MODULE_API = "0.1";
    public static final String SUMMARY_SCHEMA = "layout_stress.summary/1";

    public static final String EXPORT_INVALID = "layout_stress.export_invalid";
    public static final String EXPORT_EMPTY = "layout_stress.export_empty";
    public static final String EXPORTS_NOT_ANALYZED = "layout_stress.exports_not_analyzed";

    /** How many exports a run judges (docs/layout-stress.md, 1.1). */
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
                                    ParamSpec.requiredEnum("layoutProblem", LayoutProblem.wireValues().toArray(String[]::new)),
                                    ParamSpec.required("layoutPointer", ParamType.STRING))),
                    new FindingCodeSpec(EXPORT_EMPTY, Set.of(Severity.MEDIUM), List.of()),
                    new FindingCodeSpec(
                            EXPORTS_NOT_ANALYZED,
                            Set.of(Severity.MEDIUM),
                            List.of(
                                    ParamSpec.required("maxExports", ParamType.INTEGER),
                                    ParamSpec.required("exportsTotal", ParamType.INTEGER))),
                    rule(Rules.OFFSCREEN, Set.of(Severity.MEDIUM, Severity.HIGH)),
                    rule(Rules.OUTSIDE_VIEWPORT, Set.of(Severity.MEDIUM, Severity.HIGH), integer("outsideViewportPermille")),
                    rule(Rules.OUTSIDE_SAFE_AREA, Set.of(Severity.MEDIUM), integer("outsideSafeAreaPermille")),
                    rule(Rules.CLIPPED, Set.of(Severity.MEDIUM, Severity.HIGH), integer("clippedPermille")),
                    rule(
                            Rules.OVERLAP,
                            Set.of(Severity.MEDIUM),
                            ParamSpec.required("otherElementId", ParamType.STRING),
                            integer("overlapPermille")),
                    rule(Rules.COVERED, Set.of(Severity.HIGH), ParamSpec.required("coveringElementId", ParamType.STRING)),
                    rule(
                            Rules.TARGET_TOO_SMALL,
                            Set.of(Severity.MEDIUM, Severity.HIGH),
                            integer("widthPx"),
                            integer("heightPx"),
                            integer("requiredPx")),
                    rule(Rules.TEXT_OVERFLOW, Set.of(Severity.MEDIUM, Severity.HIGH)),
                    new FindingCodeSpec(
                            Rules.TRUNCATED,
                            Set.of(Severity.MEDIUM),
                            List.of(integer("maxFindings"), integer("findingsTotal")))));

    /** A code of a rule: the four params that name the layout and the element, then its own. */
    private static FindingCodeSpec rule(String code, Set<Severity> severities, ParamSpec... own) {
        List<ParamSpec> params = new ArrayList<>(List.of(
                ParamSpec.required("screenId", ParamType.STRING),
                integer("viewportWidthPx"),
                integer("viewportHeightPx"),
                ParamSpec.required("elementId", ParamType.STRING)));
        params.addAll(List.of(own));
        return new FindingCodeSpec(code, severities, params);
    }

    private static ParamSpec integer(String name) {
        return ParamSpec.required(name, ParamType.INTEGER);
    }

    private final Thresholds thresholds;

    /** The module with the default of the property ({@code AA}). */
    public LayoutStressModule() {
        this(Thresholds.defaults());
    }

    /**
     * @throws IllegalArgumentException for a level that is neither {@code AA} nor {@code AAA}, naming the property, so a
     *     wrong property stops the start
     */
    @Inject
    public LayoutStressModule(LayoutStressConfig config) {
        this(Thresholds.of(config));
    }

    LayoutStressModule(Thresholds thresholds) {
        this.thresholds = thresholds;
    }

    /** The thresholds in force. */
    Thresholds thresholds() {
        return thresholds;
    }

    /** The question of the AI summary of the result (docs/layout-stress.md, 6): facts of the stored result, no file. */
    @Override
    public ReportPrompt prompt(EnrichmentInput input) {
        return ReportFacts.prompt(input);
    }

    @Override
    public ModuleDescriptor descriptor() {
        return DESCRIPTOR;
    }

    /**
     * Reads a constant two-layout export with the same reader as a real one and compares what it gets with constants: the
     * sizes, the boxes, the inherited clip and the scroll exemption. It reads nothing outside the program.
     */
    @Override
    public ModuleHealth selfCheck() {
        return check(ExportReader::read);
    }

    /** {@link #selfCheck()} with its dependency as an argument, so that every way to be unavailable can be tested. */
    static ModuleHealth check(Function<byte[], ExportReader.Result> reader) {
        byte[] document = ("{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":1,\n"
                        + "\"layouts\":[{\"screen\":\"s\",\"viewport\":{\"width\":1280,\"height\":720},\"elements\":[\n"
                        + "{\"id\":\"p\",\"kind\":\"container\",\"interactive\":false,\"x\":10,\"y\":20,\"w\":300,\"h\":200,"
                        + "\"clip\":{\"x\":10,\"y\":20,\"w\":300,\"h\":200},\"scrolls\":true},\n"
                        + "{\"id\":\"b\",\"kind\":\"button\",\"interactive\":true,\"x\":-5,\"y\":30,\"w\":100,\"h\":40,"
                        + "\"z\":2,\"parent\":\"p\"}]},\n"
                        + "{\"screen\":\"s\",\"viewport\":{\"width\":640,\"height\":360},"
                        + "\"safeArea\":{\"x\":8,\"y\":4,\"w\":624,\"h\":352},\"elements\":[\n"
                        + "{\"id\":\"d\",\"kind\":\"decor\",\"interactive\":false,\"x\":0,\"y\":0,\"w\":640,\"h\":360}]}]}")
                .getBytes(StandardCharsets.UTF_8);
        ExportReader.Result result = reader.apply(document);
        if (result == null
                || !result.valid()
                || result.export().layouts().size() != 2
                || result.export().elementsTotal() != 3
                || result.export().judgedElements() != 1
                || result.export().interactiveElements() != 1
                || result.export().decorElements() != 1
                || result.export().layouts().get(0).elements().size() != 2
                || result.export().layouts().get(1).elements().size() != 1) {
            return ModuleHealth.unavailable("the export reader does not read a constant export as expected");
        }
        Layout first = result.export().layouts().get(0);
        Layout second = result.export().layouts().get(1);
        Element button = first.elements().get(1);
        if (first.width() != 1280
                || first.height() != 720
                || first.safeArea() != null
                || !new Rect(8, 4, 624, 352).equals(second.safeArea())
                || !new Rect(-5, 30, 100, 40).equals(button.box())
                || button.z() != 2
                || button.parent() != 0
                || button.ancestors() != 1
                || !new Rect(10, 20, 300, 200).equals(button.inheritedClip())
                || !button.underScroll()
                || !button.judged()
                || first.elements().get(0).judged()) {
            return ModuleHealth.unavailable("the export model does not hold a constant export as expected");
        }
        return checkRules();
    }

    /**
     * One export of one layout of 200 by 100 pixels must give exactly three findings: a button half outside the viewport
     * ({@code high}, 500), a text half hidden by its panel's clip ({@code medium}, 500) and two buttons that overlap by
     * half (500): the whole rule chain on constants.
     */
    private static ModuleHealth checkRules() {
        Rect panelBox = new Rect(0, 0, 100, 100);
        List<Element> elements = List.of(
                new Element("p", Kind.CONTAINER, false, panelBox, 0, -1, 0, panelBox, false, false, null, false),
                new Element("c", Kind.BUTTON, true, new Rect(150, 10, 100, 40), 0, -1, 0, null, false, false, null, false),
                new Element("d", Kind.TEXT, false, new Rect(90, 50, 20, 20), 0, 0, 1, null, false, false, panelBox, false),
                new Element("e", Kind.BUTTON, true, new Rect(0, 60, 40, 30), 0, -1, 0, null, false, false, null, false),
                new Element("f", Kind.BUTTON, true, new Rect(20, 60, 40, 30), 0, -1, 0, null, false, false, null, false));
        LayoutExport constant = new LayoutExport(null, null, null, List.of(new Layout("s", 200, 100, null, elements)));
        try {
            Rules.Analysis analysis = Rules.analyze(constant, Thresholds.defaults(), () -> false);
            List<Rules.Finding> findings = analysis.findings();
            if (findings.size() != 3
                    || !findings.get(0).code().equals(Rules.OUTSIDE_VIEWPORT)
                    || findings.get(0).severity() != Severity.HIGH
                    || !Long.valueOf(500).equals(findings.get(0).params().get("outsideViewportPermille"))
                    || !findings.get(1).code().equals(Rules.CLIPPED)
                    || !Long.valueOf(500).equals(findings.get(1).params().get("clippedPermille"))
                    || !findings.get(2).code().equals(Rules.OVERLAP)
                    || !Long.valueOf(500).equals(findings.get(2).params().get("overlapPermille"))
                    || analysis.failingElements() != 4
                    || analysis.pairTests() != 3) {
                return ModuleHealth.unavailable("the rules do not judge a constant export as expected");
            }
        } catch (InterruptedException e) {
            return ModuleHealth.unavailable("the rules were interrupted on a constant export");
        }
        return ModuleHealth.READY;
    }

    /** A folder or a zip that has at least one export: otherwise there is nothing to say (docs/layout-stress.md, 1.2). */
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
                params.put("layoutProblem", problem.problem().wire());
                params.put("layoutPointer", problem.pointer());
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
        LayoutExport export = result.export();
        if (export.judgedElements() == 0) {
            context.findings().emit(new FindingDraft(EXPORT_EMPTY, Severity.MEDIUM, Map.of(), path, null, null));
            return Summary.of(path, export, null);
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
            return failure(LayoutProblem.UNREADABLE);
        }
        if (entry.sizeBytes() > ExportReader.MAX_BYTES) {
            return failure(LayoutProblem.TOO_LARGE);
        }
        byte[] bytes;
        try {
            bytes = context.files().readUpTo(entry, ExportReader.MAX_BYTES + 1);
        } catch (IOException | RuntimeException e) {
            context.cancellation().throwIfCancelled();
            return failure(LayoutProblem.UNREADABLE);
        }
        if (bytes.length > ExportReader.MAX_BYTES) {
            return failure(LayoutProblem.TOO_LARGE);
        }
        if (bytes.length != entry.sizeBytes()) {
            return failure(LayoutProblem.UNREADABLE);
        }
        return ExportReader.read(bytes, context.cancellation());
    }

    private static ExportReader.Result failure(LayoutProblem problem) {
        return new ExportReader.Result(null, List.of(new Problem(problem, "", 0)));
    }
}
