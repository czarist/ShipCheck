package io.shipcheck.backend.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.db.DatabaseException;
import io.shipcheck.backend.db.Transactions;
import io.shipcheck.backend.model.Views.ArtifactView;
import io.shipcheck.backend.model.Views.FindingView;
import io.shipcheck.backend.model.Views.Page;
import io.shipcheck.backend.model.Views.ProjectView;
import io.shipcheck.backend.model.Views.RunView;
import io.shipcheck.backend.support.Fixtures;
import io.shipcheck.backend.support.ThrowawayDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The repositories of the read side and the deletes against a real PostgreSQL: the sort orders with their
 * tie-breaks, the filters (including a path prefix that looks like a pattern), paging, the derived counts, and
 * the delete rules, also against a worker that claims a run at the same moment.
 */
@Tag("integration")
class RepositoriesIntegrationTest {

    private static ThrowawayDatabase db;
    private static Transactions transactions;
    private static ProjectRepository projects;
    private static RunRepository runs;
    private static FindingRepository findings;
    private static ArtifactRepository artifacts;
    private static Fixtures fixtures;

    @BeforeAll
    static void createDatabase() {
        db = ThrowawayDatabase.create();
        transactions = db.transactions();
        projects = new ProjectRepository(transactions);
        runs = new RunRepository(transactions);
        findings = new FindingRepository(transactions);
        artifacts = new ArtifactRepository(transactions);
        fixtures = db.fixtures();
    }

    @AfterAll
    static void dropDatabase() {
        db.close();
    }

    @BeforeEach
    void emptyModel() {
        fixtures.reset();
    }

    /** Ids that sort in the order of {@code n}, as the tie-breaks need. */
    private static UUID id(int n) {
        return UUID.fromString(String.format("018f0000-0000-7000-8000-%012d", n));
    }

    private static List<UUID> ids(List<FindingView> items) {
        return items.stream().map(item -> UUID.fromString(item.id())).toList();
    }

    private static List<UUID> idsOf(int... numbers) {
        return java.util.Arrays.stream(numbers).mapToObj(RepositoriesIntegrationTest::id).toList();
    }

    private static ListQuery sorted(String sort) {
        return new ListQuery(200, 0, sort, List.of(), List.of(), List.of(), null);
    }

    // ---- projects ------------------------------------------------------------------------------

    @Test
    void givenAName_whenAProjectIsCreated_thenItIsStoredWithoutRunsAndFoundAgain() {
        ProjectView created = projects.create("Starfall", Instant.parse("2026-12-15T14:03:22.418Z"));

        assertEquals("Starfall", created.name());
        assertEquals("2026-12-15T14:03:22.418Z", created.createdAt());
        assertEquals(0, created.runCount());
        assertNull(created.lastRun());
        assertEquals(Optional.of(created), projects.find(UUID.fromString(created.id())));
        assertEquals(Optional.empty(), projects.find(id(404)));
    }

    @Test
    void givenProjectsThatTieOnTheSortKey_whenListed_thenTheyComeInIdOrderInBothDirections() {
        for (int n : new int[] {3, 1, 2}) {
            fixtures.project(id(n), "same", "2026-12-15T14:03:22.418Z");
        }

        for (String sort : List.of("name", "-name", "createdAt", "-createdAt")) {
            Page<ProjectView> page = projects.list(sorted(sort));
            assertEquals(List.of(id(1).toString(), id(2).toString(), id(3).toString()), page.items().stream().map(ProjectView::id).toList(), sort);
        }
    }

