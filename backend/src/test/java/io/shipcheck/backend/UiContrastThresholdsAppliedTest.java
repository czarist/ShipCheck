package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.ui_contrast.SampleUiExports;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * The property {@code shipcheck.ui-contrast.level} (docs/ui-contrast.md 3.3) reaches the rules through the real
 * application: at {@code AAA} the complete sample, which has no finding at {@code AA}, has one (the large {@code
 * score_text} at 3.03:1 against the 4.5:1 that large text needs), its findings say {@code requiredHundredths} 450, and
 * the result document says which level and which three requirements were in force.
 */
@QuarkusTest
@TestProfile(UiContrastThresholdsAppliedTest.Strict.class)
@Tag("integration")
class UiContrastThresholdsAppliedTest {

    public static class Strict implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "shipcheck.run.enabled", "true",
                    "shipcheck.run.poll-interval", "50ms",
                    "shipcheck.ui-contrast.level", "AAA");
        }
    }

    @Inject
    DataSource dataSource;

    @TempDir
    Path tmp;

    @BeforeEach
    void emptyModel() {
        new Fixtures(dataSource).reset();
    }

    @Test
    void givenLevelAAA_whenARunIsMade_thenTheRequirementsAreTheStrictOnesAndTheDocumentSaysWhy() throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("menus"));
        Files.write(folder.resolve(SampleUiExports.NAME), SampleUiExports.complete());

        JsonNode run = B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);

        Response findings = authed().get("/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=ui_contrast&limit=200");
        JsonNode items = Contract.json(findings.asString()).get("items");
        assertEquals(1, items.size(), findings.asString());
        JsonNode finding = items.get(0);
        assertEquals("ui_contrast.text_contrast_low", finding.get("code").asString());
        assertEquals("medium", finding.get("severity").asString());
        assertEquals("score_text", finding.get("params").get("elementId").asString());
        assertEquals(303, finding.get("params").get("ratioHundredths").asInt());
        assertEquals(450, finding.get("params").get("requiredHundredths").asInt());
        assertEquals("large", finding.get("params").get("sizeClass").asString());
        JsonNode document = Contract.json(
                        authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/ui_contrast/result").asString())
                .get("document");
        JsonNode thresholds = document.get("thresholds");
        assertEquals("AAA", thresholds.get("level").asString());
        assertEquals(700, thresholds.get("textHundredths").asInt());
        assertEquals(450, thresholds.get("largeTextHundredths").asInt());
        assertEquals(300, thresholds.get("componentHundredths").asInt());
        assertEquals(1, document.get("exports").get(0).get("failingText").asInt());
    }
}
