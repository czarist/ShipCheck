package io.shipcheck.backend.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.support.ThrowawayDatabase;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;

/**
 * V2 (the core model) against a real PostgreSQL: it applies on top of the baseline, every rule of the lifecycle
 * and of the formats is a constraint of the table that rejects a bad row (the application cannot forget one),
 * what a project or a run owns goes with it, and the text columns compare by code point.
 */
@Tag("integration")
class CoreModelMigrationTest {

    private static final String P = "'018f0000-0000-7000-8000-00000000000a'";
    private static final String R = "'018f0000-0000-7000-8000-00000000000b'";

    private static ThrowawayDatabase db;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    @BeforeEach
    void emptyTables() throws SQLException {
        db.execute("DELETE FROM project");
        db.execute("DELETE FROM module");
    }

    // ---- helpers -------------------------------------------------------------------------------

    /** A run row as raw SQL literals, so a test can break exactly one rule. */
    private record Run(String status, String phase, String kind, String path, String engine, String started, String finished) {

        static Run queued() {
            return new Run("'queued'", "NULL", "'folder'", "'/builds/game'", "NULL", "NULL", "NULL");
        }

        static Run running() {
            return new Run("'running'", "'ingesting'", "'folder'", "'/builds/game'", "NULL", "now()", "NULL");
        }

        static Run completed() {
            return new Run("'completed'", "NULL", "'zip'", "'/builds/game.zip'", "'generic'", "now()", "now()");
        }

        static Run failed() {
            return new Run("'failed'", "NULL", "'folder'", "'/builds/game'", "NULL", "NULL", "now()");
        }

        Run status(String value) {
            return new Run(value, phase, kind, path, engine, started, finished);
        }

        Run phase(String value) {
            return new Run(status, value, kind, path, engine, started, finished);
        }

        Run kind(String value) {
            return new Run(status, phase, value, path, engine, started, finished);
        }

        Run path(String value) {
            return new Run(status, phase, kind, value, engine, started, finished);
        }

        Run engine(String value) {
            return new Run(status, phase, kind, path, value, started, finished);
        }

        Run started(String value) {
            return new Run(status, phase, kind, path, engine, value, finished);
        }

        Run finished(String value) {
            return new Run(status, phase, kind, path, engine, started, value);
        }

        String insert(String id) {
            return "INSERT INTO analysis_run (id, project_id, status, phase, input_kind, input_path, engine, created_at,"
                    + " started_at, finished_at) VALUES (" + id + ", " + P + ", " + status + ", " + phase + ", " + kind
                    + ", " + path + ", " + engine + ", now(), " + started + ", " + finished + ")";
        }
    }

    private static String repeat(char c, int times) {
        return "'" + String.valueOf(c).repeat(times) + "'";
    }

    private void project() throws SQLException {
        db.execute("INSERT INTO project (id, name, created_at) VALUES (" + P + ", 'Starfall', now())");
    }

    private void run(Run run) throws SQLException {
        project();
        db.execute(run.insert(R));
    }

    private void module(String id) throws SQLException {
        db.execute("INSERT INTO module (id, version, state, updated_at) VALUES ('" + id + "', '0.1.0', 'ready', now())");
    }

    private static String findingSql(String module, String code, String severity, String params, String path, String line, String excerpt) {
        return "INSERT INTO finding (id, run_id, module_id, code, severity, params, path, line, excerpt) VALUES"
                + " (gen_random_uuid(), " + R + ", '" + module + "', " + code + ", " + severity + ", " + params + "::jsonb, "
                + path + ", " + line + ", " + excerpt + ")";
    }

    private static String finding(String code, String severity, String params, String path, String line, String excerpt) {
        return findingSql("core", code, severity, params, path, line, excerpt);
    }

    private static String goodFinding() {
        return finding("'core.entry_skipped'", "'high'", "'{}'", "NULL", "NULL", "NULL");
    }

