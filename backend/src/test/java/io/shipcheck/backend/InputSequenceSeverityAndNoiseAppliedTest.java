package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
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
 * The two properties that {@link InputSequenceThresholdsAppliedTest} leaves at their defaults reach the rules through the
 * real application: {@code severe-dead-zone-permille} 199 makes the dead zone of 200 of the broken sample {@code high}, and
 * {@code rest-noise-permille} 49 moves the bar of the leak (the two findings stay, from smaller resting values, so their
 * {@code leakPermille} falls under 50 and {@code restNoisePermille} says 49). Every other finding is what it is by
 * default.
 */
@QuarkusTest
@TestProfile(InputSequenceSeverityAndNoiseAppliedTest.Tightened.class)
@Tag("integration")
class InputSequenceSeverityAndNoiseAppliedTest {

    public static class Tightened implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "shipcheck.run.enabled", "true",
                    "shipcheck.run.poll-interval", "50ms",
                    "shipcheck.input-sequence.severe-dead-zone-permille", "199",
                    "shipcheck.input-sequence.rest-noise-permille", "49");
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
    void givenASevereBarOf199AndARestNoiseOf49_whenTheBrokenSampleIsRun_thenTheDeadZoneIsHighAndTheLeaksAreJudgedAgainst49() throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("racer"));
        Files.write(folder.resolve(SampleRecordings.A_NAME), SampleRecordings.session(SampleRecordings.A));
        Files.write(folder.resolve(SampleRecordings.B_NAME), SampleRecordings.session(SampleRecordings.B));

        JsonNode run = B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);

        JsonNode items = Contract.json(authed()
                        .get("/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=input_sequence&sort=path&limit=200")
                        .asString())
                .get("items");
        List<String> codes = new ArrayList<>();
        items.forEach(item -> codes.add(item.get("code").asString() + ":" + item.get("severity").asString()));
        codes.sort(String::compareTo);
        assertEquals(
                List.of(
                        "input_sequence.axes_dead_zone_mismatch:medium",
                        "input_sequence.axes_range_mismatch:low",
                        "input_sequence.axis_asymmetric:low",
                        "input_sequence.dead_zone_large:high",
                        "input_sequence.dead_zone_small:medium",
                        "input_sequence.dead_zone_small:medium",
                        "input_sequence.input_ignored:high",
                        "input_sequence.response_slow:medium"),
                codes);
        // the resting values of 50 are not noise any more, the smaller ones that remain are, and the finding says so
        items.forEach(item -> {
            if (item.get("code").asString().equals("input_sequence.dead_zone_small")) {
                assertEquals(49, item.get("params").get("restNoisePermille").asInt());
                assertTrue(item.get("params").get("leakPermille").asInt() <= 49, item.toString());
            }
        });

        JsonNode thresholds = Contract.json(
                        authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/input_sequence/result").asString())
                .get("document")
                .get("thresholds");
        assertEquals(199, thresholds.get("severeDeadZonePermille").asInt());
        assertEquals(49, thresholds.get("restNoisePermille").asInt());
        assertEquals(150, thresholds.get("maxDeadZonePermille").asInt());
    }
}
