package io.shipcheck.backend.model;

import io.shipcheck.backend.core.Ids;
import io.shipcheck.backend.db.Transactions;
import io.shipcheck.backend.model.Views.EvidenceView;
import io.shipcheck.backend.model.Views.FindingView;
import io.shipcheck.backend.model.Views.LocationView;
import io.shipcheck.backend.model.Views.Page;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The findings of a run (docs/api.md, "GET /runs/{runId}/findings"). */
@ApplicationScoped
public class FindingRepository {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> PARAMS = new TypeReference<>() {};

    private final Transactions transactions;

    @Inject
    public FindingRepository(Transactions transactions) {
        this.transactions = transactions;
    }

    /** A finding about to be stored, already validated and sanitized by a sink; {@code severity} is its wire value. */
    public record NewFinding(
            String code, String severity, String paramsJson, String path, Integer line, String excerpt) {}

    /** Stores the findings of one module in one run, in one transaction, in the order given. */
    public void insertAll(UUID runId, String moduleId, List<NewFinding> findings) {
        if (findings.isEmpty()) {
            return;
        }
        transactions.write(connection -> {
            insert(connection, runId, moduleId, findings);
            return null;
        });
    }

    /** The insert of {@link #insertAll} on the connection of a transaction that the caller owns. */
    static void insert(Connection connection, UUID runId, String moduleId, List<NewFinding> findings) throws SQLException {
        if (findings.isEmpty()) {
            return;
        }
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO finding (id, run_id, module_id, code, severity, params, path, line, excerpt)"
                        + " VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)")) {
            for (NewFinding finding : findings) {
                insert.setObject(1, Ids.next());
                insert.setObject(2, runId);
                insert.setString(3, moduleId);
                insert.setString(4, finding.code());
                insert.setString(5, finding.severity());
                insert.setString(6, finding.paramsJson());
                insert.setString(7, finding.path());
                if (finding.line() == null) {
                    insert.setNull(8, Types.INTEGER);
                } else {
                    insert.setInt(8, finding.line());
                }
                insert.setString(9, finding.excerpt());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    /** The page and the total of the findings that match, or empty when the run does not exist. */
    public Optional<Page<FindingView>> list(UUID runId, ListQuery query) {
        return transactions.read(connection -> {
            if (!Sql.exists(connection, "analysis_run", runId)) {
                return Optional.empty();
            }
            Filter filter = Filter.of(connection, runId, query);
            long total = filter.count(connection);
            List<FindingView> items = new ArrayList<>();
            if (!filter.nothingMatches()) {
                String sql = "SELECT id, run_id, module_id, code, severity, params::text, path, line, excerpt FROM finding"
                        + filter.where() + " ORDER BY " + orderBy(query.sort()) + " LIMIT ? OFFSET ?";
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    int next = filter.bind(statement);
                    statement.setInt(next, query.limit());
                    statement.setInt(next + 1, query.offset());
                    try (ResultSet rows = statement.executeQuery()) {
                        while (rows.next()) {
                            items.add(finding(rows));
                        }
                    }
                }
            }
            return Optional.of(new Page<>(items, total, query.limit(), query.offset()));
        });
    }

    /**
     * The order of docs/api.md "Lists": ties are broken by id, ascending in both directions. The indexes hold the
     * first 256 code points of the path (a whole one does not fit in an entry): the expression comes first so
     * that the index serves it, and the whole path after it orders the paths that share those 256 code points.
     */
    static String orderBy(String sort) {
        String key = Sql.PATH_KEY;
        return switch (sort) {
            case "severity" -> "severity_rank, code, " + key + " NULLS FIRST, path NULLS FIRST, line NULLS FIRST, id";
            case "code" -> "code, id";
            case "-code" -> "code DESC, id";
            case "path" -> key + " NULLS FIRST, path NULLS FIRST, id";
            case "-path" -> key + " DESC NULLS LAST, path DESC NULLS LAST, id";
            default -> "severity_rank DESC, code, " + key + " NULLS FIRST, path NULLS FIRST, line NULLS FIRST, id";
        };
    }

    private static FindingView finding(ResultSet rows) throws SQLException {
        int line = rows.getInt(8);
        Integer lineOrNull = rows.wasNull() ? null : line;
        return new FindingView(
                rows.getObject(1, UUID.class).toString(),
                rows.getObject(2, UUID.class).toString(),
                rows.getString(3),
                rows.getString(4),
                rows.getString(5),
                JSON.readValue(rows.getString(6), PARAMS),
                new LocationView(rows.getString(7), lineOrNull),
                new EvidenceView(rows.getString(9)));
    }

    /** The WHERE clause of a list request and what it binds, shared by the count and the page. */
    private static final class Filter {

        private final UUID runId;
        private final StringBuilder where = new StringBuilder(" WHERE run_id = ?");
        private final List<Array> arrays = new ArrayList<>();
        private String prefixPattern;
        private boolean nothingMatches;

        private Filter(UUID runId) {
            this.runId = runId;
        }

        static Filter of(Connection connection, UUID runId, ListQuery query) throws SQLException {
            Filter filter = new Filter(runId);
            filter.add(connection, "severity", query.severities());
            filter.add(connection, "module_id", query.moduleIds());
            filter.add(connection, "code", query.codes());
            if (query.pathPrefix() != null) {
                // The database cannot store a NUL, so no path has one: nothing starts with a prefix that does.
                filter.nothingMatches = query.pathPrefix().indexOf('\0') >= 0;
                filter.prefixPattern = Sql.likePrefix(query.pathPrefix());
                filter.where.append(" AND path LIKE ? ESCAPE '\\'");
            }
            return filter;
        }

        private void add(Connection connection, String column, List<String> values) throws SQLException {
            if (!values.isEmpty()) {
                where.append(" AND ").append(column).append(" = ANY(?)");
                arrays.add(connection.createArrayOf("text", values.toArray()));
            }
        }

        String where() {
            return where.toString();
        }

        boolean nothingMatches() {
            return nothingMatches;
        }

        /** Binds the filter from parameter 1; returns the index of the next free parameter. */
        int bind(PreparedStatement statement) throws SQLException {
            int index = 1;
            statement.setObject(index++, runId);
            for (Array values : arrays) {
                statement.setArray(index++, values);
            }
            if (prefixPattern != null) {
                statement.setString(index++, prefixPattern);
            }
            return index;
        }

        long count(Connection connection) throws SQLException {
            if (nothingMatches) {
                return 0;
            }
            try (PreparedStatement statement = connection.prepareStatement("SELECT count(*) FROM finding" + where())) {
                bind(statement);
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        }
    }
}
