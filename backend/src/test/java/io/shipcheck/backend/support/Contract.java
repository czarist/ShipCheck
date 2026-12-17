package io.shipcheck.backend.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.restassured.response.Response;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The machine-readable contract as the tests read it: docs/api.openapi.yaml and docs/api.md from the
 * repository (mounted read-only in Docker, see {@code SHIPCHECK_REPO_ROOT}), with helpers to validate a real
 * response against a schema of the document and to take an example of it.
 */
public final class Contract {

    /** Strict: a duplicate key in a contract file is an error, as the frontend generator treats it (regression_b20). */
    public static final YAMLMapper YAML =
            YAMLMapper.builder().enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    private static final Path ROOT = root();
    private static final JsonNode OPENAPI = read("docs/api.openapi.yaml");
    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

    private Contract() {}

    private static Path root() {
        String configured = System.getenv("SHIPCHECK_REPO_ROOT");
        return Path.of(configured == null || configured.isBlank() ? ".." : configured);
    }

    private static JsonNode read(String file) {
        try {
            return YAML.readTree(Files.readString(ROOT.resolve(file), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("the contract must be readable at " + ROOT.resolve(file), e);
        }
    }

    public static String text(String file) {
        try {
            return Files.readString(ROOT.resolve(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static JsonNode openapi() {
        return OPENAPI;
    }

    /** The {@code value} of the example {@code name} of the media type of a response, by JSON Pointer to the response. */
    public static JsonNode example(String pointerToResponse, String name) {
        JsonNode value = OPENAPI.at(pointerToResponse + "/content/application~1json/examples/" + name + "/value");
        assertFalse(value.isMissingNode(), "the contract has the example " + pointerToResponse + " " + name);
        return value;
    }

    /** The example of a response of an operation: {@code /paths/<path>/<method>/responses/<status>}. */
    public static JsonNode operationExample(String path, String method, String status, String name) {
        return example("/paths/" + path.replace("/", "~1") + "/" + method + "/responses/" + status, name);
    }

    /** The example of a shared response, {@code components.responses.<response>}. */
    public static JsonNode sharedExample(String response, String name) {
        return example("/components/responses/" + response, name);
    }

    /** The example body of a request of an operation. */
    public static JsonNode requestExample(String path, String method, String name, String mediaType) {
        JsonNode value = OPENAPI.at("/paths/" + path.replace("/", "~1") + "/" + method + "/requestBody/content/"
                + mediaType.replace("/", "~1") + "/examples/" + name + "/value");
        assertFalse(value.isMissingNode(), "the contract has the request example " + path + " " + method + " " + name);
        return value;
    }

    public static JsonNode json(String body) {
        return YAML.readTree(body);
    }

    /** The body of a real response is valid for the schema of the document, Cache-Control included. */
    public static void assertConforms(Response response, String schemaName) {
        assertEquals("no-store", response.header("Cache-Control"));
        assertTrue(response.contentType().startsWith("application/json"), response.contentType());
        assertSchema(OPENAPI.at("/components/schemas/" + schemaName), json(response.asString()));
    }

    public static void assertSchema(JsonNode schema, JsonNode value) {
        assertFalse(schema.isMissingNode(), "the contract declares a schema");
        List<Error> errors = validate(schema, value);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    /** Validates {@code value} against a schema fragment of the document, resolving its local $refs. */
    public static List<Error> validate(JsonNode schema, JsonNode value) {
        ObjectNode wrapper = YAML.createObjectNode();
        wrapper.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        wrapper.set("components", OPENAPI.get("components"));
        ArrayNode allOf = wrapper.putArray("allOf");
        allOf.add(schema);
        Schema compiled = REGISTRY.getSchema(wrapper);
        return compiled.validate(value);
    }

    /**
     * The response is the example, exactly, and also conforms to the schema: the contract and the
     * implementation say the same thing.
     */
    public static void assertIsExample(Response response, JsonNode example, String schemaName) {
        assertConforms(response, schemaName);
        assertEquals(example, json(response.asString()), response.asString());
    }
}