    @Test
    void givenProjectsOfDifferentNamesAndTimes_whenListedByEverySort_thenTheOrderIsByCodePoint() {
        fixtures.project(id(1), "b", "2026-12-15T10:00:00.000Z");
        fixtures.project(id(2), "A", "2026-12-15T12:00:00.000Z");
        fixtures.project(id(3), "é", "2026-12-15T11:00:00.000Z");
        fixtures.project(id(4), "a", "2026-12-15T09:00:00.000Z");

        assertEquals(List.of("A", "a", "b", "é"), names(projects.list(sorted("name"))));
        assertEquals(List.of("é", "b", "a", "A"), names(projects.list(sorted("-name"))));
        assertEquals(List.of("a", "b", "é", "A"), names(projects.list(sorted("createdAt"))));
        assertEquals(List.of("A", "é", "b", "a"), names(projects.list(sorted("-createdAt"))));
    }

    private static List<String> names(Page<ProjectView> page) {
        return page.items().stream().map(ProjectView::name).toList();
    }

    @Test
    void givenFiveProjects_whenPaged_thenTheTotalCoversAllPagesAndAnOffsetPastTheEndIsEmpty() {
        for (int n = 1; n <= 5; n++) {
            fixtures.project(id(n), "p" + n, "2026-12-15T14:00:0" + n + ".000Z");
        }

        Page<ProjectView> second = projects.list(new ListQuery(2, 2, "createdAt", List.of(), List.of(), List.of(), null));
        Page<ProjectView> beyond = projects.list(new ListQuery(10, 100, "createdAt", List.of(), List.of(), List.of(), null));

        assertEquals(List.of("p3", "p4"), names(second));
        assertEquals(5, second.total());
        assertEquals(2, second.limit());
        assertEquals(2, second.offset());
        assertEquals(List.of(), beyond.items());
        assertEquals(5, beyond.total());
        assertEquals(100, beyond.offset());
    }

    @Test
    void givenNoProject_whenListed_thenThePageIsEmptyWithTotalZero() {
        Page<ProjectView> page = projects.list(sorted("-createdAt"));

        assertEquals(new Page<ProjectView>(List.of(), 0, 200, 0), page);
    }

    @Test
    void givenProjectsWithRuns_whenRead_thenTheyCarryTheRunCountAndTheNewestRun() {
        UUID project = fixtures.project(id(1), "with runs", "2026-12-15T10:00:00.000Z");
        UUID empty = fixtures.project(id(2), "no runs", "2026-12-15T11:00:00.000Z");
        fixtures.run(id(10), project, "completed", "2026-12-15T10:01:00.000Z");
        fixtures.run(id(12), project, "queued", "2026-12-15T10:05:00.000Z");
        fixtures.run(id(11), project, "failed", "2026-12-15T10:05:00.000Z");

        ProjectView with = projects.find(project).orElseThrow();
        ProjectView without = projects.find(empty).orElseThrow();
        Page<ProjectView> page = projects.list(sorted("name"));

        assertEquals(3, with.runCount());
        assertEquals(id(11).toString(), with.lastRun().id(), "ties on the time go to the lower id, as in the list of runs");
        assertEquals("failed", with.lastRun().status());
        assertEquals(0, without.runCount());
        assertNull(without.lastRun());
        assertEquals(List.of(without, with), page.items());
    }

    // ---- runs ----------------------------------------------------------------------------------

    @Test
    void givenARunWithModulesFindingsAndArtifacts_whenRead_thenTheSummaryIsDerivedFromTheRows() {
        UUID project = fixtures.project(id(1), "p", "2026-12-15T10:00:00.000Z");
        UUID run = id(10);
        fixtures.run(run, project, "running", "2026-12-15T10:01:00.000Z");
        fixtures.artifacts(run, 3);
        fixtures.runModule(run, 1, "other", "running");
        fixtures.runModule(run, 0, "core", "completed");
        fixtures.finding(run, "core", "core.x", "critical", "{}", null, null, null);
        fixtures.finding(run, "core", "core.x", "critical", "{}", null, null, null);
        fixtures.finding(run, "other", "other.y", "low", "{}", "a.txt", 3, "text");

        RunView view = runs.find(run).orElseThrow();

        assertEquals(id(10).toString(), view.id());
        assertEquals(project.toString(), view.projectId());
        assertEquals("running", view.status());
        assertEquals("ingesting", view.phase());
        assertEquals(new Views.InputView("folder", "/builds/game"), view.input());
        assertNull(view.engine());
        assertEquals("2026-12-15T10:01:00.000Z", view.createdAt());
        assertEquals("2026-12-15T10:01:00.060Z", view.startedAt());
        assertNull(view.finishedAt());
        assertEquals(
                new Views.SummaryView(3, 3, Map.of("critical", 2L, "high", 0L, "medium", 0L, "low", 1L, "info", 0L)),
                view.summary());
        assertEquals(List.of("critical", "high", "medium", "low", "info"), List.copyOf(view.summary().bySeverity().keySet()));
        assertEquals(
                List.of(new Views.ModuleRunView("core", "0.1.0", "completed", 2, false),
                        new Views.ModuleRunView("other", "0.1.0", "running", 1, false)),
                view.modules());
    }

