package io.shipcheck.backend.modules.build_integrity;

import io.shipcheck.backend.support.ModuleTestKit;
import io.shipcheck.backend.support.ModuleTestKit.Outcome;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs Build Integrity on a hostile input in a JVM whose heap is capped by the test that starts it
 * ({@link BuildIntegrityMemoryTest}), so that a manifest or an inventory that makes the module hold more than its limits
 * allow ends in an {@link OutOfMemoryError}. It prints one line: {@code RESULT codes=... expected=...}.
 *
 * <p>Arguments: one of {@code files}, {@code x-members}, {@code candidates}.
 */
public final class BuildIntegrityMemoryProbe {

    private BuildIntegrityMemoryProbe() {}

    public static void main(String[] args) throws Exception {
        Map<String, byte[]> input = new LinkedHashMap<>();
        switch (args[0]) {
            case "files" -> {
                // the largest manifest the format allows in files: 100000 expected files, every one present
                StringBuilder manifest = new StringBuilder("{\"format\":\"shipcheck.manifest\",\"formatVersion\":1,\"files\":[");
                for (int i = 0; i < 100_000; i++) {
                    manifest.append(i == 0 ? "" : ",").append("{\"path\":\"data/file").append(i).append(".bin\",\"size\":1}");
                    input.put("data/file" + i + ".bin", new byte[] {1});
                }
                manifest.append("]}");
                input.put("shipcheck.manifest.json", manifest.toString().getBytes(StandardCharsets.UTF_8));
            }
            case "x-members" -> {
                // 8 MiB of extension members: each is read and forgotten
                byte[] big = new byte[8 * 1024 * 1024];
                Arrays.fill(big, (byte) ' ');
                StringBuilder head = new StringBuilder("{\"format\":\"shipcheck.manifest\",\"formatVersion\":1,\"files\":[]");
                int i = 0;
                while (head.length() < big.length - 2000) {
                    head.append(",\"x-").append(i++).append("\":\"").append("v".repeat(900)).append('"');
                }
                head.append('}');
                byte[] text = head.toString().getBytes(StandardCharsets.UTF_8);
                System.arraycopy(text, 0, big, 0, text.length);
                input.put("shipcheck.manifest.json", big);
            }
            case "wide" -> {
                // one extension member that is an object of about 900000 unique short names: the names are tracked to find a
                // repeat, and that must cost a small multiple of the document, not an object per name
                StringBuilder text = new StringBuilder("{\"format\":\"shipcheck.manifest\",\"formatVersion\":1,\"files\":[],\"x-wide\":{");
                for (int i = 0; i < 900_000; i++) {
                    text.append(i == 0 ? "" : ",").append('"').append(Integer.toString(46_656 + i, 36)).append("\":0");
                }
                text.append("}}");
                byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
                text = null;
                if (bytes.length > 8 * 1024 * 1024) {
                    throw new IllegalStateException("the probe's document is over 8 MiB: " + bytes.length);
                }
                input.put("shipcheck.manifest.json", bytes);
            }
            case "candidates" -> {
                // 100000 manifests in 100000 wrapper folders: ambiguous, and the finding holds at most 100 of them
                for (int i = 0; i < 100_000; i++) {
                    input.put("w" + i + "/shipcheck.manifest.json", new byte[0]);
                }
            }
            default -> throw new IllegalArgumentException(args[0]);
        }
        Outcome outcome = ModuleTestKit.run(new BuildIntegrityModule(), input);
        input = null;
        JsonNode document = JsonMapper.builder().build().readTree(outcome.documentJson());
        System.out.println("RESULT codes=" + outcome.codes() + " findings=" + outcome.findings().size()
                + " state=" + document.get("manifestState").asString() + " expected=" + document.get("expected").asLong()
                + " ok=" + document.get("statuses").get("ok").asLong());
    }
}
