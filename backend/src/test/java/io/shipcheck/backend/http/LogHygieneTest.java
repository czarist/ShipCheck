package io.shipcheck.backend.http;

import static io.restassured.RestAssured.given;
import static io.shipcheck.backend.support.Api.authed;
import static io.shipcheck.backend.support.Api.token;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The session token and the Authorization header never reach a log line (docs/api.md, Secrets). */
@QuarkusTest
@Tag("functional")
class LogHygieneTest {

    private final List<String> lines = new CopyOnWriteArrayList<>();

    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord record) {
            StringWriter text = new StringWriter();
            text.append(record.getMessage() == null ? "" : record.getMessage());
            if (record.getParameters() != null) {
                for (Object parameter : record.getParameters()) {
                    text.append(' ').append(String.valueOf(parameter));
                }
            }
            if (record.getThrown() != null) {
                record.getThrown().printStackTrace(new PrintWriter(text, true));
            }
            lines.add(text.toString());
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    };

    @BeforeEach
    void attach() {
        Logger.getLogger("").addHandler(capture);
    }

    @AfterEach
    void detach() {
        Logger.getLogger("").removeHandler(capture);
    }

    @Test
    void givenRequestsWithRightAndWrongTokensAndAFailure_whenLogged_thenNoLineHoldsTheTokenOrTheHeader() {
        authed().get("/api/v1/health");
        authed().get("/api/v1/_test/boom");
        given().header("Authorization", "Bearer " + token() + "x").get("/api/v1/health");
        given().header("Authorization", "Bearer secret-wrong-token-value").get("/api/v1/health");
        given().get("/api/v1/health");

        assertTrue(lines.stream().anyMatch(line -> line.contains("Unexpected failure")), "the failure was logged");
        assertFalse(lines.stream().anyMatch(line -> line.contains(token())));
        assertFalse(lines.stream().anyMatch(line -> line.contains("secret-wrong-token-value")));
        assertFalse(lines.stream().anyMatch(line -> line.toLowerCase().contains("authorization")));
        assertFalse(lines.stream().anyMatch(line -> line.contains("Bearer")));
    }
}