    @Test
    void givenAQueuedRunAndAFinishedOne_whenRead_thenTheTimesFollowTheLifecycle() {
        UUID project = fixtures.project(id(1), "p", "2026-12-15T10:00:00.000Z");
        fixtures.run(id(10), project, "queued", "2026-12-15T10:01:00.000Z");
        fixtures.run(id(11), project, "completed", "2026-12-15T10:01:00.000Z");

        RunView queued = runs.find(id(10)).orElseThrow();
        RunView completed = runs.find(id(11)).orElseThrow();

        assertNull(queued.phase());
        assertNull(queued.startedAt());
        assertNull(queued.finishedAt());
        assertEquals(new Views.SummaryView(0, 0, Map.of("critical", 0L, "high", 0L, "medium", 0L, "low", 0L, "info", 0L)), queued.summary());
        assertEquals(List.of(), queued.modules());
        assertEquals("2026-12-15T10:01:02.000Z", completed.finishedAt());
        assertEquals(Optional.empty(), runs.find(id(404)));
    }

    @Test
    void givenRunsOfAProject_whenListed_thenTheNewestComeFirstTiesByIdAndOtherProjectsAreNotMixedIn() {
        UUID project = fixtures.project(id(1), "p", "2026-12-15T10:00:00.000Z");
        UUID other = fixtures.project(id(2), "q", "2026-12-15T10:00:00.000Z");
        fixtures.run(id(10), project, "completed", "2026-12-15T10:01:00.000Z");
        fixtures.run(id(12), project, "queued", "2026-12-15T10:03:00.000Z");
        fixtures.run(id(11), project, "queued", "2026-12-15T10:03:00.000Z");
        fixtures.run(id(13), other, "queued", "2026-12-15T10:09:00.000Z");

        Page<RunView> all = runs.listByProject(project, ListQuery.page(50, 0)).orElseThrow();
        Page<RunView> second = runs.listByProject(project, ListQuery.page(1, 1)).orElseThrow();

        assertEquals(List.of(id(11).toString(), id(12).toString(), id(10).toString()), all.items().stream().map(RunView::id).toList());
        assertEquals(3, all.total());
        assertEquals(List.of(id(12).toString()), second.items().stream().map(RunView::id).toList());
        assertEquals(3, second.total());
        assertEquals(1, second.offset());
    }

    @Test
    void givenAProjectWithoutRunsAndAMissingProject_whenRunsAreListed_thenTheFirstIsAnEmptyPageAndTheSecondIsAbsent() {
        UUID project = fixtures.project(id(1), "p", "2026-12-15T10:00:00.000Z");

        assertEquals(new Page<RunView>(List.of(), 0, 50, 0), runs.listByProject(project, ListQuery.page(50, 0)).orElseThrow());
        assertEquals(Optional.empty(), runs.listByProject(id(404), ListQuery.page(50, 0)));
    }

    // ---- findings ------------------------------------------------------------------------------

