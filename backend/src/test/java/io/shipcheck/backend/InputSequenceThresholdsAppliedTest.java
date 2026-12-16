package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.input_sequence.SampleRecordings;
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
 * The properties {@code shipcheck.input-sequence.*} (docs/input-sequence.md 4.7) reach the rules through the real
 * application: with six of the eight raised just to the values of the broken sample, six of its eight findings go away,
 * and the result document says which thresholds were in force. Each of the six properties removes exactly one finding, so
 * a property that is read but not applied (or applied to another rule) fails here.
 */
@QuarkusTest
@TestProfile(InputSequenceThresholdsAppliedTest.Raised.class)
@Tag("integration")
class InputSequenceThresholdsAppliedTest {

    public static class Raised implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "shipcheck.run.enabled", "true",
                    "shipcheck.run.poll-interval", "50ms",
                    "shipcheck.input-sequence.max-dead-zone-permille", "200",
                    "shipcheck.input-sequence.max-asymmetry-permille", "200",
                    "shipcheck.input-sequence.max-axis-gap-permille", "300",
                    "shipcheck.input-sequence.max-dead-zone-gap-permille", "100",
                    "shipcheck.input-sequence.max-response-ms", "130",
                    "shipcheck.input-sequence.max-unanswered-permille", "251");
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
    void givenThresholdsRaisedToTheValuesOfTheBrokenSample_whenARunIsMade_thenOnlyTheTwoLeaksRemainAndTheDocumentSaysWhy() throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("racer"));
        Files.write(folder.resolve(SampleRecordings.A_NAME), SampleRecordings.session(SampleRecordings.A));
        Files.write(folder.resolve(SampleRecordings.B_NAME), SampleRecordings.session(SampleRecordings.B));

        JsonNode run = B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);

        Response response = authed().get("/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=input_sequence&sort=path&limit=200");
        List<String> codes = new ArrayList<>();
        Contract.json(response.asString()).get("items").forEach(item -> codes.add(item.get("code").asString()));
        assertEquals(List.of("input_sequence.dead_zone_small", "input_sequence.dead_zone_small"), codes);

        JsonNode thresholds = Contract.json(
                        authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/input_sequence/result").asString())
                .get("document")
                .get("thresholds");
        assertEquals(200, thresholds.get("maxDeadZonePermille").asInt());
        assertEquals(250, thresholds.get("severeDeadZonePermille").asInt());
        assertEquals(50, thresholds.get("restNoisePermille").asInt());
        assertEquals(200, thresholds.get("maxAsymmetryPermille").asInt());
        assertEquals(300, thresholds.get("maxAxisGapPermille").asInt());
        assertEquals(100, thresholds.get("maxDeadZoneGapPermille").asInt());
        assertEquals(130, thresholds.get("maxResponseMs").asInt());
        assertEquals(251, thresholds.get("maxUnansweredPermille").asInt());
    }
}
