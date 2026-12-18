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
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The property of docs/layout-stress.md 3.3 on the packaged jar: a level that is neither {@code AA} nor {@code AAA} stops
 * the start, before anything is served, and the error names the property. (The property is a system property or
 * {@code application.properties}; the environment is only the way this test reaches it in a child process.)
 */
@Tag("integration")
class LayoutStressPropertiesIT {

    private static final Duration EXIT = Duration.ofSeconds(60);

    @ParameterizedTest
    @ValueSource(strings = {"A", "aa", "AAAA", "banana"})
    void givenALevelNoRunCouldUse_whenTheApplicationStarts_thenItExitsBeforeServingAndTheErrorNamesTheProperty(String value)
            throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("dev");
        env.put("SHIPCHECK_LAYOUT_STRESS_LEVEL", value);
        int port = Integer.parseInt(env.get(BackendProcess.PORT));
        try (BackendProcess process = BackendProcess.start(env)) {
            Integer exit = process.waitForExit(EXIT);

            assertNotNull(exit, "the application kept running with a level that no run could use\n" + process.stdout());
            assertEquals(1, exit, process.stdout());
            assertTrue(process.stdout().contains("Failed to start quarkus"), process.stdout());
            assertTrue(process.stdout().contains("shipcheck.layout-stress.level"), process.stdout());
            assertThrows(IOException.class, () -> {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1000);
                }
            }, "something listens on the port of an application that failed to start");
        }
    }
}
