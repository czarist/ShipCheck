package io.shipcheck.backend.support;

import static io.restassured.RestAssured.given;

import io.restassured.specification.RequestSpecification;

/** Helpers for requests to the app under test. */
public final class Api {

    public static final String BASE = "/api/v1";

    private Api() {}

    /** The session token of the app under test (a random value created per run, see {@link TestEnvironment}). */
    public static String token() {
        return TestEnvironment.TOKEN;
    }

    /** A request that carries the session token. */
    public static RequestSpecification authed() {
        return given().header("Authorization", "Bearer " + token());
    }
}