    /** The statement is refused with this SQLSTATE, by one of these constraints (when named). */
    private void rejects(String sql, String sqlState, String... constraints) {
        SQLException e = assertThrows(SQLException.class, () -> db.execute(sql), sql);
        assertEquals(sqlState, e.getSQLState(), sql + " -> " + e.getMessage());
        if (constraints.length > 0) {
            String constraint = ((PSQLException) e).getServerErrorMessage().getConstraint();
            assertTrue(Arrays.asList(constraints).contains(constraint), sql + " -> " + constraint);
        }
    }

    private void rejectsCheck(String sql, String... constraints) {
        rejects(sql, "23514", constraints);
    }

    // ---- the migration -------------------------------------------------------------------------

    @Test
    void givenAnEmptyDatabase_whenMigrated_thenTheBaselineAndTheCoreModelAreAppliedAndValid() {
        MigrationInfo[] applied = db.flyway().info().applied();

        assertEquals(List.of("1", "2", "3", "4", "5", "6"), Arrays.stream(applied).map(info -> info.getVersion().getVersion()).toList());
        assertEquals(0, db.flyway().migrate().migrationsExecuted, "a second run applies nothing");
        db.flyway().validate();
    }

    /**
     * path_digest is declared IMMUTABLE and left(path, 256) counts characters: both are right only in a UTF8
     * database, so the migration refuses any other (F3) instead of leaving it to a convention, and creates nothing.
     */
    @Test
    void givenADatabaseThatIsNotUtf8_whenTheCoreModelIsMigrated_thenItStopsNamingTheEncodingAndCreatesNothing() throws SQLException {
        for (String encoding : List.of("LATIN1", "SQL_ASCII")) {
            try (ThrowawayDatabase other = ThrowawayDatabase.createEmptyWithEncoding(encoding)) {
                assertEquals(encoding, other.scalar("SELECT pg_encoding_to_char(encoding) FROM pg_database WHERE datname = current_database()"));

                FlywayException failure = assertThrows(FlywayException.class, () -> other.flyway().migrate(), encoding);

                assertTrue(
                        failure.getMessage().contains("ShipCheck needs a database with encoding UTF8, this one has " + encoding),
                        failure.getMessage());
                assertEquals(0, other.count("SELECT count(*) FROM pg_proc WHERE proname = 'path_digest'"), encoding);
                assertEquals(
                        0,
                        other.count("SELECT count(*) FROM information_schema.tables WHERE table_name IN ('module', 'project', 'artifact')"),
                        encoding);
            }
        }
    }

    @Test
    void givenTheMigration_whenTheCatalogueIsRead_thenEveryTableAndNamedIndexExists() throws SQLException {
        Set<String> tables = new TreeSet<>(db.column("SELECT tablename FROM pg_tables WHERE schemaname = 'public'"));
        Set<String> indexes = new TreeSet<>(db.column("SELECT indexname FROM pg_indexes WHERE schemaname = 'public'"));

        assertTrue(tables.containsAll(Set.of("module", "project", "analysis_run", "run_module", "artifact", "finding")), tables.toString());
        assertTrue(
                indexes.containsAll(Set.of(
                        "analysis_run_project_created", "analysis_run_active", "analysis_run_queue",
                        "project_created", "project_name", "run_module_module",
                        "artifact_run_size", "artifact_run_size_desc", "artifact_path_once",
                        "finding_run_severity_desc", "finding_run_severity_asc", "finding_run_code", "finding_run_code_desc",
                        "finding_run_module", "finding_run_path", "finding_run_path_desc", "finding_module")),
                indexes.toString());
    }

    // ---- module and project --------------------------------------------------------------------

