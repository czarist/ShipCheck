package io.shipcheck.backend.tooling;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * The coverage gate of AGENTS.md: lines, methods and classes of the JaCoCo report must each be at
 * least 80%. A method is covered when all its lines ran; a class is covered when at least one of its
 * methods ran and at least 80% of its methods are covered. Exit code 0 passes, 1 fails, 2 when the
 * report cannot be read. Run by {@code make test-backend} after the tests, with the JaCoCo XML report
 * of the Quarkus test run as its argument.
 */
public final class CoverageGate {

    public static final double THRESHOLD = 0.80;

    /** One measure: covered items over total items. */
    public record Measure(String name, int covered, int total) {

        public double ratio() {
            return total == 0 ? 1.0 : (double) covered / total;
        }

        public boolean passes() {
            return ratio() >= THRESHOLD;
        }
    }

    /** The three measures and the classes that do not count as covered. */
    public record Result(Measure lines, Measure methods, Measure classes, List<String> uncoveredClasses) {

        public boolean passes() {
            return lines.passes() && methods.passes() && classes.passes();
        }
    }

    private CoverageGate() {}

    public static void main(String[] args) {
        if (args.length != 1) {
            System.err.println("usage: CoverageGate <jacoco.xml>");
            System.exit(2);
        }
        Result result;
        try (InputStream in = Files.newInputStream(Path.of(args[0]))) {
            result = evaluate(in);
        } catch (IOException | RuntimeException | javax.xml.parsers.ParserConfigurationException
                | org.xml.sax.SAXException e) {
            System.err.println("coverage gate: cannot read " + args[0] + " (" + e.getClass().getSimpleName() + ")");
            System.exit(2);
            return;
        }
        System.out.print(report(result));
        System.exit(result.passes() ? 0 : 1);
    }

    public static Result evaluate(InputStream xml)
            throws IOException, javax.xml.parsers.ParserConfigurationException, org.xml.sax.SAXException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        // The report names a DTD (report.dtd) that is not needed and must never be fetched.
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        Document document = builder.parse(xml);

        int coveredLines = 0;
        int totalLines = 0;
        int coveredMethods = 0;
        int totalMethods = 0;
        int coveredClasses = 0;
        int totalClasses = 0;
        List<String> uncovered = new ArrayList<>();

        NodeList classes = document.getElementsByTagName("class");
        for (int i = 0; i < classes.getLength(); i++) {
            Element type = (Element) classes.item(i);
            int[] lines = counter(type, "LINE");
            coveredLines += lines[0];
            totalLines += lines[0] + lines[1];

            int methods = 0;
            int fully = 0;
            boolean anyRan = false;
            for (Node child = type.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (!(child instanceof Element method) || !"method".equals(method.getTagName())) {
                    continue;
                }
                methods++;
                int[] methodLines = counter(method, "LINE");
                int[] ran = counter(method, "METHOD");
                boolean hasLines = methodLines[0] + methodLines[1] > 0;
                boolean covered = hasLines ? methodLines[1] == 0 : ran[0] > 0;
                if (covered) {
                    fully++;
                }
                if (ran[0] > 0) {
                    anyRan = true;
                }
            }
            if (methods == 0) {
                // Interfaces without default methods, constant holders and synthetic switch maps
                // have no code to execute; JaCoCo itself leaves them out of its class counter.
                continue;
            }
            coveredMethods += fully;
            totalMethods += methods;
            totalClasses++;
            if (anyRan && (double) fully / methods >= THRESHOLD) {
                coveredClasses++;
            } else {
                uncovered.add(type.getAttribute("name").replace('/', '.') + " (" + fully + "/" + methods + " methods)");
            }
        }
        return new Result(
                new Measure("lines", coveredLines, totalLines),
                new Measure("methods", coveredMethods, totalMethods),
                new Measure("classes", coveredClasses, totalClasses),
                List.copyOf(uncovered));
    }

    /** {covered, missed} of the counter of that type among the direct children, {0, 0} when absent. */
    private static int[] counter(Element parent, String type) {
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && "counter".equals(element.getTagName())
                    && type.equals(element.getAttribute("type"))) {
                return new int[] {
                    Integer.parseInt(element.getAttribute("covered")), Integer.parseInt(element.getAttribute("missed"))
                };
            }
        }
        return new int[] {0, 0};
    }

    public static String report(Result result) {
        StringBuilder text = new StringBuilder();
        text.append("Backend coverage (JaCoCo), each measure must be at least ")
                .append((int) (THRESHOLD * 100))
                .append("%\n");
        for (Measure measure : List.of(result.lines(), result.methods(), result.classes())) {
            text.append(String.format(
                    "  %-8s %6.2f%%  (%d/%d)  %s%n",
                    measure.name(),
                    measure.ratio() * 100,
                    measure.covered(),
                    measure.total(),
                    measure.passes() ? "ok" : "BELOW THE GATE"));
        }
        if (!result.uncoveredClasses().isEmpty()) {
            text.append("Classes not counted as covered:\n");
            result.uncoveredClasses().forEach(name -> text.append("  ").append(name).append('\n'));
        }
        text.append(result.passes() ? "coverage gate: passed\n" : "coverage gate: FAILED\n");
        return text.toString();
    }
}
