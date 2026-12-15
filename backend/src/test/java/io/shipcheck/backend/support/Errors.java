package io.shipcheck.backend.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.restassured.response.Response;
import java.util.Map;
import java.util.Set;

/** Assertions for the single error format of docs/api.md. */
public final class Errors {

    private Errors() {}

    /** The response is an Error body: exactly {@code code} and {@code params}, JSON, no-store. */
    public static void assertError(Response response, int status, String code) {
        assertEquals(status, response.statusCode(), response.asString());
        assertTrue(response.contentType().startsWith("application/json"), response.contentType());
        assertEquals("no-store", response.header("Cache-Control"));
        Map<String, Object> body = response.jsonPath().getMap("$");
        assertEquals(Set.of("code", "params"), body.keySet(), response.asString());
        assertEquals(code, body.get("code"));
        assertNotNull(body.get("params"));
    }

    /** The same, and the params are exactly {@code params}. */
    public static void assertError(Response response, int status, String code, Map<String, Object> params) {
        assertError(response, status, code);
        assertEquals(params, response.jsonPath().getMap("params"), response.asString());
    }
}
