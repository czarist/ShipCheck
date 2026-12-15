# REST API 0.3.0 (DRAFT, B7 stage 1)

| Item | Value |
| --- | --- |
| Status | **DRAFT, awaiting the owner's approval** (revised after the B7 stage 1 review, 2026-12-15). It is not the contract: `docs/api.md` and `docs/api.openapi.yaml` stay at 0.2.3 until the owner approves this text. |
| Owner | backend lane |
| Consumers | frontend (F3), desktop (none), infra (smoke of X3) |
| Companion drafts | `docs/manifest.md` 0.1.0 (the Build Integrity format), `docs/module-interface.md` 0.1.4 (draft patch) |
| Validation | The YAML blocks below (those whose first line is `# merge:...`) were merged into a **scratch copy** of `docs/api.openapi.yaml` and linted with `redocly/cli` `2.92.0`, the tool of `docs/testing.md` "Tools" (result in the report of this stage). The scratch copy is not versioned. `OpenApiContractTest` has not run against them; the code stage merges them into the real pair (one version, identical) and that test validates them. |

## 1. Why a draft in a separate file

`OpenApiContractTest` and `RegisteredModulesContractTest` tie the live pair to the code (version equals `VersionResource.API_VERSION`, the operations equal the routes, the finding codes equal the module registry). Editing the live pair now would turn them red with no code to fix them. Wave 3 published its contract whole and implemented it over several commits behind a "not yet implemented" list in the tests; this draft is the same plan, one step earlier: the text is shown first, and the merge happens with B7's code. When approved, the merge changes the live pair in the same commit that bumps `VersionResource.API_VERSION`.

## 2. Version: 0.3.0, not 0.2.4

Everything below is additive under the evolution rules of `docs/api.md`: four new operations, five new error codes, thirteen new finding codes, new `Finding.params` members, one new optional member in `RunModule` and one in `Module`. No existing request, response member, enum value, status or code changes. By the patch/minor rule (a patch only clarifies or fixes text; a minor adds) this is a **minor**, 0.3.0. A clarification-only 0.2.4 would hide four endpoints for F3 behind a patch number. (Owner decision A1: published whole.)

Changelog row for the merge:

| Version | Date | Change |
| --- | --- | --- |
| 0.3.0 | (date of approval) | Build Integrity: `GET /runs/{runId}/modules/{moduleId}/result`, the AI report operations (`GET .../ai-report/preview`, `POST` and `GET .../ai-report`), error codes `module_run.not_found`, `module_run.in_progress`, `ai_report.not_found`, `ai_report.in_progress`, `ai.not_available`, `RunModule.hasResult`, `Module.aiReport`, thirteen `build_integrity.*` finding codes and their params. The convention "no display text" names its three exceptions (6). No existing operation, member or code changes. |

**Staging.** The contract is published whole, and the tasks implement their share: B7 the result endpoint, `hasResult`, `aiReport` (false until B9) and nine of the thirteen codes; B8 the other four (`file_hash_mismatch`, `hash_not_checked`, `hashing_limited`, `broken_reference`); B9 the three AI report operations. B7's code stage adds a temporary `PENDING` set to the contract tests, for the **operations, the finding codes and the params** that a task has not implemented; the registry test (R10) asserts `declared ∪ pending = FindingCode enum` and `declared ∩ pending = ∅`, and the same for the params, so an entry cannot stay in the list after it is implemented and a code cannot be in neither. Each task removes its entries and the set is empty at the end of B9. Until B9, `Module.aiReport` is `false` and the AI operations answer as an unknown route does (`resource.not_found`), as the settings operations did before B6. The module is `0.1.0` in its release (intermediate commits are not releases); its descriptor declares what the commit implements.

## 3. What does not change

- **No new `input.*` or `validation.*` code.** The manifest is a file inside the input (`docs/manifest.md`, BI-1), so `POST /projects/{projectId}/runs` is unchanged; an unreadable or invalid manifest is a finding of the run, not an error of a request. A run without a manifest completes with `build_integrity.manifest_missing`.
- **No change to `GET /runs/{runId}/findings`.** The diff F3 shows is the result document plus the findings (`docs/manifest.md`, 5.2 and BI-9, a limitation the owner ratifies); the existing filters (`moduleId`, `code`, `severity`, `path`) are enough.
- **No DELETE of an AI report.** A new `POST` replaces it; deleting the run deletes its reports (4.5).
- **`docs/desktop.md`:** nothing. The new routes are under the existing session-token and Origin rules; CORS already allows `POST`.

## 4. New operations

All four need the session token, answer with `Cache-Control: no-store`, and check in the usual order (token, request validity, then existence). Route templates use exactly the names `runId` and `moduleId` (the contract test compares them).

**Common rules for the `{moduleId}` paths.**

- The check order is: run (404 `run.not_found`, including an id that is not a UUID), then the module's row in the run, then the operation's own checks.
- A `moduleId` that does not match `^[a-z][a-z0-9_]{0,39}$` or that the run has no row for is **404 `module_run.not_found`** (never a 400: like a malformed run id).
- A run that is `queued` or `running`, whose row for the module does not exist yet or is `running`, answers **409 `module_run.in_progress`** (the client polls the run and asks again). Once the run has finished, a missing row is 404 `module_run.not_found`.
- A row that is `skipped` or `failed`, or a module that does not use the result channel or has no AI report, is 404 `module_run.not_found` (a client reads `RunModule.hasResult` and `Module.aiReport` first).
- A 405 carries `Allow: GET` on `.../result` and `.../ai-report/preview`, and `Allow: GET, POST` on `.../ai-report` (`method.not_allowed`, `docs/api.md`).

### 4.1 `GET /runs/{runId}/modules/{moduleId}/result` (`getModuleResult`)

The result document that the module put for the run (`docs/module-interface.md` 0.1.4, "Output channels"). The stored record has the schema name and the document; the response has both, **the schema name is not inside `document`**.

| Status | When |
| --- | --- |
| 200 `ModuleResult` | The row is `completed` and the module put a document. |
| 404 `run.not_found`, 404 `module_run.not_found` | As in the common rules. |
| 409 `module_run.in_progress` | The module is still running (common rules). |

`ModuleResult` is a `oneOf` with a `discriminator` on `schema`, one named schema per known document (today `BuildIntegrityResult`, whose `document` is `BuildIntegritySummary`). A client that does not know a `schema` shows nothing for the result and keeps the findings (as for an unknown finding code). The members of `BuildIntegritySummary` are in `docs/manifest.md`, 5.2 (including `unexpectedChecked`, and `manifest.formatVersion` and `manifest.build` that are `null` when the manifest is invalid).

### 4.2 `GET /runs/{runId}/modules/{moduleId}/ai-report/preview` (`getAiReportPreview`)

What the next `POST` would send, as it would be sent (`SECURITY.md`: the user can see what will be sent): the fixed **system message**, the **instruction** and the **facts**, after the cleaning and the cuts of B5. It answers whatever the AI settings are, so the button can show the data before the user configures anything, and it never contacts a server. It is produced by the same function that builds the request (`docs/manifest.md`, 6).

