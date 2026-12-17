package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * The properties {@code shipcheck.performance-budget.*} (docs/performance-budget.md 3.3) reach the rules through the real
 * application: with {@code spike-ms} raised to 150 a 150 ms frame of a capture without budget is no longer a spike, and
 * the result document says which four values were in force.
 */
@QuarkusTest
@TestProfile(PerformanceBudgetThresholdsAppliedTest.Raised.class)
@Tag("integration")
class PerformanceBudgetThresholdsAppliedTest {

    public static class Raised implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "shipcheck.run.enabled", "true",
                    "shipcheck.run.poll-interval", "50ms",
                    "shipcheck.performance-budget.min-fps", "31",
                    "shipcheck.performance-budget.sustain-ms", "1500",
                    "shipcheck.performance-budget.spike-ms", "150",
                    "shipcheck.performance-budget.max-spikes", "4");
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

    /** Two hundred frames of 20 ms and one of 150 ms, and no budget: only the four properties judge it. */
    private static byte[] withoutBudget() {
        StringBuilder out = new StringBuilder("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1,\"scenes\":[\"a\"],\"frames\":[");
        long t = 0;
        for (int i = 0; i < 201; i++) {
            long ft = i == 100 ? 150_000 : 20_000;
            out.append(i == 0 ? "" : ",").append('[').append(t).append(',').append(ft).append(']');
            t += ft;
        }
        return out.append("]}").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    void givenSpikeMsRaisedToTheWorstFrame_whenARunIsMade_thenTheSpikeFindingGoesAndTheDocumentSaysWhy() throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("racer"));
        Files.write(folder.resolve("a.perf-capture.json"), withoutBudget());

        JsonNode run = B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);

        Response findings = authed().get("/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=performance_budget&limit=200");
        List<String> codes = new ArrayList<>();
        Contract.json(findings.asString()).get("items").forEach(item -> codes.add(item.get("code").asString()));
        assertEquals(List.of(), codes, "150 ms is not over spike-ms 150");
        JsonNode document = Contract.json(
                        authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/performance_budget/result").asString())
                .get("document");
        JsonNode thresholds = document.get("thresholds");
        assertEquals(31, thresholds.get("minFps").asInt());
        assertEquals(1500, thresholds.get("sustainMs").asInt());
        assertEquals(150, thresholds.get("spikeMs").asInt());
        assertEquals(4, thresholds.get("maxSpikes").asInt());
        JsonNode budget = document.get("captures").get(0).get("scenes").get(0).get("budget");
        assertEquals(31, budget.get("minFps").asInt());
        assertEquals(150, budget.get("spikeMs").asInt());
    }
}
