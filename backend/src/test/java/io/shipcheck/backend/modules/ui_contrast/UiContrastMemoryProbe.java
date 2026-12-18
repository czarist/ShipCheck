package io.shipcheck.backend.modules.ui_contrast;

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
 * Runs UI Contrast on a hostile export in a JVM whose heap is capped by the test that starts it
 * ({@link UiContrastMemoryTest}), so that a reader that holds more than docs/ui-contrast.md 2.8 allows ends in an
 * {@link OutOfMemoryError}. The file is built when the module reads it and is not kept by the input. It prints one line:
 * {@code RESULT codes=... problems=... state=... elements=...}.
 *
 * <p>Arguments: {@code valid}, {@code non-latin}, {@code too-large}, {@code too-many-elements}, {@code deep},
 * {@code long-name}, {@code wide}.
 */
public final class UiContrastMemoryProbe {

    static final int EIGHT_MIB = 8 * 1024 * 1024;
    private static final String HEAD = "{\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":1,";
    private static final String EMPTY_SCREEN = "\"screens\":[{\"id\":\"a\",\"elements\":[]}],";

    private UiContrastMemoryProbe() {}

    private static final class Recipe implements InputFiles {
        private final long size;
        private final Supplier<byte[]> build;

        Recipe(long size, Supplier<byte[]> build) {
            this.size = size;
            this.build = build;
        }

        @Override
        public List<FileEntry> entries() {
            return List.of(new FileEntry("a.ui-contrast.json", size));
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
            return wanted.equals("a.ui-contrast.json") ? Optional.of(entries().get(0)) : Optional.empty();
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

    /** One screen with {@code count} text elements, then the end of the document. */
    private static Out elements(Out out, int count) {
        out.put("\"screens\":[{\"id\":\"a\",\"elements\":[");
        for (int i = 0; i < count; i++) {
            out.put(i == 0 ? "" : ",")
                    .put("{\"id\":\"e")
                    .put(Integer.toString(i))
                    .put("\",\"kind\":\"text\",\"fg\":\"#777777\",\"bg\":\"#ffffff\",\"sizePx\":16}");
        }
        return out.put("]}]");
    }

    /** The most elements allowed (5000), padded with white space to exactly 8 MiB. */
    private static byte[] valid(Out out) {
        return elements(out, ExportReader.MAX_ELEMENTS).put("}").paddedWithSpaces();
    }

    private static byte[] valid() {
        return valid(new Out(EIGHT_MIB).put(HEAD));
    }

    private static byte[] nonLatin() {
        Out out = new Out(EIGHT_MIB).put("{\"format\":\"shipcheck.ui-contrast\",\"formatVersion\":1,\"export\":{\"name\":\"");
        out.bytes[out.position++] = (byte) 0xCE;
        out.bytes[out.position++] = (byte) 0xA9;
        return valid(out.put("\"},"));
    }

    private static byte[] tooManyElements() {
        return elements(new Out(1_000_000).put(HEAD), ExportReader.MAX_ELEMENTS + 1).put("}").paddedWithSpaces();
    }

    private static byte[] deep() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(EMPTY_SCREEN).put("\"x-deep\":[");
        while (out.position < EIGHT_MIB - 100) {
            out.put("[[[1]]],");
        }
        out.put("[[[[[[[1]]]]]]]]}");
        return out.paddedWithSpaces();
    }

    private static byte[] longName() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(EMPTY_SCREEN).put("\"x-s\":[");
        while (out.position < EIGHT_MIB - 3000) {
            out.put("1,");
        }
        out.put("1],\"" + "n".repeat(1025) + "\":1}");
        return out.paddedWithSpaces();
    }

    private static byte[] wide() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put(EMPTY_SCREEN).put("\"x-wide\":{");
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
                    case "valid" -> new Recipe(EIGHT_MIB, UiContrastMemoryProbe::valid);
                    case "non-latin" -> new Recipe(EIGHT_MIB, UiContrastMemoryProbe::nonLatin);
                    case "too-large" -> new Recipe(EIGHT_MIB, () -> new byte[EIGHT_MIB + 1]);
                    case "too-many-elements" -> new Recipe(1_000_000, UiContrastMemoryProbe::tooManyElements);
                    case "deep" -> new Recipe(EIGHT_MIB, UiContrastMemoryProbe::deep);
                    case "long-name" -> new Recipe(EIGHT_MIB, UiContrastMemoryProbe::longName);
                    case "wide" -> new Recipe(EIGHT_MIB, UiContrastMemoryProbe::wide);
                    default -> throw new IllegalArgumentException(args[0]);
                };
        Outcome outcome = ModuleTestKit.run(
                new UiContrastModule(),
                files,
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.FOLDER);
        JsonNode entry = JsonMapper.builder().build().readTree(outcome.documentJson()).get("exports").get(0);
        String problems = outcome.findings().stream()
                .filter(finding -> finding.code().equals(UiContrastModule.EXPORT_INVALID))
                .map(finding -> finding.params().get("exportProblem") + "@" + finding.params().get("exportPointer"))
                .toList()
                .toString();
        System.out.println("RESULT codes=" + outcome.codes() + " problems=" + problems + " state=" + entry.get("state").asString()
                + " elements=" + (entry.get("textElements").asLong() + entry.get("componentElements").asLong()));
    }
}
