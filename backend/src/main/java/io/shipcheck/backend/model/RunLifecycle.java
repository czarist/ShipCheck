package io.shipcheck.backend.model;

import io.shipcheck.backend.core.Ids;
import io.shipcheck.backend.core.RunFindingSink;
import io.shipcheck.backend.core.RunResultSink;
import io.shipcheck.backend.db.DatabaseException;
import io.shipcheck.backend.db.Transactions;
import io.shipcheck.backend.model.FindingRepository.NewFinding;
import io.shipcheck.backend.model.Views.RunView;
import io.shipcheck.backend.module.InputKind;
import io.shipcheck.backend.module.Severity;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The life of a run in the database (docs/api.md, "Run lifecycle"): created {@code queued}, claimed by the worker,
 * {@code running} through {@code ingesting} and {@code analyzing}, then {@code completed} or {@code failed}. The
 * queue is this table: the worker takes the oldest {@code queued} row, so the queue survives nothing it does not
 * need to (a restart fails what was waiting, as the contract says) and has no memory of its own to bound.
 *
 * <p>Every transition is one transaction, and the ones that matter for a race lock the row. The claim and a
 * {@code DELETE} of a queued run lock the same row, so whichever commits first wins: a run is either deleted before
 * it starts or refused (409) once it has. The claim skips a row that a delete holds, so the worker never waits for a
 * request.
 */
@ApplicationScoped
public class RunLifecycle {

    /** SQLState of a foreign key violation: the project of a new run is gone. */
    private static final String FOREIGN_KEY_VIOLATION = "23503";

    /**
     * The run the worker took: what the pipeline needs to process it. {@code moduleIds} are the modules that the request
     * named (docs/api.md 0.4.0), or {@code null} for every module: the column is read here, so a run that was queued
     * before a restart keeps the list it was asked with.
     */
    public record Claimed(UUID id, UUID projectId, InputKind kind, String path, List<String> moduleIds) {

        public Claimed {
            moduleIds = moduleIds == null ? null : List.copyOf(moduleIds);
        }

        /** A run for every module. */
        public Claimed(UUID id, UUID projectId, InputKind kind, String path) {
            this(id, projectId, kind, path, null);
        }
    }

    private final Transactions transactions;

    @Inject
    public RunLifecycle(Transactions transactions) {
        this.transactions = transactions;
    }

    /**
     * Creates the run {@code queued}.
     *
     * @return the run as {@code GET /runs/{runId}} shows it, or empty when the project no longer exists (deleted
     *     between the request's check and this insert)
     */
    public Optional<RunView> create(UUID projectId, InputKind kind, String path, Instant now) {
        return create(projectId, kind, path, null, now);
    }

