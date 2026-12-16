package io.shipcheck.backend.modules.input_sequence;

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
 * Runs Input Sequence on a hostile recording in a JVM whose heap is capped by the test that starts it
 * ({@link InputSequenceMemoryTest}), so that a reader that holds more than docs/input-sequence.md 3.7 allows ends in an
 * {@link OutOfMemoryError}. The file is built when the module reads it and is not kept by the input, as a file on disk
 * is not. It prints one line: {@code RESULT codes=... state=... events=...}.
 *
 * <p>Arguments: one of {@code valid}, {@code busy} (500000 rows with every rule working), {@code non-latin}, {@code too-large}, {@code too-many-rows}, {@code deep}, {@code long-name},
 * {@code many-devices}, {@code wide}, {@code many-recordings}.
 */
public final class InputSequenceMemoryProbe {

    static final int EIGHT_MIB = 8 * 1024 * 1024;
    private static final int MANY_ROWS_SIZE = 5_100_000;
    private static final String HEAD = "{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,"
            + "\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\",\"controls\":[{\"name\":\"x\",\"type\":\"axis\"}]}],";

    private InputSequenceMemoryProbe() {}

    /** A file that exists as a recipe: every read builds the bytes again, so nothing but the reader holds them. */
    private static final class Recipe implements InputFiles {

        private final String path;
        private final long size;
        private final Supplier<byte[]> build;

        Recipe(String path, long size, Supplier<byte[]> build) {
            this.path = path;
            this.size = size;
            this.build = build;
        }

        @Override
        public List<FileEntry> entries() {
            return List.of(new FileEntry(path, size));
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
            return wanted.equals(path) ? Optional.of(entries().get(0)) : Optional.empty();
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

    /** Writes into the final array, so building the file needs no second copy. */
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

    private static byte[] valid() {
        return validRows(new Out(EIGHT_MIB).put(HEAD));
    }

    /**
     * The same file with one character outside Latin-1 (U+03A9, the two bytes CE A9) in the name of the recording: the
     * decoded text of 8 Mi characters can no longer be stored one byte per character, so it is the worst case of the
     * decoding (docs/input-sequence.md 3.7: the bytes N, the decoded characters 2N and the string 2N).
     */
    private static byte[] nonLatin() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put("\"recording\":{\"name\":\"");
        out.bytes[out.position++] = (byte) 0xCE;
        out.bytes[out.position++] = (byte) 0xA9;
        return validRows(out.put("\"},"));
    }

    private static byte[] validRows(Out out) {
        // 300000 rows of 23 bytes, padded with white space to exactly 8 MiB
        out.put("\"events\":[");
        for (int i = 0; i < 300_000; i++) {
            out.put(i == 0 ? "" : ",").put("[").put(Integer.toString(1_000_000 + i * 3)).put(",0,0,0.123456]");
        }
        out.put("]}");
        return out.paddedWithSpaces();
    }

    /**
     * 500000 rows (250000 events and 250000 applied) on a stick, a trigger and a button, in less than 8 MiB: every rule has
     * rows to work on, so this is the file at the row cap with the statistics, the indexes and the latencies of the rules
     * all alive (docs/input-sequence.md 3.7 and 4).
     */
    private static byte[] busy() {
        Out out = new Out(EIGHT_MIB)
                .put("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,")
                .put("\"devices\":[{\"id\":\"pad\",\"kind\":\"gamepad\",\"controls\":[")
                .put("{\"name\":\"left_x\",\"type\":\"axis\",\"stick\":\"left\"},{\"name\":\"left_y\",\"type\":\"axis\",\"stick\":\"left\"},")
                .put("{\"name\":\"trigger\",\"type\":\"trigger\"},{\"name\":\"a\",\"type\":\"button\"}]}],\"events\":[");
        String[] axis = {"0", "1", "0", "-1"};
        int half = RecordingReader.MAX_ROWS / 2;
        for (int array = 0; array < 2; array++) {
            for (int i = 0; i < half; i++) {
                int control = i % 4;
                int phase = (i / 4) % 4;
                String value = control < 2 ? axis[phase] : phase % 2 == 0 ? "0" : "1";
                out.put(i == 0 ? "" : ",").put("[").put(Long.toString(1000 + i * 3L + array * 2L)).put(",0,").put(Integer.toString(control))
                        .put(",").put(value).put("]");
            }
            out.put(array == 0 ? "],\"applied\":[" : "]}");
        }
        return out.paddedWithSpaces();
    }

