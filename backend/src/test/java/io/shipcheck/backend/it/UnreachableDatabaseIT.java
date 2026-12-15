package io.shipcheck.backend.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.support.TestDatabases;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What really happens when the database cannot be reached at start, on the packaged jar and with the shipped
 * configuration ({@code quarkus.flyway.migrate-at-start=true}): the migrations are the first thing that needs the
 * database, so the start fails before anything is served. The "health answers 503 and the application keeps
 * running" case exists only when the migrations are off ({@code HealthWithoutDatabaseTest}) or when the database
 * is lost after they ran; it is not what an unreachable database does at a start as shipped.
 */
@Tag("integration")
class UnreachableDatabaseIT {

    private static final Duration EXIT = Duration.ofSeconds(60);

    @Test
    void givenAnUnreachableDatabaseAndTheMigrationsAtStartWhenTheApplicationStartsThenItExitsBeforeServing()
            throws Exception {
        Map<String, String> env = BackendProcess.validEnvironment("dev");
        env.put("QUARKUS_DATASOURCE_JDBC_URL", TestDatabases.UNREACHABLE_URL);
        int port = Integer.parseInt(env.get(BackendProcess.PORT));
        String password = env.get(BackendProcess.PASSWORD);
        try (BackendProcess process = BackendProcess.start(env)) {
            Integer exit = process.waitForExit(EXIT);

            assertNotNull(exit, "the application kept running without a database\n" + process.stdout());
            assertEquals(1, exit, process.stdout());
            assertTrue(process.stdout().contains("Failed to start quarkus"), process.stdout());
            assertTrue(process.stdout().contains("FlywaySqlUnableToConnectToDbException"), process.stdout());
            assertFalse(process.stdout().contains(password) || process.stderr().contains(password),
                    "the database password reached the output");
            assertThrows(IOException.class, () -> {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1000);
                }
            }, "something listens on the port of an application that failed to start");
        }
    }
}
