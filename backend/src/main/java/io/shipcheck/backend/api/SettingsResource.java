package io.shipcheck.backend.api;

import io.shipcheck.backend.settings.Settings;
import io.shipcheck.backend.settings.SettingsChange;
import io.shipcheck.backend.settings.SettingsService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * The local settings of docs/api.md. The key is write-only: no member of any answer carries it, and
 * {@code apiKeyConfigured} comes from the flag in the database, so reading never touches the key store. The order of
 * the checks is the contract's: the gate (token, routing, body, media type, size, parse) first, then the validation of
 * the body, then the rules that need the stored state.
 */
@Path("/api/v1/settings")
@Produces(MediaType.APPLICATION_JSON)
public class SettingsResource {

    /** The media type of a merge patch (RFC 7396), the only one {@code PATCH} takes. */
    static final String MERGE_PATCH = "application/merge-patch+json";

    @Inject
    SettingsService settings;

    @GET
    public Settings get() {
        return settings.current();
    }

    @PATCH
    @Consumes(MERGE_PATCH)
    public Settings patch(JsonNode body) {
        SettingsChange change = SettingsPatch.parse(body);
        return switch (settings.apply(change)) {
            case SettingsService.Applied applied -> applied.settings();
            case SettingsService.Incomplete incomplete ->
                throw Violation.failed(List.of(
                        Violation.of("/ai/enabled", ViolationCode.SETTINGS_AI_INCOMPLETE, "missing", incomplete.missing())));
        };
    }
}