    /** Thirteen findings of one run, chosen to tie on every sort key and to look like patterns. */
    private UUID findingsRun() {
        UUID project = fixtures.project(id(1), "p", "2026-12-15T10:00:00.000Z");
        UUID run = id(10);
        fixtures.run(run, project, "completed", "2026-12-15T10:01:00.000Z");
        String skipped = "core.entry_skipped";
        String missing = "build_integrity.missing_asset";
        fixtures.finding(id(101), run, "core", skipped, "high", "{\"skipReason\":\"symlink\"}", "Data/a.bin", null, null);
        fixtures.finding(id(102), run, "core", skipped, "medium", "{}", "Data/a.bin", null, null);
        fixtures.finding(id(103), run, "core", "core.input_empty", "medium", "{}", null, null, null);
        fixtures.finding(id(104), run, "core", skipped, "high", "{}", null, null, null);
        fixtures.finding(id(105), run, "build_integrity", missing, "critical", "{\"count\":3,\"names\":[\"a\",\"b\"],\"label\":\"x\"}", "Data/b.bin", 12, "line twelve");
        fixtures.finding(id(106), run, "build_integrity", missing, "critical", "{}", "Data/b.bin", 3, null);
        fixtures.finding(id(107), run, "core", skipped, "low", "{}", "100%_done/x", null, null);
        fixtures.finding(id(108), run, "core", skipped, "low", "{}", "100xdone/x", null, null);
        fixtures.finding(id(109), run, "core", skipped, "info", "{}", "A/Upper", null, null);
        fixtures.finding(id(110), run, "core", skipped, "info", "{}", "a/lower", null, null);
        fixtures.finding(id(111), run, "core", skipped, "high", "{}", "tie", 1, null);
        fixtures.finding(id(112), run, "core", skipped, "high", "{}", "tie", 1, null);
        fixtures.finding(id(113), run, "core", skipped, "low", "{}", "back\\slash", null, null);
        return run;
    }

    private static List<UUID> findingIds(UUID run, ListQuery query) {
        return ids(findings.list(run, query).orElseThrow().items());
    }

    @Test
    void givenFindingsThatTie_whenListedByEverySort_thenTheOrderIsTheContractsAndTiesGoByIdAscending() {
        UUID run = findingsRun();

        assertEquals(idsOf(106, 105, 104, 101, 111, 112, 102, 103, 107, 108, 113, 109, 110), findingIds(run, sorted("-severity")));
        assertEquals(idsOf(109, 110, 107, 108, 113, 102, 103, 104, 101, 111, 112, 106, 105), findingIds(run, sorted("severity")));
        assertEquals(idsOf(105, 106, 101, 102, 104, 107, 108, 109, 110, 111, 112, 113, 103), findingIds(run, sorted("code")));
        assertEquals(idsOf(103, 101, 102, 104, 107, 108, 109, 110, 111, 112, 113, 105, 106), findingIds(run, sorted("-code")));
        assertEquals(idsOf(103, 104, 107, 108, 109, 101, 102, 105, 106, 110, 113, 111, 112), findingIds(run, sorted("path")));
        assertEquals(idsOf(111, 112, 113, 110, 105, 106, 101, 102, 109, 108, 107, 103, 104), findingIds(run, sorted("-path")));
    }

    @Test
    void givenFindings_whenPaged_thenThePageAndTheTotalAreOfTheSameOrderAndFilter() {
        UUID run = findingsRun();

        Page<FindingView> page = findings.list(run, new ListQuery(3, 4, "-severity", List.of(), List.of(), List.of(), null)).orElseThrow();

        assertEquals(idsOf(111, 112, 102), ids(page.items()));
        assertEquals(13, page.total());
        assertEquals(3, page.limit());
        assertEquals(4, page.offset());
        assertEquals(List.of(), findings.list(run, new ListQuery(5, 500, "-severity", List.of(), List.of(), List.of(), null)).orElseThrow().items());
    }

