package io.shipcheck.backend.model;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.support.ThrowawayDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The orders of docs/api.md "Lists" are index orders: with sequential scans and sorts switched off, the planner
 * can only answer each ordered query from the index made for it, and says which one. A change of an
 * {@code ORDER BY} in a repository, or of an index in the migration, that breaks the pairing fails here.
 */
@Tag("integration")
class ListIndexesTest {

    private static final String RUN = "'018f0000-0000-7000-8000-00000000000b'";

    private static ThrowawayDatabase db;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    /** The plan of {@code sql} when the only way to order is an index. */
    private static String plan(String sql) throws SQLException {
        try (Connection connection = db.dataSource().getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("SET enable_seqscan = off");
            statement.execute("SET enable_sort = off");
            List<String> lines = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery("EXPLAIN " + sql)) {
                while (rows.next()) {
                    lines.add(rows.getString(1));
                }
            }
            return String.join("\n", lines);
        }
    }

    /** A node of the plan that sorts everything it receives (an incremental sort has its own name). */
    private static final Pattern FULL_SORT = Pattern.compile("(?m)^\\s*(->\\s+)?Sort\\s+\\(cost");

    /** The index gives the whole order: the plan has no sort step of any kind. */
    private static void assertServedBy(String index, String sql) throws SQLException {
        String plan = plan(sql);
        assertTrue(plan.contains(index), index + " must serve\n" + sql + "\nbut the plan is\n" + plan);
        assertFalse(plan.contains("Sort"), "no sort step for\n" + sql + "\n" + plan);
    }

    /**
     * The index gives the order of the 256-code-point key of the path, and an incremental sort finishes it inside
     * each group of equal keys; there is no sort of the whole result.
     */
    private static void assertServedByTheKey(String index, String sql) throws SQLException {
        String plan = plan(sql);
        assertTrue(plan.contains(index), index + " must serve\n" + sql + "\nbut the plan is\n" + plan);
        assertTrue(plan.contains("Incremental Sort"), "the ties of the key are an incremental sort for\n" + sql + "\n" + plan);
        assertFalse(FULL_SORT.matcher(plan).find(), "no sort of everything for\n" + sql + "\n" + plan);
    }

    @Test
    void givenTheSortsOfFindings_whenPlanned_thenEachOneIsServedByItsOwnIndex() throws SQLException {
        Map<String, String> exact = Map.of(
                "code", "finding_run_code",
                "-code", "finding_run_code_desc");
        Map<String, String> byKey = Map.of(
                "-severity", "finding_run_severity_desc",
                "severity", "finding_run_severity_asc",
                "path", "finding_run_path",
                "-path", "finding_run_path_desc");

        for (Map.Entry<String, String> sort : exact.entrySet()) {
            assertServedBy(
                    sort.getValue(),
                    "SELECT id FROM finding WHERE run_id = " + RUN + " ORDER BY " + FindingRepository.orderBy(sort.getKey()) + " LIMIT 50");
        }
        for (Map.Entry<String, String> sort : byKey.entrySet()) {
            assertServedByTheKey(
                    sort.getValue(),
                    "SELECT id FROM finding WHERE run_id = " + RUN + " ORDER BY " + FindingRepository.orderBy(sort.getKey()) + " LIMIT 50");
        }
    }

    @Test
    void givenTheSortsOfArtifacts_whenPlanned_thenEachOneIsServedByItsOwnIndex() throws SQLException {
        for (String sort : new String[] {"path", "-path"}) {
            assertServedByTheKey(
                    "artifact_path_once",
                    "SELECT id FROM artifact WHERE run_id = " + RUN + " ORDER BY " + ArtifactRepository.orderBy(sort) + " LIMIT 50");
        }
        Map<String, String> exact = Map.of(
                "sizeBytes", "artifact_run_size",
                "-sizeBytes", "artifact_run_size_desc");
        for (Map.Entry<String, String> sort : exact.entrySet()) {
            assertServedBy(
                    sort.getValue(),
                    "SELECT id FROM artifact WHERE run_id = " + RUN + " ORDER BY " + ArtifactRepository.orderBy(sort.getKey()) + " LIMIT 50");
        }
    }

    @Test
    void givenTheListOfRunsOfAProject_whenPlanned_thenTheProjectIndexServesNewestFirst() throws SQLException {
        assertServedBy(
                "analysis_run_project_created",
                "SELECT id FROM analysis_run WHERE project_id = " + RUN + " ORDER BY created_at DESC, id LIMIT 50");
    }

    @Test
    void givenTheDefaultAndTheNameSortOfProjects_whenPlanned_thenTheirIndexesServeThemWithoutSorting() throws SQLException {
        assertServedBy("project_created", "SELECT id FROM project ORDER BY " + ProjectRepository.orderBy("-createdAt") + " LIMIT 50");
        assertServedBy("project_name", "SELECT id FROM project ORDER BY " + ProjectRepository.orderBy("name") + " LIMIT 50");
    }

    @Test
    void givenTheOtherSortsOfProjects_whenPlanned_thenTheyStillWalkAnIndexAndOnlyBreakTiesWithAnIncrementalSort() throws SQLException {
        assertTrue(plan("SELECT id FROM project ORDER BY " + ProjectRepository.orderBy("createdAt") + " LIMIT 50").contains("project_created"));
        assertTrue(plan("SELECT id FROM project ORDER BY " + ProjectRepository.orderBy("-name") + " LIMIT 50").contains("project_name"));
    }

    @Test
    void givenThePathPrefixFilter_whenPlanned_thenTheRunsRowsAreReadThroughAnIndexAndThePrefixIsAFilter() throws SQLException {
        String plan = plan("SELECT id FROM artifact WHERE run_id = " + RUN + " AND path LIKE 'Data/%' ESCAPE '\\' ORDER BY "
                + ArtifactRepository.orderBy("path"));

        assertTrue(plan.contains("artifact_path_once"), plan);
        assertTrue(plan.contains("Index Cond: (run_id = "), plan);
        // no index range is promised for a prefix (a whole path does not fit in an index entry)
        assertTrue(plan.contains("Filter: (path ~~ 'Data/%'::text)"), plan);
    }
}
