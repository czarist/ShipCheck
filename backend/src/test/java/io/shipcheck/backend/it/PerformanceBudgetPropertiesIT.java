package io.shipcheck.backend.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The four properties of docs/performance-budget.md 3.3 on the packaged jar: a value that no run could use stops the start,
 * before anything is served, and the error names the property. (The properties are system properties or
 * {@code application.properties}; the environment is only the way this test reaches them in a child process.)
 */
@Tag("integration")
class PerformanceBudgetPropertiesIT {

    private static final Duration EXIT = Duration.ofSeconds(60);

    @ParameterizedTest
    @CsvSource({
        "SHIPCHECK_PERFORMANCE_BUDGET_MIN_FPS, 0, shipcheck.performance-budget.min-fps",
        "SHIPCHECK_PERFORMANCE_BUDGET_MIN_FPS, 1001, shipcheck.performance-budget.min-fps",
        "SHIPCHECK_PERFORMANCE_BUDGET_SUSTAIN_MS, -1, shipcheck.performance-budget.sustain-ms",
        "SHIPCHECK_PERFORMANCE_BUDGET_SUSTAIN_MS, 600001, shipcheck.performance-budget.sustain-ms",
        "SHIPCHECK_PERFORMANCE_BUDGET_SPIKE_MS, 0, shipcheck.performance-budget.spike-ms",
        "SHIPCHECK_PERFORMANCE_BUDGET_SPIKE_MS, 60001, shipcheck.performance-budget.spike-ms",
        "SHIPCHECK_PERFORMANCE_BUDGET_MAX_SPIKES, -1, shipcheck.performance-budget.max-spikes",
        "SHIPCHECK_PERFORMANCE_BUDGET_MAX_SPIKES, 1000001, shipcheck.performance-budget.max-spikes",
    })
    void givenAValueNoRunCouldUse_whenTheApplicationStarts_thenItExitsBeforeServingAndTheErrorNamesTheProperty(
            String variable, String value, String property) throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("dev");
        env.put(variable, value);
        int port = Integer.parseInt(env.get(BackendProcess.PORT));
        try (BackendProcess process = BackendProcess.start(env)) {
            Integer exit = process.waitForExit(EXIT);

            assertNotNull(exit, "the application kept running with a value that no run could use\n" + process.stdout());
            assertEquals(1, exit, process.stdout());
            assertTrue(process.stdout().contains("Failed to start quarkus"), process.stdout());
            assertTrue(process.stdout().contains(property), process.stdout());
            assertThrows(IOException.class, () -> {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1000);
                }
            }, "something listens on the port of an application that failed to start");
        }
    }
}