    @Test
    void givenAModuleRow_whenItBreaksAFormat_thenTheTableRefusesIt() throws SQLException {
        module("core");

        rejectsCheck("INSERT INTO module VALUES ('Core', '0.1.0', 'ready', now())", "module_id_format");
        rejectsCheck("INSERT INTO module VALUES ('1core', '0.1.0', 'ready', now())", "module_id_format");
        rejectsCheck("INSERT INTO module VALUES (" + repeat('a', 41) + ", '0.1.0', 'ready', now())", "module_id_format");
        rejectsCheck("INSERT INTO module VALUES ('x', '0.1', 'ready', now())", "module_version_format");
        rejectsCheck("INSERT INTO module VALUES ('x', '0.1.0-rc1', 'ready', now())", "module_version_format");
        rejectsCheck("INSERT INTO module VALUES ('x', '0.1.0', 'broken', now())", "module_state_known");
        rejects("INSERT INTO module VALUES ('core', '0.1.0', 'ready', now())", "23505", "module_pkey");
        db.execute("INSERT INTO module VALUES (" + repeat('a', 40) + ", '10.20.30', 'unavailable', now())");
    }

    @Test
    void givenAProjectName_whenItIsEmptyOrTooLong_thenTheTableRefusesIt() throws SQLException {
        rejectsCheck("INSERT INTO project VALUES (gen_random_uuid(), '', now())", "project_name_length");
        rejectsCheck("INSERT INTO project VALUES (gen_random_uuid(), " + repeat('x', 121) + ", now())", "project_name_length");
        db.execute("INSERT INTO project VALUES (gen_random_uuid(), " + repeat('x', 120) + ", now())");
        db.execute("INSERT INTO project VALUES (gen_random_uuid(), '" + "🎮".repeat(120) + "', now())");
        rejectsCheck("INSERT INTO project VALUES (gen_random_uuid(), '" + "🎮".repeat(121) + "', now())", "project_name_length");
    }

    // ---- the lifecycle of a run ----------------------------------------------------------------

    @Test
    void givenTheFourStatuses_whenARunHasTheTimesOfItsLifecycle_thenTheTableAcceptsIt() throws SQLException {
        project();

        db.execute(Run.queued().insert("gen_random_uuid()"));
        db.execute(Run.running().insert("gen_random_uuid()"));
        db.execute(Run.running().phase("'analyzing'").insert("gen_random_uuid()"));
        db.execute(Run.completed().insert("gen_random_uuid()"));
        db.execute(Run.failed().insert("gen_random_uuid()"));
        db.execute(Run.failed().started("now()").insert("gen_random_uuid()"));

        assertEquals(6, db.count("SELECT count(*) FROM analysis_run"));
    }

    @Test
    void givenARunThatBreaksAFormat_whenInserted_thenTheTableRefusesIt() throws SQLException {
        project();

        rejectsCheck(Run.queued().status("'paused'").insert(R), "run_status_known");
        rejectsCheck(Run.running().phase("'waiting'").insert(R), "run_phase_known");
        rejectsCheck(Run.queued().kind("'tar'").insert(R), "run_input_kind_known");
        rejectsCheck(Run.queued().path("''").insert(R), "run_input_path_length");
        rejectsCheck(Run.queued().path(repeat('p', 4097)).insert(R), "run_input_path_length");
        rejectsCheck(Run.queued().engine("'Generic Engine'").insert(R), "run_engine_format");
        db.execute(Run.queued().path(repeat('p', 4096)).insert(R));
        rejects(Run.queued().insert(R), "23505", "analysis_run_pkey");
    }

    @Test
    void givenARunThatBreaksTheLifecycle_whenInserted_thenTheTableRefusesIt() throws SQLException {
        project();

        rejectsCheck(Run.running().phase("NULL").insert(R), "run_phase_only_while_running");
        rejectsCheck(Run.completed().phase("'ingesting'").insert(R), "run_phase_only_while_running");
        rejectsCheck(Run.queued().phase("'ingesting'").insert(R), "run_phase_only_while_running");
        rejectsCheck(Run.queued().started("now()").insert(R), "run_queued_has_no_times");
        rejectsCheck(Run.queued().finished("now()").insert(R), "run_queued_has_no_times", "run_finished_only_when_terminal");
        rejectsCheck(Run.running().started("NULL").insert(R), "run_running_has_started");
        rejectsCheck(Run.running().finished("now()").insert(R), "run_running_has_started", "run_finished_only_when_terminal");
        rejectsCheck(Run.completed().started("NULL").insert(R), "run_completed_has_started");
        rejectsCheck(Run.completed().finished("NULL").insert(R), "run_finished_only_when_terminal");
        rejectsCheck(Run.failed().finished("NULL").insert(R), "run_finished_only_when_terminal");
        rejects(Run.queued().insert("'018f0000-0000-7000-8000-0000000000ff'").replace(P, "'018f0000-0000-7000-8000-0000000000fe'"), "23503", "analysis_run_project_id_fkey");
    }

