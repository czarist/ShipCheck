package io.shipcheck.backend.modules.performance_budget;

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
 * Runs Performance Budget on a hostile capture in a JVM whose heap is capped by the test that starts it
 * ({@link PerformanceBudgetMemoryTest}), so that a reader that holds more than docs/performance-budget.md 2.8 allows ends
 * in an {@link OutOfMemoryError}. The file is built when the module reads it and is not kept by the input. It prints one
 * line: {@code RESULT codes=... problems=... state=... frames=...}.
 *
 * <p>Arguments: {@code valid}, {@code non-latin}, {@code too-large}, {@code too-many-frames}, {@code deep},
 * {@code long-name}, {@code wide}.
 */
public final class PerformanceBudgetMemoryProbe {

    static final int EIGHT_MIB = 8 * 1024 * 1024;
    private static final String HEAD = "{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1,"
            + "\"scenes\":[\"a\"],\"metrics\":[\"drawCalls\",\"memoryBytes\"],";

    private PerformanceBudgetMemoryProbe() {}

    private static final class Recipe implements InputFiles {
        private final long size;
        private final Supplier<byte[]> build;

        Recipe(long size, Supplier<byte[]> build) {
            this.size = size;
            this.build = build;
        }

        @Override
        public List<FileEntry> entries() {
            return List.of(new FileEntry("a.perf-capture.json", size));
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
            return wanted.equals("a.perf-capture.json") ? Optional.of(entries().get(0)) : Optional.empty();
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

    /** 250000 rows of a real capture with both metrics, padded with white space to exactly 8 MiB. */
    private static byte[] valid(Out out) {
        out.put("\"frames\":[");
        for (int i = 0; i < CaptureReader.MAX_FRAMES; i++) {
            out.put(i == 0 ? "" : ",").put("[").put(Integer.toString(100_000_000 + i * 16)).put(",16667,2150,73400320]");
        }
        out.put("]}");
        return out.paddedWithSpaces();
    }

    private static byte[] valid() {
        return valid(new Out(EIGHT_MIB).put(HEAD));
    }

    private static byte[] nonLatin() {
        Out out = new Out(EIGHT_MIB).put("{\"format\":\"shipcheck.perf-capture\",\"formatVersion\":1,\"capture\":{\"name\":\"");
        out.bytes[out.position++] = (byte) 0xCE;
        out.bytes[out.position++] = (byte) 0xA9;
        return valid(out.put("\"},\"scenes\":[\"a\"],\"metrics\":[\"drawCalls\",\"memoryBytes\"],"));
    }

    private static byte[] tooManyFrames() {
        Out out = new Out(5_000_000).put(HEAD).put("\"frames\":[");
        for (int i = 0; i < CaptureReader.MAX_FRAMES + 1; i++) {
            out.put(i == 0 ? "" : ",").put("[").put(Integer.toString(i)).put(",1,1,1]");
        }
        out.put("]}");
        return out.paddedWithSpaces();
    }

    private static byte[] deep() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put("\"frames\":[],\"x-deep\":[");
        while (out.position < EIGHT_MIB - 100) {
            out.put("[[[[1]]]],");
        }
        out.put("[[[[[[[1]]]]]]]]}");
        return out.paddedWithSpaces();
    }

    private static byte[] longName() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put("\"frames\":[],\"x-s\":\"");
        while (out.position < EIGHT_MIB - 3000) {
            out.put("v");
        }
        out.put("\",\"" + "n".repeat(1025) + "\":1}");
        return out.paddedWithSpaces();
    }

    private static byte[] wide() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put("\"frames\":[],\"x-wide\":{");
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
                    case "valid" -> new Recipe(EIGHT_MIB, PerformanceBudgetMemoryProbe::valid);
                    case "non-latin" -> new Recipe(EIGHT_MIB, PerformanceBudgetMemoryProbe::nonLatin);
                    case "too-large" -> new Recipe(EIGHT_MIB, () -> new byte[EIGHT_MIB + 1]);
                    case "too-many-frames" -> new Recipe(5_000_000, PerformanceBudgetMemoryProbe::tooManyFrames);
                    case "deep" -> new Recipe(EIGHT_MIB, PerformanceBudgetMemoryProbe::deep);
                    case "long-name" -> new Recipe(EIGHT_MIB, PerformanceBudgetMemoryProbe::longName);
                    case "wide" -> new Recipe(EIGHT_MIB, PerformanceBudgetMemoryProbe::wide);
                    default -> throw new IllegalArgumentException(args[0]);
                };
        Outcome outcome = ModuleTestKit.run(
                new PerformanceBudgetModule(),
                files,
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.FOLDER);
        JsonNode entry = JsonMapper.builder().build().readTree(outcome.documentJson()).get("captures").get(0);
        String problems = outcome.findings().stream()
                .filter(finding -> finding.code().equals(PerformanceBudgetModule.CAPTURE_INVALID))
                .map(finding -> finding.params().get("captureProblem") + "@" + finding.params().get("capturePointer"))
                .toList()
                .toString();
        System.out.println("RESULT codes=" + outcome.codes() + " problems=" + problems + " state=" + entry.get("state").asString()
                + " frames=" + entry.get("frames").asLong());
    }
}
