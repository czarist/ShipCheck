package io.shipcheck.backend.contract;

import static io.shipcheck.backend.support.Api.authed;
import static io.shipcheck.backend.support.Api.token;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.api.ErrorCode;
import io.shipcheck.backend.api.VersionResource;
import io.shipcheck.backend.api.ViolationCode;
import io.shipcheck.backend.db.JdbcDatabaseProbe;
import io.shipcheck.backend.http.RouteTable;
import io.shipcheck.backend.support.PendingContract;
import io.shipcheck.backend.support.RawHttp;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The implementation against the machine-readable contract: docs/api.openapi.yaml and docs/api.md are
 * read from the repository (mounted read-only in Docker, see SHIPCHECK_REPO_ROOT) and every response
 * of an implemented operation is checked against its schema, its documented example and its headers.
 */
@QuarkusTest
@Tag("functional")
class OpenApiContractTest {

    private static final YAMLMapper YAML = YAMLMapper.builder().build();
    private static final String API_PREFIX = "/api/v1";
    private static final String TEST_ONLY_PREFIX = API_PREFIX + "/_test";

    /** Every operation of the contract: the application implements all of them (B6 added the settings). */
    private static final Set<String> IMPLEMENTED = Set.of(
            "GET /health",
            "GET /version",
            "GET /settings",
            "PATCH /settings",
            "GET /projects",
            "POST /projects",
            "GET /projects/{projectId}",
            "DELETE /projects/{projectId}",
            "GET /projects/{projectId}/runs",
            "POST /projects/{projectId}/runs",
            "GET /runs/{runId}",
            "DELETE /runs/{runId}",
            "GET /runs/{runId}/findings",
            "GET /runs/{runId}/artifacts",
            "GET /modules",
            "GET /runs/{runId}/modules/{moduleId}/result",
            "GET /runs/{runId}/modules/{moduleId}/ai-report/preview",
            "POST /runs/{runId}/modules/{moduleId}/ai-report",
            "GET /runs/{runId}/modules/{moduleId}/ai-report");

    private static Path root;
    private static JsonNode openapi;
    private static SchemaRegistry registry;

    @Inject
    RouteTable routeTable;

    @BeforeAll
    static void loadContract() throws IOException {
        String configured = System.getenv("SHIPCHECK_REPO_ROOT");
        root = Path.of(configured == null || configured.isBlank() ? ".." : configured);
        Path yaml = root.resolve("docs/api.openapi.yaml");
        assertTrue(Files.isRegularFile(yaml), "the contract must be readable at " + yaml + " (SHIPCHECK_REPO_ROOT)");
        openapi = YAML.readTree(Files.readString(yaml, StandardCharsets.UTF_8));
        registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    }

    // ---- the document agrees with itself -------------------------------------------------------

    @Test
    void givenTheOpenApiDocument_whenEveryExampleIsValidated_thenEachOneMatchesItsSchema() {
        List<String> problems = new ArrayList<>();
        int checked = validateExamples(openapi, "#", problems);

        assertTrue(checked >= 20, "the contract has many examples, found " + checked);
        assertEquals(List.of(), problems);
    }

    @Test
    void givenTheTwoContractFiles_whenTheirVersionsAreRead_thenTheyAndTheImplementationAgree() throws IOException {
        String markdown = Files.readString(root.resolve("docs/api.md"), StandardCharsets.UTF_8);
        Matcher header = Pattern.compile("\\| Version \\| \\*\\*(\\d+\\.\\d+\\.\\d+)\\*\\* \\|").matcher(markdown);
        assertTrue(header.find(), "docs/api.md carries its version in the header table");
        String yamlVersion = openapi.get("info").get("version").asString();

        assertEquals(yamlVersion, header.group(1));
        assertTrue(markdown.contains("`info.version: " + yamlVersion + "`"));
        assertEquals(yamlVersion, VersionResource.API_VERSION);
    }

    @Test
    void givenTheVersionOfTheContract_whenTheExamplesAndTheStatusAreRead_thenEveryMentionOfTheServedVersionIsThatVersion() throws IOException {
        String version = openapi.get("info").get("version").asString();
        String markdown = Files.readString(root.resolve("docs/api.md"), StandardCharsets.UTF_8);

        // the YAML: its status line, the schema's example, the example of GET /version and the words that name the version in it
        assertTrue(openapi.get("info").get("description").asString().contains("Status: approved " + version + " ("), "info.description Status");
        assertEquals(version, openapi.at("/components/schemas/VersionInfo/properties/apiVersion/examples/0").asString());
        JsonNode example = openapi.at("/paths/~1version/get/responses/200/content/application~1json/examples/versions");
        assertEquals(version, example.at("/value/apiVersion").asString());
        assertTrue(example.get("summary").asString().endsWith("serving contract " + version + "."), example.get("summary").asString());

        // every "apiVersion" that either file spells out is the served one
        Pattern spelled = Pattern.compile("\"apiVersion\"\\s*:\\s*\"([^\"]*)\"|apiVersion:\\s*\"([^\"]*)\"");
        String yaml = Files.readString(root.resolve("docs/api.openapi.yaml"), StandardCharsets.UTF_8);
        for (String file : new String[] {markdown, yaml}) {
            Matcher found = spelled.matcher(file);
            int count = 0;
            while (found.find()) {
                count++;
                assertEquals(version, found.group(1) != null ? found.group(1) : found.group(2));
            }
            assertTrue(count >= 1, "each file shows the served apiVersion at least once");
        }
        assertTrue(markdown.contains("\"apiVersion\": \"" + version + "\""), "GET /version of docs/api.md");
    }