    @Test
    void givenARun_whenItsStatusIsUpdatedAgainstTheLifecycle_thenTheTableRefusesIt() throws SQLException {
        run(Run.queued());

        rejectsCheck("UPDATE analysis_run SET status = 'running' WHERE id = " + R, "run_phase_only_while_running", "run_running_has_started");
        db.execute("UPDATE analysis_run SET status = 'running', phase = 'ingesting', started_at = now() WHERE id = " + R);
        rejectsCheck("UPDATE analysis_run SET status = 'completed' WHERE id = " + R, "run_phase_only_while_running", "run_finished_only_when_terminal");
        db.execute("UPDATE analysis_run SET status = 'completed', phase = NULL, finished_at = now() WHERE id = " + R);
        assertEquals("completed", db.scalar("SELECT status FROM analysis_run WHERE id = " + R));
    }

    // ---- run_module ----------------------------------------------------------------------------

    @Test
    void givenRunModuleRows_whenTheyBreakARule_thenTheTableRefusesThem() throws SQLException {
        run(Run.queued());
        module("core");
        module("other");
        String insert = "INSERT INTO run_module (run_id, ordinal, module_id, version, status) VALUES (" + R + ", ";

        db.execute(insert + "0, 'core', '0.1.0', 'running')");
        rejectsCheck(insert + "-1, 'other', '0.1.0', 'running')", "run_module_ordinal");
        rejectsCheck(insert + "1, 'other', '0.1', 'running')", "run_module_version_format");
        rejectsCheck(insert + "1, 'other', '0.1.0', 'paused')", "run_module_status_known");
        rejects(insert + "1, 'core', '0.1.0', 'running')", "23505", "run_module_once");
        rejects(insert + "0, 'other', '0.1.0', 'running')", "23505", "run_module_pkey");
        rejects(insert + "1, 'unknown', '0.1.0', 'running')", "23503", "run_module_module_id_fkey");
        for (String status : List.of("running", "completed", "skipped", "failed")) {
            db.execute("UPDATE run_module SET status = '" + status + "' WHERE ordinal = 0");
        }
    }

    // ---- artifact ------------------------------------------------------------------------------

    @Test
    void givenArtifactRows_whenTheyBreakARule_thenTheTableRefusesThem() throws SQLException {
        run(Run.queued());
        String insert = "INSERT INTO artifact (id, run_id, path, size_bytes) VALUES (gen_random_uuid(), " + R + ", ";

        db.execute(insert + "'Data/level1.bin', 0)");
        db.execute(insert + repeat('a', 1024) + ", 9223372036854775807)");
        rejectsCheck(insert + "'', 1)", "artifact_path_length");
        rejectsCheck(insert + repeat('a', 1025) + ", 1)", "artifact_path_length");
        rejectsCheck(insert + "'x', -1)", "artifact_size_not_negative");
        rejects(insert + "'Data/level1.bin', 5)", "23505", "artifact_path_once");
        rejects(insert.replace(R, "'018f0000-0000-7000-8000-0000000000fd'") + "'y', 1)", "23503", "artifact_run_id_fkey");
        db.execute(insert + "'data/level1.bin', 5)");
    }

    // ---- finding -------------------------------------------------------------------------------

