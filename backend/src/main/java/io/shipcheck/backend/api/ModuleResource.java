package io.shipcheck.backend.api;

import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.core.RegisteredModule;
import io.shipcheck.backend.model.Views.ModuleView;
import io.shipcheck.backend.module.ReportEnricher;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;

/**
 * {@code GET /api/v1/modules}: the complete, read-only list of the modules compiled into the backend,
 * ordered by id, with their start-up state and the codes they declare. It answers from memory, so it works
 * without the database.
 */
@Path("/api/v1/modules")
@Produces(MediaType.APPLICATION_JSON)
public class ModuleResource {

    @Inject
    ModuleRegistry modules;

    @GET
    public ModuleList list() {
        List<ModuleView> items = modules.modules().stream().map(ModuleResource::view).toList();
        return new ModuleList(items);
    }

    private static ModuleView view(RegisteredModule module) {
        return new ModuleView(
                module.id(),
                module.descriptor().version(),
                module.state().wire(),
                ModuleRegistry.codesOf(module.descriptor()),
                module.module() instanceof ReportEnricher);
    }

    /** The body of docs/api.md "GET /modules". */
    public record ModuleList(List<ModuleView> items) {}
}