    @Test
    void givenFilters_whenFindingsAreListed_thenValuesOfOneFilterAreOrAndFiltersAreAnd() {
        UUID run = findingsRun();
        ListQuery critical = new ListQuery(200, 0, "-severity", List.of("critical"), List.of(), List.of(), null);
        ListQuery criticalOrInfo = new ListQuery(200, 0, "-severity", List.of("critical", "info"), List.of(), List.of(), null);
        ListQuery module = new ListQuery(200, 0, "-severity", List.of(), List.of("build_integrity"), List.of(), null);
        ListQuery codeAndSeverity = new ListQuery(200, 0, "-severity", List.of("medium"), List.of(), List.of("core.input_empty"), null);
        ListQuery moduleAndSeverity = new ListQuery(200, 0, "-severity", List.of("high"), List.of("core"), List.of(), null);
        ListQuery nothing = new ListQuery(200, 0, "-severity", List.of(), List.of(), List.of("core.no_such_code"), null);

        assertEquals(idsOf(106, 105), findingIds(run, critical));
        assertEquals(idsOf(106, 105, 109, 110), findingIds(run, criticalOrInfo));
        assertEquals(idsOf(106, 105), findingIds(run, module));
        assertEquals(idsOf(103), findingIds(run, codeAndSeverity));
        assertEquals(idsOf(104, 101, 111, 112), findingIds(run, moduleAndSeverity));
        assertEquals(new Page<FindingView>(List.of(), 0, 200, 0), findings.list(run, nothing).orElseThrow());
        assertEquals(2, findings.list(run, critical).orElseThrow().total());
    }

    @Test
    void givenAPathPrefix_whenFindingsAreListed_thenItIsLiteralAndCaseSensitive() {
        UUID run = findingsRun();

        assertEquals(idsOf(106, 105, 101, 102), findingIds(run, withPrefix("Data/")));
        assertEquals(idsOf(), findingIds(run, withPrefix("data/")), "case sensitive");
        assertEquals(idsOf(107), findingIds(run, withPrefix("100%")), "a percent is a percent");
        assertEquals(idsOf(107), findingIds(run, withPrefix("100%_")), "an underscore is an underscore");
        assertEquals(idsOf(), findingIds(run, withPrefix("100_")), "and not a single-character wildcard");
        assertEquals(idsOf(113), findingIds(run, withPrefix("back\\")), "a backslash is a backslash");
        assertEquals(idsOf(113), findingIds(run, withPrefix("back\\s")));
        assertEquals(idsOf(), findingIds(run, withPrefix("%")));
        assertEquals(idsOf(), findingIds(run, withPrefix("_")));
        assertEquals(idsOf(), findingIds(run, withPrefix("Data/b.bin/more")));
        assertEquals(idsOf(), findingIds(run, withPrefix("x\u0000")), "no path has a NUL");
        assertEquals(0, findings.list(run, withPrefix("x\u0000")).orElseThrow().total());
        assertEquals(idsOf(111, 112), findingIds(run, withPrefix("tie")));
    }

    private static ListQuery withPrefix(String prefix) {
        return new ListQuery(200, 0, "-severity", List.of(), List.of(), List.of(), prefix);
    }

    @Test
    void givenAFinding_whenRead_thenItsParamsLocationAndEvidenceAreTheStoredOnes() {
        UUID run = findingsRun();

        List<FindingView> items = findings.list(run, withPrefix("Data/b")).orElseThrow().items();
        FindingView withEverything = items.get(1);
        FindingView withoutAnything = items.get(0);

        assertEquals(id(105).toString(), withEverything.id());
        assertEquals(run.toString(), withEverything.runId());
        assertEquals("build_integrity", withEverything.moduleId());
        assertEquals("build_integrity.missing_asset", withEverything.code());
        assertEquals("critical", withEverything.severity());
        assertEquals(Map.of("count", 3, "names", List.of("a", "b"), "label", "x"), withEverything.params());
        assertEquals(new Views.LocationView("Data/b.bin", 12), withEverything.location());
        assertEquals(new Views.EvidenceView("line twelve"), withEverything.evidence());
        assertEquals(Map.of(), withoutAnything.params());
        assertEquals(new Views.LocationView("Data/b.bin", 3), withoutAnything.location());
        assertNull(withoutAnything.evidence().excerpt());
        FindingView about = findings.list(run, new ListQuery(200, 0, "-severity", List.of(), List.of(), List.of("core.input_empty"), null)).orElseThrow().items().get(0);
        assertEquals(new Views.LocationView(null, null), about.location());
    }

