package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.session_stability.SampleSessions;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * The two properties {@code shipcheck.session-stability.*} (docs/session-stability.md 3.3) reach the rules through the real
 * application: at 20 MiB and 100 units a minute the broken sample has no leak (the 15 MiB of the memory is under the limit,
 * so it is {@code stable}) and the handles are no longer growing; the step of the GPU memory needs 200 MiB now and the result
 * document says which limits were in force.
 */
@QuarkusTest
@TestProfile(SessionStabilityThresholdsAppliedTest.Lax.class)
@Tag("integration")
class SessionStabilityThresholdsAppliedTest {

    public static class Lax implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "shipcheck.run.enabled", "true",
                    "shipcheck.run.poll-interval", "50ms",
                    "shipcheck.session-stability.max-growth-bytes-mib-per-min", "20",
                    "shipcheck.session-stability.max-growth-items-per-min", "100");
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
    void givenTwentyMibAndOneHundredUnits_whenARunIsMade_thenTheLimitsAreInTheFindingsAndTheDocumentAndTheLeakIsGone() throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("soak"));
        Files.write(folder.resolve(SampleSessions.NAME), SampleSessions.broken());

        JsonNode run = B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);

        Response findings = authed().get("/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=session_stability&limit=200");
        JsonNode items = Contract.json(findings.asString()).get("items");
        Map<String, JsonNode> byCode = new LinkedHashMap<>();
        for (JsonNode finding : items) {
            byCode.put(finding.get("code").asString(), finding);
        }
        assertEquals(3, items.size(), findings.asString());
        assertEquals(
                List.of(
                        "session_stability.bytes_step_up", "session_stability.resource_not_judged", "session_stability.series_gap"),
                List.copyOf(byCode.keySet()).stream().sorted().toList());
        assertEquals(209_715_200L, byCode.get("session_stability.bytes_step_up").get("params").get("minStepBytes").asLong());
        JsonNode document = Contract.json(
                        authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/session_stability/result").asString())
                .get("document");
        assertEquals(20L * 1_048_576, document.get("thresholds").get("maxGrowthBytesPerMinute").asLong());
        assertEquals(100L, document.get("thresholds").get("maxGrowthItemsPerMinute").asLong());
        JsonNode resources = document.get("logs").get(0).get("resources");
        assertEquals("gpu_memory", resources.get(0).get("id").asString(), "the resources with a finding come first");
        assertEquals("process_memory", resources.get(3).get("id").asString());
        Map<String, String> trends = new LinkedHashMap<>();
        Map<String, Long> limits = new LinkedHashMap<>();
        for (JsonNode resource : resources) {
            trends.put(resource.get("id").asString(), resource.get("trend").asString());
            limits.put(resource.get("id").asString(), resource.get("maxGrowthPerMinute").asLong());
        }
        assertEquals("stable", trends.get("process_memory"));
        assertEquals("stable", trends.get("open_handles"));
        assertEquals("step", trends.get("gpu_memory"));
        assertEquals(20L * 1_048_576, limits.get("process_memory"));
        assertEquals(100L, limits.get("open_handles"));
    }
}
