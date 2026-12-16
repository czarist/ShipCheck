package io.shipcheck.backend.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.support.Contract;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The backend's own container (docs/api.md, "Ingestion": the development environment keeps the work folders on the
 * work volume). The extraction of a zip needs a writable folder: the service has a read-only root and a tmpfs on
 * {@code /tmp}, so the folder is the volume. A content test, because the real mount is only proved by the integrated
 * stack run of X2; this proves what the files say and that they say the same thing.
 */
@Tag("unit")
class ComposeFileTest {

    private static final String COMPOSE = "backend/docker-compose.backend.yml";

    private static JsonNode backendService() {
        JsonNode service = Contract.json(Contract.text(COMPOSE)).at("/services/backend");
        assertTrue(service.isObject(), "the compose file has the service backend");
        return service;
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(item -> values.add(item.asString()));
        return values;
    }

    @Test
    void givenTheBackendService_whenItsVolumesAreRead_thenTheWorkVolumeIsMountedAtTheWorkFolderOfTheDevProfile() {
        JsonNode service = backendService();

        assertTrue(texts(service.get("volumes")).contains("backend-work:/work"), "the work volume is mounted at /work");
        assertTrue(Contract.json(Contract.text(COMPOSE)).at("/volumes").has("backend-work"), "the named volume is declared");
    }

    @Test
    void givenTheBackendService_whenItsHardeningIsRead_thenTheRootStaysReadOnlyAndTheWorkVolumeIsTheOnlyWritableFolder() {
        JsonNode service = backendService();

        assertTrue(service.get("read_only").asBoolean(), "the root file system stays read-only");
        assertEquals(List.of("/tmp"), texts(service.get("tmpfs")));
        assertEquals(List.of("ALL"), texts(service.get("cap_drop")));
        assertEquals(List.of("backend-work:/work"), texts(service.get("volumes")), "no other volume, no bind of the host");
        assertEquals("dev", service.at("/environment/QUARKUS_PROFILE").asString());
    }

    @Test
    void givenTheDevProfile_whenTheWorkFolderIsRead_thenItIsTheMountOfTheServiceAndTheImageOwnsIt() throws IOException {
        Properties properties = new Properties();
        try (InputStream in = ComposeFileTest.class.getResourceAsStream("/application.properties")) {
            properties.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        }
        String dockerfile = Contract.text("backend/Dockerfile");

        assertEquals("/work", properties.getProperty("%dev.shipcheck.work-dir"));
        assertTrue(dockerfile.contains("mkdir /work && chown 10001:10001 /work"), "the runtime image creates /work for its user");
        assertTrue(dockerfile.contains("USER 10001"), "the runtime image runs as that user");
    }

    @Test
    void givenTheBuildService_whenItsVolumesAreRead_thenTheFilesThisTestReadsAreMountedReadOnly() {
        JsonNode volumes = Contract.json(Contract.text(COMPOSE)).at("/services/backend-test/volumes");
        List<String> targets = new ArrayList<>();
        volumes.forEach(volume -> {
            if (volume.isObject() && volume.path("read_only").asBoolean()) {
                targets.add(volume.get("target").asString());
            }
        });

        assertTrue(targets.contains("/contract/backend/docker-compose.backend.yml"), targets.toString());
        assertTrue(targets.contains("/contract/backend/Dockerfile"), targets.toString());
        assertTrue(targets.contains("/contract/backend/.mvn/maven.config"), targets.toString());
        assertTrue(targets.contains("/contract/backend/docker/run-maven.sh"), targets.toString());
    }