    @Test
    void givenFindingRows_whenTheyBreakAFormat_thenTheTableRefusesThem() throws SQLException {
        run(Run.queued());
        module("core");

        db.execute(goodFinding());
        db.execute(finding("'core.run_failed'", "'critical'", "'{\"cause\":\"internal\"}'", "''", "1", repeat('e', 500)));
        db.execute(finding("'core.a.b'", "'info'", "'{}'", repeat('p', 1024), "2147483647", "NULL"));
        rejectsCheck(finding("'core.Bad'", "'high'", "'{}'", "NULL", "NULL", "NULL"), "finding_code_format");
        rejectsCheck(finding("'core.a.b.c'", "'high'", "'{}'", "NULL", "NULL", "NULL"), "finding_code_format");
        rejectsCheck(finding("'core.'", "'high'", "'{}'", "NULL", "NULL", "NULL"), "finding_code_format");
        rejectsCheck(finding("'core." + "a".repeat(96) + "'", "'high'", "'{}'", "NULL", "NULL", "NULL"), "finding_code_format");
        rejectsCheck(finding("'other.entry'", "'high'", "'{}'", "NULL", "NULL", "NULL"), "finding_code_in_namespace");
        rejectsCheck(finding("'core.x'", "'urgent'", "'{}'", "NULL", "NULL", "NULL"), "finding_severity_known");
        rejectsCheck(finding("'core.x'", "'high'", "'[]'", "NULL", "NULL", "NULL"), "finding_params_object");
        rejectsCheck(finding("'core.x'", "'high'", "'\"text\"'", "NULL", "NULL", "NULL"), "finding_params_object");
        rejectsCheck(finding("'core.x'", "'high'", "'null'", "NULL", "NULL", "NULL"), "finding_params_object");
        rejectsCheck(finding("'core.x'", "'high'", "'{}'", repeat('p', 1025), "NULL", "NULL"), "finding_path_length");
        rejectsCheck(finding("'core.x'", "'high'", "'{}'", "NULL", "0", "NULL"), "finding_line_from_one");
        rejectsCheck(finding("'core.x'", "'high'", "'{}'", "NULL", "-3", "NULL"), "finding_line_from_one");
        rejectsCheck(finding("'core.x'", "'high'", "'{}'", "NULL", "NULL", repeat('e', 501)), "finding_excerpt_length");
        rejects(findingSql("missing", "'missing.x'", "'high'", "'{}'", "NULL", "NULL", "NULL"), "23503", "finding_module_id_fkey");
        assertEquals(3, db.count("SELECT count(*) FROM finding"));
    }

    @Test
    void givenAFinding_whenItsSeverityIsStored_thenTheRankIsGeneratedAndCannotBeWritten() throws SQLException {
        run(Run.queued());
        module("core");
        for (String severity : List.of("critical", "high", "medium", "low", "info")) {
            db.execute(finding("'core.x'", "'" + severity + "'", "'{}'", "NULL", "NULL", "NULL"));
        }

        assertEquals(
                List.of("critical:4", "high:3", "medium:2", "low:1", "info:0"),
                db.column("SELECT severity || ':' || severity_rank FROM finding ORDER BY severity_rank DESC"));
        rejects(
                "INSERT INTO finding (id, run_id, module_id, code, severity, severity_rank) VALUES (gen_random_uuid(), "
                        + R + ", 'core', 'core.x', 'high', 0)",
                "428C9");
    }

    @Test
    void givenParams_whenStored_thenTheyAreJsonbWithAnyScalarOrListMember() throws SQLException {
        run(Run.queued());
        module("core");

        db.execute(finding("'core.x'", "'low'", "'{\"keptPerCode\":1000,\"dropped\":4210,\"findingCode\":\"core.entry_skipped\",\"list\":[1,2]}'", "NULL", "NULL", "NULL"));

        assertEquals("1000", db.scalar("SELECT params->>'keptPerCode' FROM finding"));
        assertEquals("[1, 2]", db.scalar("SELECT (params->'list')::text FROM finding"));
    }