| Status | When |
| --- | --- |
| 200 `AiReportPreview` | The row is `completed` and the module has an AI report (`Module.aiReport`). |
| 404, 409 | As in the common rules. |

`language` is the answer language: `en` or `pt-BR` from the settings, and `en` for any other tag (the fallback of B5's `PromptRenderer`). `systemMessage` shows the random marker of the data block as `<nonce>`. `facts` are the facts that were **kept**, and `truncated` is true when the caps of B5 (`max-facts`, `max-value-chars`, `max-data-chars`) removed some. `instructionId` names the version of the instruction (`build_integrity.report/1`).

### 4.3 `POST /runs/{runId}/modules/{moduleId}/ai-report` (`requestAiReport`)

Starts the report. **No request body**: a body that is present and not empty is 400 `request.malformed` (the content type is not looked at when the body is empty). It is asynchronous like a run: it answers 202 with the report `pending` and the client polls `GET` on the same path. The reports are queued by the backend and generated one at a time, in the order requested (`docs/manifest.md`, 6): a `pending` report waits for its turn.

Check order: token, body, run (404 `run.not_found`), module row (404 `module_run.not_found`, 409 `module_run.in_progress`), AI available (409 `ai.not_available`, `reason` `disabled` or `not_configured`), no report `pending` (409 `ai_report.in_progress`), then 202. A `ready` or `failed` report is replaced by the new `pending` one. Only one report of a run and module exists at a time.

| Status | When |
| --- | --- |
| 202 `AiReport` (`status: pending`, `Location` of the `GET`) | Started. |
| 400 `request.malformed` | A non-empty body. |
| 404, 409 `module_run.in_progress` | As in the common rules. |
| 409 `ai.not_available` | The settings have AI off (`reason: disabled`) or on without a base URL, model or key (`reason: not_configured`). Nothing is sent and nothing is stored. |
| 409 `ai_report.in_progress` | A report of this run and module is `pending`. |

An `UNAVAILABLE`, `REFUSED` or `TIMEOUT` outcome of the call itself is not an HTTP error: it ends the report as `failed` (4.4).

### 4.4 `GET /runs/{runId}/modules/{moduleId}/ai-report` (`getAiReport`)

| Status | When |
| --- | --- |
| 200 `AiReport` | A report exists, in any status. |
| 404 `run.not_found`, 404 `module_run.not_found` | As in the common rules (a module still running is 404 `ai_report.not_found` here: there is no report yet). |
| 404 `ai_report.not_found` | The run and the module exist and no report was requested. |

| Member | Meaning |
| --- | --- |
| `status` | `pending`, `ready` or `failed` (`AiReportStatus`). |
| `text` | Plain text, at most 4000 characters, cleaned by B5; `null` unless `ready`. Never HTML, never followed, never run (`SECURITY.md`, "AI"). Shown as text in a bidi isolate. |
| `failure` | `null` unless `failed`; else `{ "status": ..., "cause": ... }`. `status` is the lower-case name of `AiResult.Status` without `OK` (`disabled`, `not_configured`, `unavailable`, `refused`, `timeout`) or `interrupted` (the report was `pending` when the backend stopped; set at the next start). `cause` is the lower snake case name of `AiResult.Cause` (`HTTP_SERVER_ERROR` is `http_server_error`) without `NONE`: `disabled`, `missing_setting`, `url_invalid`, `url_insecure`, `url_unsafe`, `request_too_large`, `redirect`, `http_client_error`, `http_server_error`, `rate_limited`, `network`, `dns`, `bad_content_type`, `bad_encoding`, `response_too_large`, `bad_json`, `empty_answer`, `cancelled`, `busy`, `connect_timeout`, `read_timeout`, `total_timeout`, `internal`; `null` for `interrupted`. The set is the set of B5 and a new cause there is a minor here. Never the remote's text. |
| `facts` | How many facts were sent and whether the caps cut some. |
| `language` | The language the model was asked to answer in (`en` or `pt-BR`). |
| `finishedAt` | `null` while `pending`. |

The severity of a finding is never changed by a report (`docs/manifest.md`, 6).

### 4.5 Deleting a run while a report is pending

`DELETE /runs/{runId}` and `DELETE /projects/{projectId}` are allowed while an AI report of the run is `pending`; that is **not** `run.in_progress` (that code is for a run that is being processed). The delete removes the run and its reports, and the pending call is stopped (the `cancelled` supplier of `AiAnalysisService`); the worker drops the answer when it returns. No new error code and no change to the two delete operations.

## 5. New error codes

| Code | HTTP | Params | When |
| --- | --- | --- | --- |
| `module_run.not_found` | 404 | none | The run has no usable row for the module, a malformed `moduleId`, or no result or AI report applies to it (4). |
| `module_run.in_progress` | 409 | none | The module's row is `running`, or the run is still `queued` or `running` and the row does not exist yet (4). |
| `ai_report.not_found` | 404 | none | No report was requested for the run and module. |
| `ai_report.in_progress` | 409 | none | A report of the run and module is `pending`. |
| `ai.not_available` | 409 | `reason` (`disabled`, `not_configured`) | AI is off or not configured (4.3). The frontend labels `reason` through `values.reason.*`. |

`ErrorCode` gains these five, and `ParamReason` (enum `disabled`, `not_configured`) is a new error param schema, declared once (`Error.params.reason`). Clients treat an unknown code as a generic failure (`docs/api.md`, "Error format").

## 6. Amendment to the convention "no display text"

`docs/api.md`, "Conventions" says that responses carry codes and parameters only. The merge replaces that bullet with a version that names the **exact exceptions**, three members of two responses, all of them data and none of them a message of ShipCheck's own interface:

- `AiReportPreview.instruction`: the English instruction constant of the module (`build_integrity.report/1`), shown to the user as it is, because it is the exact text that would be sent to the user's AI server.
- `AiReportPreview.systemMessage`: the fixed English system message of the AI service, for the same reason.
- `AiReport.text`: the plain-text answer of the user's AI server, shown as text in a bidi isolate (it is data of a remote, like a path is data of a file).

Everything else in the API stays a code and params. A test asserts that `preview.instruction` equals the string given to the `AiPrompt` that the `POST` builds, so the "exception" cannot drift from what is sent. The frontend shows the first two in a read-only box under a translated label; neither is translated and neither enters the locale files.

## 7. New members of existing resources

| Resource | Member | Type | Meaning |
| --- | --- | --- | --- |
| `RunModule` | `hasResult` | boolean, required | The module's row has a stored result document. Always `false` for `core`, `skipped` and `failed` rows. |
| `Module` | `aiReport` | boolean, required | The module can produce an AI report (its bean implements `ReportEnricher`). `false` for `core` and, until B9, for every module. |

Both are required members of responses only. A client written for 0.2.3 ignores them (clients ignore unknown members).

## 8. `FindingCode` catalogue (module `build_integrity`)

The `FindingCode` enum gains the thirteen codes below. The module declares exactly these in its descriptor (the descriptor of a commit declares the codes that commit implements, and the pending set of the contract tests holds the rest, section 2); the severity and the semantics of each are in `docs/manifest.md` (section 4). Every param listed is always present for its code. `location.path` is an inventory path (with the wrapper prefix, if the zip has one). Because a param name is one type and one meaning in the whole catalogue, the names say what they are about (`fileGroup`, not `group`).

| Code | Severity | Params | `location.path` |
| --- | --- | --- | --- |
| `build_integrity.manifest_missing` | `high` | none | `null` |
| `build_integrity.manifest_ambiguous` | `high` | `candidates` (string array), `candidatesTotal` | `null` |
| `build_integrity.manifest_invalid` | `high` | `manifestProblem` (enum), `manifestPointer` | the manifest (and `location.line` for `manifestProblem: syntax`) |
| `build_integrity.file_missing` | `critical` if the entry has `critical: true`, else `high` (the entry is `required`) | `fileGroup` | the expected file |
| `build_integrity.file_size_mismatch` | `critical`, `high` or `medium` by the entry's flags | `fileGroup`, `expectedBytes`, `actualBytes` | the file |
| `build_integrity.file_hash_mismatch` (B8) | same | `fileGroup`, `expectedSha256`, `actualSha256` | the file |
| `build_integrity.file_case_mismatch` | same | `fileGroup`, `foundPath` | the expected file |
| `build_integrity.file_skipped` | same | `fileGroup`, `skipReason` | the expected file |
| `build_integrity.unexpected_file` | `low` | none | the file |
| `build_integrity.broken_reference` (B8) | the target's severity (`high` if required or unlisted, `medium` if optional), raised to `critical` by a `critical` referrer when it is `high` | `referenceTarget` | the referring file |
| `build_integrity.hash_not_checked` (B8) | `medium` | `fileGroup` | the file |
| `build_integrity.hashing_limited` (B8) | `medium` | `limitedBy` (enum), `maxHashedBytes`, `notChecked` | `null` |
| `build_integrity.skip_list_truncated` | `medium` | none | `null` |

"By the entry's flags": `critical` when the manifest entry says `critical: true`, otherwise `high` when `required` and `medium` when optional (`docs/manifest.md`, 4.2). `file_missing` for an optional entry is not a finding (status `optional_missing`).

New `Finding.params` members, each declared once, each with its own named schema (naming rules 1 to 9 of `docs/api.md`):

| Param | YAML schema | Type | Meaning |
| --- | --- | --- | --- |
| `fileGroup` | `FindingParamFileGroup` | string, `^[a-z][a-z0-9_]{0,39}$` | The group of the manifest entry (`default` when it has none). Shown as it is. |
| `expectedBytes` | `FindingParamExpectedBytes` | integer, bytes, minimum 0 | The size the manifest declares. |
| `actualBytes` | `FindingParamActualBytes` | integer, bytes, minimum 0 | The size the inventory has. |
| `expectedSha256` | `FindingParamExpectedSha256` | string, 64 lowercase hexadecimal characters | The hash the manifest declares. |
| `actualSha256` | `FindingParamActualSha256` | string, 64 lowercase hexadecimal characters | The hash of the file. |
| `foundPath` | `FindingParamFoundPath` | string, an inventory path | The only file that matches the expected path when case and Unicode normalisation form are ignored. A second path, so a param (rule 7); `location.path` is the expected path. |
| `referenceTarget` | `FindingParamReferenceTarget` | string, an inventory path | The path a reference points to, as the referring file declares it (with the wrapper prefix). A second path (rule 7); `location.path` is the referring file. |
| `manifestProblem` | `FindingParamManifestProblem` | enum, below | Why the manifest is not valid. |
| `manifestPointer` | `FindingParamManifestPointer` | string, at most 128 characters | RFC 6901 pointer to the member of the manifest that is wrong, or that should exist (`""` for the whole document); an invented member name is cut (`docs/manifest.md`, 3.8). |
| `candidates` | `FindingParamCandidates` | array of strings, at most 100 items of at most 1024 characters, at most 6000 UTF-8 bytes in all | The inventory (or skipped) paths of the manifests found, in ordinal order, as many as fit. |
| `candidatesTotal` | `FindingParamCandidatesTotal` | integer, minimum 2 | The true number of candidates, at least the length of `candidates`. Not named `...Count` (reserved for derived values). |
| `maxHashedBytes` | `FindingParamMaxHashedBytes` | integer, bytes | The hashing budget in force (8 GiB by default). |
| `notChecked` | `FindingParamNotChecked` | integer, minimum 1 | How many files were not hashed because a limit was reached. |
| `limitedBy` | `FindingParamLimitedBy` | enum `bytes`, `time` | Which limit stopped the hashing. |
| `skipReason` | the existing `FindingParamSkipReason` | the existing enum | Reused for `build_integrity.file_skipped`: it keeps one meaning and one value set in the whole catalogue (rule 2). |

`manifestProblem` enum (16 values, lower snake case): `syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `invalid_path`, `duplicate_path`, `unsupported_version`, `unreadable`, `more_problems`. The frontend labels it through `values.manifest_problem.*`, as a phrase that fits a sentence (a label, not a selector).

Rule notes for the review:

- Rule 6 asks for the unit in the name: `expectedBytes`, `actualBytes`, `maxHashedBytes` say bytes; `notChecked` is a plain number of files and does not end in `Count`. The time limit has no param: its value is a property of the backend and the finding says only `limitedBy: time`.
- Rule 3 (array of strings): `candidates` is the first array param. `docs/i18n.md` hands a message the array (it can be shown as a joined list of paths, which are data) and the frontend derives the length; the message for `manifest_ambiguous` uses `candidatesTotal` (always present) for "N manifests" and shows the list. The frontend lane confirms this in F3.
- `candidates` and its two bounds exist because the sink accepts at most 8192 bytes of params: 100 items of 1024 characters would make the sink refuse the finding and fail the module. A hostile fixture of B7 (200 wrapper folders with a manifest each) proves the bound.
- `FindingParamSkipReason` keeps its description and gains a mention of `build_integrity.file_skipped`.

## 9. YAML for the merge

Each block starts with a `# merge:<name>` line that the scratch merge used (and the code stage may use); the line is removed on merge. Indentation is that of the destination in `docs/api.openapi.yaml`. Timestamps have milliseconds and ids are UUIDv7 in all examples.

### 9.1 Paths (after `/runs/{runId}/artifacts`, before `/modules` is also fine)

```yaml
# merge:paths
  /runs/{runId}/modules/{moduleId}/result:
    parameters:
      - $ref: "#/components/parameters/RunId"
      - $ref: "#/components/parameters/ModuleIdPath"
    get:
      operationId: getModuleResult
      tags: [modules]
      summary: The result document of one module in a run.
      description: |
        The document that the module put for the run, named by `schema` (the schema name is not inside `document`).
        Present when `RunModule.hasResult` is true. A 405 carries `Allow: GET`.
      responses:
        "200":
          description: The result document.
          headers:
            Cache-Control: { $ref: "#/components/headers/CacheControl" }
          content:
            application/json:
              schema: { $ref: "#/components/schemas/ModuleResult" }
              examples:
                brokenBuild:
                  summary: A build whose manifest was read; some files are wrong (B7 and B8).
                  value:
                    runId: 019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f
                    moduleId: build_integrity
                    moduleVersion: "0.1.0"
                    schema: build_integrity.summary/1
                    document:
                      manifestState: ok
                      manifest:
                        path: shipcheck.manifest.json
                        formatVersion: 1
                        build: { name: Starfall, version: "0.3.1", platform: windows-x64 }
                      expected: 7
                      statuses: { ok: 2, missing: 1, optional_missing: 1, size_mismatch: 1, hash_mismatch: 1, case_mismatch: 1, skipped: 0, unverified: 0 }
                      unexpectedChecked: true
                      unexpected: 1
                      brokenReferences: 2
                      hashedBytes: 119
                      groups:
                        - { id: audio, expected: 2, statuses: { ok: 0, missing: 1, optional_missing: 0, size_mismatch: 0, hash_mismatch: 0, case_mismatch: 1, skipped: 0, unverified: 0 } }
                invalidManifest:
                  summary: The manifest was found and is not valid (nothing of it was used).
                  value:
                    runId: 019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f
                    moduleId: build_integrity
                    moduleVersion: "0.1.0"
                    schema: build_integrity.summary/1
                    document:
                      manifestState: invalid
                      manifest: { path: shipcheck.manifest.json, formatVersion: null, build: null }
                      expected: 0
                      statuses: { ok: 0, missing: 0, optional_missing: 0, size_mismatch: 0, hash_mismatch: 0, case_mismatch: 0, skipped: 0, unverified: 0 }
                      unexpectedChecked: false
                      unexpected: 0
                      brokenReferences: 0
                      hashedBytes: 0
                      groups: []
                noManifest:
                  summary: The build has no manifest.
                  value:
                    runId: 019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f
                    moduleId: build_integrity
                    moduleVersion: "0.1.0"
                    schema: build_integrity.summary/1
                    document:
                      manifestState: missing
                      manifest: null
                      expected: 0
                      statuses: { ok: 0, missing: 0, optional_missing: 0, size_mismatch: 0, hash_mismatch: 0, case_mismatch: 0, skipped: 0, unverified: 0 }
                      unexpectedChecked: false
                      unexpected: 0
                      brokenReferences: 0
                      hashedBytes: 0
                      groups: []
        "401": { $ref: "#/components/responses/Unauthorized" }
        "403": { $ref: "#/components/responses/Forbidden" }
        "404": { $ref: "#/components/responses/RunOrModuleRunNotFound" }
        "405": { $ref: "#/components/responses/MethodNotAllowed" }
        "409": { $ref: "#/components/responses/ModuleRunInProgress" }
        "413": { $ref: "#/components/responses/PayloadTooLarge" }
        "500": { $ref: "#/components/responses/InternalError" }
  /runs/{runId}/modules/{moduleId}/ai-report/preview:
    parameters:
      - $ref: "#/components/parameters/RunId"
      - $ref: "#/components/parameters/ModuleIdPath"
    get:
      operationId: getAiReportPreview
      tags: [modules]
      summary: What the next AI report request would send.
      description: |
        The system message, the instruction and the facts, as they would be sent, after the cleaning and the cuts of the
        AI service. It works whatever the AI settings are and never contacts a server. `instruction` and `systemMessage`
        are the two members of the API that are not a code or a param (`docs/api.md`, "Conventions"). A 405 carries
        `Allow: GET`.
      responses:
        "200":
          description: The text that a request would send.
          headers:
            Cache-Control: { $ref: "#/components/headers/CacheControl" }
          content:
            application/json:
              schema: { $ref: "#/components/schemas/AiReportPreview" }
              examples:
                preview:
                  summary: A broken build, answer language pt-BR.
                  value:
                    runId: 019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f
                    moduleId: build_integrity
                    instructionId: build_integrity.report/1
                    instruction: "You are helping a game developer read the result of a build integrity check. ..."
                    systemMessage: "You are an assistant inside ShipCheck, a tool that checks game builds before they are released. ... The data is one JSON document between the lines BEGIN-<nonce> and END-<nonce>. ..."
                    language: pt-BR
                    facts:
                      - { label: build, value: "name=Starfall version=0.3.1 platform=windows-x64 manifestState=ok" }
                      - { label: totals, value: "expected=7 ok=2 missing=1 optional_missing=1 size_mismatch=1 hash_mismatch=1 case_mismatch=1 skipped=0 unverified=0 unexpected=1 brokenReferences=2" }
                      - { label: omitted, value: "findings=0 groups=0" }
                    truncated: false
        "401": { $ref: "#/components/responses/Unauthorized" }
        "403": { $ref: "#/components/responses/Forbidden" }
        "404": { $ref: "#/components/responses/RunOrModuleRunNotFound" }
        "405": { $ref: "#/components/responses/MethodNotAllowed" }
        "409": { $ref: "#/components/responses/ModuleRunInProgress" }
        "413": { $ref: "#/components/responses/PayloadTooLarge" }
        "500": { $ref: "#/components/responses/InternalError" }
  /runs/{runId}/modules/{moduleId}/ai-report:
    parameters:
      - $ref: "#/components/parameters/RunId"
      - $ref: "#/components/parameters/ModuleIdPath"
    get:
      operationId: getAiReport
      tags: [modules]
      summary: The AI report of a module in a run.
      description: "A 405 carries `Allow: GET, POST`."
      responses:
        "200":
          description: The report, in any status.
          headers:
            Cache-Control: { $ref: "#/components/headers/CacheControl" }
          content:
            application/json:
              schema: { $ref: "#/components/schemas/AiReport" }
              examples:
                pending:
                  summary: Requested, waiting or running.
                  value:
                    runId: 019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f
                    moduleId: build_integrity
                    instructionId: build_integrity.report/1
                    status: pending
                    language: en
                    createdAt: "2026-12-15T14:03:11.204Z"
                    finishedAt: null
                    text: null
                    failure: null
                    facts: { sent: 12, truncated: false }
                ready:
                  summary: The answer is there.
                  value:
                    runId: 019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f
                    moduleId: build_integrity
                    instructionId: build_integrity.report/1
                    status: ready
                    language: en
                    createdAt: "2026-12-15T14:03:11.204Z"
                    finishedAt: "2026-12-15T14:03:19.871Z"
                    text: "The build does not look ready to ship. ..."
                    failure: null
                    facts: { sent: 12, truncated: false }
                failed:
                  summary: The AI server did not answer in time.
                  value:
                    runId: 019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f
                    moduleId: build_integrity
                    instructionId: build_integrity.report/1
                    status: failed
                    language: en
                    createdAt: "2026-12-15T14:03:11.204Z"
                    finishedAt: "2026-12-15T14:04:12.530Z"
                    text: null
                    failure: { status: timeout, cause: total_timeout }
                    facts: { sent: 12, truncated: false }
        "401": { $ref: "#/components/responses/Unauthorized" }
        "403": { $ref: "#/components/responses/Forbidden" }
        "404": { $ref: "#/components/responses/AiReportNotFound" }
        "405": { $ref: "#/components/responses/MethodNotAllowed" }
        "413": { $ref: "#/components/responses/PayloadTooLarge" }
        "500": { $ref: "#/components/responses/InternalError" }
    post:
      operationId: requestAiReport
      tags: [modules]
      summary: Ask for an AI report (asynchronous).
      description: |
        No request body: a body that is present and not empty is 400 `request.malformed`. Answers 202 with the report
        `pending`; poll `GET` on the same path. Replaces a `ready` or `failed` report. The reports are generated one at
        a time, in the order requested.
      responses:
        "202":
          description: The report was started.
          headers:
            Cache-Control: { $ref: "#/components/headers/CacheControl" }
            Location: { $ref: "#/components/headers/Location" }
          content:
            application/json:
              schema: { $ref: "#/components/schemas/AiReport" }
              examples:
                started:
                  summary: A report was started.
                  value:
                    runId: 019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f
                    moduleId: build_integrity
                    instructionId: build_integrity.report/1
                    status: pending
                    language: en
                    createdAt: "2026-12-15T14:03:11.204Z"
                    finishedAt: null
                    text: null
                    failure: null
                    facts: { sent: 12, truncated: false }
        "400": { $ref: "#/components/responses/UnexpectedBody" }
        "401": { $ref: "#/components/responses/Unauthorized" }
        "403": { $ref: "#/components/responses/Forbidden" }
        "404": { $ref: "#/components/responses/RunOrModuleRunNotFound" }
        "405": { $ref: "#/components/responses/MethodNotAllowed" }
        "409": { $ref: "#/components/responses/AiReportConflict" }
        "413": { $ref: "#/components/responses/PayloadTooLarge" }
        "500": { $ref: "#/components/responses/InternalError" }
```

### 9.2 Parameters and responses

```yaml
# merge:parameters
    ModuleIdPath:
      name: moduleId
      in: path
      required: true
      description: Id of a module. A value that is not a module id, or a module the run has no row for, is a 404 `module_run.not_found`.
      schema: { $ref: "#/components/schemas/ModuleId" }
```

```yaml
# merge:responses
    RunOrModuleRunNotFound:
      description: No such run (`run.not_found`, including an id that is not a UUID), or the run has no usable row for the module (`module_run.not_found`, including a `moduleId` that is not a module id).
      headers:
        Cache-Control: { $ref: "#/components/headers/CacheControl" }
      content:
        application/json:
          schema: { $ref: "#/components/schemas/Error" }
          examples:
            runNotFound:
              summary: The run does not exist or was deleted.
              value: { code: run.not_found, params: {} }
            moduleRunNotFound:
              summary: The run has no row for the module, or the row has nothing to show.
              value: { code: module_run.not_found, params: {} }
    ModuleRunInProgress:
      description: The module is still running in this run (`module_run.in_progress`). Ask again when the run has progressed.
      headers:
        Cache-Control: { $ref: "#/components/headers/CacheControl" }
      content:
        application/json:
          schema: { $ref: "#/components/schemas/Error" }
          examples:
            moduleRunInProgress:
              summary: The run is being processed.
              value: { code: module_run.in_progress, params: {} }
    AiReportNotFound:
      description: No such run (`run.not_found`), no row for the module (`module_run.not_found`), or no report was requested (`ai_report.not_found`).
      headers:
        Cache-Control: { $ref: "#/components/headers/CacheControl" }
      content:
        application/json:
          schema: { $ref: "#/components/schemas/Error" }
          examples:
            runNotFound:
              summary: The run does not exist or was deleted.
              value: { code: run.not_found, params: {} }
            moduleRunNotFound:
              summary: The run has no row for the module.
              value: { code: module_run.not_found, params: {} }
            reportNotFound:
              summary: Nobody asked for a report of this run and module.
              value: { code: ai_report.not_found, params: {} }
    AiReportConflict:
      description: The report cannot be started now. `module_run.in_progress`, `ai.not_available` (with `reason`) or `ai_report.in_progress`.
      headers:
        Cache-Control: { $ref: "#/components/headers/CacheControl" }
      content:
        application/json:
          schema: { $ref: "#/components/schemas/Error" }
          examples:
            moduleRunInProgress:
              summary: The module is still running.
              value: { code: module_run.in_progress, params: {} }
            aiOff:
              summary: AI is off in the settings.
              value: { code: ai.not_available, params: { reason: disabled } }
            aiNotConfigured:
              summary: AI is on but the base URL, model or key is missing.
              value: { code: ai.not_available, params: { reason: not_configured } }
            reportInProgress:
              summary: A report of this run and module is pending.
              value: { code: ai_report.in_progress, params: {} }
    UnexpectedBody:
      description: The request has a body and the operation takes none (`request.malformed`).
      headers:
        Cache-Control: { $ref: "#/components/headers/CacheControl" }
      content:
        application/json:
          schema: { $ref: "#/components/schemas/Error" }
          examples:
            body:
              summary: A non-empty body was sent.
              value: { code: request.malformed, params: {} }
```

### 9.3 Schemas

```yaml
# merge:schemas
    BuildIntegrityManifestState:
      type: string
      enum: [ok, missing, ambiguous, invalid]
      description: "`manifestState` of `BuildIntegritySummary`. Response-only enum, labelled by the frontend (`docs/i18n.md`, I18N-11)."
    BuildIntegrityStatuses:
      type: object
      required: [ok, missing, optional_missing, size_mismatch, hash_mismatch, case_mismatch, skipped, unverified]
      description: The eight statuses of an expected file (`docs/manifest.md`, 4.2). They add up to the number of expected files of the set they describe.
      properties:
        ok: { type: integer, minimum: 0 }
        missing: { type: integer, minimum: 0 }
        optional_missing: { type: integer, minimum: 0 }
        size_mismatch: { type: integer, minimum: 0 }
        hash_mismatch: { type: integer, minimum: 0 }
        case_mismatch: { type: integer, minimum: 0 }
        skipped: { type: integer, minimum: 0 }
        unverified: { type: integer, minimum: 0 }
    BuildIntegritySummary:
      type: object
      required: [manifestState, manifest, expected, statuses, unexpectedChecked, unexpected, brokenReferences, hashedBytes, groups]
      description: "The document `build_integrity.summary/1` (the schema name is not a member). Untrusted text (names, paths) is shown as plain text in a bidi isolate. Semantics: `docs/manifest.md`, 5.2."
      properties:
        manifestState: { $ref: "#/components/schemas/BuildIntegrityManifestState" }
        manifest:
          type: [object, "null"]
          description: "`null` for `missing` and `ambiguous`. For `invalid`, `formatVersion` and `build` are `null`."
          required: [path, formatVersion, build]
          properties:
            path: { type: string, maxLength: 1024 }
            formatVersion: { type: [integer, "null"], minimum: 1 }
            build:
              type: [object, "null"]
              required: [name, version, platform]
              properties:
                name: { type: [string, "null"], maxLength: 120 }
                version: { type: [string, "null"], maxLength: 64 }
                platform: { type: [string, "null"], maxLength: 40 }
        expected: { type: integer, minimum: 0 }
        statuses: { $ref: "#/components/schemas/BuildIntegrityStatuses" }
        unexpectedChecked:
          type: boolean
          description: "`unexpected.report` of the manifest: false means the unlisted files were not looked at, so `unexpected` is not a zero to show."
        unexpected: { type: integer, minimum: 0 }
        brokenReferences: { type: integer, minimum: 0 }
        hashedBytes: { type: integer, minimum: 0 }
        groups:
          type: array
          maxItems: 64
          items:
            type: object
            required: [id, expected, statuses]
            properties:
              id: { type: string, pattern: '^[a-z][a-z0-9_]{0,39}$' }
              expected: { type: integer, minimum: 0 }
              statuses: { $ref: "#/components/schemas/BuildIntegrityStatuses" }
    BuildIntegrityResult:
      type: object
      required: [runId, moduleId, moduleVersion, schema, document]
      properties:
        runId: { $ref: "#/components/schemas/Id" }
        moduleId: { $ref: "#/components/schemas/ModuleId" }
        moduleVersion: { $ref: "#/components/schemas/SemVer" }
        schema: { type: string, const: "build_integrity.summary/1" }
        document: { $ref: "#/components/schemas/BuildIntegritySummary" }
    ModuleResult:
      description: The result document of a module, with the schema that names it. One named schema per known document; a client that does not know a `schema` shows nothing for the result.
      oneOf:
        - $ref: "#/components/schemas/BuildIntegrityResult"
      discriminator:
        propertyName: schema
        mapping:
          "build_integrity.summary/1": "#/components/schemas/BuildIntegrityResult"
    AiReportFact:
      type: object
      required: [label, value]
      properties:
        label: { type: string, pattern: '^[a-z][A-Za-z0-9_.]{0,39}$' }
        value: { type: string, maxLength: 500 }
    AiReportPreview:
      type: object
      required: [runId, moduleId, instructionId, instruction, systemMessage, language, facts, truncated]
      description: "`instruction` and `systemMessage` are English constants of the program, shown to the user as they are (the exceptions to \"no display text\" named in `docs/api.md`)."
      properties:
        runId: { $ref: "#/components/schemas/Id" }
        moduleId: { $ref: "#/components/schemas/ModuleId" }
        instructionId: { type: string, maxLength: 100, examples: ["build_integrity.report/1"] }
        instruction: { type: string, maxLength: 2000 }
        systemMessage: { type: string, maxLength: 4000, description: "The fixed system message, with the random data marker shown as `<nonce>`." }
        language: { $ref: "#/components/schemas/LanguageTag" }
        facts:
          type: array
          maxItems: 50
          description: The facts that were kept.
          items: { $ref: "#/components/schemas/AiReportFact" }
        truncated: { type: boolean, description: True when the caps of the AI service removed some facts. }
    AiReportStatus:
      type: string
      enum: [pending, ready, failed]
      description: Response-only enum, labelled by the frontend (`docs/i18n.md`, I18N-11).
    AiReportFailureStatus:
      type: string
      enum: [disabled, not_configured, unavailable, refused, timeout, interrupted]
      description: "The lower-case `AiResult.Status` of a failed call, or `interrupted` (the backend stopped while the report was pending). Response-only enum, labelled by the frontend."
    AiReportFailureCause:
      type: string
      enum: [disabled, missing_setting, url_invalid, url_insecure, url_unsafe, request_too_large, redirect, http_client_error, http_server_error, rate_limited, network, dns, bad_content_type, bad_encoding, response_too_large, bad_json, empty_answer, cancelled, busy, connect_timeout, read_timeout, total_timeout, internal]
      description: "The lower snake case `AiResult.Cause` (without `NONE`). Response-only enum, labelled by the frontend; a cause this client does not know is shown as a generic failure."
    AiReport:
      type: object
      required: [runId, moduleId, instructionId, status, language, createdAt, finishedAt, text, failure, facts]
      description: "`text` is the plain-text answer of the user's AI server, data and not a message (the exception named in `docs/api.md`, \"Conventions\")."
      properties:
        runId: { $ref: "#/components/schemas/Id" }
        moduleId: { $ref: "#/components/schemas/ModuleId" }
        instructionId: { type: string, maxLength: 100 }
        status: { $ref: "#/components/schemas/AiReportStatus" }
        language: { $ref: "#/components/schemas/LanguageTag" }
        createdAt: { $ref: "#/components/schemas/Timestamp" }
        finishedAt:
          oneOf: [{ $ref: "#/components/schemas/Timestamp" }, { type: "null" }]
        text: { type: [string, "null"], maxLength: 4000 }
        failure:
          type: [object, "null"]
          required: [status, cause]
          properties:
            status: { $ref: "#/components/schemas/AiReportFailureStatus" }
            cause:
              oneOf: [{ $ref: "#/components/schemas/AiReportFailureCause" }, { type: "null" }]
        facts:
          type: object
          required: [sent, truncated]
          properties:
            sent: { type: integer, minimum: 0 }
            truncated: { type: boolean }
    ParamReason:
      type: string
      enum: [disabled, not_configured]
      description: "`params.reason` of `ai.not_available`. Response-only enum."
    FindingParamFileGroup:
      type: string
      pattern: '^[a-z][a-z0-9_]{0,39}$'
      description: "`params.fileGroup` of the `build_integrity` file codes: the group of the manifest entry (`default` when it has none)."
      examples: ["audio"]
    FindingParamExpectedBytes:
      type: integer
      minimum: 0
      description: "`params.expectedBytes` of `build_integrity.file_size_mismatch`: the size the manifest declares."
      examples: [19]
    FindingParamActualBytes:
      type: integer
      minimum: 0
      description: "`params.actualBytes` of `build_integrity.file_size_mismatch`: the size the inventory has."
      examples: [9]
    FindingParamExpectedSha256:
      type: string
      pattern: '^[0-9a-f]{64}$'
      description: "`params.expectedSha256` of `build_integrity.file_hash_mismatch`: the hash the manifest declares."
      examples: ["67d572fff8688ccf444dcbd8fc94a657265cbcab7b2c35bf892a424783013822"]
    FindingParamActualSha256:
      type: string
      pattern: '^[0-9a-f]{64}$'
      description: "`params.actualSha256` of `build_integrity.file_hash_mismatch`: the SHA-256 of the file."
      examples: ["2459ed657d35665a521b7ef924704a3fa03c46fb6b960f33a804a382f511ac09"]
    FindingParamFoundPath:
      type: string
      maxLength: 1024
      description: "`params.foundPath` of `build_integrity.file_case_mismatch`: the only inventory path that matches the expected path when letter case and Unicode normalisation form are ignored."
      examples: ["Starfall_Data/audio/Sfx_Jump.ogg"]
    FindingParamReferenceTarget:
      type: string
      maxLength: 1024
      description: "`params.referenceTarget` of `build_integrity.broken_reference`: the path that the referring file declares and the build does not have, with the wrapper prefix of a zip."
      examples: ["Starfall_Data/audio/theme.ogg"]
    FindingParamManifestProblem:
      type: string
      enum: [syntax, encoding, too_large, too_deep, too_many_items, too_long, duplicate_key, unknown_member, missing_member, wrong_type, invalid_value, invalid_path, duplicate_path, unsupported_version, unreadable, more_problems]
      description: "`params.manifestProblem` of `build_integrity.manifest_invalid`: why the manifest is not valid (`docs/manifest.md`, 3). `more_problems` says that the manifest has more problems than the 20 reported. Response-only enum."
    FindingParamManifestPointer:
      type: string
      maxLength: 128
      description: "`params.manifestPointer` of `build_integrity.manifest_invalid`: an RFC 6901 pointer to the wrong member of the manifest, or to the member that should exist; `\"\"` for the whole document. An invented member name is cut."
      examples: ["/files/0/size"]
    FindingParamCandidates:
      type: array
      maxItems: 100
      description: "`params.candidates` of `build_integrity.manifest_ambiguous`: the paths of the manifests found, in ordinal order, as many as fit in 100 items and 6000 UTF-8 bytes."
      items: { type: string, maxLength: 1024 }
    FindingParamCandidatesTotal:
      type: integer
      minimum: 2
      description: "`params.candidatesTotal` of `build_integrity.manifest_ambiguous`: how many manifests were found, which is at least the length of `candidates`."
      examples: [200]
    FindingParamMaxHashedBytes:
      type: integer
      minimum: 1
      description: "`params.maxHashedBytes` of `build_integrity.hashing_limited`: the hashing budget in force, in bytes (8 GiB by default)."
      examples: [8589934592]
    FindingParamNotChecked:
      type: integer
      minimum: 1
      description: "`params.notChecked` of `build_integrity.hashing_limited`: how many files were not hashed because a limit was reached."
      examples: [3]
    FindingParamLimitedBy:
      type: string
      enum: [bytes, time]
      description: "`params.limitedBy` of `build_integrity.hashing_limited`: the byte budget or the time bound stopped the hashing. Response-only enum."
```

### 9.4 Members and enumerations of existing schemas

Each block lists the lines to add; the line before which they go is named.

```yaml
# merge:error-codes (ErrorCode.enum, after input.archive_unreadable)
        - module_run.not_found
        - module_run.in_progress
        - ai_report.not_found
        - ai_report.in_progress
        - ai.not_available
```

```yaml
# merge:error-params (Error.params.properties, after actualKind)
            reason:
              $ref: "#/components/schemas/ParamReason"
```

```yaml
# merge:finding-codes (FindingCode.enum, after core.findings_truncated)
        - build_integrity.manifest_missing
        - build_integrity.manifest_ambiguous
        - build_integrity.manifest_invalid
        - build_integrity.file_missing
        - build_integrity.file_size_mismatch
        - build_integrity.file_hash_mismatch
        - build_integrity.file_case_mismatch
        - build_integrity.file_skipped
        - build_integrity.unexpected_file
        - build_integrity.broken_reference
        - build_integrity.hash_not_checked
        - build_integrity.hashing_limited
        - build_integrity.skip_list_truncated
```

```yaml
# merge:finding-params (Finding.params.properties, after dropped)
            fileGroup:
              $ref: "#/components/schemas/FindingParamFileGroup"
            expectedBytes:
              $ref: "#/components/schemas/FindingParamExpectedBytes"
            actualBytes:
              $ref: "#/components/schemas/FindingParamActualBytes"
            expectedSha256:
              $ref: "#/components/schemas/FindingParamExpectedSha256"
            actualSha256:
              $ref: "#/components/schemas/FindingParamActualSha256"
            foundPath:
              $ref: "#/components/schemas/FindingParamFoundPath"
            referenceTarget:
              $ref: "#/components/schemas/FindingParamReferenceTarget"
            manifestProblem:
              $ref: "#/components/schemas/FindingParamManifestProblem"
            manifestPointer:
              $ref: "#/components/schemas/FindingParamManifestPointer"
            candidates:
              $ref: "#/components/schemas/FindingParamCandidates"
            candidatesTotal:
              $ref: "#/components/schemas/FindingParamCandidatesTotal"
            maxHashedBytes:
              $ref: "#/components/schemas/FindingParamMaxHashedBytes"
            notChecked:
              $ref: "#/components/schemas/FindingParamNotChecked"
            limitedBy:
              $ref: "#/components/schemas/FindingParamLimitedBy"
```

```yaml
# merge:runmodule (RunModule.properties, after findings; and add hasResult to RunModule.required)
        hasResult:
          type: boolean
          description: The module's row has a stored result document (`GET /runs/{runId}/modules/{moduleId}/result`). Always false for `core` and for `skipped` and `failed` rows.
```

```yaml
# merge:module (Module.properties, after findingCodes; and add aiReport to Module.required)
        aiReport:
          type: boolean
          description: The module can produce an AI report (`POST .../ai-report`). False for `core` and, until B9, for every module.
```

```yaml
# merge:modules-example (GET /modules, example coreOnly: after the last code of the core item)
                        aiReport: false
                      - id: build_integrity
                        version: "0.1.0"
                        state: ready
                        aiReport: true
                        findingCodes:
                          - build_integrity.broken_reference
                          - build_integrity.file_case_mismatch
                          - build_integrity.file_hash_mismatch
                          - build_integrity.file_missing
                          - build_integrity.file_size_mismatch
                          - build_integrity.file_skipped
                          - build_integrity.hash_not_checked
                          - build_integrity.hashing_limited
                          - build_integrity.manifest_ambiguous
                          - build_integrity.manifest_invalid
                          - build_integrity.manifest_missing
                          - build_integrity.skip_list_truncated
                          - build_integrity.unexpected_file
```

The merge also (a) adds `hasResult: false` to every existing example run module (`{ moduleId: core, ..., findings: N }`: seven examples of 0.2.3 would otherwise stop conforming to the schema, which the lint reports), (b) adds `aiReport: false` to the core item of the `GET /modules` example and the item above, shown with the `aiReport` of the finished module (`true` once B9 lands; `false` until then), (c) adds `build_integrity.file_skipped` to the description of `FindingParamSkipReason`, (d) sets `info.version` to `0.3.0`.

## 10. Texts the frontend must provide (F3)

| Namespace | Keys | Args |
| --- | --- | --- |
| `errors` | `errors.module_run.not_found`, `errors.module_run.in_progress`, `errors.ai_report.not_found`, `errors.ai_report.in_progress` | none |
| `errors` | `errors.ai.not_available` | `reason` (label through `values.reason.*`, written as `{reason}`) |
| `values` | `values.reason.disabled`, `.not_configured` | |
| `values` | `values.manifest_problem.syntax`, `.encoding`, `.too_large`, `.too_deep`, `.too_many_items`, `.too_long`, `.duplicate_key`, `.unknown_member`, `.missing_member`, `.wrong_type`, `.invalid_value`, `.invalid_path`, `.duplicate_path`, `.unsupported_version`, `.unreadable`, `.more_problems` | |
| `values` | `values.limited_by.bytes`, `.time` | |
| `findings` | `findings.build_integrity.manifest_missing.*` | none |
| `findings` | `findings.build_integrity.manifest_ambiguous.*` | `candidates` (shown as paths), `candidatesTotal` (`number` or `plural`) |
| `findings` | `findings.build_integrity.manifest_invalid.*` | `manifestProblem` (the label), `manifestPointer` (as it is) |
| `findings` | `findings.build_integrity.file_missing.*` | `fileGroup` |
| `findings` | `findings.build_integrity.file_size_mismatch.*` | `fileGroup`, `expectedBytes`, `actualBytes` (`number`; the message says the unit) |
| `findings` | `findings.build_integrity.file_hash_mismatch.*` | `fileGroup`, `expectedSha256`, `actualSha256` (as they are) |
| `findings` | `findings.build_integrity.file_case_mismatch.*` | `fileGroup`, `foundPath` |
| `findings` | `findings.build_integrity.file_skipped.*` | `fileGroup`, `skipReason` (label through the existing `values.skip_reason.*`) |
| `findings` | `findings.build_integrity.unexpected_file.*` | none |
| `findings` | `findings.build_integrity.broken_reference.*` | `referenceTarget` |
| `findings` | `findings.build_integrity.hash_not_checked.*` | `fileGroup` |
| `findings` | `findings.build_integrity.hashing_limited.*` | `limitedBy` (label), `maxHashedBytes`, `notChecked` |
| `findings` | `findings.build_integrity.skip_list_truncated.*` | none |

`.*` is `.title`, `.description` and an optional `.remediation`.

**I18N-11 (`docs/i18n.md`, "check rule", `enumLabels` / `enumExempt` of the i18n check configuration).** The new top-level enum schemas need an `enumLabels` entry each, with the prefix F3 chooses (the keys are ordinary literal keys of its feature namespace, used by the labelling service): `BuildIntegrityManifestState` (`ok`, `missing`, `ambiguous`, `invalid`), `AiReportStatus` (`pending`, `ready`, `failed`), `AiReportFailureStatus` (6 values) and `AiReportFailureCause` (23 values). The file statuses (`ok`, `missing`, `optional_missing`, `size_mismatch`, `hash_mismatch`, `case_mismatch`, `skipped`, `unverified`) are property names of `BuildIntegrityStatuses`, not an enum, so F3 labels them as ordinary keys. `ParamReason`, `FindingParamManifestProblem` and `FindingParamLimitedBy` are param enums, labelled through `values.<param>.<value>` and covered by the existing rule. None needs `enumExempt`. The name of the module `build_integrity` by id is a feature key too. Text from a file (a path, a group, a build name, a pointer) is shown in a bidi isolate. The AI report `text`, the preview `instruction` and `systemMessage` and the fact values are data, not messages.

## 11. Texts for the merge into `docs/api.md`

- "Conventions", "No display text": replace by the text of section 6 (the exact exceptions).
- "Endpoints": the four operations of section 4 and the common rules; the 405 `Allow` lines (`.../result` and `.../ai-report/preview`: `GET`; `.../ai-report`: `GET, POST`); the route parameter names `runId` and `moduleId`.
- "Error format": the five codes of section 5.
- "Findings": the catalogue and the params of section 8.
- Changelog row of section 2; `VersionResource.API_VERSION` and the YAML `info.version` become `0.3.0`.

## 12. Consequences and plan

- B7: `VersionResource.API_VERSION` becomes `0.3.0`; `ErrorCode` gains the five codes; `Module` and `RunModule` gain their members (migration for `module_result`, `RunModule.hasResult` from it); the `PENDING` set of the contract tests as in section 2; the operation count of `OpenApiContractTest` becomes 19 and the three AI operations are in `NOT_YET_IMPLEMENTED` until B9; the registry test and the YAML must agree on the declared codes and params at every commit.
- B9: table `ai_report` (one row per run and module), the recovery step that turns `pending` into `failed`/`interrupted` at start, the worker that queues the reports, the preview method in the `ai` package, the enrichment SPI of `docs/module-interface.md`, the delete that cancels a pending report, the fake client in tests.
- **The commit that publishes the merged contract is red on purpose** for the frontend checks, as at wave 3: the generated client check (`api-generate --check`, `API_CONTRACT_VERSION`) and the i18n check I18N-06 stay red until F3 regenerates the client and adds the texts of section 10. Nothing else is affected.
- **F3 consequence of the diff limit (`docs/manifest.md`, BI-9):** F3 shows totals, per-group counts and the findings list; it does not show a table of every expected file. Its task text says so.
- **`AGENTS.md` task rows** (for the coordinator, who edits that file): B7 is broader than "docs/manifest.md + folder/manifest analysis": it also carries the 0.1.4 patch of the module interface, the result channel and its endpoint and a migration. B9 carries the AI report endpoints, the storage and the preview API of the `ai` package. Neither changes a lane.

## 13. Decisions for the owner

| # | Decision | Alternative |
| --- | --- | --- |
| A1 | Version 0.3.0 (minor), published whole and implemented in three tasks behind pending sets. **Decided by the owner (published whole).** | 0.2.4 per task; three small minors, one per task. |
| A2 | The module result is a generic endpoint with a `schema`-discriminated document; B10 reuses it. | A Build Integrity specific endpoint (`/runs/{id}/build-integrity`); the diff as findings only. |
| A3 | The AI report is on demand, asynchronous (202 and polling), queued and previewable. The F3 view shows totals, per-group counts and findings, **not a table of every file** (a limitation the owner may ratify, BI-9); a paged per-file status endpoint is a later additive option. | Synchronous `POST` that holds the connection up to the AI timeout; an automatic report at the end of every run; a per-file status table now. |
| A4 | The preview returns the English `instruction` and `systemMessage` as data, and the convention "no display text" names the three exceptions (6), with a test that the preview equals what is sent. **Decided by the owner.** | Return only `instructionId` and facts (the user would not see the whole message sent). |
| A5 | AI unavailable at `POST` is a 409 (`ai.not_available`, `reason`), a failing call is a `failed` report. | Always 202, and the report is `failed` with `disabled` or `not_configured`. |
| A6 | No `input.*` or `validation.*` code is added; a bad manifest is a finding. | A request field that names the manifest path (`input.manifestPath`, additive later) or a `validation` code for a run with no manifest. |
| A7 | No endpoint to delete a report; a delete of the run cancels a pending one (4.5). | `DELETE .../ai-report`; `run.in_progress` while a report is pending. |
| A8 | A module that is still running is `409 module_run.in_progress`; a malformed or unknown `moduleId` is `404 module_run.not_found`. | Treat a running module as 404 (a client could not tell "not yet" from "never"). |