    @Test
    void givenTheErrorCatalogue_whenComparedWithTheContract_thenTheCodesAreTheSameSet() throws IOException {
        Set<String> inYaml = new TreeSet<>();
        openapi.get("components").get("schemas").get("ErrorCode").get("enum").forEach(code -> inYaml.add(code.asString()));
        Set<String> inCode = new TreeSet<>();
        Arrays.stream(ErrorCode.values()).forEach(code -> inCode.add(code.wire()));
        String markdown = Files.readString(root.resolve("docs/api.md"), StandardCharsets.UTF_8);

        assertEquals(inYaml, inCode);
        inYaml.forEach(code -> assertTrue(markdown.contains("`" + code + "`"), code + " is in docs/api.md"));
    }

    @Test
    void givenTheRoutesOfTheApplication_whenComparedWithTheContract_thenNoOperationIsUndocumented() {
        Set<String> documented = new TreeSet<>();
        openapi.get("paths").properties().forEach(path -> path.getValue().propertyNames().stream()
                .filter(key -> Set.of("get", "put", "post", "delete", "patch", "head", "options").contains(key))
                .forEach(method -> documented.add(method.toUpperCase() + " " + path.getKey())));

        Set<String> implemented = new TreeSet<>();
        routeTable.routes().stream()
                .filter(route -> !route.template().startsWith(TEST_ONLY_PREFIX))
                .forEach(route -> implemented.add(route.method() + " " + route.template().substring(API_PREFIX.length())));

        assertTrue(documented.containsAll(implemented), "undocumented operations: " + difference(implemented, documented));
        assertEquals(
                PendingContract.OPERATIONS,
                difference(documented, implemented),
                "documented operations that nothing implements are exactly the pending ones");
        assertEquals(Set.of(), difference(implemented, documented));
        assertEquals(
                Set.of(),
                difference(IMPLEMENTED, difference(IMPLEMENTED, PendingContract.OPERATIONS)),
                "an operation is implemented or pending, never both");
        assertEquals(IMPLEMENTED, implemented);
        Set<String> everything = new TreeSet<>(IMPLEMENTED);
        everything.addAll(PendingContract.OPERATIONS);
        assertEquals(documented, everything, "implemented and pending operations are the contract");
    }

    @Test
    void givenTheViolationCatalogue_whenComparedWithTheContract_thenTheCodesAreTheSameSet() throws IOException {
        Set<String> inYaml = new TreeSet<>();
        openapi.get("components").get("schemas").get("ViolationCode").get("enum").forEach(code -> inYaml.add(code.asString()));
        Set<String> inCode = new TreeSet<>();
        Arrays.stream(ViolationCode.values()).forEach(code -> inCode.add(code.wire()));
        String markdown = Files.readString(root.resolve("docs/api.md"), StandardCharsets.UTF_8);

        assertEquals(inYaml, inCode);
        inYaml.forEach(code -> assertTrue(markdown.contains("`" + code + "`"), code + " is in docs/api.md"));
    }

    @Test
    void givenTheOperationIdsOfTheYaml_whenComparedWithTheEndpointTable_thenThereAreNineteenAndEachIsNamedInDocsApiMd() throws IOException {
        String markdown = Files.readString(root.resolve("docs/api.md"), StandardCharsets.UTF_8);
        Set<String> ids = new TreeSet<>();
        openapi.get("paths").properties().forEach(path -> path.getValue().properties().stream()
                .filter(entry -> entry.getValue().isObject() && entry.getValue().has("operationId"))
                .forEach(entry -> ids.add(entry.getValue().get("operationId").asString())));

        assertEquals(19, ids.size());
        ids.forEach(id -> assertTrue(markdown.contains("`" + id + "`"), id + " is in the endpoint table of docs/api.md"));
    }

