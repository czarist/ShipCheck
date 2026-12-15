package io.shipcheck.backend;

import static io.shipcheck.backend.support.Api.authed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.shipcheck.backend.core.CoreModule;
import io.shipcheck.backend.core.ModuleRegistry;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InvalidFindingException;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import io.shipcheck.backend.support.Contract;
import io.shipcheck.backend.support.Errors;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.ModuleTestKit;
import io.shipcheck.backend.support.Modules;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * B3: the core data model, the module interface and the read side of the API. The criteria that go through
 * HTTP; the schema rules, the registry rules, the sandbox and the query rules have their own layers (see the
 * traceability table of docs/testing.md). Runs cannot be created through the API before B4, so the rows a
 * run will have are inserted with SQL, in the shape the schema allows.
 */
@QuarkusTest
@Tag("acceptance")
class B3AcceptanceTest {

    private static final String PROJECT = "018f0000-0000-7000-8000-000000000001";
    private static final String RUN = "018f0000-0000-7000-8000-000000000010";

    @Inject
    DataSource dataSource;

    Fixtures fixtures;

    @BeforeEach
    void emptyModel() {
        fixtures = new Fixtures(dataSource);
        fixtures.reset();
    }

    private static JsonNode json(Response response) {
        return Contract.json(response.asString());
    }

    @Test
    void givenTheBackend_whenTheModulesAreListed_thenCoreIsReadyAndItsCodesAreTheFindingCodeEnumOfTheContract() {
        Response response = authed().get("/api/v1/modules");

        Contract.assertConforms(response, "ModuleList");
        JsonNode core = null;
        for (JsonNode item : json(response).get("items")) {
            if ("core".equals(item.get("id").asString())) {
                core = item;
            }
        }
        assertNotNull(core, "core is listed (the list is ordered by id, so it is not always the first)");
        assertEquals("ready", core.get("state").asString());
        Set<String> listed = new TreeSet<>();
        core.get("findingCodes").forEach(code -> listed.add(code.asString()));
        Set<String> contract = new TreeSet<>();
        Contract.openapi().at("/components/schemas/FindingCode/enum").forEach(code -> {
            if (code.asString().startsWith("core.")) {
                contract.add(code.asString());
            }
        });
        assertEquals(contract, listed, "the codes the module declares are the codes the contract publishes");
        assertEquals(7, listed.size());
    }

    @Test
    void givenAProject_whenItIsCreatedListedReadAndDeleted_thenEachStepFollowsTheContract() {
        Response created = authed().contentType("application/json").body("{\"name\":\"  Starfall  \"}").post("/api/v1/projects");

        assertEquals(201, created.statusCode());
        Contract.assertConforms(created, "Project");
        String id = created.jsonPath().getString("id");
        assertEquals("/api/v1/projects/" + id, created.header("Location"));
        assertEquals("Starfall", created.jsonPath().getString("name"));
        assertEquals(0, created.jsonPath().getInt("runCount"));

        JsonNode list = json(authed().get("/api/v1/projects"));
        assertEquals(1, list.get("total").asInt());
        assertEquals(id, list.get("items").get(0).get("id").asString());
        assertEquals(json(created), json(authed().get("/api/v1/projects/" + id)));
        assertEquals(0, json(authed().get("/api/v1/projects/" + id + "/runs")).get("total").asInt());

        assertEquals(204, authed().delete("/api/v1/projects/" + id).statusCode());
        Errors.assertError(authed().get("/api/v1/projects/" + id), 404, "project.not_found", Map.of());
        assertEquals(0, json(authed().get("/api/v1/projects")).get("total").asInt());
    }

    @Test
    void givenARunWithModulesFindingsAndArtifacts_whenItsResultIsRead_thenTheNumbersAgreeAndFindingsHaveCodesAndParamsOnly() {
        fixtures.project(UUID.fromString(PROJECT), "Starfall", "2026-12-15T14:03:22.418Z");
        fixtures.run(UUID.fromString(RUN), UUID.fromString(PROJECT), "completed", "2026-12-15T14:04:00.000Z");
        UUID run = UUID.fromString(RUN);
        fixtures.runModule(run, 0, "core", "completed");
        fixtures.finding(run, "core", "core.entry_skipped", "high", "{\"skipReason\":\"symlink\"}", "Data/link", null, "link");
        fixtures.finding(run, "core", "core.entry_skipped", "medium", "{\"skipReason\":\"encrypted\"}", "Data/secret.zip", null, null);
        fixtures.finding(run, "core", "core.input_empty", "medium", "{}", null, null, null);
        fixtures.artifacts(run, 12);

        JsonNode view = json(authed().get("/api/v1/runs/" + RUN));
        Response findingsResponse = authed().get("/api/v1/runs/" + RUN + "/findings");
        JsonNode findings = json(findingsResponse);
        JsonNode artifacts = json(authed().get("/api/v1/runs/" + RUN + "/artifacts?limit=5"));

        Contract.assertConforms(authed().get("/api/v1/runs/" + RUN), "Run");
        Contract.assertConforms(findingsResponse, "FindingList");
        assertEquals(findings.get("total").asInt(), view.get("summary").get("findings").asInt());
        assertEquals(3, view.get("summary").get("findings").asInt());
        long bySeverity = 0;
        for (JsonNode count : view.get("summary").get("bySeverity")) {
            bySeverity += count.asLong();
        }
        assertEquals(3, bySeverity, "the severities add up to the findings");
        assertEquals(3, view.get("modules").get(0).get("findings").asInt());
        assertEquals(artifacts.get("total").asInt(), view.get("summary").get("artifacts").asInt());
        assertEquals(5, artifacts.get("items").size());

        Set<String> contractCodes = new TreeSet<>();
        Contract.openapi().at("/components/schemas/FindingCode/enum").forEach(code -> contractCodes.add(code.asString()));
        Set<String> members = Set.of("id", "runId", "moduleId", "code", "severity", "params", "location", "evidence");
        for (JsonNode finding : findings.get("items")) {
            Set<String> names = new TreeSet<>();
            finding.properties().forEach(member -> names.add(member.getKey()));
            assertEquals(new TreeSet<>(members), names, "a finding has a code and params, and no display text");
            assertTrue(contractCodes.contains(finding.get("code").asString()), finding.get("code").asString());
        }
        assertEquals("core.entry_skipped", findings.get("items").get(0).get("code").asString());
        assertEquals("symlink", findings.get("items").get(0).get("params").get("skipReason").asString());
    }

