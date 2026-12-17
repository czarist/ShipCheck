package io.shipcheck.backend.modules.performance_budget;

import java.nio.charset.StandardCharsets;

/**
 * The generated sessions of docs/performance-budget.md 8.2, built in memory by the exact generator of the document: two
 * profiles of one script, {@code complete} (every frame 20000 microseconds) and {@code broken} (two freezes, a stretch at
 * 25 FPS, draw calls that rise before it, memory that grows in the forest and a lost second of the clock). All numbers are
 * integers; the file is {@code {}, one line per member, one frame row per line and one LF.
 */
public final class SampleCaptures {

    public static final String NAME = "playtest.perf-capture.json";

    private static final String[] SCENES = {"menu", "forest", "boss_arena"};
    private static final int[] FRAMES = {250, 2000, 1000};
    private static final long MIB = 1_048_576L;

    private SampleCaptures() {}

    public static byte[] complete() {
        return session(false);
    }

    public static byte[] broken() {
        return session(true);
    }

    private static byte[] session(boolean broken) {
        StringBuilder out = new StringBuilder(160_000);
        out.append("{\n");
        out.append("\"format\": \"shipcheck.perf-capture\",\n");
        out.append("\"formatVersion\": 1,\n");
        out.append("\"capture\": {\"name\": \"Racer playtest\"},\n");
        out.append("\"scenes\": [\"menu\", \"forest\", \"boss_arena\"],\n");
        out.append("\"metrics\": [\"drawCalls\", \"memoryBytes\"],\n");
        out.append("\"budget\": {\"default\": {\"minFps\": 30, \"sustainMs\": 1000, \"spikeMs\": 100, \"maxSpikes\": 0,"
                + " \"maxDrawCalls\": 2500, \"maxMemoryMiB\": 2048}, \"scenes\": [{\"id\": \"boss_arena\", \"minFps\": 45,"
                + " \"sustainMs\": 2000, \"maxDrawCalls\": 3000}, {\"id\": \"forest\", \"maxMemoryGrowthMiBPerMin\": 60}]},\n");

        long[] times = new long[3250];
        int[] frameTimes = new int[3250];
        int[] draws = new int[3250];
        long[] memory = new long[3250];
        int g = 0;
        long clock = 1_000_000;
        for (int scene = 0; scene < 3; scene++) {
            for (int f = 0; f < FRAMES[scene]; f++, g++) {
                int ft = 20_000;
                if (broken && scene == 1 && (f == 50 || f == 1950)) {
                    ft = 150_000;
                }
                if (broken && scene == 2 && f >= 400 && f <= 549) {
                    ft = 40_000;
                }
                int dc = scene == 0 ? 200 : scene == 1 ? 1200 : 1800;
                if (broken && scene == 2 && f >= 380 && f <= 579) {
                    dc = 3400;
                }
                long mib = scene == 0 ? 300 : scene == 1 ? (broken ? 600 + f / 20 : 600) : 900;
                if (broken && scene == 2 && f == 801) {
                    clock += 1_000_000;
                }
                times[g] = clock;
                frameTimes[g] = ft;
                draws[g] = dc;
                memory[g] = mib * MIB;
                clock += ft;
            }
        }
        out.append("\"markers\": [[1000000, 0], [").append(times[250]).append(", 1], [").append(times[2250]).append(", 2]],\n");
        out.append("\"frames\": [\n");
        for (int i = 0; i < 3250; i++) {
            out.append('[').append(times[i]).append(',').append(frameTimes[i]).append(',').append(draws[i]).append(',')
                    .append(memory[i]).append(']').append(i < 3249 ? ",\n" : "\n");
        }
        out.append("]\n}\n");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }
}
