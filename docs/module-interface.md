# Analyzer module interface

| | |
| --- | --- |
| Version | **0.1.7** (a patch of 0.1.6, B25: one row of the Sandbox table; 0.1.6 is a patch of 0.1.5; B7 implements the skipped entries and the result channel, B8 the two clarifications of 0.1.5, the enrichment SPI is implemented by B9, with no change to its text; 0.1.6 is written by B10 stage 1 and implemented by B10 and B11) |
| Status | 0.1.0 to 0.1.5 **approved** (0.1.6 and 0.1.7 are additive patches, 0.1.7 with B25) (0.1.3: 2026-12-15; 0.1.4: approved with B7 stage 1, 2026-12-15, `DECISIONS.md` #34 to #40; 0.1.5: found by B8 and its review, 2026-12-15, no rule that a module relied on changes). **0.1.6 is approved** with `docs/input-sequence.md` (B10 stage 1, 2026-12-15, `DECISIONS.md` #41 to #43; items (1) and (2) of its changelog row, decisions IS-9 and IS-2 of that document, were accepted by the coordinator on 2026-12-15) and **implemented by B10** (the `moduleIds` selection in the core's per-run step 3, the module `input_sequence`). |
| Owner | backend lane (B3) |
| Consumers | backend modules (B7 Build Integrity, B10 Input Sequence and every later module), engine adapters, the test harness of B3 |
| Related | `docs/api.md` 0.3.0 ("Findings", `FindingCode`, param naming rules, the result endpoint) and `docs/api.openapi.yaml`, `docs/i18n.md` (finding codes become text in the frontend), `SECURITY.md` ("Analyzed inputs", "AI"), `DECISIONS.md` #8 (codes, never text), #9 (AI), #10 (engines and inputs) |

"Must", "never" and "may" are normative. Only the backend lane edits this file. A change after approval bumps the version, and the coordinator opens follow-up tasks for the modules.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-15 | First version: the interface, the lifecycle, the determinism rules, the engine adapters, the registration rules and the checklist for B7 and B10. |
| 0.1.1 | 2026-12-15 | Additive, found by the review of B3 (R2 accepts it: no module re-declares). Start-up step 4: an unreachable database is a warning and the start continues, `recordModules()` is idempotent and runs again before the first run; a reachable database that refuses the write stops the start. The sink bounds a list param to 100 items and the params of a finding to 8192 bytes of canonical JSON, and a violation fails the module like any invalid finding. A `Detection` confidence outside 0 to 100 is a defect of the adapter and counts as 0. The sandbox also forbids `java.sql`, `javax.sql`, Agroal, Flyway, Vert.x, `javax.net`, `FileChannel`, `ZipFile` and `JarFile`. R10 is stated for every registered module and every param type. The schema needs a UTF8 database. |
| 0.1.2 | 2026-12-15 | Corrections and clarifications found by the reviews of B3 and B4a (R2 accepts it: a patch, no module re-declares, and no module's behaviour changes). **Start-up step 4 corrected:** the 0.1.1 row said that an unreachable database is a warning and the start continues; with the shipped configuration (`quarkus.flyway.migrate-at-start=true`) it is not: the migration fails first and the start stops before anything is served (exit 1, proved on the packaged jar by `UnreachableDatabaseIT`), and the warning branch is reached only with the migrations off or a database lost between the migration and this step. **The sink replaces lone surrogates** (half of a surrogate pair, which UTF-8 and the database cannot hold) by U+FFFD like control characters, in `path`, `excerpt` and every string param. **The core's own findings** go through a sink of their own, `RunFindingSink.forIngestion` (the same descriptor check, cap per code and canonical order; the `path` of `core.entry_skipped` is the name of an entry, which need not be a valid inventory path, and is cut at 1024 characters instead of being refused), not around the sink. The packages table has `io.shipcheck.backend.ingest`. Migration V2 enforces the UTF8 database (an error that names the encoding found) instead of assuming it. |
| 0.1.3 | 2026-12-15 | Clarification found by B5 (R2 accepts it: a patch, no rule and no module changes). The "AI" section names what B5 delivered: `io.shipcheck.backend.ai.AiAnalysisService` exists and `ai/AiPackageTest` ties the name that the sandbox bans to it; its entry point, `complete(runId, AiPrompt, cancelled)`, gives an `AiResult` for every failure (a `RuntimeException` of the wire or of the settings is caught; an `Error` is not), and B9's enrichment step is the only caller. The prompt is an `AiPrompt`: an instruction that is a constant of the module and facts (label chosen by the module, value that may be file text), never file text in the instruction. No module-facing type changes. |
| 0.1.4 | 2026-12-15 | **Additive, R2 accepts it: a patch, no module re-declares. Implemented by B7: (1) and (2) and `SafeJson`; (3) is B9's.** Four additions that `docs/manifest.md` needs, all announced by earlier versions: (1) `InputFiles.skippedEntries()` and `skippedEntriesComplete()` (the read-only list that 0.1.0 said B7 may add, "What a module receives"); (2) the second output channel, `AnalysisContext.results()` with a `ResultSink` and one bounded JSON document per module and run ("Output channels", decision M13), stored when the module ends `completed`; (3) the enrichment SPI of B9 in `io.shipcheck.backend.module` (`ReportEnricher`, `ReportPrompt`, `ReportFact`, `EnrichmentInput`: it does not use `io.shipcheck.backend.ai`, which the sandbox bans for modules; the core maps it to an `AiPrompt`), decision M10; (4) `ModuleDescriptor` is unchanged: a module that has an AI report is one whose bean also implements `ReportEnricher` (the registry reads that, `GET /modules` reports it as `aiReport`, `docs/api.md`). (5) Test note, not a rule of the interface: a module that is delivered over several tasks (Build Integrity: B7, B8, B9) is `0.1.0` in its release; the descriptor of an intermediate commit declares the codes and params that commit implements, and the contract tests keep a temporary set of pending codes for the rest (`PendingContract` in the tests, each with the severities and params of its row in `docs/api.md`), checked as `declared ∪ pending = FindingCode enum` and `declared ∩ pending = ∅`, and held to the contract exactly as a declared code is (`docs/testing.md`, "Acceptance traceability", the B7 row of the contract). Decisions M18 to M20 below. |
| 0.1.5 | 2026-12-15 | **Clarifications found by B8 and its review (R2 accepts it: a patch, no module re-declares).** **(1) A file that grew since the walk (`InputFiles.open`):** the stream still delivers no more than the recorded size, and it now **fails with an `IOException` when the reader has had every recorded byte, asks for more and the file has more** (before, it ended there, so a module hashed the prefix of a grown file and took it for the file). A reader that stops at the recorded size (`readUpTo(entry, n)` with `n` at most the size, a read loop bounded by the size) never asks and sees no difference; one that asks for more than the size (`readAllBytes`, `readUpTo(entry, big)`) of a grown file gets the `IOException` the section "What a module receives" already tells it to handle. A file that shrank ends early, as before. **(2) The clock:** `context.clock()` stays metadata, **except for a time bound that the module's format document states and that is a configuration limit of the backend** (Build Integrity's `shipcheck.build-integrity.hash-time-limit`, `docs/manifest.md` 4.4). A result that depends on such a bound is not deterministic across machines, and the module says so in a finding when it happens; a run that never reaches the bound is deterministic. The clock is the wall clock of the application and can be set back: a module that decides with it takes a reading that is earlier than the one before it as the bound reached (never as time that did not pass). |
| 0.1.6 | 2026-12-15 | **Live with B10, additive, R2 accepts it: a patch, no module re-declares.** Three additions that `docs/input-sequence.md` needs. **(1) D7 clarified:** a threshold may be a **configuration property of the backend** when the module's format document says so, names the property and its range, and says that the value in force is recorded in the finding it decides and in the module's result document; a property is a quality bar that a project may move (what counts as "too large"), never the definition of a measurement or the amount of evidence, which stay constants of the module version. A property is read like `shipcheck.build-integrity.*` (`@ConfigMapping` of the module's own package, validated at start with an error that names the property). The result is deterministic for a given configuration; D2 is unchanged (no other time source, no environment variable). **(2) Per run, step 3 (decision IS-2, accepted 2026-12-15; a run whose `moduleIds` is absent, a `NULL` column, runs every module):** a row is also `skipped` when the run request names modules (`moduleIds`, `docs/api.md`, `POST /projects/{projectId}/runs`) and this one is not among them; `core` always runs and is never named. **(3) "Parsers":** `SafeJson` is used by the second module with its own limits, as 0.1.4 foresaw; B10 may add an option to build the pointer of an event only on demand if 500000-row recordings are too slow with it (an additive change to the SPI package, an additive patch of this document at that time). Decision M21 below. |
| 0.1.7 | 2026-12-18 | **Additive, enforced by `ModuleSandboxTest`; no existing module is affected (none references an image API).** The "Sandbox" table gains the group Images (`javax.imageio.*`, `java.awt.image.*`, `javax.swing.*`), which `docs/ui-contrast.md` 7 requires. Found by B25. |

## Principles

1. **A core and modules.** The core ingests the input, detects the engine, runs the modules and stores their findings. A module knows one kind of problem (build integrity, input sequences) and nothing about HTTP, the database or the user interface.
2. **Deterministic first.** The same input, module version, adapter version and configuration (the thresholds that D7 allows as properties) give the same findings. Rules are code, not prompts.
3. **AI is optional.** A module produces its complete result without AI. The AI only adds an explanation afterwards, from findings, and its absence or failure changes nothing (see "AI").
4. **Read-only.** A module never executes, loads or modifies anything of the input, and has no way to: it reads through `InputFiles` only.
5. **A finding, not a crash.** Bad input, an unsupported file or a limit produces a finding. An unexpected error of a module fails that module, with a finding, and never the run.
6. **Codes, never text.** A finding is a code plus params (`docs/api.md`, "Findings"). The module has no display text and no locale.
7. **Compiled in.** Modules are classes of the backend, discovered at build time. The backend never loads code from disk, from the input or from the network.
8. **One catalogue.** What the modules declare equals the `FindingCode` enum and the `Finding.params` of the YAML. A test fails when they differ.

## Vocabulary

| Term | Meaning |
| --- | --- |
| Core | The pipeline and the built-in module `core` (ingestion, run-level findings). |
| Module | A class implementing `AnalyzerModule`, one CDI bean, with a unique `id` (`^[a-z][a-z0-9_]{0,39}$`) that is also the prefix of every finding code it owns. |
| Engine adapter | A class implementing `EngineAdapter`: knowledge of one game engine (Unity, Godot, Unreal, or none: `generic`). It plugs into modules through capabilities. |
| Capability | An interface, defined by a module, that adapters implement to give that module engine-specific knowledge (for example, how to list the assets a scene references). |
| Input | The folder or zip of a run, seen through `InputFiles`. |
| Inventory | The list of files the core read, the artifacts of the run. |

## Packages

```text
io.shipcheck.backend.module            the SPI of this document: what a module implements and receives
io.shipcheck.backend.core              the pipeline and the built-in module `core`
io.shipcheck.backend.ingest            the ingestion: the folder walk, the zip reader and extractor, the limits, the work folder
io.shipcheck.backend.engine            EngineAdapter implementations (one sub-package per engine)
io.shipcheck.backend.modules.<id>      one package per module (the capability interfaces it owns are in <id>.spi)
```

Allowed dependencies, enforced by the sandbox test (see "Sandbox"):

| From | May use |
| --- | --- |
| a class of `modules.<id>` | the SPI package, its own package (`modules.<id>` and `modules.<id>.spi`), the Java standard library except what the sandbox rules forbid, and nothing else of the backend. Never `io.shipcheck.backend.engine`, never another module's package. |
| a class of `engine.<engine>` | the SPI package, its own package, and the `spi` package of the modules it supports (`modules.<id>.spi`: the capability interfaces it implements), plus the standard library as above. Never a module's other packages, never another engine's package. |

The edge adapter to `modules.<id>.spi` is the one deliberate coupling (see "Engine adapters"); the reverse edge, a module to an adapter, is forbidden, so a module compiles and runs with no engine package.

## Lifecycle

```text
start-up   discover beans -> validate descriptors -> selfCheck -> record in table `module` -> state ready | unavailable
a run      core ingests -> engine is detected -> for each ready module, by id: appliesTo -> analyze -> store findings
shutdown   the run in progress is asked to stop and becomes failed (core.run_failed, interrupted) within the stop grace; what a crash leaves is failed the same way at the next start
```

### Start-up

| Step | What happens | If it fails |
| --- | --- | --- |
| 1 | CDI gives every `AnalyzerModule` and `EngineAdapter` bean to the registries. | |
| 2 | Each descriptor is validated by rules R1 to R9 below. | The application does not start; a descriptor is code, so this is a defect that the registry test finds first. |
| 3 | `selfCheck()` runs for each module: it loads what it needs (rule tables, data files) and returns `ModuleHealth.READY` or `ModuleHealth.unavailable(reasonForTheLog)`. | The module's `state` is `unavailable`, the reason is logged, every run skips it. The application starts. |
| 4 | A row of table `module` is inserted or updated: id, version, state (`recordModules()`, idempotent). | A database that cannot be reached when this step runs: a warning is logged (the class of the failure, no connection detail), the start continues, `GET /health` is 503 `DOWN` while it is gone and the read side answers 500 `server.internal`; the pipeline calls `recordModules()` again before the first run (B4b), so the row is there when a run needs it. This branch exists only with the migrations off (`quarkus.flyway.migrate-at-start=false`, the `HealthWithoutDatabaseTest` profile) or when the database is lost between the migration and this step: with the shipped configuration an unreachable database stops the start earlier, at the migration, before anything is served (Flyway's `FlywaySqlUnableToConnectToDbException`, exit 1; `UnreachableDatabaseIT`; B12 maps a database failure of the `desktop` profile to exit 69). A reachable database that refuses the write (a missing table, a constraint) stops the start. |

### Per run

The pipeline runs on one worker, one run at a time. Each step has a status in `Run.modules` and `Run.phase` of `docs/api.md`.

| Step | `phase` | What happens |
| --- | --- | --- |
| 1 | `ingesting` | A row for `core` is added (`running`). The core inventories the folder, or extracts the zip into the run's folder, with the rules and limits of `docs/api.md` "Ingestion". Artifacts are stored in batches. Findings of `core` go through the sink of `core` (the same descriptor check, cap and order as every module's; see "The core's own findings"). An aggregate limit (entries or bytes written) stops the ingestion and the input is marked incomplete; a per-entry limit skips only that entry. `core` ends `completed`. The ingestion has its own wall-clock budget and a free-space guard (`docs/api.md`, "Ingestion"). |
| 2 | `analyzing` | The engine adapters are asked to detect (see "Engine adapters"); the chosen id is stored in `Run.engine`. |
| 3 | `analyzing` | For each module in `ready` state, ordered by id and excluding `core`, one row is added. It is `skipped` when the module is `unavailable`, when the input is incomplete, when the module's `inputKinds` do not include the run's kind, when the run request names modules and this one is not among them (0.1.6, decision IS-2 of `docs/input-sequence.md`), or when `appliesTo` returns false. Otherwise it is `running`: `analyze` is called and, when it returns, the module's findings are stored (step 5) and the row is `completed`. |
| 4 | `analyzing` | If `analyze` throws anything but the cooperative stop, or does not return within its time budget, the row is `failed`, the findings emitted before are kept, and the core adds one `core.module_failed` (`cause` `internal` or `timeout`). The next module runs. |
| 5 | | **Storing findings.** The sink of a module keeps, for each code, the 1000 findings with the smallest canonical key and counts the rest. When the module ends the core stores them in canonical order and, for each code that overflowed, one `core.findings_truncated`. **(0.1.4)** When the row ends `completed`, the core also stores the module's result document, if it put one (see "Output channels"); a `failed` or `skipped` row has none. |
| 6 | | The core deletes the extracted folder, writes the final counts, sets `completed` and `finishedAt`. An unexpected error of the pipeline itself sets `failed` with one `core.run_failed` (`internal`); an input that vanished, changed kind or became unreadable, at pickup or during ingestion, is `input_unavailable`; an ingestion over its time budget is `timeout`; a disk without room for the extraction is `no_space`; a stop of the backend is `interrupted`. |

**Canonical key** of a finding, compared in this order and ordinally (by code point): `location.path` (missing sorts first), `location.line` (missing sorts first), `code`, the params serialized as JSON with the member names sorted. Equal keys keep emission order. It orders storage and the cap; the API sorts differently (`docs/api.md`, "Lists").

`core` is registered like any module, so that its codes are validated and listed, but the pipeline calls its ingestion directly, before an `InputFiles` exists; its `appliesTo` is always false and its `analyze` does nothing.

## The interface

Normative signatures, in `io.shipcheck.backend.module`. Names may be refined by B3 as long as the rules of this document hold; a changed rule is a version of this document.

```java
public interface AnalyzerModule {

    /** Identity, versions and everything the module can emit. Called once, at start-up. */
    ModuleDescriptor descriptor();

    /** Start-up self check: load rule tables and data files. Default: ready. */
    default ModuleHealth selfCheck() { return ModuleHealth.READY; }

    /** Cheap and pure: is there anything here for this module? Reads the inventory, not file contents. */
    boolean appliesTo(AnalysisContext context);

    /** The analysis. Deterministic. Reports through context.findings(); returns nothing. */
    void analyze(AnalysisContext context) throws InterruptedException;
}

public record ModuleDescriptor(
        String id,                     // also the prefix of every code
        String version,                // MAJOR.MINOR.PATCH of the module
        String moduleApi,              // MAJOR.MINOR of this document the module was written for
        Set<InputKind> inputKinds,     // the kinds of input it can analyze (folder, zip)
        List<FindingCodeSpec> findingCodes) {}

public record FindingCodeSpec(String code, Set<Severity> severities, List<ParamSpec> params) {}

public record ParamSpec(String name, ParamType type, boolean required, List<String> values) {}

public enum ParamType { STRING, INTEGER, NUMBER, BOOLEAN, STRING_LIST, INTEGER_LIST, NUMBER_LIST }

public interface AnalysisContext {
    RunInfo run();                 // run id, project id, input kind
    InputFiles files();            // the read-only inventory and reader
    EngineProfile engine();        // the adapter chosen for this input
    FindingSink findings();        // where results go
    Clock clock();                 // metadata, never a result; one exception: a stated time bound (0.1.5, D2)
    Cancellation cancellation();   // cooperative stop; throwIfCancelled()
    ResultSink results();          // (0.1.4) the optional second output, see "Output channels"
}

public interface InputFiles {
    List<FileEntry> entries();                                         // every artifact, ordinal order of path
    Optional<FileEntry> find(String path);
    InputStream open(FileEntry entry) throws IOException;              // read-only, bounded
    byte[] readUpTo(FileEntry entry, int maxBytes) throws IOException; // the first maxBytes bytes
    List<SkippedEntry> skippedEntries();                               // (0.1.4) what the core did not read
    boolean skippedEntriesComplete();                                  // (0.1.4) false when the list had to be cut
}

public record FileEntry(String path, long sizeBytes) {}                // path relative to the root, "/" separators

/** (0.1.4) An entry that core.entry_skipped recorded: its name as found, and the skipReason of docs/api.md. */
public record SkippedEntry(String path, String reason) {}

/** (0.1.4) The second output: one document per module and run. */
public interface ResultSink {
    void put(String schema, Map<String, Object> document);   // validated; throws InvalidResultException; a second call replaces the first
}

public interface FindingSink {
    void emit(FindingDraft draft);  // validated; throws InvalidFindingException on a violation of the descriptor
}

public record FindingDraft(String code, Severity severity, Map<String, Object> params,
                           String path, Integer line, String excerpt) {}
```

### What a module receives

- `InputFiles` is the only way to the input. A `FileEntry` comes only from `entries()` or `find`, so a module cannot name a file that is not in the inventory, escape the root or reach a symbolic link (there are none in the inventory). There is no `Path`, no `File`, and nothing to write with. The implementation of `open` refuses a link at open time as well: it opens the last component without following links and checks that the resolved real path is still inside the root, so an entry that became a link after the walk (a folder is read in place and can change during a run) is not read; that failure is an `IOException`.
- `open` and `readUpTo` read the bytes of the file as it is; `open` is bounded by the size limit of `docs/api.md`. **(0.1.5)** The stream of `open` delivers at most the size that the inventory recorded; when a reader has had all of those bytes, asks for more and the file has grown, the read fails with an `IOException` instead of ending, so the prefix of a grown file is never taken for the file. A read that fails with an `IOException` is for the module to handle: report it with a code the module declares, or let it propagate, which fails the module (`core.module_failed`).
- `entries()` is sorted ordinally by path and does not change during the run. Entries the core skipped (`core.entry_skipped`) are not in it, and a module cannot tell them from files that were never there; a module whose rules report missing files (B7) must say in its format document how it avoids a false positive. **(0.1.4)** `docs/manifest.md` does so with `skippedEntries()`: the names that `core.entry_skipped` recorded (path as found, sanitized, cut at 1024 characters, with the `skipReason` value of `docs/api.md`; the entries whose name the core does not keep, `absolute_path` and `path_traversal`, are not listed), sorted by path and then reason, at most 1000; an entry may be the name of a folder (a symbolic link to a folder is skipped as `symlink`), so a module that asks "was this file skipped" must also look at the entries that are an **ancestor** of its path on a segment boundary (`docs/manifest.md`, 4.2, rule 5). `skippedEntriesComplete()` is false when the core had to drop some (it stored `core.findings_truncated` for `core.entry_skipped`), so a module knows that a file it cannot find may be one of the entries that are not listed. Both are computed by the core from what the ingestion recorded and do not change during the run (D1).
- A zip's paths are as in the zip: the core does not strip a wrapper folder, so a build packed as `Game-1.2/...` keeps that prefix in every path. Engine adapters handle it (see "Engine adapters"), and an engine-independent rule must not assume that the root of the inventory is the root of the build.
- Parsers: XML and JSON are read only through the safe factories of `io.shipcheck.backend.module.parse` (`SafeXml`: DTDs and external entities off, secure processing on, size and depth limits; `SafeJson`: depth and size limits), which the first module that parses (B7) adds with its tests. **(0.1.4)** `SafeJson` (`io.shipcheck.backend.module.parse`, in the SPI package so the sandbox allows it) is a thin layer over the streaming parser of Jackson (no data binding, no default typing) with duplicate-name detection on, numbers delivered as text, and the limits (nesting, string length in code points, document length) given by the caller, so a second module can use it with its own limits; the manifest profile is in `docs/manifest.md`, 3.1 and 3.8. A module never builds its own parser; the sandbox test enforces it (`SECURITY.md`, "Analyzed inputs").
- Untrusted content: text read from a file is data. It goes into a finding only as `evidence.excerpt` (at most 500 characters) or as a documented param (a path or an identifier), never as a sentence of the module.

### What a module emits

`FindingDraft` becomes a finding of `docs/api.md`. The sink validates it and throws `InvalidFindingException` (a defect of the module, so the module fails) when:

- the code is not in the descriptor, or the severity is not in the set declared for that code;
- a param is missing (a declared `required` one), is not declared for the code, has the wrong type, or has a `STRING` value, or a `STRING_LIST` item, outside its declared `values`; a param string (or an item of a list) is longer than 1024 characters; a list param has more than 100 items; the params of the finding, written as canonical JSON (the form of the canonical key: member names sorted), are longer than 8192 bytes in UTF-8, so a finding stays a short record whatever the module does;
- `path` is not a normalized relative path (`/` separators, no leading `/` or `./`, no `..`, no empty segment), is longer than 1024 characters, or `line` is below 1;
- `excerpt` is longer than 500 characters.

**Sanitizing.** The sink replaces control characters (Unicode Cc) and lone surrogates (a half of a surrogate pair, which UTF-8 and the database cannot hold) by U+FFFD in `path`, in `excerpt` and in every string param, and in every item of a string-list param, so `docs/api.md` ("Untrusted text") and this document say the same: a module need not do it, and nothing file-derived reaches the database with a control character. The sink leaves bidirectional controls (U+202E and its kin) alone, because they can be legitimate in a name or a file; the contract makes the UI render every such text in a bidi isolate.

**The core's own findings.** The sink above is for modules. The core builds the findings of `core` itself through a sink of its own (`RunFindingSink.forIngestion`): the same descriptor check, cap per code and canonical order, with two differences. `core.entry_skipped` has a `location.path` that is the name of an entry that is not in the inventory, so it may be a name that is not a valid inventory path (an empty segment, a reserved name, a trailing dot); and a name that is over-long is cut at 1024 characters instead of being rejected, because a hostile archive can bring any name and the core must record that it skipped it (`docs/api.md`, "Untrusted text"). The rule that matters most is kept: an absolute or `..` name is never stored, and for `absolute_path` and `path_traversal` the path is `null` (`docs/api.md`, "Ingestion"). A module cannot emit such a path, or an over-long one, under any code: it fails with `InvalidFindingException`. Both sinks replace control characters and lone surrogates by U+FFFD.

**Output channels.** A module's only output today is findings. B7 (the expected-versus-actual diff of F3) and B10 (the timeline and curve data of F4) need to present more than findings. This document chooses the additive route: the second channel is an optional member added to `AnalysisContext` (a result sink beside the finding sink) in an additive patch of this document, before the code of the first module that needs it, with its shape defined in that module's format document (`docs/manifest.md`, `docs/input-sequence.md`) and its REST member added as a minor of `docs/api.md`. A module that does not use it is unaffected and does not re-declare. The alternative, a pre-1.0 minor of this document that changes `analyze` and makes every module re-declare, is rejected (decision M13).

**The result document (0.1.4).** `context.results().put(schema, document)` gives the core one JSON document for the run. The sink is the same kind of door as the finding sink and throws `InvalidResultException` (a defect of the module, so the module fails) when:

- `schema` does not match `^<moduleId>\.[a-z][a-z0-9_]*/[1-9][0-9]*$` (`build_integrity.summary/1`: the module's own name, a name and a schema version), or the module already put a document with a different schema;
- the document is not a tree of `Map<String, Object>` with member names of 1 to 40 code points (two names that are the same once sanitized are refused), `List`, `String`, `Long` or `Integer`, `Boolean` and `null`: no `Double` or `Float` (D5), no other class, no cycle, a nesting deeper than 8 (the document is level 1 and a list is a level of its own), more than 10000 values in all (every member and every list item counts as one), a string longer than 1024 code points;
- the document written as canonical JSON (member names sorted, no white space) is longer than 64 KiB in UTF-8. The canonical text is how the size is measured and what is handed to the database; the database keeps the document as a tree and not as that text, so the order of the members is not kept and no reader relies on it (the answer of the endpoint is a JSON object).

The sink replaces control characters and lone surrogates in every string as the finding sink does. A second `put` of the same schema replaces the first. The core stores the document when the module's row ends `completed`, with the module version, in a `jsonb` column that belongs to the module's row in the run (it needs that row), and never when it ends `failed` or `skipped`, because a document written before a failure describes a part of the work as if it were all of it (a finding, which is true on its own, is kept). It is read through `GET /runs/{runId}/modules/{moduleId}/result` (`docs/api.md`). A document that breaks a rule fails the module even when the module caught the exception (the core remembers the violation, as for a finding). The tree is checked and copied before the sink's lock is taken, so a map of the module whose methods never return blocks that module's thread only. The document, like a finding, is part of the module's deterministic output (D1) and carries no display text; its members and their meaning are the module's format document's, and the contract test of that task checks the schema named in the YAML against the golden documents.

## Severity

`critical`: the build cannot ship or the result cannot be trusted. `high`: a serious defect that players or the pipeline will see, or the analysis is incomplete. `medium`: should be fixed before release. `low`: minor. `info`: informative. Severity is deterministic: a module computes it from the input with rules, never from a model. The descriptor lists, for each code, the severities it may take, and the code's catalogue row in `docs/api.md` says when each applies.

## Determinism

Normative. The tests of "Tests every module brings" check them.

| Rule | |
| --- | --- |
| D1 | The same input (names, sizes, bytes), module version, adapter version and configuration (the properties of D7, with the value in force recorded in the finding) give the same findings: the same codes, severities, params, paths, lines and excerpts, stored in the same canonical order. Ids and timestamps are not part of a finding's content. |
| D2 | No clock (`Instant.now`, `System.currentTimeMillis`, `nanoTime`; use `context.clock()` for metadata only; the one exception, 0.1.5, is a time bound that the module's format document states and that is a configuration limit, which a module checks with `context.clock()` and never with another time source), no randomness (`Random`, `ThreadLocalRandom`, `UUID.randomUUID`), no environment variable, system property, default locale or default time zone, no network, no database, no AI. |
| D3 | Iteration order never decides a result. `HashMap` and `HashSet` are sorted before they are traversed for output; `entries()` is already sorted. |
| D4 | Text is locale independent: `toLowerCase(Locale.ROOT)`, no `Collator`, explicit UTF-8 decoding with a documented treatment of invalid bytes, explicit line-ending handling. |
| D5 | Params hold integers, exact decimals as integers of a documented unit (permille, milliunits) or strings, not floating-point results. A module that needs floating-point math rounds to such a unit before it emits. |
| D6 | Parallelism inside `analyze` is allowed only when the result does not depend on scheduling: collect, then sort. |
| D7 | Thresholds and rules are constants of the module version. Nothing depends on free memory, free disk or elapsed time, except the time budget below, which fails the module instead of changing a result. **(0.1.6)** A threshold may instead be a configuration property of the backend when the module's format document names it, gives its range and says that the value in force is written in the finding it decides and in the result document (`docs/input-sequence.md` 4.7); the amount of evidence a rule needs and the definition of a measurement are never properties. |

### Time budget and stopping

Each module has a wall-clock budget per run, 300 seconds by default (a configuration property of the backend, not an environment variable). The module checks `context.cancellation().throwIfCancelled()` at least at each file; at the budget the core interrupts the module's thread and waits 10 more seconds. If the module has not returned it is recorded as `failed` with `core.module_failed` (`timeout`), its sink is closed so late emissions are ignored, and the pipeline goes on; a thread that never returns is a defect of the module and is logged. The budget is one for the module and the run: `appliesTo` and `analyze` draw on the same 300 seconds. Shutting the backend down asks the module to stop the same way (its `Cancellation` says so and its thread is interrupted); the run ends `failed` with `core.run_failed` and `interrupted` inside the stop grace of the backend, the module's row is `failed` and no `core.module_failed` is written for it (the run is the failure), and a module that does not return is abandoned after what is left of that stop grace, not after its own 10 seconds.

## Declaring finding codes

A module declares every code it may emit in its descriptor: the code, the severities, and the params with type, whether required, and the closed set of values for an enum. That declaration is checked at start-up (R1 to R9) and against the contract by a test (R10). The contract side:

| Where | What a new code adds | Version |
| --- | --- | --- |
| `docs/api.openapi.yaml` | the code in `FindingCode`; each new param as a property of `Finding.params` with a named schema (`FindingParam<Name>`); `enum` for a closed set | minor of the contract |
| `docs/api.md` | a row in the finding catalogue: code, severities, params, `location`, when it is emitted | same version |
| frontend locale files | `findings.<code>.title`, `.description`, optional `.remediation`, and `values.<param>.<value>` for each enum value, in `en` and `pt-BR`, in the same wave (`docs/i18n.md`, "API codes to keys") | frontend task |
| the module | the descriptor entry and the tests | the task |

The param naming rules are in `docs/api.md`, "Param naming rules"; a param name is global, so a module that needs an existing name uses it with the same type and meaning, and otherwise chooses a new one. A module never emits a code of another module's namespace.

## Engine adapters

Engine-specific knowledge lives in adapters, so that the core and the modules stay engine-agnostic and a new engine is added without touching either (`DECISIONS.md` #10).

```java
public interface EngineAdapter {
    String id();                                                      // ^[a-z][a-z0-9_]{0,39}$
    Detection detect(InputFiles files);                               // pure; names, sizes, small reads
    <T extends EngineCapability> Optional<T> capability(Class<T> type);
}

public record Detection(int confidence, List<String> evidence) {}     // 0 to 100 (else a defect); the paths that justify it

public interface EngineCapability {}                                  // marker; modules extend it

public interface EngineProfile {                                      // what a module sees of the chosen adapter
    String id();
    <T extends EngineCapability> Optional<T> capability(Class<T> type);
}
```

- **Detection.** After ingestion the core calls `detect` on every adapter, ordered by id. The adapter with the highest `confidence` of at least 50 is chosen; a tie goes to the smallest id; when none reaches 50 the adapter `generic` is chosen. An adapter that throws, answers nothing or answers a confidence outside 0 to 100 has a defect: it counts as 0 and the core logs its id (never the value), so a broken adapter never fails the run and a confidence of 101 never outbids an honest one. `generic` always exists, always answers confidence 0, and needs no engine marker, so no engine is ever required. The chosen id is `Run.engine`. Detection reads only names, sizes and, at most, the first bytes of a small file; it is deterministic and never executes anything.
- **Capabilities.** A module that needs engine knowledge defines an interface extending `EngineCapability`, in its own `spi` package (for example, "list the asset references of a scene file"), and asks `context.engine().capability(ThatInterface.class)`. An adapter implements the interfaces of the modules it supports. The dependency points from the adapter to the module's `spi`, never from the module to an adapter, so the module compiles and runs without any engine package.
- **A wrapper folder.** The core does not unwrap a zip whose whole build sits in one top-level folder (`Game-1.2/Game.exe`, `Game-1.2/Game_Data/...`): every path keeps the prefix. Detection and every capability of an adapter must therefore work when the markers sit one directory down, and the adapter may report the prefix it found (an `EngineProfile` method added by B7 when a capability needs it, an additive patch); the adapter's fixtures include a wrapped and an unwrapped build.
- **Without a capability** the module applies only its engine-independent rules and reports nothing for the rest; it never fails because an engine is `generic`. A module states in its own documentation which of its rules need which capability.
- **Adding an engine** is: a package `io.shipcheck.backend.engine.<engine>` with the adapter bean and its capability implementations, fixtures of that engine's builds, and the adapter's tests (detection on a real-shaped fixture and on a foreign one, each capability). No change to the core, to a module, to the contract (`Run.engine` is an open string) or to the API. The UI shows an unknown engine id as it is and may add a label. Typical markers, to be confirmed by the adapter's fixtures and not normative: a Windows Unity build has a `<Name>_Data` folder next to `UnityPlayer.dll`; a Godot export has a `.pck` file; a packaged Unreal game has `Content/Paks`.
- An adapter has no state, no network, and never runs engine tools or loads engine libraries.
- Registration is by CDI like modules; the registry checks that ids are unique, well formed and include `generic`.

B3 ships only the `generic` adapter, with no capability. B7 adds the first capability interface and the adapters it needs.

## AI

- AI is never an input of `analyze`: the context has no AI handle, and the sandbox test forbids references to `io.shipcheck.backend.ai` from module and adapter classes. That prefix is the package name B5 must use for the AI service and its client (`AiAnalysisService` lives in `io.shipcheck.backend.ai`), and B5 adds a test that asserts it, so the rule cannot rot into a check of a package that does not exist.
- An explanation is a separate, optional step after the findings are stored: a module may implement an enrichment interface (**0.1.4: defined below, "The enrichment SPI", for B9, the first task that sends anything; implemented by B9 in `io.shipcheck.backend.module`, as `ReportEnricher`**; it was announced as an additive patch after 0.1.2; a module written for `moduleApi` 0.1 keeps running and does not re-declare, R2). It receives findings (code, params, severity, path) and excerpts, never whole files, builds the prompt with file-derived text in a delimited data block, and the result is stored apart from the findings and shown as plain text in the user's language (`SECURITY.md`, "AI").
- The service (B5, 0.1.3): `AiAnalysisService.complete(runId, AiPrompt, cancelled)` returns an `AiResult` whose status is `OK`, `DISABLED`, `NOT_CONFIGURED`, `UNAVAILABLE`, `REFUSED` or `TIMEOUT` with a stable cause code; it turns every `RuntimeException` into `UNAVAILABLE` (an `Error` propagates), never carries text that the remote said, and only an `OK` has text. An `AiPrompt` is an instruction that the enrichment's own code wrote as a constant and a list of facts (a label chosen by the code, a value that may be text of a file); file text is never part of the instruction. The enrichment treats the answer as untrusted plain text. What B5 sends and how it limits it is in `backend/README.md` ("AI (B5)") and `SECURITY.md`.
- If AI is off, unconfigured, slow or failing, the run, its findings and its status are identical; only the explanation is absent.
- **The enrichment SPI (0.1.4, implemented by B9).** B9 adds, in `io.shipcheck.backend.module` (not in `ai`, which modules may not reference), an optional interface that a module bean implements besides `AnalyzerModule`; a module written for `moduleApi` 0.1 that does not implement it is unaffected and does not re-declare (R2):

  ```java
  public interface ReportEnricher {
      ReportPrompt prompt(EnrichmentInput input);   // pure: same input, same prompt
  }

  /** What a module wants to ask: an instruction written as a constant by the module, and facts. */
  public record ReportPrompt(String instructionId, String instruction, List<ReportFact> facts) {}
  public record ReportFact(String label, String value) {}   // label [a-z][A-Za-z0-9_.]{0,39}; the value may be file-derived text

  /** What the core hands over, read from the stored run: never an InputFiles, never a file. */
  public record EnrichmentInput(String runId, String moduleId, String moduleVersion,
                                Map<String, Object> result,          // the stored result document, or empty
                                List<StoredFinding> findings) {}     // in canonical order, at most the stored 1000 per code

  /** A finding as it was stored: no id, no run, no evidence beyond the excerpt (which Build Integrity never has). */
  public record StoredFinding(String code, Severity severity, String path, Integer line,
                              Map<String, Object> params, String excerpt) {}   // path, line and excerpt may be null
  ```

  The core, not the module, builds the `AiPrompt` from a `ReportPrompt` (field by field), calls `AiAnalysisService.complete` and stores the outcome (an `ai_report` row, `docs/api.md`). The module sees no AI type, no key, no answer and no setting; its `prompt` runs after the module's rows are stored, on the stored data, so what is sent is what the user can read in the run. The instruction is a constant of the module and its `instructionId` (`build_integrity.report/1`) changes whenever the text does. A fact value is never part of the instruction (`SECURITY.md`, "AI"). The facts of `build_integrity` are in `docs/manifest.md`, section 6. A module is listed with `aiReport: true` in `GET /modules` when its bean implements `ReportEnricher`.

## Registration and validation

Rules checked at start-up by the registry; a violation stops the application. `ModuleRegistryTest` has one test per rule.

| Rule | |
| --- | --- |
| R1 | `id` matches `^[a-z][a-z0-9_]{0,39}$` and is unique; `core` belongs to the built-in module. |
| R2 | `version` is `MAJOR.MINOR.PATCH`; `moduleApi` is `MAJOR.MINOR` and is accepted by the core: while this document is 0.x, `MAJOR.MINOR` must equal the core's, and **any patch of the same `MAJOR.MINOR` is accepted** (a module written for 0.1 runs under 0.1.1 and 0.1.2); from 1.0, `MAJOR`. Additive changes of this document (B9's enrichment hook, the second output channel, `skippedEntries()`) are patches, so none of them makes B7, B8 or B10 re-declare. |
| R3 | Every code matches `^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){1,2}$`, starts with `<id>.`, is unique across all modules, and is not a dot-prefix of another code. |
| R4 | Every code has at least one severity. |
| R5 | A param name matches `^[a-z][A-Za-z0-9]*$`, does not end in `Count`, and appears once per code. |
| R6 | A param name has the same type and the same `values` in every code and module that declares it. |
| R7 | `values` is allowed only for `STRING` and `STRING_LIST` params (an array of an enum, as `docs/api.md` rules 3 and 4 and `docs/i18n.md` allow), is non-empty, and each value matches `^[a-z][a-z0-9_]*$`. |
| R8 | `inputKinds` is not empty. |
| R9 | A module declares no code outside its namespace. |
| R10 | (A test, not start-up.) It runs over every registered module, so a module added later is checked without a new test: the union of the declared codes equals the `FindingCode` enum of the YAML; every declared param is a property of `Finding.params` with the same type (every `ParamType`: strings, numbers, booleans and arrays with their item type) and the same enum values, and `Finding.params` has no property that no module declares; the module's table in `docs/api.md` (the section "`FindingCode` catalogue (module `<id>`)") lists exactly its codes, severities and params. The frontend's I18N-06 is the check that the texts exist. |

Engine registry rules: ids unique and well formed; exactly one `generic`; a capability class extends `EngineCapability`.

## Persistence

- The core owns the tables of the model (project, run, artifact, finding, run module, module). A module has no database access: it reads the input and emits findings.
- The schema relies on a UTF-8 database: `path_digest` (SHA-256 of the path in UTF-8) is declared `IMMUTABLE`, which is true only when the database encoding is UTF8. Migration V2 enforces it: on a database of another encoding it stops with an error that names the encoding found (`CoreModelMigrationTest`), before creating anything. The test databases are created with UTF8, and the embedded PostgreSQL of B12 must be initialised with it. Paths are indexed by their first 256 code points plus that digest, never whole, so a path of the contract's 1024 code points (4096 bytes) fits a btree entry; a list order on a path is the 256-code-point key and then the whole path.
- A module that needs its own data may own tables named `<moduleId>_*`, created by its own Flyway migration, but `analyze` still cannot read them, because that would make the result depend on state outside the input (D1). Anything a module needs besides the input (an expected-assets list, for example) must enter the run as part of the input or as a documented field of the run request, which is a contract change decided in that module's format document (B7, B10) before any code.

## Sandbox

`ModuleSandboxTest` reads the compiled classes of `io.shipcheck.backend.modules` and `io.shipcheck.backend.engine` with the class-file API of the JDK (`java.lang.classfile`, final since JDK 24, so no new tool) and fails on a reference to any of the following. The list is a minimum.

| Group | Forbidden |
| --- | --- |
| Processes and loading | `ProcessBuilder`, `Runtime.exec`, `java.lang.reflect`, `ClassLoader`, `MethodHandles.Lookup.defineClass`, `System.load`, `System.loadLibrary` |
| Network (the classes that open a connection, not all of `java.net`) | `Socket`, `ServerSocket`, `DatagramSocket`, `MulticastSocket`, `URL`, `URLConnection`, `HttpURLConnection`, `java.net.http.*`, `java.nio.channels.SocketChannel`, `ServerSocketChannel`, `DatagramChannel`, `AsynchronousSocketChannel`, `InetAddress` lookups (`getByName`, `getAllByName`), `javax.net.*` (socket factories and TLS). `java.net.URI`, `URLEncoder` and `URLDecoder` are string handling and stay allowed. |
| Environment and time | `System.getenv`, `System.getProperty`, `System.currentTimeMillis`, `System.nanoTime`, `Instant.now`, `LocalDateTime.now` and the other `now` methods |
| Randomness | `java.util.Random`, `ThreadLocalRandom`, `UUID.randomUUID` |
| File system (modules reach the files only through `InputFiles`) | `java.nio.file`, `java.io.File*`, `RandomAccessFile`, `java.nio.channels.FileChannel`, `java.util.zip.ZipFile`, `java.util.jar.JarFile` |
| Framework and storage | `jakarta.persistence`, `jakarta.ws.rs`, JDBC (`java.sql`, `javax.sql`), the pool and the migrations (`io.agroal`, `org.flywaydb`), `io.vertx` (a module has no database access and no HTTP types, see "Persistence") |
| Parsers (use the safe factories) | the XML and JSON parser classes of the JDK and of Jackson |
| Images (a module has no way to open a picture, `docs/ui-contrast.md` 7) | `javax.imageio.*`, `java.awt.image.*`, `javax.swing.*` |
| AI | `io.shipcheck.backend.ai` (B5 must use exactly this package name, see "AI") |
| Layering | from `modules.<id>`: `io.shipcheck.backend.engine` and other modules' packages; from `engine.<engine>`: any `modules` package except an `<id>.spi`, and other engines (see "Packages") |

**The scanner is tested itself.** A scanner that finds nothing is indistinguishable from a scanner that scans nothing, so `ModuleSandboxTest` has a self-test: a deliberately bad fixture class, compiled with the tests and placed in a package of its own that the production scan does not include, references one item of every group above, and the test runs the same scanner on that package and asserts one violation per group. Another assertion checks that the production scan visits at least the `generic` adapter (the `modules` package is empty until B7, so the scan of `engine` is what proves it is not empty), and a third that a fixture class of the `modules` kind with an edge to `engine` fails. The test is a lint for mistakes and for review, not a security boundary against hostile code, which is why modules are only compiled in (M1).

## Versioning

| What | Rule |
| --- | --- |
| This document (`moduleApi`) | While 0.x a minor change may break modules and raises `MAJOR.MINOR` of `moduleApi`; the registry refuses a module written for another one (R2). Additive changes (a new optional hook) raise the patch, and a module of the same `MAJOR.MINOR` keeps running without re-declaring (R2). |
| A module's `version` | MAJOR: a code or a required param is removed, renamed or retyped, or its meaning changes; this is breaking for stored runs and for the API (`docs/api.md`), so it is only allowed with an API major. MINOR: a new code, an optional param, a new rule, a new severity of a code. PATCH: a fix that changes which findings appear for the same input (a false positive or negative) without touching the catalogue. |
| Stored data | A run stores the version of each module that ran (`Run.modules[].version`); findings are never rewritten. Comparing two runs made by different versions of a module is not a like-for-like comparison. |
| The contract | Any change of the catalogue (a code, a param, a severity) is a minor version of `docs/api.md` in the same task. A released code never changes meaning. |

## Adding a module: B7 and B10

1. **Format first.** B7 writes `docs/manifest.md` and B10 `docs/input-sequence.md`, and the owner approves it before any code (`AGENTS.md`). The document says what enters the run, what the module reads, and which rules emit which codes; an input that needs a new `InputKind` (B10 may need a single file) is a new value of a request enum, an additive minor of `docs/api.md`.
2. **Package** `io.shipcheck.backend.modules.<id>` (`build_integrity`, `input_sequence`): the `AnalyzerModule` bean, its descriptor, its rules as pure classes, its `spi` package for capabilities.
3. **Codes.** Declare them in the descriptor; add them to the YAML and `docs/api.md` (minor); list the texts for the frontend task; the module's wave includes that frontend task (F3, F4).
4. **Engines.** B7 adds the capability interfaces it needs and the adapters (starting with the engines of its fixtures); the module works on `generic` with the engine-independent rules.
5. **Tests**, below, and an acceptance test named after the task (`B7AcceptanceTest`).
6. **AI** (B9, B11): the enrichment of "AI", after the deterministic rules are green.
7. **Documents**: the `SECURITY.md` lines of the task (parsers, limits), the CHANGELOG line, the ROADMAP box.

## Tests every module brings

| Test | Layer | What it proves |
| --- | --- | --- |
| Golden | unit | A fixture input (a map of path to bytes, built by B3's `ModuleTestKit`) gives exactly the expected findings, as a JSON file in the module's test resources. One fixture per code at least. |
| Determinism | unit | The same input and configuration run twice, and under a different default locale, time zone, clock and number of threads, gives equal findings (D1 to D7). The exception of D2 (0.1.5) is tested with a fake clock, and a clock that is set back is tested too; a run that reaches a stated time bound is the one result that may differ between machines. |
| Declaration | unit | Every finding the tests produce is valid for the descriptor, and every declared code is produced by at least one test. |
| Registry | unit | The module passes R1 to R10. |
| Sandbox | unit | `ModuleSandboxTest` is green. |
| No AI | unit | The module's golden test passes with the AI beans absent. |
| Contract | functional | A run through the API lists the module in `GET /modules` and returns its findings as the YAML says; `OpenApiContractTest` stays green. |
| Security | security | The `SECURITY.md` lines of the task: hostile fixtures (XXE, deep nesting, huge files) end in findings, not in a crash or a read outside the input. |
| Acceptance | acceptance | `B<N>AcceptanceTest`, given/when/then, through the API. |

## Decisions for the owner

Choices the documents did not fix; the recommended default is what this draft says. Each is easy to change before approval.

| # | Choice | Alternatives |
| --- | --- | --- |
| M1 | Modules and adapters are compiled into the backend; no plugin is loaded from disk, the network or the input. A plugin would be foreign code with the user's rights, against the "never executes" principle. | A plugin folder with signed jars (after 1.0, with its own threat model). |
| M2 | Engine knowledge reaches a module through capability interfaces that the module owns and adapters implement; the core knows only `EngineAdapter`, `Detection` and the marker. | One large interface in the core with a method per kind of knowledge (couples the core to every module). |
| M3 | Detection: highest confidence of at least 50, ties to the smallest id, `generic` otherwise; no user override in 0.2. | An engine hint in the run request or on the project. |
| M4 | The sink sorts and caps by a canonical key per module, and the core stores a module's findings when the module ends. The cost is that findings appear module by module while a run is `running`. | Store each finding as it is emitted and cap in emission order (then the cap depends on the module's traversal). |
| M5 | The time budget is 300 seconds per module and run, cooperative, then an interrupt and 10 seconds of grace; a module that never returns is abandoned, not killed. | A hard kill in a child process; no budget. |
| M6 | Modules are independent: no module reads another's findings, they run in id order, and share no state. | Declared dependencies between modules. |
| M7 | `analyze` has no access to data outside the input (D1); a module that needs reference data must get it into the run through its format document and a contract change. | Let a module read its own tables. |
| M8 | The sandbox is a class-scanning test with the JDK class-file API; the Security Manager no longer exists and a child process per module is heavy. | ArchUnit (a new dependency); a separate process per module. |
| M9 | `moduleApi` starts at 0.1.0 and a 0.x minor may break modules. | Freeze at 1.0.0 now. |
| M10 | The AI enrichment interface is defined by B9, the first task that sends anything, as an additive patch of this document (a version after 0.1.2) that R2 accepts, so B7, B8 and B10 never re-declare; only the invariants are fixed here. | Define the interface now without a user; a minor (0.2) that makes every module re-declare. |
| M11 | The safe XML and JSON factories are created by the first module that parses (B7), with their tests. | Create them in B3 without a user. |
| M12 | `core` is registered through the same interface, but ingestion is called by the pipeline directly because no `InputFiles` exists yet. | A separate non-module component whose codes are special. |
| M13 | **A second output channel** (the diff of B7, the curves of B10) is an optional, additive member of `AnalysisContext`, added as a patch of this document before the first module that needs it, with its shape in that module's format document. | A minor of this document that changes `analyze` and makes every module re-declare; B7 and B10 each decide alone. |
| M14 | Engine adapters may depend on the `spi` package of the modules they support, and nothing else of a module; a module never depends on an adapter. | No dependency at all (adapters would have no way to implement a capability); modules may use adapters (couples a module to an engine). |
| M15 | The core does not unwrap a wrapper folder in a zip; adapters handle the prefix. | The core strips a single top-level folder (changes every path and breaks the link between a finding and the user's zip). |
| M16 | The sink replaces Cc controls in path, excerpt and every string param, and leaves bidi controls alone; the UI isolates bidi text. | Strip or reject bidi controls in file-derived text. |
| M17 | The sandbox test forbids the classes that open a connection, not all of `java.net`, and tests itself with a bad fixture class. | Forbid all of `java.net` (blocks `URI` parsing, which a manifest reader may need); no self-test. |
| M18 (0.1.4) | `InputFiles` gains read-only `skippedEntries()` and `skippedEntriesComplete()`, computed by the core from what `core.entry_skipped` recorded; a module that reports missing files uses them so that a file the core skipped is not reported as missing. | Each module recomputes it (it cannot: it has no access to the ingestion record); the module reports "missing" and accepts the false positives. |
| M19 (0.1.4) | The second output channel (M13) is `context.results().put(schema, document)`: one JSON document per module and run, at most 64 KiB, no floating point, sanitized like findings, stored only when the module ends `completed`. | A list of rows per module (a second table to keep in step with the findings); the module writes its own table (breaks D1 and the sandbox); a document that is also stored when the module fails. |
| M20 (0.1.4, B9) | The enrichment SPI (M10) lives in `module` with its own types (`ReportEnricher`, `ReportPrompt`, `ReportFact`, `EnrichmentInput`, `StoredFinding`); the core maps it to `AiPrompt`, builds the preview and the request with the same function of the `ai` package, queues the reports one at a time and stores the answer apart from the findings. | The module receives `AiAnalysisService` (breaks the rule that AI is never an input of a module and the sandbox ban on `ai`); one enrichment class per module inside `ai`. |
| M21 (0.1.6, B10) | A module's **quality thresholds** may be backend properties (D7), with the value in force in the finding and in the result document; **evidence minima and definitions stay constants** of the module version. | All thresholds constants (no tuning without a release); every number a property (the definition of a measurement would depend on configuration, and two machines would disagree about what was measured). |
