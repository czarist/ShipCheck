package io.shipcheck.backend.model;

import io.shipcheck.backend.model.Views.InputView;
import io.shipcheck.backend.model.Views.ModuleRunView;
import io.shipcheck.backend.model.Views.RunView;
import io.shipcheck.backend.model.Views.SummaryView;
import io.shipcheck.backend.module.Severity;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Builds the {@code Run} of docs/api.md for one or many runs with a fixed number of queries: the rows,
 * then the modules, the artifact counts, the finding counts per module and the finding counts per
 * severity. The counts are derived at read time, so they are always the ones of the rows that exist and
 * a running run's {@code summary} grows as its findings are stored. The caller's connection decides
 * the snapshot, so the pieces of one answer agree.
 */
final class RunQueries {

    private RunQueries() {}

    /** The run rows of {@code ids}, with modules and counts. Ids that do not exist are absent from the map. */
    static Map<UUID, RunView> load(Connection connection, Collection<UUID> ids) throws SQLException {
        Map<UUID, RunView> runs = new HashMap<>();
        if (ids.isEmpty()) {
            return runs;
        }
        Array idArray = connection.createArrayOf("uuid", ids.toArray());
        Map<UUID, Long> artifacts =
                counts(connection, "SELECT run_id, count(*) FROM artifact WHERE run_id = ANY(?) GROUP BY run_id", idArray);
        Map<UUID, Map<String, Long>> bySeverity = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT run_id, severity, count(*) FROM finding WHERE run_id = ANY(?) GROUP BY run_id, severity")) {
            statement.setArray(1, idArray);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    bySeverity
                            .computeIfAbsent(rows.getObject(1, UUID.class), id -> new HashMap<>())
                            .put(rows.getString(2), rows.getLong(3));
                }
            }
        }
        Map<UUID, Map<String, Long>> byModule = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT run_id, module_id, count(*) FROM finding WHERE run_id = ANY(?) GROUP BY run_id, module_id")) {
            statement.setArray(1, idArray);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    byModule
                            .computeIfAbsent(rows.getObject(1, UUID.class), id -> new HashMap<>())
                            .put(rows.getString(2), rows.getLong(3));
                }
            }
        }
        Map<UUID, List<ModuleRunView>> modules = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT m.run_id, m.module_id, m.version, m.status,
                       EXISTS (SELECT 1 FROM module_result r WHERE r.run_id = m.run_id AND r.module_id = m.module_id)
                FROM run_module m WHERE m.run_id = ANY(?) ORDER BY m.run_id, m.ordinal""")) {
            statement.setArray(1, idArray);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    UUID runId = rows.getObject(1, UUID.class);
                    String moduleId = rows.getString(2);
                    long findings = byModule.getOrDefault(runId, Map.of()).getOrDefault(moduleId, 0L);
                    modules.computeIfAbsent(runId, id -> new ArrayList<>())
                            .add(new ModuleRunView(moduleId, rows.getString(3), rows.getString(4), findings, rows.getBoolean(5)));
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT id, project_id, status, phase, input_kind, input_path, engine, created_at, started_at, finished_at
                FROM analysis_run WHERE id = ANY(?)""")) {
            statement.setArray(1, idArray);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    UUID id = rows.getObject(1, UUID.class);
                    Map<String, Long> severities = severityCounts(bySeverity.getOrDefault(id, Map.of()));
                    long findings = severities.values().stream().mapToLong(Long::longValue).sum();
                    runs.put(id, new RunView(
                            id.toString(),
                            rows.getObject(2, UUID.class).toString(),
                            rows.getString(3),
                            rows.getString(4),
                            new InputView(rows.getString(5), rows.getString(6)),
                            rows.getString(7),
                            Timestamps.format(rows.getObject(8, OffsetDateTime.class)),
                            Timestamps.format(rows.getObject(9, OffsetDateTime.class)),
                            Timestamps.format(rows.getObject(10, OffsetDateTime.class)),
                            new SummaryView(artifacts.getOrDefault(id, 0L), findings, severities),
                            List.copyOf(modules.getOrDefault(id, List.of()))));
                }
            }
        }
        return runs;
    }

    /** The five severities, most severe first, zero where there is none. */
    private static Map<String, Long> severityCounts(Map<String, Long> counted) {
        Map<String, Long> all = new LinkedHashMap<>();
        for (Severity severity : Severity.values()) {
            all.put(severity.wire(), counted.getOrDefault(severity.wire(), 0L));
        }
        return all;
    }

    private static Map<UUID, Long> counts(Connection connection, String sql, Array ids) throws SQLException {
        Map<UUID, Long> counted = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, ids);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    counted.put(rows.getObject(1, UUID.class), rows.getLong(2));
                }
            }
        }
        return counted;
    }
}