    @Test
    void givenAMissingRun_whenFindingsOrArtifactsAreListed_thenTheAnswerIsAbsent() {
        assertEquals(Optional.empty(), findings.list(id(404), sorted("-severity")));
        assertEquals(Optional.empty(), artifacts.list(id(404), sorted("path")));
    }

    // ---- artifacts -----------------------------------------------------------------------------

    private UUID artifactsRun() {
        UUID project = fixtures.project(id(1), "p", "2026-12-15T10:00:00.000Z");
        UUID run = id(10);
        fixtures.run(run, project, "completed", "2026-12-15T10:01:00.000Z");
        fixtures.artifact(id(201), run, "Data/b.bin", 10);
        fixtures.artifact(id(202), run, "Data/a.bin", 10);
        fixtures.artifact(id(203), run, "a.txt", 5);
        fixtures.artifact(id(204), run, "100%_x", 0);
        fixtures.artifact(id(205), run, "100xx", 0);
        fixtures.artifact(id(206), run, "Z", 99);
        fixtures.artifact(id(207), run, "é", 7);
        fixtures.artifact(id(208), run, "Data/sub/c.bin", 10);
        return run;
    }

    private static List<UUID> artifactIds(UUID run, String sort, String prefix) {
        return artifacts.list(run, new ListQuery(200, 0, sort, List.of(), List.of(), List.of(), prefix)).orElseThrow().items().stream()
                .map(item -> UUID.fromString(item.id()))
                .toList();
    }

    @Test
    void givenArtifacts_whenListedByEverySort_thenTheOrderIsByCodePointAndSizeTiesGoByIdAscending() {
        UUID run = artifactsRun();

        assertEquals(idsOf(204, 205, 202, 201, 208, 206, 203, 207), artifactIds(run, "path", null));
        assertEquals(idsOf(207, 203, 206, 208, 201, 202, 205, 204), artifactIds(run, "-path", null));
        assertEquals(idsOf(204, 205, 203, 207, 201, 202, 208, 206), artifactIds(run, "sizeBytes", null));
        assertEquals(idsOf(206, 201, 202, 208, 207, 203, 204, 205), artifactIds(run, "-sizeBytes", null));
    }

    @Test
    void givenArtifacts_whenFilteredByPrefixAndPaged_thenTheTotalIsOfTheFilter() {
        UUID run = artifactsRun();

        assertEquals(idsOf(202, 201, 208), artifactIds(run, "path", "Data/"));
        assertEquals(idsOf(208), artifactIds(run, "path", "Data/s"));
        assertEquals(idsOf(204), artifactIds(run, "path", "100%"));
        assertEquals(idsOf(), artifactIds(run, "path", "100_"));
        assertEquals(idsOf(), artifactIds(run, "path", "data"));
        assertEquals(idsOf(), artifactIds(run, "path", "\u0000"));
        assertEquals(idsOf(207), artifactIds(run, "path", "é"));

        Page<ArtifactView> page = artifacts.list(run, new ListQuery(2, 1, "path", List.of(), List.of(), List.of(), "Data/")).orElseThrow();
        assertEquals(List.of("Data/b.bin", "Data/sub/c.bin"), page.items().stream().map(ArtifactView::path).toList());
        assertEquals(3, page.total());
        assertEquals(new ArtifactView(id(201).toString(), "Data/b.bin", 10), page.items().get(0));
        assertEquals(0, artifacts.list(run, new ListQuery(2, 1, "path", List.of(), List.of(), List.of(), "\u0000")).orElseThrow().total());
    }