    @Test
    void givenBodiesThatBreakTheContract_whenValidated_thenTheValidatorRejectsThem() {
        JsonNode error = openapi.at("/components/schemas/Error");
        JsonNode health = openapi.at("/components/schemas/Health");

        assertFalse(validate(error, YAML.readTree("{\"code\":\"made.up\",\"params\":{}}")).isEmpty(), "unknown code");
        assertFalse(validate(error, YAML.readTree("{\"code\":\"server.internal\"}")).isEmpty(), "params is required");
        assertFalse(validate(error, YAML.readTree("{\"code\":\"validation.failed\",\"params\":{}}")).isEmpty(), "violations");
        assertFalse(validate(health, YAML.readTree("{\"status\":\"SIDEWAYS\",\"checks\":{\"database\":\"UP\"}}")).isEmpty());
        assertFalse(validate(health, YAML.readTree("{\"status\":\"UP\",\"checks\":{}}")).isEmpty(), "database check required");
        assertTrue(validate(error, YAML.readTree("{\"code\":\"server.internal\",\"params\":{}}")).isEmpty());
    }

    // ---- the implementation answers as the document says ---------------------------------------

    @Test
    void givenARunningBackend_whenHealthIsRequested_thenTheBodyIsTheUpExample() {
        Response response = authed().get(API_PREFIX + "/health");

        assertEquals(200, response.statusCode());
        assertResponse(response, "/health", "get", "200");
        assertSameAsExample(response, openapi.at("/paths/~1health/get/responses/200/content/application~1json/examples/up/value"));
    }

    @Test
    void givenADatabaseThatIsDown_whenHealthIsRequested_thenTheBodyIsTheDatabaseDownExample() {
        QuarkusMock.installMockForType(
                new JdbcDatabaseProbe(null) {
                    @Override
                    public boolean isUp() {
                        return false;
                    }
                },
                JdbcDatabaseProbe.class);

        Response response = authed().get(API_PREFIX + "/health");

        assertEquals(503, response.statusCode());
        assertResponse(response, "/health", "get", "503");
        assertSameAsExample(
                response, openapi.at("/paths/~1health/get/responses/503/content/application~1json/examples/databaseDown/value"));
    }

    @Test
    void givenARunningBackend_whenVersionIsRequested_thenItMatchesTheSchemaTheContractAndTheVersionFile() throws IOException {
        Response response = authed().get(API_PREFIX + "/version");

        assertEquals(200, response.statusCode());
        assertResponse(response, "/version", "get", "200");
        assertEquals(Files.readString(root.resolve("VERSION"), StandardCharsets.UTF_8).trim(), response.jsonPath().getString("version"));
        assertEquals(openapi.get("info").get("version").asString(), response.jsonPath().getString("apiVersion"));
        assertEquals(Set.of("version", "apiVersion"), response.jsonPath().getMap("$").keySet());
    }

    @Test
    void givenNoToken_whenAnOperationIsCalled_thenItIsTheTokenMissingExample() {
        Response response = given().get(API_PREFIX + "/health");

        assertEquals(401, response.statusCode());
        assertSharedResponse(response, "Unauthorized", "tokenMissing");
        assertEquals("Bearer", response.header("WWW-Authenticate"));
    }

    @Test
    void givenAWrongToken_whenAnOperationIsCalled_thenItIsTheTokenInvalidExample() {
        Response response = given().header("Authorization", "Bearer " + token() + "x").get(API_PREFIX + "/health");

        assertEquals(401, response.statusCode());
        assertSharedResponse(response, "Unauthorized", "tokenInvalid");
        assertEquals("Bearer", response.header("WWW-Authenticate"));
    }

    @Test
    void givenAHostThatIsNotAllowed_whenAnOperationIsCalled_thenItIsTheHostNotAllowedExample() {
        Response response = given().header("Host", "evil.example").get(API_PREFIX + "/health");

        assertEquals(403, response.statusCode());
        assertSharedResponse(response, "Forbidden", "hostNotAllowed");
    }

    @Test
    void givenAnUnknownPath_whenCalledWithTheToken_thenItIsTheNotFoundExample() {
        Response response = authed().get(API_PREFIX + "/nothing");

        assertEquals(404, response.statusCode());
        assertSharedResponse(response, "NotFound", "notFound");
    }

    @Test
    void givenAMethodTheReadOnlyPathDoesNotHave_whenCalledWithTheToken_thenItIsTheReadOnlyPathExampleAndAllowMatches() {
        Response response = authed().post(API_PREFIX + "/health");

        assertEquals(405, response.statusCode());
        assertSharedResponse(response, "MethodNotAllowed", "readOnlyPath");
        assertEquals(
                openapi.at("/components/responses/MethodNotAllowed/headers/Allow/examples/readOnlyPath/value").asString(),
                response.header("Allow"));
        assertEquals(String.join(", ", response.jsonPath().getList("params.allowed", String.class)), response.header("Allow"));
    }

