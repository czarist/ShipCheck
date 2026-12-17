package io.shipcheck.backend.modules.audio_cues;

import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.InputFiles;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.SkippedEntry;
import io.shipcheck.backend.support.ModuleTestKit;
import io.shipcheck.backend.support.ModuleTestKit.Outcome;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs Audio Cues on a hostile log in a JVM whose heap is capped by the test that starts it ({@link AudioCuesMemoryTest}),
 * so that a reader that holds more than docs/audio-cues.md 2.8 allows ends in an {@link OutOfMemoryError}. The file is
 * built when the module reads it and is not kept by the input. It prints one line:
 * {@code RESULT codes=... problems=... state=... audio=...}.
 *
 * <p>Arguments: {@code valid}, {@code non-latin}, {@code too-large}, {@code too-many-events}, {@code deep},
 * {@code long-name}, {@code wide}.
 */
public final class AudioCuesMemoryProbe {

    static final int EIGHT_MIB = 8 * 1024 * 1024;
    private static final String HEAD = "{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":1,";
    private static final String CATALOGUE =
            "\"cues\":[{\"id\":\"a\",\"role\":\"gameplay\",\"alternatives\":[\"v\"],\"directional\":true}],\"visuals\":[\"v\"],";

    private AudioCuesMemoryProbe() {}

    private static final class Recipe implements InputFiles {
        private final long size;
        private final Supplier<byte[]> build;

        Recipe(long size, Supplier<byte[]> build) {
            this.size = size;
            this.build = build;
        }

        @Override
        public List<FileEntry> entries() {
            return List.of(new FileEntry("a.audio-cues.json", size));
        }

        @Override
        public List<SkippedEntry> skippedEntries() {
            return List.of();
        }

        @Override
        public boolean skippedEntriesComplete() {
            return true;
        }

        @Override
        public Optional<FileEntry> find(String wanted) {
            return wanted.equals("a.audio-cues.json") ? Optional.of(entries().get(0)) : Optional.empty();
        }

        @Override
        public InputStream open(FileEntry entry) throws IOException {
            return new ByteArrayInputStream(build.get());
        }

        @Override
        public byte[] readUpTo(FileEntry entry, int maxBytes) throws IOException {
            byte[] bytes = build.get();
            return bytes.length <= maxBytes ? bytes : Arrays.copyOf(bytes, maxBytes);
        }
    }

    private static final class Out {
        final byte[] bytes;
        int position;

        Out(int size) {
            bytes = new byte[size];
        }

        Out put(String text) {
            for (int i = 0; i < text.length(); i++) {
                bytes[position++] = (byte) text.charAt(i);
            }
            return this;
        }

        byte[] paddedWithSpaces() {
            Arrays.fill(bytes, position, bytes.length, (byte) ' ');
            return bytes;
        }
    }

    private static Out events(Out out, int audio, int visual) {
        out.put("\"audioEvents\":[");
        for (int i = 0; i < audio; i++) {
            out.put(i == 0 ? "" : ",").put("[").put(Integer.toString(100_000_000 + i * 16)).put(",0,").put(Integer.toString(1 + i % 8)).put("]");
        }
        out.put("],\"visualEvents\":[");
        for (int i = 0; i < visual; i++) {
            out.put(i == 0 ? "" : ",").put("[").put(Integer.toString(100_000_000 + i * 11)).put(",0,").put(Integer.toString(i % 9)).put("]");
        }
        return out.put("]");
    }

    /** The most events allowed (100000 audio, 150000 visual), padded with white space to exactly 8 MiB. */
    private static byte[] valid(Out out) {
        return events(out.put(CATALOGUE), CAP_AUDIO, CAP_VISUAL).put("}").paddedWithSpaces();
    }

    private static final int CAP_AUDIO = LogReader.MAX_AUDIO_EVENTS;
    private static final int CAP_VISUAL = LogReader.MAX_VISUAL_EVENTS;

    private static byte[] valid() {
        return valid(new Out(EIGHT_MIB).put(HEAD));
    }

    private static byte[] nonLatin() {
        Out out = new Out(EIGHT_MIB).put("{\"format\":\"shipcheck.audio-cues\",\"formatVersion\":1,\"log\":{\"name\":\"");
        out.bytes[out.position++] = (byte) 0xCE;
        out.bytes[out.position++] = (byte) 0xA9;
        return valid(out.put("\"},"));
    }

    private static byte[] tooManyEvents() {
        return events(new Out(5_000_000).put(HEAD).put(CATALOGUE), CAP_AUDIO + 1, 0).put("}").paddedWithSpaces();
    }

    private static byte[] deep() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(CATALOGUE).put("\"audioEvents\":[],\"visualEvents\":[],\"x-deep\":[");
        while (out.position < EIGHT_MIB - 100) {
            out.put("[[[1]]],");
        }
        out.put("[[[[[[[1]]]]]]]]}");
        return out.paddedWithSpaces();
    }

    private static byte[] longName() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(CATALOGUE).put("\"audioEvents\":[],\"visualEvents\":[],\"x-s\":[");
        while (out.position < EIGHT_MIB - 3000) {
            out.put("1,");
        }
        out.put("1],\"" + "n".repeat(1025) + "\":1}");
        return out.paddedWithSpaces();
    }

    private static byte[] wide() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(CATALOGUE).put("\"audioEvents\":[],\"visualEvents\":[],\"x-wide\":{");
        int i = 0;
        while (out.position < EIGHT_MIB - 100) {
            out.put(i == 0 ? "" : ",").put("\"").put(Integer.toString(46_656 + i++, 36)).put("\":0");
        }
        out.put("}}");
        return out.paddedWithSpaces();
    }

    public static void main(String[] args) throws Exception {
        InputFiles files =
                switch (args[0]) {
                    case "valid" -> new Recipe(EIGHT_MIB, AudioCuesMemoryProbe::valid);
                    case "non-latin" -> new Recipe(EIGHT_MIB, AudioCuesMemoryProbe::nonLatin);
                    case "too-large" -> new Recipe(EIGHT_MIB, () -> new byte[EIGHT_MIB + 1]);
                    case "too-many-events" -> new Recipe(5_000_000, AudioCuesMemoryProbe::tooManyEvents);
                    case "deep" -> new Recipe(EIGHT_MIB, AudioCuesMemoryProbe::deep);
                    case "long-name" -> new Recipe(EIGHT_MIB, AudioCuesMemoryProbe::longName);
                    case "wide" -> new Recipe(EIGHT_MIB, AudioCuesMemoryProbe::wide);
                    default -> throw new IllegalArgumentException(args[0]);
                };
        Outcome outcome = ModuleTestKit.run(
                new AudioCuesModule(),
                files,
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.FOLDER);
        JsonNode entry = JsonMapper.builder().build().readTree(outcome.documentJson()).get("logs").get(0);
        String problems = outcome.findings().stream()
                .filter(finding -> finding.code().equals(AudioCuesModule.LOG_INVALID))
                .map(finding -> finding.params().get("logProblem") + "@" + finding.params().get("logPointer"))
                .toList()
                .toString();
        System.out.println("RESULT codes=" + outcome.codes() + " problems=" + problems + " state=" + entry.get("state").asString()
                + " audio=" + entry.get("audioEvents").asLong());
    }
}
