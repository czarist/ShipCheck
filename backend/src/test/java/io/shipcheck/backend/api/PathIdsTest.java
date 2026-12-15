package io.shipcheck.backend.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
    void givenAPathWithoutAnIdSegment_whenParsed_thenItNamesNothing() {
        assertEquals(Optional.empty(), PathIds.of("/api/v1/projects"));
        assertEquals(Optional.empty(), PathIds.of("/api/v1"));
        assertEquals(Optional.empty(), PathIds.of("/"));
        assertEquals(Optional.empty(), PathIds.of(""));
    }
}