    @Test
    void givenABodyLargerThanTheLimit_whenAnOperationIsCalled_thenItIsTheTooLargeExample() throws IOException {
        RawHttp.Response raw = RawHttp.send("GET " + API_PREFIX + "/health HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer "
                + token() + "\r\nContent-Length: 65537\r\nConnection: close\r\n\r\n");

        assertEquals(413, raw.status());
        assertEquals("no-store", raw.header("cache-control"));
        JsonNode body = YAML.readTree(raw.body());
        assertSchema(openapi.at("/components/responses/PayloadTooLarge/content/application~1json/schema"), body);
        assertEquals(
                openapi.at("/components/responses/PayloadTooLarge/content/application~1json/examples/tooLarge/value"), body);
    }

    @Test
    void givenAnUnexpectedFailure_whenAnOperationFails_thenItIsTheInternalExample() {
        Response response = authed().get(TEST_ONLY_PREFIX + "/boom");

        assertEquals(500, response.statusCode());
        assertSharedResponse(response, "InternalError", "internal");
    }

    // ---- helpers --------------------------------------------------------------------------------

    private static Set<String> difference(Set<String> left, Set<String> right) {
        Set<String> result = new TreeSet<>(left);
        result.removeAll(right);
        return result;
    }

    /** Status line, body schema and Cache-Control of a real response of an operation. */
    private void assertResponse(Response response, String path, String method, String status) {
        JsonNode declared = openapi.at("/paths/" + path.replace("/", "~1") + "/" + method + "/responses/" + status);
        assertFalse(declared.isMissingNode(), "the contract declares " + status + " for " + method + " " + path);
        assertEquals("no-store", response.header("Cache-Control"));
        assertTrue(response.contentType().startsWith("application/json"), response.contentType());
        JsonNode schema = declared.at("/content/application~1json/schema");
        assertSchema(schema, YAML.readTree(response.asString()));
    }

    /** A response of {@code components.responses.<name>}: schema, example and Cache-Control. */
    private void assertSharedResponse(Response response, String name, String example) {
        JsonNode declared = openapi.at("/components/responses/" + name);
        assertEquals("no-store", response.header("Cache-Control"));
        assertTrue(response.contentType().startsWith("application/json"), response.contentType());
        JsonNode body = YAML.readTree(response.asString());
        assertSchema(declared.at("/content/application~1json/schema"), body);
        assertEquals(declared.at("/content/application~1json/examples/" + example + "/value"), body);
    }

    private void assertSameAsExample(Response response, JsonNode example) {
        assertFalse(example.isMissingNode());
        assertEquals(example, YAML.readTree(response.asString()));
    }

    private static void assertSchema(JsonNode schema, JsonNode value) {
        assertFalse(schema.isMissingNode(), "the contract declares a schema");
        List<Error> errors = validate(schema, value);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    /** Validates {@code value} against a schema fragment of the document, resolving its local $refs. */
    private static List<Error> validate(JsonNode schema, JsonNode value) {
        ObjectNode wrapper = YAML.createObjectNode();
        wrapper.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        wrapper.set("components", openapi.get("components"));
        ArrayNode allOf = wrapper.putArray("allOf");
        allOf.add(schema);
        Schema compiled = registry.getSchema(wrapper);
        return compiled.validate(value);
    }

    /** Walks the document; every media type with a schema has its examples validated. Returns how many. */
    private static int validateExamples(JsonNode node, String pointer, List<String> problems) {
        int checked = 0;
        if (node.isObject()) {
            JsonNode content = node.get("content");
            if (content != null && content.isObject()) {
                for (Map.Entry<String, JsonNode> media : content.properties()) {
                    JsonNode schema = media.getValue().get("schema");
                    if (schema == null) {
                        continue;
                    }
                    JsonNode examples = media.getValue().get("examples");
                    if (examples != null) {
                        for (Map.Entry<String, JsonNode> example : examples.properties()) {
                            checked += check(schema, example.getValue().get("value"), pointer + "/" + media.getKey() + "/" + example.getKey(), problems);
                        }
                    }
                    JsonNode single = media.getValue().get("example");
                    if (single != null) {
                        checked += check(schema, single, pointer + "/" + media.getKey() + "/example", problems);
                    }
                }
            }
            for (Map.Entry<String, JsonNode> child : node.properties()) {
                checked += validateExamples(child.getValue(), pointer + "/" + child.getKey(), problems);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                checked += validateExamples(node.get(i), pointer + "/" + i, problems);
            }
        }
        return checked;
    }

    private static int check(JsonNode schema, JsonNode value, String where, List<String> problems) {
        assertNotNull(value, "an example has a value: " + where);
        List<Error> errors = validate(schema, value);
        errors.forEach(error -> problems.add(where + ": " + error));
        return 1;
    }
}
