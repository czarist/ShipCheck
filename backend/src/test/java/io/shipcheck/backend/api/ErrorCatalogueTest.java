package io.shipcheck.backend.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class ErrorCatalogueTest {

    @Test
    void givenTheCatalogue_whenListed_thenEveryCodeIsLowerCaseDotSeparatedAndUnique() {
        List<String> wire = Arrays.stream(ErrorCode.values()).map(ErrorCode::wire).toList();

        assertEquals(wire.size(), Set.copyOf(wire).size());
        assertTrue(wire.stream().allMatch(code -> code.matches("[a-z]+(_[a-z]+)?\\.[a-z_]+")));
    }

    @Test
    void givenTheCatalogue_whenListed_thenTheStatusesAreTheOnesOfDocsApi() {
        Map<String, Integer> statuses = Arrays.stream(ErrorCode.values())
                .collect(Collectors.toMap(ErrorCode::wire, ErrorCode::status, (a, b) -> a, LinkedHashMap::new));

        assertEquals(
                Map.ofEntries(
                        Map.entry("auth.token_missing", 401),
                        Map.entry("auth.token_invalid", 401),
                        Map.entry("request.host_not_allowed", 403),
                        Map.entry("request.malformed", 400),
                        Map.entry("request.unsupported_media_type", 415),
                        Map.entry("request.too_large", 413),
                        Map.entry("validation.failed", 400),
                        Map.entry("resource.not_found", 404),
                        Map.entry("method.not_allowed", 405),
                        Map.entry("server.internal", 500),
                        Map.entry("project.not_found", 404),
                        Map.entry("run.not_found", 404),
                        Map.entry("run.in_progress", 409),
                        Map.entry("input.not_found", 422),
                        Map.entry("input.not_readable", 422),
                        Map.entry("input.kind_mismatch", 422),
                        Map.entry("input.archive_unreadable", 422),
                        Map.entry("module_run.not_found", 404),
                        Map.entry("module_run.in_progress", 409),
                        Map.entry("ai_report.not_found", 404),
                        Map.entry("ai_report.in_progress", 409),
                        Map.entry("ai.not_available", 409)),
                statuses);
    }

    @Test
    void givenTheViolationCatalogue_whenListed_thenEveryCodeIsLowerCaseDotSeparatedAndUnique() {
        List<String> wire = Arrays.stream(ViolationCode.values()).map(ViolationCode::wire).toList();

        assertEquals(13, wire.size());
        assertEquals(wire.size(), Set.copyOf(wire).size());
        assertTrue(wire.stream().allMatch(code -> code.matches("[a-z]+\\.[a-z_]+")));
    }

    @Test
    void givenAnErrorWithoutParams_whenBuilt_thenParamsIsAnEmptyObject() {
        assertEquals(Map.of(), ErrorBody.of(ErrorCode.AUTH_TOKEN_MISSING).params());
        assertEquals(Map.of(), new ErrorBody("x.y", null).params());
    }

    @Test
    void givenAParam_whenBuilt_thenItIsKeptAndTheMapCannotChange() {
        ErrorBody body = ErrorBody.of(ErrorCode.REQUEST_TOO_LARGE, "max", 65536);

        assertEquals("request.too_large", body.code());
        assertEquals(Map.of("max", 65536), body.params());
        assertThrows(UnsupportedOperationException.class, () -> body.params().put("x", 1));
    }

    @Test
    void givenAnApiException_whenRead_thenItCarriesTheCodeAndParamsAndOnlyTheWireCodeAsMessage() {
        ApiException e = new ApiException(ErrorCode.VALIDATION_FAILED, Map.of("violations", List.of()));

        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        assertEquals("validation.failed", e.getMessage());
        assertEquals(Map.of("violations", List.of()), e.body().params());
        assertEquals(Map.of(), new ApiException(ErrorCode.SERVER_INTERNAL).body().params());
    }
}
