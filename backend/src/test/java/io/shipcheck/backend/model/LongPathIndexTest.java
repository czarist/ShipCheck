package io.shipcheck.backend.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.shipcheck.backend.model.Views.ArtifactView;
import io.shipcheck.backend.model.Views.FindingView;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;

/**
 * The longest path the contract allows is 1024 code points, and in UTF-8 that is up to 4096 bytes, more than a
 * btree entry can hold (about 2.7 KB). A path of high-entropy supplementary characters (four bytes each, nothing
 * a compressor can shrink) goes through every index that has a path in it, the unique one and the ones that
 * serve the sort orders, and comes back in code point order.
 */
@Tag("integration")
class LongPathIndexTest {

    private static final int LONGEST = 1024;
    private static final String RUN_CREATED = "2026-12-15T10:00:00.000Z";

    private static ThrowawayDatabase db;
    private static UUID run;
    private static ArtifactRepository artifacts;
    private static FindingRepository findings;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
        UUID project = db.fixtures().project("Starfall", RUN_CREATED);
        run = db.fixtures().run(project, "queued", RUN_CREATED);
        artifacts = new ArtifactRepository(db.transactions());
        findings = new FindingRepository(db.transactions());
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    /** {@code length} code points between U+10000 and U+10FFFF, from a fixed seed, so every run is the same. */
    private static String supplementary(long seed, int length) {
        Random random = new Random(seed);
        int[] codePoints = new int[length];
        for (int i = 0; i < length; i++) {
            codePoints[i] = 0x10000 + random.nextInt(0x10FFFF - 0x10000 + 1);
        }
        return new String(codePoints, 0, length);
    }

    /** The same text with the code point at {@code index} replaced by another one. */
    private static String withCodePoint(String text, int index, int codePoint) {
        int[] codePoints = text.codePoints().toArray();
        codePoints[index] = codePoint;
        return new String(codePoints, 0, codePoints.length);
    }

    private static final Comparator<String> BY_CODE_POINT = (a, b) -> Arrays.compare(a.codePoints().toArray(), b.codePoints().toArray());

    @Test
    void givenThePremise_whenAPathOfTheLongestLengthIsMeasured_thenItIsFarOverTheSizeOfABtreeEntry() {
        String path = supplementary(1, LONGEST);

        assertEquals(LONGEST, path.codePointCount(0, path.length()));
        assertEquals(4 * LONGEST, path.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }

    @Test
    void givenArtifactsWithTheLongestPaths_whenTheyAreStored_thenTheyAreUniqueAndListedInCodePointOrder() throws SQLException {
        String base = supplementary(2, LONGEST);
        // the same first 600 code points as base, a different tail: only a comparison of the whole path tells them apart
        String sameHead = withCodePoint(base, LONGEST - 1, 0x10FFFF);
        String sameHeadAndMiddle = withCodePoint(base, 700, 0x10000);
        String other = supplementary(3, LONGEST);
        String shortOne = "Data/level1.bin";
        String bmpAfterSupplementary = "�" + "x";
        List<String> paths = List.of(base, sameHead, sameHeadAndMiddle, other, shortOne, bmpAfterSupplementary);
        assertEquals(paths.size(), new HashSet<>(paths).size());
        for (String path : paths) {
            db.fixtures().artifact(run, path, path.length());
        }

        assertUniqueViolation("artifact_path_once", () -> db.fixtures().artifact(run, base, 1));
        assertEquals(paths.size(), db.count("SELECT count(*) FROM artifact WHERE run_id = ?", run));

        List<String> expected = paths.stream().sorted(BY_CODE_POINT).toList();
        assertEquals(expected, artifactPaths("path"));
        assertEquals(expected.reversed(), artifactPaths("-path"));
        // a prefix filter on the whole of a long path finds exactly that path (and not the one that differs in the tail)
        ListQuery filter = new ListQuery(50, 0, "path", List.of(), List.of(), List.of(), base);
        assertEquals(List.of(base), artifacts.list(run, filter).orElseThrow().items().stream().map(ArtifactView::path).toList());
        // and a prefix of the first 300 code points finds the three that share it
        String head = new String(base.codePoints().limit(300).toArray(), 0, 300);
        ListQuery headFilter = new ListQuery(50, 0, "path", List.of(), List.of(), List.of(), head);
        assertEquals(
                paths.stream().filter(path -> path.startsWith(head)).sorted(BY_CODE_POINT).toList(),
                artifacts.list(run, headFilter).orElseThrow().items().stream().map(ArtifactView::path).toList());
        // the size orders do not have a path in the key
        assertEquals(paths.size(), artifacts.list(run, new ListQuery(50, 0, "sizeBytes", List.of(), List.of(), List.of(), null)).orElseThrow().total());
    }

    private static List<String> artifactPaths(String sort) {
        return artifacts.list(run, new ListQuery(50, 0, sort, List.of(), List.of(), List.of(), null)).orElseThrow().items().stream()
                .map(ArtifactView::path)
                .collect(Collectors.toList());
    }

    @Test
    void givenFindingsWithTheLongestPaths_whenTheyAreStored_thenEverySortOrderReturnsThemInCodePointOrder() {
        String base = supplementary(4, LONGEST);
        String sameHead = withCodePoint(base, LONGEST - 1, 0x10FFFF);
        String sameHeadAndMiddle = withCodePoint(base, 700, 0x10000);
        String other = supplementary(5, LONGEST);
        List<String> paths = new ArrayList<>(List.of(base, sameHead, sameHeadAndMiddle, other, "Data/level1.bin"));
        for (String path : paths) {
            db.fixtures().finding(run, "core", "core.entry_skipped", "low", "{}", path, 3, null);
        }
        // one without a path sorts first in ascending order and last in descending order, whatever it is compared with
        db.fixtures().finding(run, "core", "core.entry_skipped", "low", "{}", null, null, null);

        List<String> sorted = paths.stream().sorted(BY_CODE_POINT).toList();
        List<String> ascending = new ArrayList<>(sorted);
        ascending.addFirst(null);
        List<String> descending = new ArrayList<>(sorted.reversed());
        descending.addLast(null);

        assertEquals(ascending, findingPaths("path"));
        assertEquals(descending, findingPaths("-path"));
        // the severity orders carry the path after the code, with the same tie rules
        assertEquals(ascending, findingPaths("severity"));
        assertEquals(ascending, findingPaths("-severity"));
        assertEquals(6, findingPaths("code").size());
        assertEquals(6, findingPaths("-code").size());
        // the filter on the whole long path
        ListQuery filter = new ListQuery(50, 0, "path", List.of(), List.of(), List.of(), base);
        assertEquals(List.of(base), findings.list(run, filter).orElseThrow().items().stream().map(item -> item.location().path()).toList());
    }

    private static List<String> findingPaths(String sort) {
        List<String> found = new ArrayList<>();
        for (FindingView item : findings.list(run, new ListQuery(50, 0, sort, List.of(), List.of(), List.of(), null)).orElseThrow().items()) {
            found.add(item.location().path());
        }
        return found;
    }

    /** The insert is refused by the unique index of that name (SQLState 23505). */
    private static void assertUniqueViolation(String constraint, Runnable insert) {
        IllegalStateException refused = assertThrows(IllegalStateException.class, insert::run);
        PSQLException cause = (PSQLException) refused.getCause();
        assertEquals("23505", cause.getSQLState());
        assertEquals(constraint, cause.getServerErrorMessage().getConstraint());
    }
}
