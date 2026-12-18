package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.layout_stress.SampleLayoutExports;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * The property {@code shipcheck.layout-stress.level} (docs/layout-stress.md 3.3) reaches the rules through the real
 * application: at {@code AAA} the broken sample has one {@code target_too_small} more than at {@code AA} ({@code shop_button},
 * 40 px, {@code medium}), {@code menu_button} (20 px) becomes {@code high}, all three findings say {@code requiredPx} 44, and
 * the result document says which level and which minimum were in force (8.4, "Level AAA").
 */
@QuarkusTest
@TestProfile(LayoutStressThresholdsAppliedTest.Strict.class)
@Tag("integration")
class LayoutStressThresholdsAppliedTest {

    public static class Strict implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "shipcheck.run.enabled", "true",
                    "shipcheck.run.poll-interval", "50ms",
                    "shipcheck.layout-stress.level", "AAA");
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
    void givenLevelAAA_whenARunIsMade_thenTheMinimumIsFortyFourAndTheDocumentSaysWhy() throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("menus"));
        Files.write(folder.resolve(SampleLayoutExports.NAME), SampleLayoutExports.broken());

        JsonNode run = B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);

        Response findings = authed().get("/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=layout_stress&limit=200");
        JsonNode items = Contract.json(findings.asString()).get("items");
        assertEquals(11, items.size(), findings.asString());
        Map<String, String> severities = new LinkedHashMap<>();
        for (JsonNode finding : items) {
            if (finding.get("code").asString().equals("layout_stress.target_too_small")) {
                assertEquals(44, finding.get("params").get("requiredPx").asInt());
                severities.put(finding.get("params").get("elementId").asString(), finding.get("severity").asString());
            }
        }
        assertEquals(Map.of("shop_button", "medium", "menu_button", "high", "mute_button", "high"), severities);
        JsonNode document = Contract.json(
                        authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/layout_stress/result").asString())
                .get("document");
        JsonNode thresholds = document.get("thresholds");
        assertEquals("AAA", thresholds.get("level").asString());
        assertEquals(44, thresholds.get("minTargetPx").asInt());
        assertEquals(10, thresholds.get("overlapMinPercent").asInt());
        assertEquals(3, document.get("exports").get(0).get("byRule").get("tooSmall").asInt());
    }
}
