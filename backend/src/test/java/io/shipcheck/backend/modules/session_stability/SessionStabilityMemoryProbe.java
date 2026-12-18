package io.shipcheck.backend.modules.session_stability;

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
 * Runs Session Stability on a hostile file in a JVM whose heap is capped by the test that starts it
 * ({@link SessionStabilityMemoryTest}), so that a reader that holds more than docs/session-stability.md 2.8 allows ends in
 * an {@link OutOfMemoryError}. The file is built when the module reads it and is not kept by the input. It prints one line:
 * {@code RESULT codes=... problems=... state=... samples=...}.
 *
 * <p>Arguments: {@code valid}, {@code judged}, {@code non-latin}, {@code too-large}, {@code too-many-samples}, {@code deep},
 * {@code long-name}, {@code wide}.
 */
public final class SessionStabilityMemoryProbe {

    static final int EIGHT_MIB = 8 * 1024 * 1024;
    private static final String HEAD = "{\"format\":\"shipcheck.session-stability\",\"formatVersion\":1,";
    private static final String EMPTY_RESOURCE = "\"resources\":[{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[]}],";
    private static final String NAME = "a.session-stability.json";
    /** The widest legal row: a time of 13 digits near 2^40 and a value of 2^53 - 1 (33 bytes with its comma). */
    private static final long FIRST_TIME = 1_099_511_577_776L;

    private SessionStabilityMemoryProbe() {}

    private static final class Recipe implements InputFiles {
        private final long size;
        private final Supplier<byte[]> build;

        Recipe(long size, Supplier<byte[]> build) {
            this.size = size;
            this.build = build;
        }

        @Override
        public List<FileEntry> entries() {
            return List.of(new FileEntry(NAME, size));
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
            return wanted.equals(NAME) ? Optional.of(entries().get(0)) : Optional.empty();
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

        Out put(long number) {
            return put(Long.toString(number));
        }

        byte[] paddedWithSpaces() {
            Arrays.fill(bytes, position, bytes.length, (byte) ' ');
            return bytes;
        }
    }

    /** {@code resources} resources of {@code each} widest rows, the last one of {@code lastOne} when that is above 0. */
    private static Out samples(Out out, int resources, int each, int lastOne) {
        return samples(out, resources, each, lastOne, 1, false);
    }

    /** The same, {@code step} ms apart and, when {@code alternating}, with the value jumping between 0 and 2^53 - 1. */
    private static Out samples(Out out, int resources, int each, int lastOne, int step, boolean alternating) {
        out.put("\"resources\":[");
        for (int r = 0; r < resources; r++) {
            int count = r == resources - 1 && lastOne > 0 ? lastOne : each;
            out.put(r == 0 ? "" : ",").put("{\"id\":\"r").put(r).put("\",\"kind\":\"handles\",\"unit\":\"count\",\"samples\":[");
            for (int i = 0; i < count; i++) {
                out.put(i == 0 ? "" : ",").put("[").put((step > 1 ? 0 : FIRST_TIME) + (long) i * step).put(alternating && i % 2 == 0 ? ",0]" : ",9007199254740991]");
            }
            out.put("]}");
        }
        return out.put("]");
    }

    /** The most samples allowed (four resources of 50000 of the widest rows), padded with white space to exactly 8 MiB. */
    private static byte[] valid(Out out) {
        return samples(out, 4, SessionReader.MAX_RESOURCE_SAMPLES, 0).put("}").paddedWithSpaces();
    }

    private static byte[] valid() {
        return valid(new Out(EIGHT_MIB).put(HEAD));
    }

    /** Four resources of 50000 samples 40 ms apart (a window of 2000000 ms, so judged) that jump between 0 and 2^53 - 1. */
    private static byte[] judged() {
        return samples(new Out(EIGHT_MIB).put(HEAD), 4, SessionReader.MAX_RESOURCE_SAMPLES, 0, 40, true).put("}").paddedWithSpaces();
    }

    private static byte[] nonLatin() {
        Out out = new Out(EIGHT_MIB).put("{\"format\":\"shipcheck.session-stability\",\"formatVersion\":1,\"session\":{\"name\":\"");
        out.bytes[out.position++] = (byte) 0xCE;
        out.bytes[out.position++] = (byte) 0xA9;
        return valid(out.put("\"},"));
    }

    private static byte[] tooManySamples() {
        return samples(new Out(EIGHT_MIB).put(HEAD), 5, SessionReader.MAX_RESOURCE_SAMPLES, 1).put("}").paddedWithSpaces();
    }

    private static byte[] deep() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(EMPTY_RESOURCE).put("\"x-deep\":[");
        while (out.position < EIGHT_MIB - 100) {
            out.put("[[[1]]],");
        }
        out.put("[[[[[[[1]]]]]]]]}");
        return out.paddedWithSpaces();
    }

    private static byte[] longName() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(EMPTY_RESOURCE).put("\"x-s\":[");
        while (out.position < EIGHT_MIB - 3000) {
            out.put("1,");
        }
        out.put("1],\"" + "n".repeat(1025) + "\":1}");
        return out.paddedWithSpaces();
    }

    private static byte[] wide() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(EMPTY_RESOURCE).put("\"x-wide\":{");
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
                    case "valid" -> new Recipe(EIGHT_MIB, SessionStabilityMemoryProbe::valid);
                    case "judged" -> new Recipe(EIGHT_MIB, SessionStabilityMemoryProbe::judged);
                    case "non-latin" -> new Recipe(EIGHT_MIB, SessionStabilityMemoryProbe::nonLatin);
                    case "too-large" -> new Recipe(EIGHT_MIB, () -> new byte[EIGHT_MIB + 1]);
                    case "too-many-samples" -> new Recipe(EIGHT_MIB, SessionStabilityMemoryProbe::tooManySamples);
                    case "deep" -> new Recipe(EIGHT_MIB, SessionStabilityMemoryProbe::deep);
                    case "long-name" -> new Recipe(EIGHT_MIB, SessionStabilityMemoryProbe::longName);
                    case "wide" -> new Recipe(EIGHT_MIB, SessionStabilityMemoryProbe::wide);
                    default -> throw new IllegalArgumentException(args[0]);
                };
        Outcome outcome = ModuleTestKit.run(
                new SessionStabilityModule(),
                files,
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.FOLDER);
        JsonNode entry = JsonMapper.builder().build().readTree(outcome.documentJson()).get("logs").get(0);
        String problems = outcome.findings().stream()
                .filter(finding -> finding.code().equals(SessionStabilityModule.LOG_INVALID))
                .map(finding -> finding.params().get("sessionProblem") + "@" + finding.params().get("sessionPointer"))
                .toList()
                .toString();
        System.out.println("RESULT codes=" + outcome.codes() + " problems=" + problems + " state=" + entry.get("state").asString()
                + " samples=" + entry.get("samples").asLong());
    }
}
