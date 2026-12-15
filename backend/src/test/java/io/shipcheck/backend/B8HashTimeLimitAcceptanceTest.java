package io.shipcheck.backend;

import static io.shipcheck.backend.B8AcceptanceTest.codes;
import static io.shipcheck.backend.B8AcceptanceTest.createProject;
import static io.shipcheck.backend.B8AcceptanceTest.findings;
import static io.shipcheck.backend.B8AcceptanceTest.folder;
import static io.shipcheck.backend.B8AcceptanceTest.result;
import static io.shipcheck.backend.B8AcceptanceTest.run;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.shipcheck.backend.modules.build_integrity.SampleBuilds;
import io.shipcheck.backend.support.Fixtures;
import jakarta.inject.Inject;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/**
 * B8, the property {@code shipcheck.build-integrity.hash-time-limit} reaches the module through the application's
 * configuration: a limit of {@code 0s} is reached before the first file, so nothing is read and every declared file
 * stays {@code unverified} behind one {@code hashing_limited} with {@code limitedBy} {@code time}.
 */
@QuarkusTest
@TestProfile(B8HashTimeLimitAcceptanceTest.NoTime.class)
@Tag("acceptance")
class B8HashTimeLimitAcceptanceTest {

    public static class NoTime implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "shipcheck.run.enabled", "true",
                    "shipcheck.run.poll-interval", "50ms",
                    "shipcheck.build-integrity.hash-time-limit", "0s");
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
    void givenATimeLimitOfZero_whenTheCompleteBuildIsAnalyzed_thenNothingIsReadAndOneFindingSaysTime() throws Exception {
        JsonNode run = run(createProject(), folder(tmp, SampleBuilds.complete()));

        assertEquals("completed", run.get("status").asString());
        JsonNode findings = findings(run);
        assertEquals(List.of("hashing_limited"), codes(findings));
        assertEquals("time", findings.get(0).get("params").get("limitedBy").asString());
        assertEquals(7, findings.get(0).get("params").get("notChecked").asInt());
        JsonNode document = result(run);
        assertEquals(7, document.get("statuses").get("unverified").asInt());
        assertEquals(0, document.get("hashedBytes").asInt());
    }
}