    /** 500001 rows of 10 bytes, padded with white space to exactly {@link #MANY_ROWS_SIZE}. */
    private static byte[] manyRows() {
        Out out = new Out(MANY_ROWS_SIZE).put(HEAD).put("\"events\":[");
        for (int i = 0; i < RecordingReader.MAX_ROWS + 1; i++) {
            out.put(i == 0 ? "" : ",").put("[0,0,0,0]");
        }
        out.put("]}");
        return out.paddedWithSpaces();
    }

    private static byte[] deep() {
        // the deepest allowed, over and over in an extension member, and then one level too many
        Out out = new Out(EIGHT_MIB).put(HEAD).put("\"events\":[],\"x-deep\":[");
        while (out.position < EIGHT_MIB - 100) {
            out.put("[[[[1]]]],");
        }
        out.put("[[[[[[[1]]]]]]]]}");
        return out.paddedWithSpaces();
    }

    private static byte[] longName() {
        Out out = new Out(EIGHT_MIB).put(HEAD).put("\"events\":[],\"x-s\":\"");
        while (out.position < EIGHT_MIB - 3000) {
            out.put("v");
        }
        out.put("\",\"" + "n".repeat(1025) + "\":1}");
        return out.paddedWithSpaces();
    }

    private static byte[] manyDevices() {
        Out out = new Out(EIGHT_MIB).put("{\"format\":\"shipcheck.input-sequence\",\"formatVersion\":1,\"events\":[],\"devices\":[");
        int i = 0;
        while (out.position < EIGHT_MIB - 200) {
            out.put(i == 0 ? "" : ",").put("{\"id\":\"d").put(Integer.toString(i++)).put("\",\"kind\":\"gamepad\",\"controls\":[]}");
        }
        out.put("]}");
        return out.paddedWithSpaces();
    }

    private static byte[] wide() {
        // one extension member that is an object of about 700000 unique short names: the names are tracked to find a repeat
        Out out = new Out(EIGHT_MIB).put(HEAD).put("\"events\":[],\"x-wide\":{");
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
                    case "valid" -> new Recipe("a.input-sequence.json", EIGHT_MIB, InputSequenceMemoryProbe::valid);
                    case "busy" -> new Recipe("a.input-sequence.json", EIGHT_MIB, InputSequenceMemoryProbe::busy);
                    case "non-latin" -> new Recipe("a.input-sequence.json", EIGHT_MIB, InputSequenceMemoryProbe::nonLatin);
                    case "too-large" -> new Recipe("a.input-sequence.json", EIGHT_MIB, () -> new byte[EIGHT_MIB + 1]);
                    case "too-many-rows" -> new Recipe("a.input-sequence.json", MANY_ROWS_SIZE, InputSequenceMemoryProbe::manyRows);
                    case "deep" -> new Recipe("a.input-sequence.json", EIGHT_MIB, InputSequenceMemoryProbe::deep);
                    case "long-name" -> new Recipe("a.input-sequence.json", EIGHT_MIB, InputSequenceMemoryProbe::longName);
                    case "many-devices" -> new Recipe("a.input-sequence.json", EIGHT_MIB, InputSequenceMemoryProbe::manyDevices);
                    case "wide" -> new Recipe("a.input-sequence.json", EIGHT_MIB, InputSequenceMemoryProbe::wide);
                    default -> throw new IllegalArgumentException(args[0]);
                };
        Outcome outcome = ModuleTestKit.run(
                new InputSequenceModule(),
                files,
                ModuleTestKit.genericEngine(),
                ModuleTestKit.neverCancelled(),
                ModuleTestKit.CLOCK,
                InputKind.FOLDER);
        JsonNode entry = JsonMapper.builder().build().readTree(outcome.documentJson()).get("sequences").get(0);
        String problems = outcome.findings().stream()
                .filter(finding -> finding.code().equals(InputSequenceModule.SEQUENCE_INVALID))
                .map(finding -> finding.params().get("sequenceProblem") + "@" + finding.params().get("sequencePointer"))
                .toList()
                .toString();
        System.out.println("RESULT codes=" + outcome.codes() + " problems=" + problems + " state=" + entry.get("state").asString()
                + " events=" + entry.get("events").asLong());
    }
}
