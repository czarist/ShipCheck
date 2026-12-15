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
 * B8, the properties of BI6: {@code shipcheck.build-integrity.max-hashed-bytes} reaches the module through the
 * application's configuration, a limited run is still completed, and what was not read stays {@code unverified}.
 */
@QuarkusTest
@TestProfile(B8HashLimitsAcceptanceTest.Small.class)
@Tag("acceptance")
class B8HashLimitsAcceptanceTest {

    public static class Small implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "shipcheck.run.enabled", "true",
                    "shipcheck.run.poll-interval", "50ms",
                    "shipcheck.build-integrity.max-hashed-bytes", "30");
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
    void givenABudgetOfThirtyBytes_whenTheCompleteBuildIsAnalyzed_thenTheCriticalFileIsHashedFirstAndTheRestIsUnverifiedWithOneFinding()
            throws Exception {
        JsonNode run = run(createProject(), folder(tmp, SampleBuilds.complete()));

        // the run is not failed by the limit
        assertEquals("completed", run.get("status").asString());
        JsonNode findings = findings(run);
        assertEquals(List.of("hashing_limited"), codes(findings));
        JsonNode finding = findings.get(0);
        assertEquals("medium", finding.get("severity").asString());
        assertEquals("bytes", finding.get("params").get("limitedBy").asString());
        assertEquals(30, finding.get("params").get("maxHashedBytes").asInt());
        // 7 files declare a hash: Starfall.exe (critical, 23 bytes) goes first and fits; the next one would reach 32
        assertEquals(6, finding.get("params").get("notChecked").asInt());
        JsonNode document = result(run);
        assertEquals(1, document.get("statuses").get("ok").asInt());
        assertEquals(6, document.get("statuses").get("unverified").asInt());
        assertEquals(23, document.get("hashedBytes").asInt());
    }
}