    /** Regression: B12g, a mirror mid-sync (index size mismatch, exit 100) is not retried by apt's Acquire::Retries. */
    @Test
    void givenTheTestToolsStage_whenAptRunsAgainstAMirrorMidSync_thenEveryUpdateAndInstallRunsInTheBoundedShellRetryAndTheMadisonCheckDoesNot() {
        String stage = Contract.text("backend/Dockerfile").split("(?m)^FROM ")[0];
        for (String candidate : Contract.text("backend/Dockerfile").split("(?m)^FROM ")) {
            if (candidate.startsWith("build-tools AS test-tools")) {
                stage = candidate;
            }
        }
        List<String> code = stage.lines().filter(line -> !line.startsWith("#")).toList();
        String run = String.join("\n", code);

        int definition = run.indexOf("apt_retry() {");
        int madison = run.indexOf("if ! apt-cache madison");
        int madisonEnd = run.indexOf("fi;", madison);
        assertTrue(definition >= 0, "the retry function is defined");
        assertTrue(run.contains("if \"$@\"; then return 0; fi"), "the command is an if-condition, so set -e does not abort on its first failure");
        assertTrue(run.contains("[ \"$attempt\" -ge 5 ]"), "bounded: at most 5 attempts");
        assertTrue(run.contains("sleep $((attempt * 15))"), "growing sleeps (15, 30, 45, 60 s)");
        assertTrue(run.contains("rm -rf /var/lib/apt/lists/partial/*") && run.contains("rm -rf /var/lib/apt/lists/*"), "partial downloads and, after a failed update, the lists are cleared");
        assertTrue(run.contains("ERROR: ${step} failed after"), "a clear error names the step after the last attempt");
        assertTrue(run.indexOf("Acquire::Retries \"5\"") < definition, "the apt.conf.d setting is still written first");

        // Every apt-get call is the command of apt_retry, outside its own definition, and the madison check is outside it.
        java.util.regex.Matcher calls = java.util.regex.Pattern.compile("(?<!\")apt-get (update|install)").matcher(run);
        int found = 0;
        while (calls.find()) {
            String lineStart = run.substring(run.lastIndexOf('\n', calls.start()) + 1, calls.start());
            assertTrue(lineStart.contains("apt_retry \""), "apt-get " + calls.group(1) + " runs inside apt_retry: " + lineStart);
            found++;
        }
        assertEquals(4, found, "two updates and two installs");
        assertTrue(madison > definition && madisonEnd > madison, "the madison check follows the function");
        assertTrue(!run.substring(madison, madisonEnd).contains("apt_retry"), "the madison check is never retried");
        assertTrue(run.contains("PG_PACKAGE_VERSION"), "the pin stays");
    }

    @Test
    void givenTheDockerfile_whenAStageUsesApt_thenItWritesTheRetrySettingBeforeTheFirstAptGetAndKeepsThePackageCheck() {
        String dockerfile = Contract.text("backend/Dockerfile");
        int stages = 0;
        for (String stage : dockerfile.split("(?m)^FROM ")) {
            if (!stage.contains("apt-get ")) {
                continue;
            }
            stages++;
            int firstApt = stage.indexOf("apt-get ", stage.indexOf("RUN set -eux"));
            int retries = stage.indexOf("Acquire::Retries \"5\"");
            assertTrue(retries >= 0 && retries < firstApt, "retry setting before the first apt-get: " + stage.lines().findFirst().orElse(""));
            assertTrue(stage.contains("/etc/apt/apt.conf.d/80-retries"), "written as an apt.conf.d file");
            assertTrue(stage.contains("Acquire::http::Timeout \"30\"") && stage.contains("Acquire::https::Timeout \"30\""), "timeouts");
            assertTrue(stage.contains("apt-cache madison postgresql-19 | grep -F") && stage.contains("exit 1"), "the pinned-package check still fails clearly");
        }
        assertTrue(stages >= 1, "at least the test-tools stage uses apt");
    }

    @Test
    void givenTheMavenConfig_whenItIsRead_thenTheResolverRetriesRateLimitsLongerAndBothBuildsCarryIt() {
        String config = Contract.text("backend/.mvn/maven.config");
        String dockerfile = Contract.text("backend/Dockerfile");
        String runMaven = Contract.text("backend/docker/run-maven.sh");

        assertTrue(config.contains("-Daether.transport.http.retryHandler.count=8"), config);
        assertTrue(config.contains("-Daether.transport.http.retryHandler.interval=5000"), config);
        assertTrue(config.contains("-Daether.transport.http.retryHandler.intervalMax=60000"), config);
        assertTrue(config.contains("-Daether.transport.http.retryHandler.serviceUnavailable=429,502,503,504"), config);
        assertTrue(dockerfile.contains(".mvn/maven.config /work/.mvn/maven.config"), "the package stage copies it");
        assertTrue(runMaven.contains("/src/.mvn"), "the test container copies it next to the pom");
    }
}
