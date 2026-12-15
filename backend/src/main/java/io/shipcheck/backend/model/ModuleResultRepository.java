package io.shipcheck.backend.model;

import io.shipcheck.backend.db.Transactions;
import io.shipcheck.backend.model.Views.ModuleResultView;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.UUID;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The result document of a module in a run (docs/api.md, "GET /runs/{runId}/modules/{moduleId}/result"). */
@ApplicationScoped
public class ModuleResultRepository {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> DOCUMENT = new TypeReference<>() {};

    /** What the lookup found, in the order of the checks of the contract. */
    public enum Status {
        /** There is no such run: {@code run.not_found}. */
        RUN_NOT_FOUND,
        /** The run is still being processed and the module has not ended: {@code module_run.in_progress}. */
        IN_PROGRESS,
        /** The module took no part, was skipped or failed, or put no document: {@code module_run.not_found}. */
        NOT_FOUND,
        FOUND
    }

    public record Lookup(Status status, ModuleResultView view) {

        static Lookup of(Status status) {
            return new Lookup(status, null);
        }
    }

    private final Transactions transactions;

    @Inject
    public ModuleResultRepository(Transactions transactions) {
        this.transactions = transactions;
    }

    /**
     * @param moduleId the id of the module, or {@code null} for an id that is not a module id (the run is still looked
     *     up first: a malformed module id is a 404 of the module only after the run exists)
     */
    public Lookup find(UUID runId, String moduleId) {
        return transactions.read(connection -> {
            String runStatus;
            try (PreparedStatement select = connection.prepareStatement("SELECT status FROM analysis_run WHERE id = ?")) {
                select.setObject(1, runId);
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Lookup.of(Status.RUN_NOT_FOUND);
                    }
                    runStatus = rows.getString(1);
                }
            }
            boolean active = "queued".equals(runStatus) || "running".equals(runStatus);
            if (moduleId == null) {
                return Lookup.of(Status.NOT_FOUND);
            }
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT m.status, m.version, r.schema, r.document::text
                    FROM run_module m LEFT JOIN module_result r ON r.run_id = m.run_id AND r.module_id = m.module_id
                    WHERE m.run_id = ? AND m.module_id = ?""")) {
                select.setObject(1, runId);
                select.setString(2, moduleId);
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        return Lookup.of(active ? Status.IN_PROGRESS : Status.NOT_FOUND);
                    }
                    if ("running".equals(rows.getString(1))) {
                        return Lookup.of(Status.IN_PROGRESS);
                    }
                    if (!"completed".equals(rows.getString(1)) || rows.getString(3) == null) {
                        return Lookup.of(Status.NOT_FOUND);
                    }
                    return new Lookup(
                            Status.FOUND,
                            new ModuleResultView(
                                    runId.toString(),
                                    moduleId,
                                    rows.getString(2),
                                    rows.getString(3),
                                    JSON.readValue(rows.getString(4), DOCUMENT)));
                }
            }
        });
    }
}
