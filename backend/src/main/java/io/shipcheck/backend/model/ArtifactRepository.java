package io.shipcheck.backend.model;

import io.shipcheck.backend.core.Ids;
import io.shipcheck.backend.db.Transactions;
import io.shipcheck.backend.model.Views.ArtifactView;
import io.shipcheck.backend.model.Views.Page;
import io.shipcheck.backend.module.FileEntry;
import io.shipcheck.backend.module.SkippedEntry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The inventory of a run (docs/api.md, "GET /runs/{runId}/artifacts"). */
@ApplicationScoped
public class ArtifactRepository {

    private final Transactions transactions;

    @Inject
    public ArtifactRepository(Transactions transactions) {
        this.transactions = transactions;
    }

    /** One file of the inventory about to be stored: a normalized relative path and its size in bytes. */
    public record NewArtifact(String path, long sizeBytes) {}

    /**
     * Stores a batch of artifacts of a run in one transaction (the ingestion stores them in batches, so a client that
     * polls the run sees the inventory grow). A path is unique within a run: a repeated one is a constraint violation
     * and nothing of the batch is stored.
     */
    public void insertAll(UUID runId, List<NewArtifact> artifacts) {
        if (artifacts.isEmpty()) {
            return;
        }
        transactions.write(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO artifact (id, run_id, path, size_bytes) VALUES (?, ?, ?, ?)")) {
                for (NewArtifact artifact : artifacts) {
                    insert.setObject(1, Ids.next());
                    insert.setObject(2, runId);
                    insert.setString(3, artifact.path());
                    insert.setLong(4, artifact.sizeBytes());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return null;
        });
    }

    /**
     * The whole inventory of a run in the ordinal order of the path (the order of {@code InputFiles.entries()} of
     * docs/module-interface.md): the first 256 code points, which the index serves, then the whole path. At most the
     * entry limit of the ingestion (200,000 by default), so a list of them is a bounded amount of memory.
     */
    public List<FileEntry> inventory(UUID runId) {
        return transactions.read(connection -> {
            List<FileEntry> entries = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT path, size_bytes FROM artifact WHERE run_id = ? ORDER BY " + Sql.PATH_KEY + ", path")) {
                select.setObject(1, runId);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        entries.add(new FileEntry(rows.getString(1), rows.getLong(2)));
                    }
                }
            }
            return List.copyOf(entries);
        });
    }

    /** What {@code InputFiles.skippedEntries()} and {@code skippedEntriesComplete()} give a module. */
    public record Skipped(List<SkippedEntry> entries, boolean complete) {}

    /**
     * The entries that the ingestion did not read, from the {@code core.entry_skipped} findings it stored (docs/
     * module-interface.md, "What a module receives"): the ones that have a name, sorted by path and then reason in
     * code point order, at most 1000 (the cap of one code). The list is complete unless the core stored a
     * {@code core.findings_truncated} for {@code core.entry_skipped}.
     */
    public Skipped skipped(UUID runId) {
        return transactions.read(connection -> {
            List<SkippedEntry> entries = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT path, params->>'skipReason' AS reason FROM finding
                    WHERE run_id = ? AND module_id = 'core' AND code = 'core.entry_skipped' AND path IS NOT NULL
                    ORDER BY path COLLATE "C", (params->>'skipReason') COLLATE "C" LIMIT 1000""")) {
                select.setObject(1, runId);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        entries.add(new SkippedEntry(rows.getString(1), rows.getString(2)));
                    }
                }
            }
            boolean complete;
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT NOT EXISTS (SELECT 1 FROM finding WHERE run_id = ? AND module_id = 'core'
                                       AND code = 'core.findings_truncated'
                                       AND params->>'findingCode' = 'core.entry_skipped')""")) {
                select.setObject(1, runId);
                try (ResultSet rows = select.executeQuery()) {
                    rows.next();
                    complete = rows.getBoolean(1);
                }
            }
            return new Skipped(List.copyOf(entries), complete);
        });
    }

    /** The page and the total of the artifacts that match, or empty when the run does not exist. */
    public Optional<Page<ArtifactView>> list(UUID runId, ListQuery query) {
        return transactions.read(connection -> {
            if (!Sql.exists(connection, "analysis_run", runId)) {
                return Optional.empty();
            }
            String prefix = query.pathPrefix();
            // The database cannot store a NUL, so no path has one: nothing starts with a prefix that does.
            boolean nothingMatches = prefix != null && prefix.indexOf('\0') >= 0;
            String where = " WHERE run_id = ?" + (prefix == null ? "" : " AND path LIKE ? ESCAPE '\\'");
            long total = 0;
            List<ArtifactView> items = new ArrayList<>();
            if (!nothingMatches) {
                try (PreparedStatement count = connection.prepareStatement("SELECT count(*) FROM artifact" + where)) {
                    bind(count, runId, prefix);
                    try (ResultSet rows = count.executeQuery()) {
                        rows.next();
                        total = rows.getLong(1);
                    }
                }
                try (PreparedStatement select = connection.prepareStatement(
                        "SELECT id, path, size_bytes FROM artifact" + where + " ORDER BY " + orderBy(query.sort())
                                + " LIMIT ? OFFSET ?")) {
                    int next = bind(select, runId, prefix);
                    select.setInt(next, query.limit());
                    select.setInt(next + 1, query.offset());
                    try (ResultSet rows = select.executeQuery()) {
                        while (rows.next()) {
                            items.add(new ArtifactView(
                                    rows.getObject(1, UUID.class).toString(), rows.getString(2), rows.getLong(3)));
                        }
                    }
                }
            }
            return Optional.of(new Page<>(items, total, query.limit(), query.offset()));
        });
    }

    /** Binds the filter from parameter 1; returns the index of the next free parameter. */
    private static int bind(PreparedStatement statement, UUID runId, String prefix) throws SQLException {
        statement.setObject(1, runId);
        if (prefix == null) {
            return 2;
        }
        statement.setString(2, Sql.likePrefix(prefix));
        return 3;
    }

    /**
     * The order of docs/api.md "Lists": ties are broken by id, ascending in both directions. A path is unique
     * within a run, so a path order has no ties and needs no tie-break. The unique index holds the first 256
     * code points of the path and serves that key; the whole path orders the paths that share it.
     */
    static String orderBy(String sort) {
        return switch (sort) {
            case "-path" -> Sql.PATH_KEY + " DESC, path DESC";
            case "sizeBytes" -> "size_bytes, id";
            case "-sizeBytes" -> "size_bytes DESC, id";
            default -> Sql.PATH_KEY + ", path";
        };
    }
}