    @Test
    void givenRunsInEachState_whenTheyAreDeleted_thenAQueuedRunIsCancelledAndARunningOneIsRefused() {
        fixtures.project(UUID.fromString(PROJECT), "Starfall", "2026-12-15T14:03:22.418Z");
        UUID queued = fixtures.run(UUID.fromString(PROJECT), "queued", "2026-12-15T14:04:00.000Z");
        UUID running = fixtures.run(UUID.fromString(PROJECT), "running", "2026-12-15T14:05:00.000Z");

        assertEquals(204, authed().delete("/api/v1/runs/" + queued).statusCode());
        Errors.assertError(authed().get("/api/v1/runs/" + queued), 404, "run.not_found", Map.of());
        Errors.assertError(authed().delete("/api/v1/runs/" + running), 409, "run.in_progress", Map.of());
        Errors.assertError(authed().delete("/api/v1/projects/" + PROJECT), 409, "run.in_progress", Map.of());
        assertEquals("running", authed().get("/api/v1/runs/" + running).jsonPath().getString("status"));

        fixtures.execute("UPDATE analysis_run SET status = 'completed', phase = NULL, finished_at = now() WHERE id = ?", running);

        assertEquals(204, authed().delete("/api/v1/projects/" + PROJECT).statusCode());
        Errors.assertError(authed().get("/api/v1/runs/" + running), 404, "run.not_found", Map.of());
    }

    @Test
    void givenQueriesThatBreakTheRules_whenListed_thenTheViolationsAreCodesAndParametersAndNeverTheValues() {
        fixtures.project(UUID.fromString(PROJECT), "Starfall", "2026-12-15T14:03:22.418Z");

        Response response = authed().get("/api/v1/projects?limit=500&sort=password");

        Errors.assertError(response, 400, "validation.failed");
        assertEquals(
                List.of(
                        Map.of("field", "/query/limit", "code", "validation.out_of_range", "params", Map.of("min", 1, "max", 200)),
                        Map.of("field", "/query/sort", "code", "validation.invalid_value", "params", Map.of())),
                response.jsonPath().getList("params.violations"));
        assertFalse(response.asString().contains("password"));
        assertFalse(response.asString().contains("500"));
    }

    // ---- the module interface (no HTTP: modules know nothing about it) -------------------------

    @Test
    void givenAModule_whenItEmitsFindings_thenTheCoreStoresOnlyWhatItDeclaredInACanonicalOrder() throws Exception {
        ModuleDescriptor descriptor = Modules.descriptor(
                "sample",
                new FindingCodeSpec(
                        "sample.large_file", Set.of(Severity.HIGH), List.of(ParamSpec.required("sizeBytes", ParamType.INTEGER))));
        var module = Modules.analyzing(descriptor, context -> {
            List<String> paths = new ArrayList<>(List.of("b.bin", "a.bin"));
            for (String path : paths) {
                context.findings().emit(new FindingDraft(
                        "sample.large_file", Severity.HIGH, Map.of("sizeBytes", 42L), path, null, "line\u0007one"));
            }
        });
        new ModuleRegistry(List.of(new CoreModule(), module));

        ModuleTestKit.Outcome outcome = ModuleTestKit.run(module, ModuleTestKit.text("a.bin", "x"));

        assertEquals(List.of("a.bin", "b.bin"), outcome.findings().stream().map(finding -> finding.path()).toList(), "canonical order, not emission order");
        assertEquals("line�one", outcome.findings().get(0).excerpt(), "control characters of file-derived text are replaced");
        ModuleTestKit.assertEveryDeclaredCodeIsProduced(descriptor, List.of(outcome));

        var undeclared = Modules.analyzing(
                descriptor, context -> context.findings().emit(FindingDraft.about("sample.other", Severity.HIGH, Map.of())));
        assertThrows(InvalidFindingException.class, () -> ModuleTestKit.run(undeclared, ModuleTestKit.text("a.bin", "x")));
    }
}
