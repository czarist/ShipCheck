package io.shipcheck.backend.modules.build_integrity;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The sample builds of docs/manifest.md, section 8, as in-memory inputs: every content is the text of 8.1 followed by one
 * line feed, so the sizes and hashes are the ones the document prints. X3 builds the same bytes on disk with a script.
 */
public final class SampleBuilds {

    public static final String MANIFEST_PATH = "shipcheck.manifest.json";

    /** Section 8.2. */
    public static final String MANIFEST = """
            {
              "format": "shipcheck.manifest",
              "formatVersion": 1,
              "build": { "name": "Starfall", "version": "0.3.1", "platform": "windows-x64" },
              "unexpected": { "report": true, "ignore": ["Starfall_Data/Logs"] },
              "files": [
                { "path": "Starfall.exe", "size": 23, "sha256": "2469bb32f0449b38429805909e7273b2399e07f27c398118b0f48098b3fae55a", "group": "executable", "critical": true },
                { "path": "Starfall_Data/level0", "size": 85, "sha256": "fa53bfe3646e3e5331ed560de957462bbcec421d1d8e517cea605927923f2a92", "group": "data",
                  "references": ["Starfall_Data/textures/hero.png", "Starfall_Data/audio/theme.ogg", "Starfall_Data/audio/sfx_jump.ogg", "Starfall_Data/shaders/lit.shader"] },
                { "path": "Starfall_Data/textures/hero.png", "size": 19, "sha256": "996ffda7de17b52c9f705d97ab4e004da05eadb93ccba3aee0dad88b73a674aa", "group": "graphics" },
                { "path": "Starfall_Data/audio/theme.ogg", "size": 16, "sha256": "c187df78f9803ba5d7cd8133fc350d314be83310023cf8399bc68501ffffa489", "group": "audio" },
                { "path": "Starfall_Data/audio/sfx_jump.ogg", "size": 9, "sha256": "779b0dd460595497265355fcdce3019c8e53f2ca2a263e5253361c652eff39a8", "group": "audio" },
                { "path": "Starfall_Data/shaders/lit.shader", "size": 11, "sha256": "67d572fff8688ccf444dcbd8fc94a657265cbcab7b2c35bf892a424783013822", "group": "shaders" },
                { "path": "Starfall_Data/credits.txt", "size": 19, "sha256": "f8eb9e1523c17fef0ed3aabeb7e65932a4dad64996bbcce1becc9f4966f2a604", "group": "data", "required": false }
              ]
            }
            """;

    private SampleBuilds() {}

    private static byte[] line(String content) {
        return (content + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** 8.3: the complete build. */
    public static Map<String, byte[]> complete() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(MANIFEST_PATH, MANIFEST.getBytes(StandardCharsets.UTF_8));
        files.put("Starfall.exe", line("MZ-starfall-executable"));
        files.put(
                "Starfall_Data/level0",
                line("level0 needs textures/hero.png audio/theme.ogg audio/sfx_jump.ogg shaders/lit.shader"));
        files.put("Starfall_Data/textures/hero.png", line("PNG-hero-sprite-v1"));
        files.put("Starfall_Data/audio/theme.ogg", line("OGG-theme-music"));
        files.put("Starfall_Data/audio/sfx_jump.ogg", line("OGG-jump"));
        files.put("Starfall_Data/shaders/lit.shader", line("shader-lit"));
        files.put("Starfall_Data/credits.txt", line("Thanks for playing"));
        return files;
    }

    /** 8.4: the broken build. */
    public static Map<String, byte[]> broken() {
        Map<String, byte[]> files = complete();
        files.put("Starfall_Data/textures/hero.png", line("PNG-hero"));
        files.remove("Starfall_Data/audio/theme.ogg");
        files.remove("Starfall_Data/audio/sfx_jump.ogg");
        files.put("Starfall_Data/audio/Sfx_Jump.ogg", line("OGG-jump"));
        files.put("Starfall_Data/shaders/lit.shader", line("shader-LIT"));
        files.remove("Starfall_Data/credits.txt");
        files.put("Starfall_Data/Logs/player.log", line("started"));
        files.put("Thumbs.db", line("junk"));
        return files;
    }

    /** 8.5: the broken build packed from the folder {@code Starfall-0.3.1/}, with a macOS entry next to it. */
    public static Map<String, byte[]> wrapped() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        broken().forEach((path, bytes) -> files.put("Starfall-0.3.1/" + path, bytes));
        files.put("__MACOSX/._Starfall.exe", line("apple"));
        return files;
    }
}
