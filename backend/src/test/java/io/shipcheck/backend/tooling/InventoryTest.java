package io.shipcheck.backend.tooling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@Tag("unit")
class InventoryTest {

    private static String render(String components) throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<bom xmlns=\"http://cyclonedx.org/schema/bom/1.6\" version=\"1\">"
                + "<metadata><tools><components><component type=\"library\"><group>org.cyclonedx</group>"
                + "<name>cyclonedx-maven-plugin</name><version>9.9.9</version></component></components></tools>"
                + "<component type=\"library\"><group>io.shipcheck</group><name>shipcheck-backend</name>"
                + "<version>0.1.0.0</version></component></metadata>"
                + "<components>" + components + "</components></bom>";
        return Inventory.render(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private static String component(String group, String name, String version, String licenses) {
        return "<component type=\"library\"><group>" + group + "</group><name>" + name + "</name><version>" + version
                + "</version>" + licenses + "</component>";
    }

    private static String id(String id) {
        return "<license><id>" + id + "</id></license>";
    }

    @Test
    void givenABom_whenRendered_thenTheHeaderComesFirstAndOnlyProductComponentsFollowSorted() throws Exception {
        String text = render(component("org.b", "two", "2.0", "<licenses>" + id("MIT") + "</licenses>")
                + component("org.a", "one", "1.0", "<licenses>" + id("Apache-2.0") + "</licenses>"));

        assertEquals(
                List.of("# shipcheck-inventory v1", "org.a:one\t1.0\tApache-2.0", "org.b:two\t2.0\tMIT"),
                List.of(text.split("\n")));
        assertTrue(text.endsWith("\n"));
        assertTrue(!text.contains("cyclonedx") && !text.contains("shipcheck-backend"), "tools and project are not listed");
    }

    @Test
    void givenSeveralLicensesOfOneComponent_whenRendered_thenTheyAreAlternativesJoinedWithOr() throws Exception {
        String text = render(component("jakarta.ws.rs", "jakarta.ws.rs-api", "4.0.0",
                "<licenses>" + id("EPL-2.0") + id("GPL-2.0-with-classpath-exception") + id("EPL-2.0") + "</licenses>"));

        assertTrue(text.contains("jakarta.ws.rs:jakarta.ws.rs-api\t4.0.0\tEPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0\n"));
    }

    @Test
    void givenAComponentWithoutALicense_whenRendered_thenItFailsTheCheckByName() throws Exception {
        String text = render(component("org.x", "nolicense", "1", ""));

        assertTrue(text.contains("org.x:nolicense\t1\tLicenseRef-NO-LICENSE-DECLARED\n"));
    }

    @Test
    void givenNestedComponents_whenRendered_thenTheyAreListedToo() throws Exception {
        String inner = "<components>" + component("org.n", "inner", "3", "<licenses>" + id("MIT") + "</licenses>") + "</components>";
        String outer = "<component type=\"library\"><group>org.n</group><name>outer</name><version>2</version>"
                + "<licenses>" + id("MIT") + "</licenses>" + inner + "</component>";

        String text = render(outer);

        assertTrue(text.contains("org.n:outer\t2\tMIT\n"));
        assertTrue(text.contains("org.n:inner\t3\tMIT\n"));
    }

    @Test
    void givenAnSpdxExpressionInTheBom_whenRendered_thenItIsKept() throws Exception {
        String text = render(component("org.e", "expr", "1", "<licenses><expression>MIT OR Apache-2.0</expression></licenses>"));

        assertTrue(text.contains("org.e:expr\t1\tMIT OR Apache-2.0\n"));
    }

    @Test
    void givenAWebsiteReference_whenRendered_thenOnlyAPlainHttpsUrlBecomesTheFourthColumn() throws Exception {
        String https = "<externalReferences><reference type=\"website\"><url>https://example.org/lib</url></reference></externalReferences>";
        String http = "<externalReferences><reference type=\"website\"><url>http://example.org/lib</url></reference></externalReferences>";
        String tilde = "<externalReferences><reference type=\"website\"><url>https://example.org/~lib</url></reference></externalReferences>";
        String licenses = "<licenses>" + id("MIT") + "</licenses>";

        String text = render(component("a", "https", "1", licenses + https)
                + component("a", "http", "1", licenses + http)
                + component("a", "tilde", "1", licenses + tilde));

        assertTrue(text.contains("a:https\t1\tMIT\thttps://example.org/lib\n"));
        assertTrue(text.contains("a:http\t1\tMIT\n"));
        assertTrue(text.contains("a:tilde\t1\tMIT\n"));
    }

    @Test
    void givenACellThatTheFormatForbids_whenRendered_thenItFailsLoudly() {
        assertThrows(IllegalStateException.class, () -> render(component("a", "bad|name", "1", "<licenses>" + id("MIT") + "</licenses>")));
        assertThrows(IllegalStateException.class, () -> render(component("a", "empty", " ", "<licenses>" + id("MIT") + "</licenses>")));
    }

    @Test
    void givenABomWithADoctype_whenRendered_thenItIsRefused() {
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE bom [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><bom><components/></bom>";

        assertThrows(Exception.class, () -> Inventory.render(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "GNU General Public License, version 2 with the GNU Classpath Exception | GPL-2.0-only WITH Classpath-exception-2.0",
        "The Apache Software License, Version 2.0 | Apache-2.0",
        "Apache License, Version 2.0 | Apache-2.0",
        "The MIT License | MIT",
        "Eclipse Public License v2.0 | EPL-2.0",
        "Eclipse Public License - v 1.0 | EPL-1.0",
        "Eclipse Distribution License - v 1.0 | BSD-3-Clause",
        "The BSD 3-Clause License | BSD-3-Clause",
        "BSD 2-Clause License | BSD-2-Clause",
        "GNU Lesser General Public License, version 2.1 | LGPL-2.1-only",
        "GNU Lesser General Public License v3 | LGPL-3.0-only",
    })
    void givenALicenseKnownOnlyByName_whenMapped_thenItIsAnSpdxIdentifier(String name, String expected) {
        assertEquals(expected, Inventory.spdx("", name, ""));
    }

    @Test
    void givenAPublicDomainDedicationWithTheCc0Text_whenMapped_thenItIsCc0() {
        assertEquals("CC0-1.0", Inventory.spdx("", "Public Domain", "http://repository.jboss.org/licenses/cc0-1.0.txt"));
    }

    @Test
    void givenALicenseThatIsNotKnown_whenMapped_thenItBecomesALicenseRefThatNeedsApproval() {
        assertEquals("LicenseRef-Some-Custom-License-1.0", Inventory.spdx("", "Some Custom License (1.0)", ""));
        assertEquals("LicenseRef-NO-LICENSE-DECLARED", Inventory.spdx("", "", ""));
        assertEquals("GPL-3.0-only", Inventory.spdx("GPL-3.0", "", ""));
        assertEquals("EPL-2.0", Inventory.spdx("EPL-2.0", "", ""));
    }
}
