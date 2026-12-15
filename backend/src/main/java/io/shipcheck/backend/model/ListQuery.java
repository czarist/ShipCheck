package io.shipcheck.backend.model;

import java.util.List;

/**
 * A validated list request (docs/api.md, "Lists: paging, sorting, filters"). {@code sort} is one of the closed
 * set of the operation, {@code null} for an operation without a sort parameter; a filter is empty when absent.
 * Built by the query validator of the API layer, so the repositories only ever see valid values.
 */
public record ListQuery(
        int limit,
        int offset,
        String sort,
        List<String> severities,
        List<String> moduleIds,
        List<String> codes,
        String pathPrefix) {

    public ListQuery {
        severities = List.copyOf(severities);
        moduleIds = List.copyOf(moduleIds);
        codes = List.copyOf(codes);
    }

    /** Paging only. */
    public static ListQuery page(int limit, int offset) {
        return new ListQuery(limit, offset, null, List.of(), List.of(), List.of(), null);
    }
}
