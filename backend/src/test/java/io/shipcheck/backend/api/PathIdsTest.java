package io.shipcheck.backend.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Only the canonical spelling of an id, as it stands in the path of the request line, names a resource. */
@Tag("unit")
class PathIdsTest {

    private static final String ID = "0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c11";

    @Test
    void givenAPathWithTheCanonicalId_whenParsed_thenItIsTheId() {
        UUID expected = UUID.fromString(ID);

        assertEquals(Optional.of(expected), PathIds.of("/api/v1/projects/" + ID));
        assertEquals(Optional.of(expected), PathIds.of("/api/v1/runs/" + ID + "/findings"));
        assertEquals(Optional.of(expected), PathIds.of("/api/v1/runs/" + ID + "/artifacts"));
        assertEquals(Optional.of(expected), PathIds.of("api/v1/projects/" + ID + "/runs"));
    }

    @Test
    void givenAnyOtherSpellingOfTheId_whenParsed_thenItNamesNothing() {
        for (String spelling : new String[] {
            ID.toUpperCase(), "%30" + ID.substring(1), ID.replace("-", "%2D"), ID.replace("-", ""), "%7B" + ID + "%7D",
            "{" + ID + "}", "urn:uuid:" + ID, " " + ID, ID + " ", ID + "%20", ID.substring(1), ID + "0", "", "abc"
        }) {
            assertEquals(Optional.empty(), PathIds.of("/api/v1/projects/" + spelling), spelling);
        }
    }

    @Test
    void givenAPathWithADotSegment_whenParsed_thenItIsResourceNotFoundWhereverTheDotSegmentIs() {
        for (String path : new String[] {
            "/api/v1/projects/" + ID + "/../" + ID, "/api/v1/projects/./" + ID, "/api/v1/projects/" + ID + "/..",
            "/api/v1/projects/" + ID + "/.", "/api/v1/runs/%2e/" + ID, "/api/v1/runs/%2E/" + ID, "/api/v1/runs/" + ID + "/%2e%2e/" + ID + "/findings",
            "/api/v1/runs/" + ID + "/.%2e/x", "/api/v1/runs/" + ID + "/%2E./x", "/./api/v1/projects/" + ID, "/../api/v1/projects/" + ID,
            "/api/v1/projects/.", "/api/v1/projects/..", "api/v1/projects/" + ID + "/runs/../.."
        }) {
            ApiException failure = assertThrows(ApiException.class, () -> PathIds.of(path), path);

            assertEquals(ErrorCode.RESOURCE_NOT_FOUND, failure.code(), path);
        }
    }

    @Test
    void givenSegmentsThatOnlyLookLikeDotSegments_whenParsed_thenTheyAreNotDotSegments() {
        UUID expected = UUID.fromString(ID);

        for (String segment : new String[] {"...", ".a", "a.", "%2e%2e%2e", "%2", "%2f", "%252e", "x%2e", "..;x=1", "%2e%20"}) {
            assertEquals(Optional.of(expected), PathIds.of("/api/v1/projects/" + ID + "/runs/" + segment), segment);
        }
    }

    @Test
    void givenAPathWithoutAnIdSegment_whenParsed_thenItNamesNothing() {
        assertEquals(Optional.empty(), PathIds.of("/api/v1/projects"));
        assertEquals(Optional.empty(), PathIds.of("/api/v1"));
        assertEquals(Optional.empty(), PathIds.of("/"));
        assertEquals(Optional.empty(), PathIds.of(""));
    }
}
