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
        assertTrue(wire.stream().allMatch(code -> code.matches("[a-z]+\\.[a-z_]+")));
    }

    @Test
    void givenTheCatalogue_whenListed_thenTheStatusesAreTheOnesOfDocsApi() {
        Map<String, Integer> statuses = Arrays.stream(ErrorCode.values())
                .collect(Collectors.toMap(ErrorCode::wire, ErrorCode::status, (a, b) -> a, LinkedHashMap::new));

        assertEquals(
                Map.of(
                        "auth.token_missing", 401,
                        "auth.token_invalid", 401,
                        "request.host_not_allowed", 403,
                        "request.malformed", 400,
                        "request.unsupported_media_type", 415,
                        "request.too_large", 413,
                        "validation.failed", 400,
                        "resource.not_found", 404,
                        "method.not_allowed", 405,
                        "server.internal", 500),
                statuses);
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
