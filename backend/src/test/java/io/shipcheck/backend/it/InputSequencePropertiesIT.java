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
 * The thresholds of docs/input-sequence.md 4.7 on the packaged jar: a value that no run could use stops the start, before
 * anything is served, and the error names the property. (The properties are system properties or
 * {@code application.properties}; the environment is only the way this test reaches them in a child process.)
 */
@Tag("integration")
class InputSequencePropertiesIT {

    private static final Duration EXIT = Duration.ofSeconds(60);

    @ParameterizedTest
    @CsvSource({
        "SHIPCHECK_INPUT_SEQUENCE_MAX_DEAD_ZONE_PERMILLE, 0, shipcheck.input-sequence.max-dead-zone-permille",
        "SHIPCHECK_INPUT_SEQUENCE_MAX_DEAD_ZONE_PERMILLE, 1001, shipcheck.input-sequence.max-dead-zone-permille",
        "SHIPCHECK_INPUT_SEQUENCE_SEVERE_DEAD_ZONE_PERMILLE, 149, shipcheck.input-sequence.severe-dead-zone-permille",
        "SHIPCHECK_INPUT_SEQUENCE_SEVERE_DEAD_ZONE_PERMILLE, 1001, shipcheck.input-sequence.severe-dead-zone-permille",
        "SHIPCHECK_INPUT_SEQUENCE_REST_NOISE_PERMILLE, 0, shipcheck.input-sequence.rest-noise-permille",
        "SHIPCHECK_INPUT_SEQUENCE_MAX_ASYMMETRY_PERMILLE, 1001, shipcheck.input-sequence.max-asymmetry-permille",
        "SHIPCHECK_INPUT_SEQUENCE_MAX_AXIS_GAP_PERMILLE, -1, shipcheck.input-sequence.max-axis-gap-permille",
        "SHIPCHECK_INPUT_SEQUENCE_MAX_DEAD_ZONE_GAP_PERMILLE, 0, shipcheck.input-sequence.max-dead-zone-gap-permille",
        "SHIPCHECK_INPUT_SEQUENCE_MAX_RESPONSE_MS, 501, shipcheck.input-sequence.max-response-ms",
        "SHIPCHECK_INPUT_SEQUENCE_MAX_RESPONSE_MS, 0, shipcheck.input-sequence.max-response-ms",
        "SHIPCHECK_INPUT_SEQUENCE_MAX_UNANSWERED_PERMILLE, 0, shipcheck.input-sequence.max-unanswered-permille",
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
