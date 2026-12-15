package io.shipcheck.backend.model;

import io.shipcheck.backend.db.DatabaseException;
import io.shipcheck.backend.db.Transactions;
import io.shipcheck.backend.model.Views.AiReportFactsView;
import io.shipcheck.backend.model.Views.AiReportFailureView;
import io.shipcheck.backend.model.Views.AiReportView;
import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.module.StoredFinding;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The AI report of a module in a run (docs/api.md, "POST /runs/{runId}/modules/{moduleId}/ai-report"; table
 * {@code ai_report} of {@code V5__ai_report.sql}), and what the report is made from: the module's stored result and
 * findings. Plain JDBC; every method is one transaction.
 */
@ApplicationScoped
public class AiReportRepository implements AiReportQueue {

    /** The most findings of one module that are read for a report: the sink stores 1000 per code, so this is never reached. */
    static final int MAX_FINDINGS = 50_000;

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};
    private static final String FOREIGN_KEY_VIOLATION = "23503";

    /** What the run and the module's row say, in the order of the contract's checks. */
    public enum Row {
        /** There is no such run: {@code run.not_found}. */
        RUN_NOT_FOUND,
        /** The run is still being processed and the module has not ended: {@code module_run.in_progress}. */
        IN_PROGRESS,
        /** The module took no part, was skipped or failed: {@code module_run.not_found}. */
        NOT_FOUND,
        /** The module ended {@code completed}. */
        COMPLETED
    }

    /** What {@link #find} found. */
    public enum Presence {
        RUN_NOT_FOUND,
        /** No report, and the module has no completed row in the run. */
        NO_MODULE,
        /** No report was requested, and the module has a completed row. */
        NOT_REQUESTED,
        FOUND
    }

    public record Found(Presence presence, AiReportView view) {

        static Found of(Presence presence) {
            return new Found(presence, null);
        }
    }

    public enum Started {
        /** The report is stored {@code pending}. */
        STARTED,
        /** A report of this run and module is pending: {@code ai_report.in_progress}. */
        IN_PROGRESS,
        /** The run was deleted meanwhile. */
        GONE
    }

    public record Requested(Started started, AiReportView view) {}

    private final Transactions transactions;

    @Inject
    public AiReportRepository(Transactions transactions) {
        this.transactions = transactions;
    }

    // ---- what the report is made from -------------------------------------------------------------

    /**
     * The state of the run and of the module's row, cheaply. {@code moduleId} may be {@code null} for an id that is not a
     * module id: the run is still looked up first, as a malformed module id is a 404 of the module only after the run exists.
     */
    public Row row(UUID runId, String moduleId) {
        return transactions.read(connection -> row(connection, runId, moduleId));
    }

    private static Row row(Connection connection, UUID runId, String moduleId) throws SQLException {
        String runStatus;
        try (PreparedStatement select = connection.prepareStatement("SELECT status FROM analysis_run WHERE id = ?")) {
            select.setObject(1, runId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return Row.RUN_NOT_FOUND;
                }
                runStatus = rows.getString(1);
            }
        }
        boolean active = "queued".equals(runStatus) || "running".equals(runStatus);
        if (moduleId == null) {
            return Row.NOT_FOUND;
        }
        String moduleStatus = moduleStatus(connection, runId, moduleId);
        if (moduleStatus == null) {
            return active ? Row.IN_PROGRESS : Row.NOT_FOUND;
        }
        if ("running".equals(moduleStatus)) {
            return Row.IN_PROGRESS;
        }
        return "completed".equals(moduleStatus) ? Row.COMPLETED : Row.NOT_FOUND;
    }

    private static String moduleStatus(Connection connection, UUID runId, String moduleId) throws SQLException {
        try (PreparedStatement select =
                connection.prepareStatement("SELECT status FROM run_module WHERE run_id = ? AND module_id = ?")) {
            select.setObject(1, runId);
            select.setString(2, moduleId);
            try (ResultSet rows = select.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    /**
     * The stored result document and the findings of a module in a run, in one snapshot: what the module's enrichment
     * works on. Empty unless the module's row in the run is {@code completed}.
     */
    public Optional<EnrichmentInput> load(UUID runId, String moduleId) {
        return transactions.read(connection -> {
            String version;
            String document;
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT m.status, m.version, r.document::text
                    FROM run_module m LEFT JOIN module_result r ON r.run_id = m.run_id AND r.module_id = m.module_id
                    WHERE m.run_id = ? AND m.module_id = ?""")) {
                select.setObject(1, runId);
                select.setString(2, moduleId);
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next() || !"completed".equals(rows.getString(1))) {
                        return Optional.<EnrichmentInput>empty();
                    }
                    version = rows.getString(2);
                    document = rows.getString(3);
                }
            }
            Map<String, Object> result = document == null ? Map.of() : JSON.readValue(document, OBJECT);
            return Optional.of(new EnrichmentInput(runId.toString(), moduleId, version, result, findings(connection, runId, moduleId)));
        });
    }

    private static List<StoredFinding> findings(Connection connection, UUID runId, String moduleId) throws SQLException {
        List<StoredFinding> found = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT code, severity, path, line, params::text, excerpt FROM finding
                WHERE run_id = ? AND module_id = ?
                ORDER BY path NULLS FIRST, line NULLS FIRST, code, id
                LIMIT ?""")) {
            select.setObject(1, runId);
            select.setString(2, moduleId);
            select.setInt(3, MAX_FINDINGS);
            try (ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    int line = rows.getInt(4);
                    Integer lineOrNull = rows.wasNull() ? null : line;
                    found.add(new StoredFinding(
                            rows.getString(1),
                            Severity.fromWire(rows.getString(2)).orElseThrow(),
                            rows.getString(3),
                            lineOrNull,
                            JSON.readValue(rows.getString(5), OBJECT),
                            rows.getString(6)));
                }
            }
        }
        return found;
    }

    // ---- the report itself -----------------------------------------------------------------------

    /** The report of a module in a run, or why there is none: the run is missing, the module took no part, nobody asked. */
    public Found find(UUID runId, String moduleId) {
        return transactions.read(connection -> {
            Optional<AiReportView> report = report(connection, runId, moduleId);
            if (report.isPresent()) {
                return new Found(Presence.FOUND, report.get());
            }
            Row row = row(connection, runId, moduleId);
            return switch (row) {
                case RUN_NOT_FOUND -> Found.of(Presence.RUN_NOT_FOUND);
                case COMPLETED -> Found.of(Presence.NOT_REQUESTED);
                case IN_PROGRESS, NOT_FOUND -> Found.of(Presence.NO_MODULE);
            };
        });
    }

    private static Optional<AiReportView> report(Connection connection, UUID runId, String moduleId) throws SQLException {
        if (moduleId == null) {
            return Optional.empty();
        }
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT instruction_id, status, language, created_at, finished_at, answer, failure_status, failure_cause,
                       facts_sent, facts_truncated
                FROM ai_report WHERE run_id = ? AND module_id = ?""")) {
            select.setObject(1, runId);
            select.setString(2, moduleId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                String failureStatus = rows.getString(7);
                return Optional.of(new AiReportView(
                        runId.toString(),
                        moduleId,
                        rows.getString(1),
                        rows.getString(2),
                        rows.getString(3),
                        Timestamps.format(rows.getObject(4, OffsetDateTime.class)),
                        Timestamps.format(rows.getObject(5, OffsetDateTime.class)),
                        rows.getString(6),
                        failureStatus == null ? null : new AiReportFailureView(failureStatus, rows.getString(8)),
                        new AiReportFactsView(rows.getInt(9), rows.getBoolean(10))));
            }
        }
    }

    /**
     * Stores a new {@code pending} report at the end of the queue, replacing a {@code ready} or {@code failed} one, in one
     * statement: of two requests that arrive together, one is stored and the other finds it pending. Nothing is stored when a
     * report of the run and module is pending or when the module has no {@code completed} row.
     */
    public Requested request(
            UUID runId, String moduleId, String instructionId, String language, int factsSent, boolean truncated, Instant now) {
        try {
            return transactions.write(connection -> {
                int stored;
                try (PreparedStatement upsert = connection.prepareStatement("""
                        INSERT INTO ai_report (run_id, module_id, ticket, instruction_id, status, language, created_at,
                                               facts_sent, facts_truncated)
                        SELECT ?, ?, nextval('ai_report_ticket'), ?, 'pending', ?, ?, ?, ?
                        WHERE EXISTS (SELECT 1 FROM run_module WHERE run_id = ? AND module_id = ? AND status = 'completed')
                        ON CONFLICT (run_id, module_id) DO UPDATE SET
                            ticket = EXCLUDED.ticket, instruction_id = EXCLUDED.instruction_id, status = 'pending',
                            language = EXCLUDED.language, created_at = EXCLUDED.created_at, finished_at = NULL,
                            answer = NULL, failure_status = NULL, failure_cause = NULL,
                            facts_sent = EXCLUDED.facts_sent, facts_truncated = EXCLUDED.facts_truncated
                        WHERE ai_report.status <> 'pending'""")) {
                    upsert.setObject(1, runId);
                    upsert.setString(2, moduleId);
                    upsert.setString(3, instructionId);
                    upsert.setString(4, language);
                    upsert.setObject(5, Timestamps.toDatabase(now));
                    upsert.setInt(6, factsSent);
                    upsert.setBoolean(7, truncated);
                    upsert.setObject(8, runId);
                    upsert.setString(9, moduleId);
                    stored = upsert.executeUpdate();
                }
                Optional<AiReportView> current = report(connection, runId, moduleId);
                if (stored == 1) {
                    return new Requested(Started.STARTED, current.orElseThrow());
                }
                boolean pending = current.isPresent() && "pending".equals(current.get().status());
                return new Requested(pending ? Started.IN_PROGRESS : Started.GONE, null);
            });
        } catch (DatabaseException e) {
            // the run was deleted between the check of the module's row and the foreign key check of the insert
            if (FOREIGN_KEY_VIOLATION.equals(e.sqlState())) {
                return new Requested(Started.GONE, null);
            }
            throw e;
        }
    }

    // ---- the queue ---------------------------------------------------------------------------------

    @Override
    public Optional<Pending> oldestPending() {
        return transactions.read(connection -> {
            try (PreparedStatement select = connection.prepareStatement(
                            "SELECT run_id, module_id, ticket FROM ai_report WHERE status = 'pending' ORDER BY ticket LIMIT 1");
                    ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    return Optional.<Pending>empty();
                }
                return Optional.of(new Pending(rows.getObject(1, UUID.class), rows.getString(2), rows.getLong(3)));
            }
        });
    }

    @Override
    public boolean isPending(Pending pending) {
        return transactions.read(connection -> {
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT 1 FROM ai_report WHERE run_id = ? AND module_id = ? AND ticket = ? AND status = 'pending'")) {
                select.setObject(1, pending.runId());
                select.setString(2, pending.moduleId());
                select.setLong(3, pending.ticket());
                try (ResultSet rows = select.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }

    @Override
    public boolean finish(Pending pending, Instant at, Outcome outcome) {
        return transactions.write(connection -> {
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE ai_report SET status = ?, finished_at = ?, answer = ?, failure_status = ?, failure_cause = ?
                    WHERE run_id = ? AND module_id = ? AND ticket = ? AND status = 'pending'""")) {
                update.setString(1, outcome.status());
                update.setObject(2, Timestamps.toDatabase(at));
                setText(update, 3, outcome.text());
                setText(update, 4, outcome.failureStatus());
                setText(update, 5, outcome.failureCause());
                update.setObject(6, pending.runId());
                update.setString(7, pending.moduleId());
                update.setLong(8, pending.ticket());
                return update.executeUpdate() == 1;
            }
        });
    }

    @Override
    public int failInterrupted(Instant cutoff, Instant at) {
        return transactions.write(connection -> {
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE ai_report SET status = 'failed', finished_at = ?, failure_status = 'interrupted', failure_cause = NULL
                    WHERE status = 'pending' AND created_at < ?""")) {
                update.setObject(1, Timestamps.toDatabase(at));
                update.setObject(2, Timestamps.toDatabase(cutoff));
                return update.executeUpdate();
            }
        });
    }

    private static void setText(PreparedStatement statement, int index, String value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.VARCHAR);
        } else {
            statement.setString(index, value);
        }
    }
}
