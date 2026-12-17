package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.response.Response;
import io.shipcheck.backend.modules.audio_cues.SampleAudioLogs;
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
 * The properties {@code shipcheck.audio-cues.*} (docs/audio-cues.md 3.3) reach the rules through the real application: with
 * {@code window-ms} 300 the caption at +300 ms and the ping 300 ms away are in time, with {@code max-uncovered-permille}
 * 400 one miss in three and two lost directions in six are under the share, and the result document says which two
 * values were in force. A cue's own {@code windowMs} still wins.
 */
@QuarkusTest
@TestProfile(AudioCuesThresholdsAppliedTest.Raised.class)
@Tag("integration")
class AudioCuesThresholdsAppliedTest {

    public static class Raised implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "shipcheck.run.enabled", "true",
                    "shipcheck.run.poll-interval", "50ms",
                    "shipcheck.audio-cues.window-ms", "300",
                    "shipcheck.audio-cues.max-uncovered-permille", "400");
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
    void givenTheTwoPropertiesRaised_whenARunIsMade_thenTheFindingsUnderTheShareGoAndTheDocumentSaysWhy() throws Exception {
        Path folder = Files.createDirectories(tmp.resolve("dungeon"));
        Files.write(folder.resolve(SampleAudioLogs.NAME), SampleAudioLogs.broken());

        JsonNode run = B8AcceptanceTest.run(B8AcceptanceTest.createProject(), folder);

        Response findings = authed().get("/api/v1/runs/" + run.get("id").asString() + "/findings?moduleId=audio_cues&limit=200");
        List<String> codes = new ArrayList<>();
        JsonNode items = Contract.json(findings.asString()).get("items");
        items.forEach(item -> codes.add(item.get("code").asString()));
        codes.sort(String::compareTo);
        assertEquals(
                List.of("audio_cues.cue_never_covered", "audio_cues.cue_not_exercised", "audio_cues.cue_without_alternative"),
                codes,
                "the footsteps and the objective are under 400 permille at a window of 300 ms");
        for (JsonNode item : items) {
            if (item.get("code").asString().equals("audio_cues.cue_never_covered")) {
                assertEquals(300, item.get("params").get("windowMs").asInt());
            }
        }
        JsonNode document = Contract.json(
                        authed().get("/api/v1/runs/" + run.get("id").asString() + "/modules/audio_cues/result").asString())
                .get("document");
        assertEquals(300, document.get("thresholds").get("windowMs").asInt());
        assertEquals(400, document.get("thresholds").get("maxUncoveredPermille").asInt());
        JsonNode cues = document.get("logs").get(0).get("cues");
        assertEquals(300, cues.get(0).get("windowMs").asInt(), "timer_expired, flagged, first");
        assertEquals("enemy_footstep_near", cues.get(3).get("id").asString());
        assertEquals(4, cues.get(3).get("covered").asInt());
        assertEquals(2, cues.get(3).get("directionLost").asInt());
        assertEquals(500, cues.get(5).get("windowMs").asInt(), "the cue's own window wins");
    }
}
