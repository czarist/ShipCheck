package io.shipcheck.backend.it;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntPredicate;

/**
 * Ports for a process that binds them later. A port cannot be reserved for another process, so they come from outside
 * the kernel's ephemeral range: no outgoing connection and no port 0 bind is given one of them in between. Each port is
 * considered once, so none is handed out twice in one JVM. A port something already holds is skipped.
 */
final class TestPorts {

    /** Below this are the ports of well-known services (and of the dev backend, 8080). */
    private static final int FIRST = 10_000;

    private static final int LAST = 65_535;

    private final int low;
    private final int high;
    private final IntPredicate canBind;
    private final int size;
    private final int start;
    private int used;

    /**
     * @param low the first ephemeral port
     * @param high the last ephemeral port
     * @param start which candidate comes first, so two JVMs seldom try the same ones
     */
    TestPorts(int low, int high, int start, IntPredicate canBind) {
        this.low = low;
        this.high = high;
        this.canBind = canBind;
        this.size = below() + Math.max(0, LAST - Math.max(high, FIRST - 1));
        this.start = size == 0 ? 0 : Math.floorMod(start, size);
    }

    /** The ports of this machine: the range is the kernel's (Linux, the test container). */
    static TestPorts ofThisMachine() {
        try {
            // readAllLines, not readString: a sysctl file has size 0 and only answers a read from its start.
            String[] range = Files.readAllLines(Path.of("/proc/sys/net/ipv4/ip_local_port_range"))
                    .get(0).strip().split("\\s+");
            return new TestPorts(Integer.parseInt(range[0]), Integer.parseInt(range[1]),
                    ThreadLocalRandom.current().nextInt(LAST), TestPorts::canBindLoopback);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    synchronized int next() {
        while (used < size) {
            int index = (start + used++) % size;
            int port = index < below() ? FIRST + index : Math.max(high + 1, FIRST) + index - below();
            if (canBind.test(port)) {
                return port;
            }
        }
        throw new IllegalStateException("no free port left in " + FIRST + "-" + LAST + " outside the ephemeral range "
                + low + "-" + high);
    }

    /** How many candidates lie under the ephemeral range. */
    private int below() {
        return Math.max(0, Math.min(low, LAST + 1) - FIRST);
    }

    static boolean canBindLoopback(int port) {
        try (ServerSocket socket = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