    @Test
    void givenManyArtifacts_whenAPageIsRead_thenOnlyThePageIsReturnedWithTheFullTotal() {
        UUID project = fixtures.project(id(1), "p", "2026-12-15T10:00:00.000Z");
        fixtures.run(id(10), project, "completed", "2026-12-15T10:01:00.000Z");
        fixtures.artifacts(id(10), 2500);

        Page<ArtifactView> page = artifacts.list(id(10), new ListQuery(200, 2400, "path", List.of(), List.of(), List.of(), null)).orElseThrow();

        assertEquals(100, page.items().size());
        assertEquals(2500, page.total());
        assertEquals("file-002400.bin", page.items().get(0).path());
        assertEquals(2500, runs.find(id(10)).orElseThrow().summary().artifacts());
    }

    // ---- deletes -------------------------------------------------------------------------------

    private UUID runWith(String status) {
        UUID project = fixtures.project(id(1), "p", "2026-12-15T10:00:00.000Z");
        UUID run = id(10);
        fixtures.run(run, project, status, "2026-12-15T10:01:00.000Z");
        fixtures.runModule(run, 0, "core", status.equals("running") ? "running" : "completed");
        fixtures.artifact(run, "a", 1);
        fixtures.finding(run, "core", "core.x", "low", "{}", null, null, null);
        return run;
    }

    private long rows(String table) throws SQLException {
        return db.count("SELECT count(*) FROM " + table);
    }

    @Test
    void givenARunThatIsNotRunning_whenItIsDeleted_thenItAndWhatItOwnsAreGone() throws SQLException {
        for (String status : List.of("queued", "completed", "failed")) {
            fixtures.reset();
            UUID run = runWith(status);

            assertEquals(DeleteOutcome.DELETED, runs.delete(run), status);

            assertEquals(Optional.empty(), runs.find(run), status);
            assertEquals(0, rows("run_module") + rows("artifact") + rows("finding") + rows("analysis_run"), status);
            assertEquals(1, rows("project"), "the project stays");
        }
    }

    @Test
    void givenARunThatIsRunning_whenItIsDeleted_thenItIsRefusedAndNothingChanges() throws SQLException {
        UUID run = runWith("running");

        assertEquals(DeleteOutcome.IN_PROGRESS, runs.delete(run));

        assertEquals(1, rows("analysis_run"));
        assertEquals(1, rows("finding"));
        assertEquals(DeleteOutcome.NOT_FOUND, runs.delete(id(404)));
    }

    @Test
    void givenAProjectWithoutRunningRuns_whenItIsDeleted_thenEverythingItOwnsGoesWithIt() throws SQLException {
        UUID project = id(1);
        runWith("completed");
        fixtures.run(id(11), project, "queued", "2026-12-15T10:02:00.000Z");

        assertEquals(DeleteOutcome.DELETED, projects.delete(project));

        for (String table : List.of("project", "analysis_run", "run_module", "artifact", "finding")) {
            assertEquals(0, rows(table), table);
        }
        assertEquals(DeleteOutcome.NOT_FOUND, projects.delete(project));
    }

    @Test
    void givenAProjectWithARunningRun_whenItIsDeleted_thenItIsRefusedAndNothingChanges() throws SQLException {
        UUID project = id(1);
        runWith("completed");
        fixtures.run(id(11), project, "running", "2026-12-15T10:02:00.000Z");

        assertEquals(DeleteOutcome.IN_PROGRESS, projects.delete(project));

        assertEquals(1, rows("project"));
        assertEquals(2, rows("analysis_run"));
        assertEquals(1, rows("finding"));
    }

    @Test
    void givenAnEmptyProject_whenItIsDeleted_thenItIsGone() throws SQLException {
        fixtures.project(id(1), "p", "2026-12-15T10:00:00.000Z");

        assertEquals(DeleteOutcome.DELETED, projects.delete(id(1)));
        assertEquals(0, rows("project"));
    }

