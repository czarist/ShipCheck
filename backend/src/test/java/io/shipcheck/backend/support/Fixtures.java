package io.shipcheck.backend.support;

import io.shipcheck.backend.core.Ids;
import io.shipcheck.backend.module.Severity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import tools.jackson.databind.JsonNode;

/**
 * Rows for the tests of the read side. There is no production code that creates a run until B4, so the
 * tests insert what the pipeline will insert, with plain SQL, in the shape the schema allows. Every
 * method opens its own short transaction.
 */
public final class Fixtures {

    private final DataSource dataSource;

    /** Set once the data source has been seen to lead to a test database; every insert and delete asks for it. */
    private volatile boolean verified;

    public Fixtures(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Empties the model (the module rows stay: the application wrote them at start). Like every other method that
     * writes, it refuses to run unless the database is one that a test created ({@link ThrowawayDatabase#PREFIX}),
     * so it can never empty or fill the data of a development database that a test was pointed at by mistake.
     */
    public void reset() {
        requireTestDatabase();
        execute("DELETE FROM project");
    }

    /** Puts the one settings row back to a fresh install (English, AI off, nothing configured), under the same guard. */
    public void resetSettings() {
        requireTestDatabase();
        execute(
                "UPDATE settings SET language = 'en', ai_enabled = false, ai_base_url = NULL, ai_model = NULL,"
                        + " ai_api_key_configured = false, updated_at = now() WHERE id = 1");
    }

    /** Throws unless {@code name} is the name of a database that a test created. */
    static void requireTestDatabase(String name) {
        TestDatabases.requireTestDatabase(name);
    }

    /** Asked before the first write of this instance and remembered: the data source always leads to one database. */
    private void requireTestDatabase() {
        if (verified) {
            return;
        }
        try (Connection connection = dataSource.getConnection()) {
            TestDatabases.requireTestDatabase(connection);
        } catch (SQLException e) {
            throw new IllegalStateException("fixture failed: current_database()", e);
        }
        verified = true;
    }

    public void module(String id, String version) {
        execute(
                "INSERT INTO module (id, version, state, updated_at) VALUES (?, ?, 'ready', now()) "
                        + "ON CONFLICT (id) DO UPDATE SET version = EXCLUDED.version",
                id,
                version);
    }

    public UUID project(String name, String createdAt) {
        return project(Ids.next(), name, createdAt);
    }

    public UUID project(UUID id, String name, String createdAt) {
        execute("INSERT INTO project (id, name, created_at) VALUES (?, ?, ?)", id, name, instant(createdAt));
        return id;
    }

    /** A run of the given status with the times the lifecycle of docs/api.md gives that status. */
    public UUID run(UUID project, String status, String createdAt) {
        UUID id = Ids.next();
        run(id, project, status, createdAt);
        return id;
    }

    public void run(UUID id, UUID project, String status, String createdAt) {
        String phase = status.equals("running") ? "ingesting" : null;
        boolean started = !status.equals("queued");
        boolean finished = status.equals("completed") || status.equals("failed");
        Instant created = Instant.parse(createdAt);
        execute(
                "INSERT INTO analysis_run (id, project_id, status, phase, input_kind, input_path, engine, created_at,"
                        + " started_at, finished_at) VALUES (?, ?, ?, ?, 'folder', '/builds/game', NULL, ?, ?, ?)",
                id,
                project,
                status,
                phase,
                created.atOffset(ZoneOffset.UTC),
                started ? created.plusMillis(60).atOffset(ZoneOffset.UTC) : null,
                finished ? created.plusMillis(2000).atOffset(ZoneOffset.UTC) : null);
    }

    /** Inserts a run exactly as an API {@code Run} example describes it, with the rows that make its counts. */
    public void runLike(JsonNode example) {
        UUID id = UUID.fromString(example.get("id").asString());
        UUID project = UUID.fromString(example.get("projectId").asString());
        execute(
                "INSERT INTO project (id, name, created_at) VALUES (?, 'Starfall', ?) ON CONFLICT (id) DO NOTHING",
                project,
                instant("2026-12-15T14:03:22.418Z"));
        JsonNode input = example.get("input");
        execute(
                "INSERT INTO analysis_run (id, project_id, status, phase, input_kind, input_path, engine, created_at,"
                        + " started_at, finished_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id,
                project,
                example.get("status").asString(),
                text(example.get("phase")),
                input.get("kind").asString(),
                input.get("path").asString(),
                text(example.get("engine")),
                instant(example.get("createdAt").asString()),
                nullableInstant(example.get("startedAt")),
                nullableInstant(example.get("finishedAt")));
        JsonNode summary = example.get("summary");
        artifacts(id, summary.get("artifacts").asInt());
        List<String> severities = new ArrayList<>();
        for (Severity severity : Severity.values()) {
            for (int i = 0; i < summary.get("bySeverity").get(severity.wire()).asInt(); i++) {
                severities.add(severity.wire());
            }
        }
        int ordinal = 0;
        int next = 0;
        for (JsonNode module : example.get("modules")) {
            String moduleId = module.get("moduleId").asString();
            module(moduleId, module.get("version").asString());
            execute(
                    "INSERT INTO run_module (run_id, ordinal, module_id, version, status) VALUES (?, ?, ?, ?, ?)",
                    id,
                    ordinal++,
                    moduleId,
                    module.get("version").asString(),
                    module.get("status").asString());
            for (int i = 0; i < module.get("findings").asInt(); i++) {
                finding(id, moduleId, moduleId + ".example", severities.get(next++), "{}", null, null, null);
            }
        }
    }

    /** {@code count} files {@code file-000000.bin} and so on, sized by their number, in one batch. */
    public void artifacts(UUID run, int count) {
        requireTestDatabase();
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO artifact (id, run_id, path, size_bytes) VALUES (?, ?, ?, ?)")) {
            for (int i = 0; i < count; i++) {
                statement.setObject(1, Ids.next());
                statement.setObject(2, run);
                statement.setString(3, String.format("file-%06d.bin", i));
                statement.setLong(4, i);
                statement.addBatch();
            }
            statement.executeBatch();
        } catch (SQLException e) {
            throw new IllegalStateException("fixture failed: artifacts", e);
        }
    }

    public void artifact(UUID run, String path, long size) {
        execute("INSERT INTO artifact (id, run_id, path, size_bytes) VALUES (?, ?, ?, ?)", Ids.next(), run, path, size);
    }

    public void artifact(UUID id, UUID run, String path, long size) {
        execute("INSERT INTO artifact (id, run_id, path, size_bytes) VALUES (?, ?, ?, ?)", id, run, path, size);
    }

    public void runModule(UUID run, int ordinal, String moduleId, String status) {
        module(moduleId, "0.1.0");
        execute(
                "INSERT INTO run_module (run_id, ordinal, module_id, version, status) VALUES (?, ?, ?, '0.1.0', ?)",
                run,
                ordinal,
                moduleId,
                status);
    }

    public UUID finding(
            UUID run, String moduleId, String code, String severity, String paramsJson, String path, Integer line, String excerpt) {
        UUID id = Ids.next();
        finding(id, run, moduleId, code, severity, paramsJson, path, line, excerpt);
        return id;
    }

    public void finding(
            UUID id,
            UUID run,
            String moduleId,
            String code,
            String severity,
            String paramsJson,
            String path,
            Integer line,
            String excerpt) {
        module(moduleId, "0.1.0");
        execute(
                "INSERT INTO finding (id, run_id, module_id, code, severity, params, path, line, excerpt)"
                        + " VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)",
                id,
                run,
                moduleId,
                code,
                severity,
                paramsJson,
                path,
                line,
                excerpt);
    }

    /** Same as above for a finding with the id of an API example, from its JSON. */
    public void findingLike(JsonNode example) {
        JsonNode location = example.get("location");
        finding(
                UUID.fromString(example.get("id").asString()),
                UUID.fromString(example.get("runId").asString()),
                example.get("moduleId").asString(),
                example.get("code").asString(),
                example.get("severity").asString(),
                example.get("params").toString(),
                text(location.get("path")),
                location.get("line").isNull() ? null : location.get("line").asInt(),
                text(example.get("evidence").get("excerpt")));
    }

    public void execute(String sql, Object... parameters) {
        requireTestDatabase();
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("fixture failed: " + sql, e);
        }
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }

    private static OffsetDateTime instant(String text) {
        return Instant.parse(text).atOffset(ZoneOffset.UTC);
    }

    private static OffsetDateTime nullableInstant(JsonNode node) {
        return node == null || node.isNull() ? null : instant(node.asString());
    }
}