    /**
     * Creates the run {@code queued}, for the modules named in {@code moduleIds} (1 to 32 ids, already validated by the
     * API), or for every module when it is {@code null}.
     */
    public Optional<RunView> create(UUID projectId, InputKind kind, String path, List<String> moduleIds, Instant now) {
        UUID id = Ids.next();
        try {
            return transactions.write(connection -> {
                try (PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO analysis_run (id, project_id, status, input_kind, input_path, created_at, module_ids)
                        VALUES (?, ?, 'queued', ?, ?, ?, ?)""")) {
                    insert.setObject(1, id);
                    insert.setObject(2, projectId);
                    insert.setString(3, kind.wire());
                    insert.setString(4, path);
                    insert.setObject(5, Timestamps.toDatabase(now));
                    if (moduleIds == null) {
                        insert.setNull(6, java.sql.Types.ARRAY);
                    } else {
                        insert.setArray(6, connection.createArrayOf("text", moduleIds.toArray()));
                    }
                    insert.executeUpdate();
                }
                return Optional.of(RunQueries.load(connection, List.of(id)).get(id));
            });
        } catch (DatabaseException e) {
            if (FOREIGN_KEY_VIOLATION.equals(e.sqlState())) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /**
     * The worker's claim: the oldest {@code queued} run becomes {@code running} in the phase {@code ingesting}, with
     * its row for the module {@code core}, in one transaction. A row that a {@code DELETE} holds is skipped, never
     * waited for. Empty when nothing is waiting.
     */
    public Optional<Claimed> claimNext(Instant now, String coreVersion) {
        return transactions.write(connection -> {
            Claimed claimed;
            try (PreparedStatement claim = connection.prepareStatement("""
                    UPDATE analysis_run SET status = 'running', phase = 'ingesting', started_at = ?
                    WHERE id = (SELECT id FROM analysis_run WHERE status = 'queued'
                                ORDER BY created_at, id LIMIT 1 FOR UPDATE SKIP LOCKED)
                    RETURNING id, project_id, input_kind, input_path, module_ids""")) {
                claim.setObject(1, Timestamps.toDatabase(now));
                try (ResultSet rows = claim.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    java.sql.Array named = rows.getArray(5);
                    claimed = new Claimed(
                            rows.getObject(1, UUID.class),
                            rows.getObject(2, UUID.class),
                            InputKind.fromWire(rows.getString(3)).orElseThrow(),
                            rows.getString(4),
                            named == null ? null : List.of((String[]) named.getArray()));
                }
            }
            addModule(connection, claimed.id(), 0, "core", coreVersion, "running");
            return Optional.of(claimed);
        });
    }

    /** The ingestion ended well: {@code core} is {@code completed} and the run moves to {@code analyzing}. */
    public void ingested(UUID runId) {
        transactions.write(connection -> {
            try (PreparedStatement module = connection.prepareStatement(
                    "UPDATE run_module SET status = 'completed' WHERE run_id = ? AND module_id = 'core'")) {
                module.setObject(1, runId);
                module.executeUpdate();
            }
            try (PreparedStatement phase = connection.prepareStatement(
                    "UPDATE analysis_run SET phase = 'analyzing' WHERE id = ? AND status = 'running'")) {
                phase.setObject(1, runId);
                phase.executeUpdate();
            }
            return null;
        });
    }

    /** The engine detection ended: the id of the adapter chosen ({@code generic} when none is recognized). */
    public void engine(UUID runId, String engineId) {
        transactions.write(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE analysis_run SET engine = ? WHERE id = ? AND status = 'running'")) {
                update.setString(1, engineId);
                update.setObject(2, runId);
                update.executeUpdate();
            }
            return null;
        });
    }

    /** One row of {@code run_module} for a module that takes part in the run, in the order they start. */
    public void addModule(UUID runId, int ordinal, String moduleId, String version, String status) {
        transactions.write(connection -> {
            addModule(connection, runId, ordinal, moduleId, version, status);
            return null;
        });
    }

    private static void addModule(
            Connection connection, UUID runId, int ordinal, String moduleId, String version, String status)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO run_module (run_id, ordinal, module_id, version, status) VALUES (?, ?, ?, ?, ?)")) {
            insert.setObject(1, runId);
            insert.setInt(2, ordinal);
            insert.setString(3, moduleId);
            insert.setString(4, version);
            insert.setString(5, status);
            insert.executeUpdate();
        }
    }

    /**
     * A module ended: its row gets the final status and its findings are stored, with the findings that the core
     * adds about it ({@code core.module_failed}, {@code core.findings_truncated}), in one transaction, so a client
     * never sees a module {@code completed} with its findings missing.
     */
    public void finishModule(
            UUID runId, String moduleId, String status, List<NewFinding> ownFindings, List<NewFinding> coreFindings) {
        finishModule(runId, moduleId, status, ownFindings, coreFindings, Optional.empty());
    }

    /**
     * Same, and the result document of the module (docs/module-interface.md, "Output channels") in the same
     * transaction, so a client never sees a module {@code completed} whose document is missing. The caller gives one
     * only for a module that ended {@code completed}.
     */
    public void finishModule(
            UUID runId,
            String moduleId,
            String status,
            List<NewFinding> ownFindings,
            List<NewFinding> coreFindings,
            Optional<RunResultSink.Stored> document) {
        transactions.write(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE run_module SET status = ? WHERE run_id = ? AND module_id = ?")) {
                update.setString(1, status);
                update.setObject(2, runId);
                update.setString(3, moduleId);
                update.executeUpdate();
            }
            FindingRepository.insert(connection, runId, moduleId, ownFindings);
            FindingRepository.insert(connection, runId, "core", coreFindings);
            if (document.isPresent()) {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO module_result (run_id, module_id, schema, document) VALUES (?, ?, ?, ?::jsonb)")) {
                    insert.setObject(1, runId);
                    insert.setString(2, moduleId);
                    insert.setString(3, document.get().schema());
                    insert.setString(4, document.get().json());
                    insert.executeUpdate();
                }
            }
            return null;
        });
    }

    /**
     * The pipeline reached its end: {@code completed}, {@code finishedAt} set. Only a {@code running} run can complete.
     *
     * @return false when the run was not {@code running} (it is already terminal)
     */
    public boolean complete(UUID runId, Instant now) {
        return transactions.write(connection -> {
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE analysis_run SET status = 'completed', phase = NULL, finished_at = ?
                    WHERE id = ? AND status = 'running'""")) {
                update.setObject(1, Timestamps.toDatabase(now));
                update.setObject(2, runId);
                return update.executeUpdate() == 1;
            }
        });
    }