    // ---- ownership and cascades ----------------------------------------------------------------

    @Test
    void givenAProjectWithARunAndItsRows_whenTheProjectIsDeleted_thenEverythingItOwnsGoesAndTheModuleStays() throws SQLException {
        run(Run.completed());
        module("core");
        db.execute("INSERT INTO run_module VALUES (" + R + ", 0, 'core', '0.1.0', 'completed')");
        db.execute("INSERT INTO artifact VALUES (gen_random_uuid(), " + R + ", 'a', 1)");
        db.execute(goodFinding());

        db.execute("DELETE FROM project WHERE id = " + P);

        for (String table : List.of("analysis_run", "run_module", "artifact", "finding")) {
            assertEquals(0, db.count("SELECT count(*) FROM " + table), table);
        }
        assertEquals(1, db.count("SELECT count(*) FROM module"));
    }

    @Test
    void givenARunWithItsRows_whenTheRunIsDeleted_thenItsRowsGoAndTheProjectStays() throws SQLException {
        run(Run.failed());
        module("core");
        db.execute("INSERT INTO run_module VALUES (" + R + ", 0, 'core', '0.1.0', 'failed')");
        db.execute("INSERT INTO artifact VALUES (gen_random_uuid(), " + R + ", 'a', 1)");
        db.execute(goodFinding());

        db.execute("DELETE FROM analysis_run WHERE id = " + R);

        for (String table : List.of("run_module", "artifact", "finding")) {
            assertEquals(0, db.count("SELECT count(*) FROM " + table), table);
        }
        assertEquals(1, db.count("SELECT count(*) FROM project"));
    }

    @Test
    void givenAModuleThatARunUses_whenTheModuleIsDeleted_thenItIsRefused() throws SQLException {
        run(Run.completed());
        module("core");
        db.execute(goodFinding());

        rejects("DELETE FROM module WHERE id = 'core'", "23503", "finding_module_id_fkey");
    }

    // ---- text and time -------------------------------------------------------------------------

    @Test
    void givenPathsAndNamesAndCodes_whenSorted_thenTheOrderIsByCodePointNotByLocale() throws SQLException {
        run(Run.queued());
        module("core");
        for (String path : List.of("z", "é", "Z", "a", "🎮", "B", "_", "a/b", "a.b")) {
            db.execute("INSERT INTO artifact VALUES (gen_random_uuid(), " + R + ", ?, 1)", path);
        }
        for (String name : List.of("b", "A", "é", "a")) {
            db.execute("INSERT INTO project VALUES (gen_random_uuid(), ?, now())", name);
        }

        assertEquals(
                List.of("B", "Z", "_", "a", "a.b", "a/b", "z", "é", "🎮"),
                db.column("SELECT path FROM artifact ORDER BY path"));
        assertEquals(
                List.of("A", "a", "b", "é"),
                db.column("SELECT name FROM project WHERE name <> 'Starfall' ORDER BY name"));
        assertEquals(
                List.of("a/b", "a.b"),
                db.column("SELECT path FROM artifact WHERE path LIKE 'a%' AND path > 'a' ORDER BY path DESC"));
    }

    @Test
    void givenATextWithNul_whenStored_thenTheDatabaseRefusesItSoNoPathHasOne() {
        SQLException e = assertThrows(
                SQLException.class, () -> db.execute("INSERT INTO project VALUES (gen_random_uuid(), ?, now())", "a\u0000b"));

        assertEquals("22021", e.getSQLState(), e.getMessage());
    }

    @Test
    void givenATimestamp_whenStored_thenItKeepsMilliseconds() throws SQLException {
        db.execute("INSERT INTO project VALUES (gen_random_uuid(), 'p', '2026-12-15T14:03:22.418999Z')");

        assertEquals(
                "2026-12-15T14:03:22.419",
                db.scalar("SELECT to_char(created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.MS') FROM project"));
    }
}
