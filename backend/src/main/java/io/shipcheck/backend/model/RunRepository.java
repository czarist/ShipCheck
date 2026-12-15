package io.shipcheck.backend.model;

import io.shipcheck.backend.db.Transactions;
import io.shipcheck.backend.model.Views.Page;
import io.shipcheck.backend.model.Views.RunView;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Reads and deletes runs (docs/api.md, "Resources"). Runs are created by the ingestion task (B4). */
@ApplicationScoped
public class RunRepository {

    private final Transactions transactions;

    @Inject
    public RunRepository(Transactions transactions) {
        this.transactions = transactions;
    }

    public Optional<RunView> find(UUID id) {
        return transactions.read(connection -> Optional.ofNullable(RunQueries.load(connection, List.of(id)).get(id)));
    }

    /** The runs of a project, newest first (ties by id); empty when the project does not exist. */
    public Optional<Page<RunView>> listByProject(UUID projectId, ListQuery query) {
        return transactions.read(connection -> {
            try (PreparedStatement exists = connection.prepareStatement("SELECT 1 FROM project WHERE id = ?")) {
                exists.setObject(1, projectId);
                try (ResultSet rows = exists.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                }
            }
            long total;
            try (PreparedStatement count =
                    connection.prepareStatement("SELECT count(*) FROM analysis_run WHERE project_id = ?")) {
                count.setObject(1, projectId);
                try (ResultSet rows = count.executeQuery()) {
                    rows.next();
                    total = rows.getLong(1);
                }
            }
            List<UUID> ids = new ArrayList<>();
            try (PreparedStatement page = connection.prepareStatement("""
                    SELECT id FROM analysis_run WHERE project_id = ?
                    ORDER BY created_at DESC, id LIMIT ? OFFSET ?""")) {
                page.setObject(1, projectId);
                page.setInt(2, query.limit());
                page.setInt(3, query.offset());
                try (ResultSet rows = page.executeQuery()) {
                    while (rows.next()) {
                        ids.add(rows.getObject(1, UUID.class));
                    }
                }
            }
            var loaded = RunQueries.load(connection, ids);
            List<RunView> items = ids.stream().map(loaded::get).toList();
            return Optional.of(new Page<>(items, total, query.limit(), query.offset()));
        });
    }

    /**
     * Deletes the run with its artifacts, findings and module rows. A {@code queued} run is cancelled this way
     * and never starts; a {@code running} one is refused. The delete and the worker's claim of a queued run
     * lock the same row, so whichever commits first wins and a run is never deleted while it is processed.
     */
    public DeleteOutcome delete(UUID id) {
        return transactions.write(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM analysis_run WHERE id = ? AND status <> 'running'")) {
                delete.setObject(1, id);
                if (delete.executeUpdate() == 1) {
                    return DeleteOutcome.DELETED;
                }
            }
            try (PreparedStatement exists = connection.prepareStatement("SELECT 1 FROM analysis_run WHERE id = ?")) {
                exists.setObject(1, id);
                try (ResultSet rows = exists.executeQuery()) {
                    return rows.next() ? DeleteOutcome.IN_PROGRESS : DeleteOutcome.NOT_FOUND;
                }
            }
        });
    }
}
