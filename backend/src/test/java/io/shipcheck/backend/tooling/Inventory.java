package io.shipcheck.backend.tooling;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Turns the CycloneDX BOM of the backend (compile and runtime scopes, produced by the
 * cyclonedx-maven-plugin) into the dependency inventory of infra/README.md: a header line, then
 * {@code name TAB version TAB SPDX expression [TAB https URL]} per component, sorted, on stdout.
 *
 * <p>It fails closed: a license that cannot be mapped to a known SPDX identifier becomes a
 * {@code LicenseRef-...} that the license check rejects until the owner approves it, and a
 * component with no license at all becomes {@code LicenseRef-NO-LICENSE-DECLARED}.
 */
public final class Inventory {

    public static final String HEADER = "# shipcheck-inventory v1";

    private static final String GPL_CLASSPATH = "GPL-2.0-only WITH Classpath-exception-2.0";
    private static final String CELL_FORBIDDEN = "`|<>[]~";

    private Inventory() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("usage: Inventory <bom.xml>");
            System.exit(2);
        }
        try (InputStream in = Files.newInputStream(Path.of(args[0]))) {
            System.out.print(render(in));
        }
    }

    public static String render(InputStream bom) throws IOException, ParserConfigurationException, SAXException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document document = factory.newDocumentBuilder().parse(bom);

        // Components of the product only: the direct children of <bom><components>, not the tools
        // of <metadata> and not the project itself.
        Set<String> lines = new TreeSet<>();
        for (Node child = document.getDocumentElement().getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && "components".equals(element.getTagName())) {
                collect(element, lines);
            }
        }
        StringBuilder text = new StringBuilder(HEADER).append('\n');
        lines.forEach(line -> text.append(line).append('\n'));
        return text.toString();
    }

    private static void collect(Element components, Set<String> lines) {
        for (Node child = components.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (!(child instanceof Element component) || !"component".equals(component.getTagName())) {
                continue;
            }
            String group = text(component, "group");
            String name = text(component, "name");
            String version = text(component, "version");
            String coordinates = group.isEmpty() ? name : group + ":" + name;
            List<String> cells = new ArrayList<>(List.of(cell(coordinates), cell(version), cell(license(component))));
            String url = website(component);
            if (url != null) {
                cells.add(url);
            }
            lines.add(String.join("\t", cells));
            for (Node nested = component.getFirstChild(); nested != null; nested = nested.getNextSibling()) {
                if (nested instanceof Element inner && "components".equals(inner.getTagName())) {
                    collect(inner, lines);
                }
            }
        }
    }

    /** Alternatives of the POM (several {@code <license>} entries) are joined with OR. */
    static String license(Element component) {
        Set<String> alternatives = new LinkedHashSet<>();
        for (Element licenses : children(component, "licenses")) {
            for (Element license : children(licenses, "license")) {
                alternatives.add(spdx(text(license, "id"), text(license, "name"), text(license, "url")));
            }
            for (Element expression : children(licenses, "expression")) {
                String value = expression.getTextContent().trim();
                if (!value.isEmpty()) {
                    alternatives.add(value);
                }
            }
        }
        return alternatives.isEmpty() ? "LicenseRef-NO-LICENSE-DECLARED" : String.join(" OR ", alternatives);
    }

    /** The SPDX identifier of a license entry, from its id when it has one, else from its name and URL. */
    static String spdx(String id, String name, String url) {
        if (!id.isEmpty()) {
            return switch (id) {
                case "GPL-2.0-with-classpath-exception" -> GPL_CLASSPATH;
                case "GPL-2.0" -> "GPL-2.0-only";
                case "GPL-3.0" -> "GPL-3.0-only";
                case "LGPL-2.1" -> "LGPL-2.1-only";
                case "LGPL-3.0" -> "LGPL-3.0-only";
                case "AGPL-3.0" -> "AGPL-3.0-only";
                default -> id;
            };
        }
        String n = name.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        String u = url.toLowerCase(Locale.ROOT);
        if (n.contains("classpath exception") && (n.contains("general public license") || n.contains("gpl"))) {
            return GPL_CLASSPATH;
        }
        if (n.equals("public domain") && u.contains("cc0")) {
            return "CC0-1.0";
        }
        if (n.contains("apache") && (n.contains("2.0") || n.contains("version 2"))) {
            return "Apache-2.0";
        }
        if (n.equals("mit") || n.equals("mit license") || n.equals("the mit license")) {
            return "MIT";
        }
        if (n.contains("eclipse public license")) {
            if (n.contains("2.0") || n.contains("v2") || n.contains("v 2")) {
                return "EPL-2.0";
            }
            if (n.contains("1.0") || n.contains("v1") || n.contains("v 1")) {
                return "EPL-1.0";
            }
        }
        if (n.contains("eclipse distribution license")) {
            return "BSD-3-Clause";
        }
        if (n.contains("bsd") && (n.contains("3-clause") || n.contains("new bsd"))) {
            return "BSD-3-Clause";
        }
        if (n.contains("bsd") && (n.contains("2-clause") || n.contains("simplified"))) {
            return "BSD-2-Clause";
        }
        if (n.contains("lesser general public license") || n.contains("lgpl")) {
            return n.contains("3") ? "LGPL-3.0-only" : "LGPL-2.1-only";
        }
        if (n.isEmpty()) {
            return "LicenseRef-NO-LICENSE-DECLARED";
        }
        // Not recognised: a syntactically valid reference that no policy accepts without approval.
        return "LicenseRef-" + name.replaceAll("[^A-Za-z0-9.-]+", "-").replaceAll("^-+|-+$", "");
    }

    /** The website of the component when it is a plain https URL; any other form is left out. */
    private static String website(Element component) {
        for (Element references : children(component, "externalReferences")) {
            for (Element reference : children(references, "reference")) {
                if ("website".equals(reference.getAttribute("type"))) {
                    String url = text(reference, "url");
                    if (url.startsWith("https://") && url.chars().allMatch(c -> c > 0x20 && c < 0x7f && CELL_FORBIDDEN.indexOf(c) < 0)) {
                        return url;
                    }
                }
            }
        }
        return null;
    }

    private static String cell(String value) {
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalStateException("an inventory cell is empty");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT || CELL_FORBIDDEN.indexOf(c) >= 0) {
                throw new IllegalStateException("an inventory cell holds a character the inventory format forbids");
            }
        }
        return trimmed;
    }

    private static String text(Element parent, String tag) {
        for (Element child : children(parent, tag)) {
            return child.getTextContent().trim();
        }
        return "";
    }

    private static List<Element> children(Element parent, String tag) {
        List<Element> found = new ArrayList<>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element element && tag.equals(element.getTagName())) {
                found.add(element);
            }
        }
        return found;
    }
}