    // ---- a worker that claims a queued run while it is being deleted ---------------------------

    /**
     * The worker of B4 starts a run with one UPDATE in a transaction of its own. This test is that worker: it
     * claims the run and keeps the transaction open while a delete starts, then commits. The delete must wait
     * for it and then see a running run, instead of removing a run that is being processed.
     */
    private <T> T deleteWhileClaimed(java.util.function.Supplier<T> delete) throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection worker = db.dataSource().getConnection()) {
            worker.setAutoCommit(false);
            try (Statement claim = worker.createStatement()) {
                claim.executeUpdate("UPDATE analysis_run SET status = 'running', phase = 'ingesting', started_at = now() WHERE status = 'queued'");
            }
            Callable<T> task = delete::get;
            Future<T> deleted = pool.submit(task);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (db.count("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'") == 0) {
                assertFalse(System.nanoTime() > deadline, "the delete waits for the claim");
                assertFalse(deleted.isDone(), () -> "the delete must wait for the claim, but it already finished");
                Thread.sleep(20);
            }
            worker.commit();
            return deleted.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void givenAWorkerThatClaimsAQueuedRun_whenTheRunIsDeletedAtTheSameTime_thenItIsRefusedAsRunning() throws Exception {
        UUID run = runWith("queued");

        DeleteOutcome outcome = deleteWhileClaimed(() -> runs.delete(run));

        assertEquals(DeleteOutcome.IN_PROGRESS, outcome);
        assertEquals("running", db.scalar("SELECT status FROM analysis_run WHERE id = ?", run));
        assertEquals(1, rows("finding"));
    }

    @Test
    void givenAWorkerThatClaimsAQueuedRun_whenItsProjectIsDeletedAtTheSameTime_thenItIsRefusedAsRunning() throws Exception {
        runWith("queued");

        DeleteOutcome outcome = deleteWhileClaimed(() -> projects.delete(id(1)));

        assertEquals(DeleteOutcome.IN_PROGRESS, outcome);
        assertEquals(1, rows("project"));
        assertEquals(1, rows("analysis_run"));
    }

    // ---- transactions against the real database ------------------------------------------------

    @Test
    void givenAReadInTheMiddleOfAnInsert_whenItCountsTwice_thenBothCountsAreOfTheSameSnapshot() {
        fixtures.project(id(1), "p", "2026-12-15T10:00:00.000Z");

        long[] counts = transactions.read(connection -> {
            long before = scalar(connection, "SELECT count(*) FROM project");
            fixtures.project(id(2), "q", "2026-12-15T10:00:00.000Z");
            long after = scalar(connection, "SELECT count(*) FROM project");
            return new long[] {before, after};
        });

        assertEquals(1, counts[0]);
        assertEquals(1, counts[1], "the insert committed meanwhile is not seen inside the snapshot");
        assertEquals(2, projects.list(sorted("name")).total());
    }

    @Test
    void givenAWriteThatFails_whenItRollsBack_thenNothingOfItIsStored() throws SQLException {
        DatabaseException failure = assertThrows(DatabaseException.class, () -> transactions.write(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO project VALUES (gen_random_uuid(), 'half', now())");
                statement.executeUpdate("INSERT INTO project VALUES (gen_random_uuid(), '', now())");
            }
            return null;
        }));

        assertEquals("23514", failure.sqlState());
        assertEquals(0, rows("project"));
    }

    @Test
    void givenAWriteInAReadTransaction_whenItIsAttempted_thenTheDatabaseRefusesIt() throws SQLException {
        DatabaseException failure = assertThrows(DatabaseException.class, () -> transactions.read(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO project VALUES (gen_random_uuid(), 'x', now())");
            }
            return null;
        }));

        assertEquals("25006", failure.sqlState());
        assertEquals(0, rows("project"));
        assertTrue(failure.getMessage().contains("25006"));
    }

    private static long scalar(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
                var rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
