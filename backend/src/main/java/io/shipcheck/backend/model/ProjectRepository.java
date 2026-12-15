package io.shipcheck.backend.model;

import io.shipcheck.backend.core.Ids;
import io.shipcheck.backend.db.Transactions;
import io.shipcheck.backend.model.Views.Page;
import io.shipcheck.backend.model.Views.ProjectView;
import io.shipcheck.backend.model.Views.RunView;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Projects (docs/api.md, "Resources"): create, read, list and delete. */
@ApplicationScoped
public class ProjectRepository {

    private record Row(UUID id, String name, OffsetDateTime createdAt) {}

    private final Transactions transactions;

    @Inject
    public ProjectRepository(Transactions transactions) {
        this.transactions = transactions;
    }

    /** @param name already validated and trimmed */
    public ProjectView create(String name, Instant now) {
        UUID id = Ids.next();
        return transactions.write(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO project (id, name, created_at) VALUES (?, ?, ?)")) {
                insert.setObject(1, id);
                insert.setString(2, name);
                insert.setObject(3, Timestamps.toDatabase(now));
                insert.executeUpdate();
            }
            return new ProjectView(id.toString(), name, Timestamps.format(now), 0, null);
        });
    }

    /** Whether a project has this id: the check of {@code POST /projects/{projectId}/runs} before the input is looked at. */
    public boolean exists(UUID id) {
        return transactions.read(connection -> Sql.exists(connection, "project", id));
    }

    public Optional<ProjectView> find(UUID id) {
        return transactions.read(connection -> {
            try (PreparedStatement select =
                    connection.prepareStatement("SELECT id, name, created_at FROM project WHERE id = ?")) {
                select.setObject(1, id);
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    Row row = new Row(rows.getObject(1, UUID.class), rows.getString(2), rows.getObject(3, OffsetDateTime.class));
                    return Optional.of(views(connection, List.of(row)).get(0));
                }
            }
        });
    }

    public Page<ProjectView> list(ListQuery query) {
        return transactions.read(connection -> {
            long total;
            try (PreparedStatement count = connection.prepareStatement("SELECT count(*) FROM project");
                    ResultSet rows = count.executeQuery()) {
                rows.next();
                total = rows.getLong(1);
            }
            List<Row> page = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT id, name, created_at FROM project ORDER BY " + orderBy(query.sort()) + " LIMIT ? OFFSET ?")) {
                select.setInt(1, query.limit());
                select.setInt(2, query.offset());
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        page.add(new Row(
                                rows.getObject(1, UUID.class), rows.getString(2), rows.getObject(3, OffsetDateTime.class)));
                    }
                }
            }
            return new Page<>(views(connection, page), total, query.limit(), query.offset());
        });
    }

    /**
     * Deletes the project with every run, artifact and finding it owns (queued runs are cancelled with it). The
     * project row and its run rows are locked first, so a worker that claims a queued run at the same moment either
     * committed before (the run is {@code running}: refused) or finds the run gone.
     */
    public DeleteOutcome delete(UUID id) {
        return transactions.write(connection -> {
            try (PreparedStatement lock = connection.prepareStatement("SELECT 1 FROM project WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, id);
                try (ResultSet rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        return DeleteOutcome.NOT_FOUND;
                    }
                }
            }
            try (PreparedStatement runs = connection.prepareStatement(
                    "SELECT status FROM analysis_run WHERE project_id = ? FOR UPDATE")) {
                runs.setObject(1, id);
                try (ResultSet rows = runs.executeQuery()) {
                    while (rows.next()) {
                        if (rows.getString(1).equals("running")) {
                            return DeleteOutcome.IN_PROGRESS;
                        }
                    }
                }
            }
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM project WHERE id = ?")) {
                delete.setObject(1, id);
                delete.executeUpdate();
            }
            return DeleteOutcome.DELETED;
        });
    }

    /** The order of docs/api.md "Lists": ties are broken by id, ascending in both directions. */
    static String orderBy(String sort) {
        return switch (sort) {
            case "name" -> "name, id";
            case "-name" -> "name DESC, id";
            case "createdAt" -> "created_at, id";
            default -> "created_at DESC, id";
        };
    }

    /** Adds the run count and the latest run to a page of project rows, in the order of the rows. */
    private static List<ProjectView> views(Connection connection, List<Row> rows) throws SQLException {
        if (rows.isEmpty()) {
            return List.of();
        }
        Array ids = connection.createArrayOf("uuid", rows.stream().map(Row::id).toArray());
        Map<UUID, Long> counts = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT project_id, count(*) FROM analysis_run WHERE project_id = ANY(?) GROUP BY project_id")) {
            statement.setArray(1, ids);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    counts.put(result.getObject(1, UUID.class), result.getLong(2));
                }
            }
        }
        // The first run of the list of GET /projects/{projectId}/runs: newest first, ties by id.
        Map<UUID, UUID> lastRunIds = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT DISTINCT ON (project_id) project_id, id FROM analysis_run
                WHERE project_id = ANY(?) ORDER BY project_id, created_at DESC, id""")) {
            statement.setArray(1, ids);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    lastRunIds.put(result.getObject(1, UUID.class), result.getObject(2, UUID.class));
                }
            }
        }
        Map<UUID, RunView> lastRuns = RunQueries.load(connection, lastRunIds.values());
        List<ProjectView> views = new ArrayList<>();
        for (Row row : rows) {
            UUID lastRunId = lastRunIds.get(row.id());
            views.add(new ProjectView(
                    row.id().toString(),
                    row.name(),
                    Timestamps.format(row.createdAt()),
                    counts.getOrDefault(row.id(), 0L),
                    lastRunId == null ? null : lastRuns.get(lastRunId)));
        }
        return views;
    }
}
