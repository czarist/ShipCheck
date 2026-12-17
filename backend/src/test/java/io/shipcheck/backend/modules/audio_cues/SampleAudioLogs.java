package io.shipcheck.backend.modules.audio_cues;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The generated sessions of docs/audio-cues.md 8.2, built in memory by the exact generator of the document: two profiles
 * of one script, {@code complete} (every essential cue has its alternative, on time and, where directional, on the right
 * side) and {@code broken} (the faults of 8.4: two more cues and one more visual). All numbers are integers; the file is
 * {@code {}, one member or row per line and one LF. The clock starts at 5000000 microseconds.
 */
public final class SampleAudioLogs {

    public static final String NAME = "session.audio-cues.json";

    private static final long T0 = 5_000_000L;

    private static final String[] CUES = {
        "{\"id\": \"enemy_footstep_near\", \"role\": \"gameplay\", \"alternatives\": [\"radar_ping\"], \"directional\": true}",
        "{\"id\": \"objective_complete\", \"role\": \"gameplay\", \"alternatives\": [\"objective_banner\", \"caption_objective\"]}",
        "{\"id\": \"door_open\", \"role\": \"gameplay\", \"alternatives\": [\"door_anim\"], \"windowMs\": 500}",
        "{\"id\": \"timer_expired\", \"role\": \"gameplay\", \"alternatives\": [\"timer_flash\"]}",
        "{\"id\": \"ambient_wind\", \"role\": \"flavor\", \"alternatives\": []}",
        "{\"id\": \"low_health_beep\", \"role\": \"gameplay\", \"alternatives\": []}",
        "{\"id\": \"boss_roar\", \"role\": \"gameplay\", \"alternatives\": [\"boss_banner\"]}"
    };

    private static final String[] VISUALS = {
        "radar_ping", "objective_banner", "caption_objective", "door_anim", "timer_flash", "boss_banner"
    };

    private static final long[][] COMPLETE_AUDIO = {
        {0, 4, 0}, {17500, 4, 0}, {32000, 4, 0}, {50000, 4, 0},
        {10000, 0, 3}, {20000, 0, 7}, {30000, 0, 1}, {40000, 0, 5},
        {15000, 1, 0}, {45000, 1, 0}, {25000, 2, 0}, {35000, 2, 0}, {55000, 3, 0}
    };
    private static final long[][] BROKEN_AUDIO = {
        {0, 4, 0}, {17500, 4, 0}, {32000, 4, 0}, {50000, 4, 0},
        {10000, 0, 3}, {20000, 0, 7}, {30000, 0, 1}, {40000, 0, 5}, {48000, 0, 6}, {52000, 0, 2},
        {15000, 1, 0}, {45000, 1, 0}, {58000, 1, 0}, {25000, 2, 0}, {35000, 2, 0}, {55000, 3, 0},
        {12000, 5, 0}, {22000, 5, 0}, {33000, 5, 0}, {43000, 5, 0}
    };
    private static final long[][] COMPLETE_VISUAL = {
        {10050, 0, 3}, {12000, 0, 2}, {20050, 0, 7}, {30050, 0, 1}, {40050, 0, 5},
        {15100, 1, 0}, {15120, 2, 0}, {45180, 2, 0}, {24700, 3, 0}, {35500, 3, 0}, {55000, 4, 0}
    };
    private static final long[][] BROKEN_VISUAL = {
        {10050, 0, 3}, {12000, 0, 2}, {20050, 0, 1}, {30050, 0, 0}, {40300, 0, 5}, {48100, 0, 5}, {51850, 0, 1},
        {15100, 1, 0}, {45300, 2, 0}, {24700, 3, 0}, {35500, 3, 0}
    };

    private SampleAudioLogs() {}

    public static byte[] complete() {
        return session(false);
    }

    public static byte[] broken() {
        return session(true);
    }

    private static byte[] session(boolean broken) {
        int cues = broken ? 7 : 5;
        int visuals = broken ? 6 : 5;
        StringBuilder out = new StringBuilder(2_000);
        out.append("{\n");
        out.append("\"format\": \"shipcheck.audio-cues\",\n");
        out.append("\"formatVersion\": 1,\n");
        out.append("\"log\": {\"name\": \"Dungeon run\"},\n");
        out.append("\"cues\": [\n");
        for (int i = 0; i < cues; i++) {
            out.append(CUES[i]).append(i < cues - 1 ? ",\n" : "\n");
        }
        out.append("],\n");
        out.append("\"visuals\": [");
        for (int i = 0; i < visuals; i++) {
            out.append(i == 0 ? "" : ", ").append('"').append(VISUALS[i]).append('"');
        }
        out.append("],\n");
        rows(out, "audioEvents", broken ? BROKEN_AUDIO : COMPLETE_AUDIO, true);
        rows(out, "visualEvents", broken ? BROKEN_VISUAL : COMPLETE_VISUAL, false);
        out.append("}\n");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void rows(StringBuilder out, String member, long[][] source, boolean more) {
        List<long[]> sorted = new ArrayList<>(List.of(source));
        sorted.sort(Comparator.<long[]>comparingLong(row -> row[0])
                .thenComparingLong(row -> row[1])
                .thenComparingLong(row -> row[2]));
        out.append('"').append(member).append("\": [\n");
        for (int i = 0; i < sorted.size(); i++) {
            long[] row = sorted.get(i);
            out.append('[').append(T0 + row[0] * 1000).append(',').append(row[1]).append(',').append(row[2]).append(']')
                    .append(i < sorted.size() - 1 ? ",\n" : "\n");
        }
        out.append(more ? "],\n" : "]\n");
    }
}