    /**
     * The run did not reach its end: {@code failed} with exactly one {@code core.run_failed} whose {@code cause} is
     * given, and every module row that is still {@code running} is {@code failed} with it. A run that is already
     * terminal is left alone, so the finding is never written twice.
     *
     * @return true when this call failed the run
     */
    public boolean fail(UUID runId, String cause, Instant now) {
        return transactions.write(connection -> failOne(connection, runId, cause, now));
    }

    private static boolean failOne(Connection connection, UUID runId, String cause, Instant now)
            throws SQLException {
        try (PreparedStatement update = connection.prepareStatement("""
                UPDATE analysis_run SET status = 'failed', phase = NULL, finished_at = ?
                WHERE id = ? AND status IN ('queued', 'running')""")) {
            update.setObject(1, Timestamps.toDatabase(now));
            update.setObject(2, runId);
            if (update.executeUpdate() != 1) {
                return false;
            }
        }
        try (PreparedStatement modules = connection.prepareStatement(
                "UPDATE run_module SET status = 'failed' WHERE run_id = ? AND status = 'running'")) {
            modules.setObject(1, runId);
            modules.executeUpdate();
        }
        FindingRepository.insert(connection, runId, "core", List.of(runFailed(cause)));
        return true;
    }

    /** The one {@code core.run_failed} of a failed run. */
    public static NewFinding runFailed(String cause) {
        return new NewFinding(
                "core.run_failed",
                Severity.CRITICAL.wire(),
                RunFindingSink.canonicalJson(Map.of("cause", cause)),
                null,
                null,
                null);
    }

    /**
     * What the start of the backend does with the runs that the last process left: every run that is still
     * {@code queued} or {@code running} becomes {@code failed} with {@code core.run_failed} and the cause
     * {@code interrupted} (docs/api.md, "Run lifecycle"), and a module row that was {@code running} is {@code failed}.
     *
     * <p>Only a run created at or before {@code cutoff} (the instant this process started) is a left-over: a recovery
     * that runs late, because the database was away, never fails a run that this process accepted.
     *
     * @return how many runs were failed
     */
    public int failInterrupted(Instant cutoff, Instant now) {
        return transactions.write(connection -> {
            List<UUID> ids = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT id FROM analysis_run WHERE status IN ('queued', 'running') AND created_at <= ?"
                            + " ORDER BY created_at, id FOR UPDATE")) {
                select.setObject(1, cutoff.atOffset(java.time.ZoneOffset.UTC));
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        ids.add(rows.getObject(1, UUID.class));
                    }
                }
            }
            int failed = 0;
            for (UUID id : ids) {
                if (failOne(connection, id, "interrupted", now)) {
                    failed++;
                }
            }
            return failed;
        });
    }
}
