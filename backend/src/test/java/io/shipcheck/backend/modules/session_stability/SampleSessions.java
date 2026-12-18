package io.shipcheck.backend.modules.session_stability;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntToLongFunction;
import java.util.stream.IntStream;

/**
 * The generated sessions of docs/session-stability.md 8.2, built in memory by the exact generator of the document: two
 * profiles of one script sampled every 10 seconds ({@code i = 0 ... 360}, a 60-minute session) with the producer's clock at
 * 7200000 ms, {@code complete} (three resources that settle after the warm-up) and {@code broken} (five resources: a leak, a
 * step, a plateau with a hole, a flat count and a short series). All numbers are integers; the file is {@code {}, the four
 * lines of 8.2, one resource head and one row per line and one LF.
 */
public final class SampleSessions {

    public static final String NAME = "soak.session-stability.json";

    static final long T0 = 7_200_000;
    static final long MIB = 1_048_576;
    private static final int SAMPLES = 361;

    private record Resource(String id, String kind, String unit, int[] indexes, IntToLongFunction value) {}

    private SampleSessions() {}

    /** w(i) = ((5 * i) mod 7 - 3) * MiB: the small repeating swing that a garbage collector would cause. */
    private static long wobble(int i) {
        return ((5 * i) % 7 - 3) * MIB;
    }

    public static byte[] complete() {
        return session(List.of(
                new Resource("process_memory", "memory", "bytes", range(SAMPLES), i -> (600 + 8 * Math.min(i, 30)) * MIB + wobble(i)),
                new Resource("open_handles", "handles", "count", range(SAMPLES), i -> 400 + (i % 3)),
                new Resource("worker_threads", "threads", "count", range(SAMPLES), i -> 32)));
    }

    public static byte[] broken() {
        int[] withHole = IntStream.range(0, SAMPLES).filter(i -> i < 250 || i > 268).toArray();
        return session(List.of(
                new Resource("process_memory", "memory", "bytes", range(SAMPLES), i -> 800 * MIB + wobble(i) + 2_621_440L * Math.max(0, i - 60)),
                new Resource("gpu_memory", "gpu_memory", "bytes", range(SAMPLES), i -> 1024 * MIB + (i >= 180 ? 512 * MIB : 0)),
                new Resource("open_handles", "handles", "count", withHole, i -> 200 + 8 * Math.min(i, 220)),
                new Resource("worker_threads", "threads", "count", range(SAMPLES), i -> 32),
                new Resource("scene_objects", "objects", "count", range(73), i -> 4000 + i)));
    }

    private static int[] range(int count) {
        return IntStream.range(0, count).toArray();
    }

    private static byte[] session(List<Resource> resources) {
        List<String> lines = new ArrayList<>();
        lines.add("{");
        lines.add("\"format\": \"shipcheck.session-stability\",");
        lines.add("\"formatVersion\": 1,");
        lines.add("\"session\": {\"name\": \"Soak test, 60 minutes\"},");
        lines.add("\"resources\": [");
        for (int n = 0; n < resources.size(); n++) {
            Resource resource = resources.get(n);
            lines.add("{\"id\": \"" + resource.id() + "\", \"kind\": \"" + resource.kind() + "\", \"unit\": \"" + resource.unit()
                    + "\", \"samples\": [");
            int[] indexes = resource.indexes();
            for (int k = 0; k < indexes.length; k++) {
                int i = indexes[k];
                lines.add("[" + (T0 + 10_000L * i) + "," + resource.value().applyAsLong(i) + "]" + (k < indexes.length - 1 ? "," : ""));
            }
            lines.add("]}" + (n < resources.size() - 1 ? "," : ""));
        }
        lines.add("]");
        lines.add("}");
        return (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8);
    }
}
