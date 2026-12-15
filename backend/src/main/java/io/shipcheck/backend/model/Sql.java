package io.shipcheck.backend.model;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/** Small helpers shared by the repositories. Table names are constants of this package, never input. */
final class Sql {

    /**
     * The first 256 code points of {@code path}: the part of a path that the indexes hold (a whole path, up to
     * 4096 bytes, does not fit in a btree entry; see V2__core_model.sql). It is monotone in the code point order,
     * so {@code ORDER BY left(path, 256), path} is the order of {@code path}, and the index serves the first key.
     */
    static final String PATH_KEY = "left(path, 256)";

    private Sql() {}

    static boolean exists(Connection connection, String table, UUID id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM " + table + " WHERE id = ?")) {
            statement.setObject(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /**
     * The {@code LIKE} pattern of a case-sensitive string prefix (docs/api.md, "pathPrefix"): the characters
     * that {@code LIKE} treats as wildcards or as the escape are escaped with a backslash, so the prefix means
     * exactly what it says. The filter is a plain {@code LIKE}; no index is promised for it (the run's rows are
     * read through the run's index).
     */
    static String likePrefix(String prefix) {
        StringBuilder pattern = new StringBuilder(prefix.length() + 8);
        for (int i = 0; i < prefix.length(); i++) {
            char c = prefix.charAt(i);
            if (c == '\\' || c == '%' || c == '_') {
                pattern.append('\\');
            }
            pattern.append(c);
        }
        return pattern.append('%').toString();
    }
}
