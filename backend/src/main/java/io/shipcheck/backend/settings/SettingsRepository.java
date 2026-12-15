package io.shipcheck.backend.settings;

import io.shipcheck.backend.db.Transactions;
import io.shipcheck.backend.model.Timestamps;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;

/** The one row of the table {@code settings} (V3): read it, and replace it as a whole. */
@ApplicationScoped
public class SettingsRepository {

    private final Transactions transactions;

    @Inject
    public SettingsRepository(Transactions transactions) {
        this.transactions = transactions;
    }

    /** The stored settings (the migration creates the row, so there is always one). */
    public Settings load() {
        return transactions.read(connection -> {
            try (PreparedStatement select = connection.prepareStatement(
                            "SELECT language, ai_enabled, ai_base_url, ai_model, ai_api_key_configured FROM settings WHERE id = 1");
                    ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalStateException("the settings row is missing");
                }
                return new Settings(
                        rows.getString(1),
                        new Settings.Ai(rows.getBoolean(2), rows.getString(3), rows.getString(4), rows.getBoolean(5)));
            }
        });
    }

    /** Replaces the row with these settings, already validated; the table refuses what the contract does not allow. */
    public void save(Settings settings, Instant now) {
        transactions.write(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE settings SET language = ?, ai_enabled = ?, ai_base_url = ?, ai_model = ?,"
                            + " ai_api_key_configured = ?, updated_at = ? WHERE id = 1")) {
                update.setString(1, settings.language());
                update.setBoolean(2, settings.ai().enabled());
                update.setString(3, settings.ai().baseUrl());
                update.setString(4, settings.ai().model());
                update.setBoolean(5, settings.ai().apiKeyConfigured());
                update.setObject(6, Timestamps.toDatabase(now));
                if (update.executeUpdate() != 1) {
                    throw new IllegalStateException("the settings row is missing");
                }
            }
            return null;
        });
    }
}
