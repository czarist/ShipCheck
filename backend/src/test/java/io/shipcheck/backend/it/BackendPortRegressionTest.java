package io.shipcheck.backend.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * B32: a port of the kernel's ephemeral range can be taken by any outgoing connection or port 0 bind between the
 * moment a test picks it and the moment the backend process binds it.
 */
class BackendPortRegressionTest {

    @Test
    @Tag("regression")
    void regression_thePortPickedForTheBackendIsNotOneTheKernelHandsToOtherSockets() throws IOException {
        // readAllLines, not readString: a sysctl file has size 0 and only answers a read from its start.
        String[] range = Files.readAllLines(Path.of("/proc/sys/net/ipv4/ip_local_port_range")).get(0).strip().split("\\s+");
        int low = Integer.parseInt(range[0]);
        int high = Integer.parseInt(range[1]);
        Set<Integer> picked = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            int port = BackendProcess.freePort();
            assertTrue(port < low || port > high, port + " is in the ephemeral range " + low + "-" + high);
            assertTrue(picked.add(port), port + " was handed out twice");
        }
    }

    @Test
    @Tag("regression")
    void regression_thePortsComeFromBothSidesOfTheRangeOnceEachAndSkipWhatIsTaken() {
        TestPorts ports = new TestPorts(10_003, 65_533, 0, port -> port != 10_001);
        assertEquals(10_000, ports.next());
        assertEquals(10_002, ports.next());
        assertEquals(65_534, ports.next());
        assertEquals(65_535, ports.next());
        IllegalStateException none = assertThrows(IllegalStateException.class, ports::next);
        assertTrue(none.getMessage().contains("10003-65533"), none.getMessage());
    }

    @Test
    @Tag("regression")
    void regression_aRangeThatLeavesNoPortIsAClearError() {
        TestPorts ports = new TestPorts(1024, 65_535, 7, port -> true);
        assertThrows(IllegalStateException.class, ports::next);
    }

    @Test
    @Tag("regression")
    void regression_aPortThatIsHeldIsRefusedByTheRealProbe() throws IOException {
        try (ServerSocket held = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            assertFalse(TestPorts.canBindLoopback(held.getLocalPort()));
        }
    }
}
