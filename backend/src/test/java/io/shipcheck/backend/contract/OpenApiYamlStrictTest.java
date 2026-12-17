package io.shipcheck.backend.contract;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.support.Contract;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;

/**
 * regression_b20_openapi_duplicate_example_key: B20 shipped docs/api.openapi.yaml with the key {@code recordedSession} twice
 * in one {@code examples} map, which the frontend generator rejects as DUPLICATE_KEY. The contract files are now read with
 * a strict parser that refuses a duplicate key at any level, and this test proves both the parser and the file.
 */
@Tag("unit")
class OpenApiYamlStrictTest {

    private static Path root() {
        String configured = System.getenv("SHIPCHECK_REPO_ROOT");
        return Path.of(configured == null || configured.isBlank() ? ".." : configured);
    }

    @Test
    void regression_b20_givenADuplicateKeyInAMapping_whenParsed_thenTheStrictParserRefusesIt() {
        String yaml = "examples:\n  recordedSession:\n    a: 1\n  recordedSession:\n    b: 2\n";

        assertThrows(JacksonException.class, () -> Contract.YAML.readTree(yaml));
    }

    @Test
    void regression_b20_givenTheContractFiles_whenParsedStrictly_thenThereIsNoDuplicateKey() throws Exception {
        for (String file : new String[] {"docs/api.openapi.yaml"}) {
            String text = Files.readString(root().resolve(file), StandardCharsets.UTF_8);

            assertDoesNotThrow(() -> Contract.YAML.readTree(text), file);
            assertTrue(text.contains("recordedAudioSession:"), file);
        }
    }
}
