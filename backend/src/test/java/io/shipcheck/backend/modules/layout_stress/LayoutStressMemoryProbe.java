package io.shipcheck.backend.modules.layout_stress;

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
 * Runs Layout Stress on a hostile export in a JVM whose heap is capped by the test that starts it
 * ({@link LayoutStressMemoryTest}), so that a reader that holds more than docs/layout-stress.md 2.7 allows ends in an
 * {@link OutOfMemoryError}. The file is built when the module reads it and is not kept by the input. It prints one line:
 * {@code RESULT codes=... problems=... state=... elements=...}.
 *
 * <p>Arguments: {@code valid}, {@code non-latin}, {@code too-large}, {@code too-many-elements}, {@code deep},
 * {@code long-name}, {@code wide}.
 */
public final class LayoutStressMemoryProbe {

    static final int EIGHT_MIB = 8 * 1024 * 1024;
    private static final String HEAD = "{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":1,";
    private static final String EMPTY_LAYOUT = "\"layouts\":[{\"screen\":\"s\",\"viewport\":{\"width\":1280,\"height\":720},\"elements\":[]}],";
    private static final String NAME = "a.layout-stress.json";

    private LayoutStressMemoryProbe() {}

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

        byte[] paddedWithSpaces() {
            Arrays.fill(bytes, position, bytes.length, (byte) ' ');
            return bytes;
        }
    }

    /** {@code layouts} layouts of {@code each} compact text elements, then the end of the layouts array. */
    private static Out elements(Out out, int layouts, int each, int lastOne) {
        out.put("\"layouts\":[");
        int number = 0;
        for (int l = 0; l < layouts; l++) {
            int count = l == layouts - 1 && lastOne > 0 ? lastOne : each;
            out.put(l == 0 ? "" : ",")
                    .put("{\"screen\":\"s")
                    .put(Integer.toString(l))
                    .put("\",\"viewport\":{\"width\":1280,\"height\":720},\"elements\":[");
            for (int i = 0; i < count; i++) {
                out.put(i == 0 ? "" : ",")
                        .put("{\"id\":\"e")
                        .put(Integer.toString(number++))
                        .put("\",\"kind\":\"text\",\"interactive\":false,\"x\":10,\"y\":10,\"w\":80,\"h\":20}");
            }
            out.put("]}");
        }
        return out.put("]");
    }

    /** The most elements allowed (10 layouts of 1000), padded with white space to exactly 8 MiB. */
    private static byte[] valid(Out out) {
        return elements(out, 10, ExportReader.MAX_ELEMENTS_PER_LAYOUT, 0).put("}").paddedWithSpaces();
    }

    private static byte[] valid() {
        return valid(new Out(EIGHT_MIB).put(HEAD));
    }

    private static byte[] nonLatin() {
        Out out = new Out(EIGHT_MIB).put("{\"format\":\"shipcheck.layout-stress\",\"formatVersion\":1,\"export\":{\"name\":\"");
        out.bytes[out.position++] = (byte) 0xCE;
        out.bytes[out.position++] = (byte) 0xA9;
        return valid(out.put("\"},"));
    }

    private static byte[] tooManyElements() {
        return elements(new Out(2_000_000).put(HEAD), 11, ExportReader.MAX_ELEMENTS_PER_LAYOUT, 1).put("}").paddedWithSpaces();
    }

    private static byte[] deep() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(EMPTY_LAYOUT).put("\"x-deep\":[");
        while (out.position < EIGHT_MIB - 100) {
            out.put("[[[1]]],");
        }
        out.put("[[[[[[[1]]]]]]]]}");
        return out.paddedWithSpaces();
    }

    private static byte[] longName() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(EMPTY_LAYOUT).put("\"x-s\":[");
        while (out.position < EIGHT_MIB - 3000) {
            out.put("1,");
        }
        out.put("1],\"" + "n".repeat(1025) + "\":1}");
        return out.paddedWithSpaces();
    }

    private static byte[] wide() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(EMPTY_LAYOUT).put("\"x-wide\":{");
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
                    case "valid" -> new Recipe(EIGHT_MIB, LayoutStressMemoryProbe::valid);
                    case "non-latin" -> new Recipe(EIGHT_MIB, LayoutStressMemoryProbe::nonLatin);
                    case "too-large" -> new Recipe(EIGHT_MIB, () -> new byte[EIGHT_MIB + 1]);
                    case "too-many-elements" -> new Recipe(2_000_000, LayoutStressMemoryProbe::tooManyElements);
                    case "deep" -> new Recipe(EIGHT_MIB, LayoutStressMemoryProbe::deep);
                    case "long-name" -> new Recipe(EIGHT_MIB, LayoutStressMemoryProbe::longName);
                    case "wide" -> new Recipe(EIGHT_MIB, LayoutStressMemoryProbe::wide);
                    default -> throw new IllegalArgumentException(args[0]);
                };
        Outcome outcome = ModuleTestKit.run(
                new LayoutStressModule(),
                files,
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.FOLDER);
        JsonNode entry = JsonMapper.builder().build().readTree(outcome.documentJson()).get("exports").get(0);
        String problems = outcome.findings().stream()
                .filter(finding -> finding.code().equals(LayoutStressModule.EXPORT_INVALID))
                .map(finding -> finding.params().get("layoutProblem") + "@" + finding.params().get("layoutPointer"))
                .toList()
                .toString();
        System.out.println("RESULT codes=" + outcome.codes() + " problems=" + problems + " state=" + entry.get("state").asString()
                + " elements=" + entry.get("elementsTotal").asLong());
    }
}
