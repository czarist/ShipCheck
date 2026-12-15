package io.shipcheck.backend.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.shipcheck.backend.model.ListQuery;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The query rules of docs/api.md ("Lists: paging, sorting, filters"), one violation per parameter, in a fixed order. */
@Tag("unit")
class QueryValidatorTest {

    private static Map<String, List<String>> query(String... pairs) {
        Map<String, List<String>> params = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            params.computeIfAbsent(pairs[i], key -> new java.util.ArrayList<>()).add(pairs[i + 1]);
        }
        return params;
    }

    private static List<Violation> violations(Map<String, List<String>> params, QueryValidator.Spec spec) {
        ApiException e = assertThrows(ApiException.class, () -> QueryValidator.validate(params, spec));
        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        @SuppressWarnings("unchecked")
        List<Violation> list = (List<Violation>) e.body().params().get("violations");
        return list;
    }

    private static Violation one(String field, ViolationCode code) {
        return Violation.of(field, code);
    }

    // ---- defaults ------------------------------------------------------------------------------

    @Test
    void givenNoParameter_whenValidated_thenTheDefaultsApply() {
        assertEquals(new ListQuery(50, 0, "-createdAt", List.of(), List.of(), List.of(), null), QueryValidator.validate(query(), QueryValidator.PROJECTS));
        assertEquals(new ListQuery(50, 0, null, List.of(), List.of(), List.of(), null), QueryValidator.validate(query(), QueryValidator.RUNS));
        assertEquals("-severity", QueryValidator.validate(query(), QueryValidator.FINDINGS).sort());
        assertEquals("path", QueryValidator.validate(query(), QueryValidator.ARTIFACTS).sort());
    }

    @Test
    void givenUnknownParameters_whenValidated_thenTheyAreIgnoredAndSoIsAFilterTheOperationDoesNotHave() {
        ListQuery result = QueryValidator.validate(query("color", "red", "severity", "nonsense", "sort", "whatever"), QueryValidator.RUNS);

        assertEquals(new ListQuery(50, 0, null, List.of(), List.of(), List.of(), null), result);
        assertEquals(List.of(), QueryValidator.validate(query("severity", "nonsense"), QueryValidator.ARTIFACTS).severities());
    }

    // ---- limit and offset ----------------------------------------------------------------------

    @Test
    void givenLimitAndOffsetAtTheirBounds_whenValidated_thenTheyAreAccepted() {
        assertEquals(1, QueryValidator.validate(query("limit", "1"), QueryValidator.RUNS).limit());
        assertEquals(200, QueryValidator.validate(query("limit", "200"), QueryValidator.RUNS).limit());
        assertEquals(0, QueryValidator.validate(query("offset", "0"), QueryValidator.RUNS).offset());
        assertEquals(1_000_000, QueryValidator.validate(query("offset", "1000000"), QueryValidator.RUNS).offset());
        assertEquals(7, QueryValidator.validate(query("limit", "007"), QueryValidator.RUNS).limit());
    }

    @Test
    void givenLimitOrOffsetOutOfRange_whenValidated_thenItIsOutOfRangeWithTheBounds() {
        Violation limit = new Violation("/query/limit", "validation.out_of_range", Map.of("min", 1, "max", 200));
        Violation offset = new Violation("/query/offset", "validation.out_of_range", Map.of("min", 0, "max", 1_000_000));

        for (String value : List.of("0", "201", "-1", "99999999999999999999999")) {
            assertEquals(List.of(limit), violations(query("limit", value), QueryValidator.RUNS), value);
        }
        for (String value : List.of("-1", "1000001", "99999999999999999999999")) {
            assertEquals(List.of(offset), violations(query("offset", value), QueryValidator.RUNS), value);
        }
    }

    @Test
    void givenLimitOrOffsetThatIsNotAWholeNumber_whenValidated_thenItIsInvalidTypeExpectingInteger() {
        for (String value : List.of("abc", "", " 5", "5 ", "1.5", "+5", "1e2", "0x10", "٥", "5\n", "--5", "-")) {
            assertEquals(List.of(Violation.expected("/query/limit", "integer")), violations(query("limit", value), QueryValidator.RUNS), value);
            assertEquals(List.of(Violation.expected("/query/offset", "integer")), violations(query("offset", value), QueryValidator.RUNS), value);
        }
    }

    @Test
    void givenASingleValueParameterGivenTwice_whenValidated_thenItIsInvalidValue() {
        assertEquals(
                List.of(one("/query/limit", ViolationCode.INVALID_VALUE), one("/query/offset", ViolationCode.INVALID_VALUE)),
                violations(query("limit", "10", "limit", "20", "offset", "1", "offset", "1"), QueryValidator.RUNS));
        assertEquals(List.of(one("/query/sort", ViolationCode.INVALID_VALUE)), violations(query("sort", "name", "sort", "name"), QueryValidator.PROJECTS));
        assertEquals(
                List.of(one("/query/pathPrefix", ViolationCode.INVALID_VALUE)),
                violations(query("pathPrefix", "a", "pathPrefix", "a"), QueryValidator.ARTIFACTS));
    }

    // ---- sort ----------------------------------------------------------------------------------

    @Test
    void givenEverySortOfAnOperation_whenValidated_thenItIsAccepted() {
        for (String sort : List.of("name", "-name", "createdAt", "-createdAt")) {
            assertEquals(sort, QueryValidator.validate(query("sort", sort), QueryValidator.PROJECTS).sort());
        }
        for (String sort : List.of("-severity", "severity", "code", "-code", "path", "-path")) {
            assertEquals(sort, QueryValidator.validate(query("sort", sort), QueryValidator.FINDINGS).sort());
        }
        for (String sort : List.of("path", "-path", "sizeBytes", "-sizeBytes")) {
            assertEquals(sort, QueryValidator.validate(query("sort", sort), QueryValidator.ARTIFACTS).sort());
        }
    }

    @Test
    void givenASortOutsideTheSetOfTheOperation_whenValidated_thenItIsInvalidValue() {
        for (String sort : List.of("id", "", "Name", "+name", "name,id", "sizeBytes")) {
            assertEquals(List.of(one("/query/sort", ViolationCode.INVALID_VALUE)), violations(query("sort", sort), QueryValidator.PROJECTS), sort);
        }
        assertEquals(List.of(one("/query/sort", ViolationCode.INVALID_VALUE)), violations(query("sort", "name"), QueryValidator.ARTIFACTS));
    }

    // ---- filters -------------------------------------------------------------------------------

    @Test
    void givenRepeatedFilters_whenValidated_thenEveryValueIsKeptOnceInOrder() {
        ListQuery result = QueryValidator.validate(
                query(
                        "severity", "high",
                        "severity", "critical",
                        "severity", "high",
                        "moduleId", "core",
                        "moduleId", "build_integrity",
                        "code", "core.entry_skipped",
                        "code", "a.b.c",
                        "pathPrefix", "Data/"),
                QueryValidator.FINDINGS);

        assertEquals(List.of("high", "critical"), result.severities());
        assertEquals(List.of("core", "build_integrity"), result.moduleIds());
        assertEquals(List.of("core.entry_skipped", "a.b.c"), result.codes());
        assertEquals("Data/", result.pathPrefix());
    }

    @Test
    void givenAWellFormedModuleOrCodeThatNothingHas_whenValidated_thenItIsAccepted() {
        ListQuery result = QueryValidator.validate(query("moduleId", "no_such_module", "code", "no.such_code"), QueryValidator.FINDINGS);

        assertEquals(List.of("no_such_module"), result.moduleIds());
        assertEquals(List.of("no.such_code"), result.codes());
    }

    @Test
    void givenMalformedFilters_whenValidated_thenEachParameterHasOneInvalidValueViolationInTheFixedOrder() {
        List<Violation> found = violations(
                query("code", "Core.Entry", "moduleId", "Bad Id", "severity", "urgent", "severity", "high", "code", "x"), QueryValidator.FINDINGS);

        assertEquals(
                List.of(
                        one("/query/severity", ViolationCode.INVALID_VALUE),
                        one("/query/moduleId", ViolationCode.INVALID_VALUE),
                        one("/query/code", ViolationCode.INVALID_VALUE)),
                found);
        for (String code : List.of("core", "core.", "core.a.b.c", "Core.x", "core.x y", "a." + "b".repeat(99), "a.".repeat(60))) {
            assertEquals(List.of(one("/query/code", ViolationCode.INVALID_VALUE)), violations(query("code", code), QueryValidator.FINDINGS), code);
        }
        for (String module : List.of("", "9a", "A", "a-b", "a".repeat(41))) {
            assertEquals(List.of(one("/query/moduleId", ViolationCode.INVALID_VALUE)), violations(query("moduleId", module), QueryValidator.FINDINGS), module);
        }
        assertEquals(List.of("critical", "high", "medium", "low", "info"), QueryValidator.validate(
                query("severity", "critical", "severity", "high", "severity", "medium", "severity", "low", "severity", "info"), QueryValidator.FINDINGS).severities());
    }

    @Test
    void givenAPathPrefix_whenValidated_thenEmptyAndTooLongAreRefusedAndTheLimitIsInCodePoints() {
        assertEquals(List.of(one("/query/pathPrefix", ViolationCode.EMPTY)), violations(query("pathPrefix", ""), QueryValidator.FINDINGS));
        assertEquals(List.of(Violation.tooLong("/query/pathPrefix", 1024)), violations(query("pathPrefix", "a".repeat(1025)), QueryValidator.ARTIFACTS));
        assertEquals("a".repeat(1024), QueryValidator.validate(query("pathPrefix", "a".repeat(1024)), QueryValidator.ARTIFACTS).pathPrefix());
        assertEquals(
                "😀".repeat(1024),
                QueryValidator.validate(query("pathPrefix", "😀".repeat(1024)), QueryValidator.ARTIFACTS).pathPrefix());
        assertEquals("%_\\", QueryValidator.validate(query("pathPrefix", "%_\\"), QueryValidator.ARTIFACTS).pathPrefix(), "no wildcard at this layer");
    }

    // ---- every violation at once ---------------------------------------------------------------

    @Test
    void givenSeveralBadParameters_whenValidated_thenEveryViolationIsReportedInTheFixedOrderWithoutTheValues() {
        List<Violation> found = violations(query("limit", "0", "offset", "abc", "sort", "id", "pathPrefix", ""), QueryValidator.FINDINGS);

        assertEquals(
                List.of(
                        new Violation("/query/limit", "validation.out_of_range", Map.of("min", 1, "max", 200)),
                        Violation.expected("/query/offset", "integer"),
                        one("/query/sort", ViolationCode.INVALID_VALUE),
                        one("/query/pathPrefix", ViolationCode.EMPTY)),
                found);
        assertNull(QueryValidator.validate(query(), QueryValidator.FINDINGS).pathPrefix());
    }
}
