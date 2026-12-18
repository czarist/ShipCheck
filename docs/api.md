# REST API contract

| | |
| --- | --- |
| Version | **0.9.0** |
| Status | **approved** (2026-12-15, `DECISIONS.md` Approvals). 0.9.0 (B29, the module `session_stability` of `docs/session-stability.md`, approved 2026-12-18) is a minor, additive release published whole: B29 implements three of its nine codes and the file-level members of its result document, B30 the other six codes, the statistics, `thresholds` and the AI summary. 0.8.0 (B27, the module `layout_stress` of `docs/layout-stress.md`, approved 2026-12-18) is a minor, additive release published whole: B27 implemented three of its twelve codes and the file-level members of its result document, B28 the other nine codes, the statistics, `thresholds` and the AI summary (both are implemented). 0.7.0 (B25, the module `ui_contrast` of `docs/ui-contrast.md`, approved 2026-12-18) is a minor, additive release published whole: B25 implemented three of its seven codes and the file-level members of its result document, B26 the other four codes, the statistics, `thresholds` and the AI summary (both are implemented). 0.6.0 (B20, the module `audio_cues` of `docs/audio-cues.md`, approved 2026-12-17) is a minor, additive release published whole: B20 implements three of its eight codes and the file-level members of its result document, B21 the other five codes, the statistics, `thresholds` and the AI summary. 0.5.0 (B14, the module `performance_budget` of `docs/performance-budget.md`, approved 2026-12-17) is a minor, additive release published whole: B14 implemented four of its eleven codes and the file-level members of its result document, B15 the other seven codes, the statistics, `thresholds` and the AI summary (both are implemented). 0.4.0 (B10 stage 2) is a minor, additive release published whole: B10 implemented part of it and B11 the rest (both are implemented; see the changelog). 0.2.0 only adds to 0.1.1; 0.2.1 changes no endpoint, member, code, status or limit and settles the cases of the ingestion text that 0.2.0 left open, three of them as rules; 0.2.2 (B4b, the first implementation of the `POST` and the worker) changes no wire shape and states, as clarifications, what that implementation settled (see the changelog and "Settled by the first implementation"); 0.2.3 (B6, the first implementation of the settings) changes no response shape and no endpoint, member, code or status, but it tightens what `PATCH /settings` accepts (which base URLs and which keys are `validation.invalid_url` and `validation.invalid_characters`) and caps the `validation.unknown_field` violations at 20; see the changelog; **0.3.0 (B7 stage 2, approved with the stage 1 contracts, `DECISIONS.md` #34 to #40) is a minor, additive release:** the result document of a module, the AI report operations (implemented by B9), five error codes, `RunModule.hasResult`, `Module.aiReport` and the finding codes of the module `build_integrity` (`docs/manifest.md`); nothing that exists changes |
| Owner | backend lane (B1; B3 stage 1 for 0.2.0; B4a for 0.2.1; B4b for 0.2.2; B6 for 0.2.3; B7 for 0.3.0; B10 for 0.4.0; B14 for 0.5.0; B20 for 0.6.0; B25 for 0.7.0; B27 for 0.8.0; B29 for 0.9.0) |
| Consumers | frontend (typed client, F2), desktop (health wait), backend modules (`docs/module-interface.md`) |
| Machine-readable twin | [`api.openapi.yaml`](api.openapi.yaml) (OpenAPI 3.1, `info.version: 0.9.0`) |

Both files are one contract with one version and must agree: every endpoint, field, code and example in one is in the other. The frontend generates its client from the YAML. Scope of 0.3: health, version, settings, projects, analysis runs with their ingestion, artifacts, findings, modules, the result document of a module, the AI report of a module, and the error format. The settings operations were published in 0.1 and are implemented by B6; 0.2.0 does not change their shapes.

The YAML holds the complete set of examples: one or more for every response of every operation, and for every request body. The snippets in this file are a subset and never differ from it. No example contains a real key; `<api-key>` is a placeholder.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-15 | First approved version: `GET /health`, `GET /version`, `GET`/`PATCH /settings`, error format and catalogue, evolution and client rules, complete examples in the YAML. |
| 0.1.1 | 2026-12-15 | Patch by exception: adds the response header `Cache-Control: no-store` to every response, a behavior change released as a patch only because no implementation consumes the contract yet (later header additions are minor); clarifies that a request without the token gets 401 `auth.token_missing`, which clients may use to probe whether a backend is listening; and that `SHIPCHECK_ALLOWED_HOSTS` entries are host names without a port and match the host part of `Host` only. No new endpoint, field or code. |
| 0.2.0 | 2026-12-15 | Minor, additive only (draft). **New operations:** projects (`GET`/`POST /projects`, `GET`/`DELETE /projects/{projectId}`), runs (`GET`/`POST /projects/{projectId}/runs`, `GET`/`DELETE /runs/{runId}`), `GET /runs/{runId}/findings`, `GET /runs/{runId}/artifacts`, `GET /modules`. **New error codes:** `project.not_found`, `run.not_found`, `run.in_progress`, `input.not_found`, `input.not_readable`, `input.kind_mismatch`, `input.archive_unreadable`; **new violation codes:** `validation.invalid_value`, `validation.out_of_range`, `validation.invalid_path`, `validation.invalid_characters`; `validation.required` is now used (it was reserved). **New catalogue:** `FindingCode` with the seven codes of the built-in module `core`, the param naming rules, the severity scale. **New evolution rules (table below):** loosening an ingestion limit is minor and tightening one is breaking; removing, renaming or retyping a finding param is breaking; a new value of the response-only enums `Severity`, `RunStatus`, `RunPhase`, `ModuleRunStatus`, `ModuleState` and of the param enums is minor. **Additive changes to existing members:** `ParamExpectedType` gains `integer`; `Error.params` gains `actualKind`; violation `params` gains `min`; the CORS preflight answers `Access-Control-Allow-Methods: GET, POST, PATCH, DELETE, OPTIONS`; the check order gains the steps after validation (404, 422, 409); `SHIPCHECK_DATA_DIR` is mentioned as a desktop-profile variable that is not part of the API. **Behavior of the settings written in 0.1 that 0.2.0 fixes before B6 implements it** (no implementation consumes it yet, as for 0.1.1): changing `ai.baseUrl` clears the stored key unless the same request sets one, and `GET /settings` never reads the key store. Nothing is removed or retyped, so the number is a minor, as the evolution rules say for new endpoints. `GET /version` answers `apiVersion` `0.2.0` once B3 implements it. |
| 0.2.1 | 2026-12-15 | Patch (B4a): no endpoint, member, code, status or limit changes, and no implementation consumes the ingestion yet (as for 0.1.1 and 0.2.0, which is why behavior decisions can be settled in a patch). It corrects wording and examples, and it settles the cases the ingestion text left open; **three of those are rules, not wording:** a folder entry whose name is not text (a U+FFFD, or a lone surrogate, in the name the file system gave) is skipped as `invalid_name`, the one exception to "rules 1 to 4 do not apply to a folder"; the reserved device names of rule 3 are `COM0` to `COM9` and `LPT0` to `LPT9` (with the superscript digits), and the stem is read without the spaces before its dot; and the markers `0xFFFF` and `0xFFFFFFFF` of the end record are plain values unless a zip64 locator is there. **Examples:** the `listProjects` `page` example describes the same project as the `getProject` `withRuns` example (three runs, the last one failed); `getRun` and `listRuns` gain a `queued` example (a queued run has `phase`, `startedAt`, `finishedAt` and `engine` `null`, an empty `modules` list and a `summary` of zeros, as the schema says). **Wording:** a request that the HTTP server rejects before the application sees it gets the server's own bare 400, outside the error format; the server resolves dot segments of the path before routing, and a path that names a resource by its id and has a dot segment is 404 `resource.not_found`; the names of the `shipcheck.ingest.*` configuration properties are settled; the ingestion text says how the cases it did not name are decided (what a readable central directory is, the zip name decoding, the meaning of rule 13 and of the depth and path length, a folder name that is not text, the cap on the findings of `core`, and the worker-time `input_unavailable` of an unreadable archive); the text says that the core's findings are truncated to their limits while a module's are rejected; and a finding without a line sorts first. `GET /version` answers `apiVersion` `0.2.1`. |
| 0.2.2 | 2026-12-15 | Patch (B4b): no endpoint, member, code, status, limit or schema changes (the generated client is the same except for the version). The contract is unpublished and B4b is the first implementation of the `POST` and of the worker, so this patch states as clarifications of 0.2.1 the cases that it settled; they are collected in "Settled by the first implementation" below and are labelled so. `GET /version` answers `apiVersion` `0.2.2`. |
| 0.2.3 | 2026-12-15 | Patch (B6, the first implementation of the settings): no endpoint, member, code or status is added or removed and no response shape changes, **but it tightens the input that `PATCH /settings` accepts**: the `ai.apiKey` pattern (printable ASCII), the stricter URL parse, `validation.invalid_url` for link-local, unspecified, multicast and metadata hosts, and a cap of 20 `validation.unknown_field` violations per request. By the evolution rules below, tightening an accepted input is a breaking change; it is made in a patch on purpose, because the settings operations were not implemented before B6 (the 404 of an unimplemented route was all a client ever got), so no client has sent such a value, and the contract is unpublished, as for 0.2.1 and 0.2.2. The generated client changes in the `apiKey` pattern and in descriptions, not in any type. **The rules that the settings text left open:** (1) `validation.invalid_url` also covers a host that is never a valid place for the key to go, whatever the scheme: a link-local address (`169.254.0.0/16`, `fe80::/10`), the unspecified address (`0.0.0.0` and the whole of `0.0.0.0/8`, `::`), a multicast address, the cloud metadata addresses (`169.254.169.254` is link-local; also `100.100.100.200`, `168.63.129.16` and `fd00:ec2::254`) and the metadata names `metadata` and `metadata.google.internal`, together with an IPv6 address that carries an IPv4 one in its last four bytes (IPv4-compatible and NAT64 forms); and the URL is parsed more strictly than the 0.2.2 text said: ASCII only, no backslash, no `@`, `?` or `#` anywhere, a host without an underscore, a port from 1 to 65535, and a numeric host only as a plain dotted quad (`2130706433` and `0x7f.1` are not hosts). (2) A key that has a character outside printable ASCII (`0x21` to `0x7E`: no space, no control character, no non-ASCII) is `validation.invalid_characters` at `/ai/apiKey`, because the key goes into an `Authorization` header and one that cannot is no key. (3) At most 20 `validation.unknown_field` violations are returned for one body (the members of the body and of `ai` together, in body order); the other violations are returned as before. **Clarifications:** the stored `ai.baseUrl` is the string as the user sent it (no normalisation), so "sending the stored value again" compares the same strings. `GET /version` answers `apiVersion` `0.2.3`. |
| 0.3.0 | 2026-12-15 | Minor, additive only (B7, with the contracts of B7 stage 1: `docs/manifest.md`, `docs/module-interface.md` 0.1.4). **New operations:** `GET /runs/{runId}/modules/{moduleId}/result` (`getModuleResult`), `GET /runs/{runId}/modules/{moduleId}/ai-report/preview` (`getAiReportPreview`), `POST` and `GET /runs/{runId}/modules/{moduleId}/ai-report` (`requestAiReport`, `getAiReport`). **New error codes:** `module_run.not_found`, `module_run.in_progress`, `ai_report.not_found`, `ai_report.in_progress`, `ai.not_available` (param `reason`). **New members:** `RunModule.hasResult`, `Module.aiReport` (both required members of responses). **New finding codes** (module `build_integrity`, thirteen) and the `Finding.params` they use. **Convention:** "No display text" names its exceptions (`AiReportPreview.instruction`, `AiReportPreview.systemMessage`, `AiReport.text`). No existing operation, member, code, status or limit changes. The contract is published whole; B7 implements the result operation and nine of the thirteen codes, B8 the other four, B9 the three AI operations (all implemented: `Module.aiReport` is `true` for `build_integrity`). `GET /version` answers `apiVersion` `0.3.0`. |
| 0.4.0 | 2026-12-15 | Minor, additive only (B10, with the contracts of B10 stage 1: `docs/input-sequence.md`, `docs/module-interface.md` 0.1.6, `docs/manifest.md` 0.1.5). **New request member:** `moduleIds`, optional, of `POST /projects/{projectId}/runs`: it limits the run to the modules named (the others get a `skipped` row, `core` always runs); absent means every module, as before. It is validated with the existing violation codes and the run does not echo it. **New finding codes** (module `input_sequence`, ten) and the 25 `Finding.params` they use. **New result document:** `input_sequence.summary/1` (a new member of the `ModuleResult` `oneOf`), served by the operation that 0.3.0 added. **Additive change to an existing member:** `ParamExpectedType` gains `array`. No new operation, no new error code, no new violation code; no existing operation, member, code, status or limit changes. The contract is published whole; B10 implements the request member, the result document with the members of the file and three of the ten codes (`sequence_invalid`, `sequence_empty`, `sequences_not_analyzed`); B11 the other seven codes, the statistics of the result document and the AI summary (all implemented: `Module.aiReport` is `true` for `input_sequence`). `GET /version` answers `apiVersion` `0.4.0`. |
| 0.5.0 | 2026-12-17 | Minor, additive only (B14, with `docs/performance-budget.md` 0.1.1, approved 2026-12-17). **New finding codes** (module `performance_budget`, eleven) and the 28 `Finding.params` they use (new enum param `captureProblem`, declared apart from `sequenceProblem`). **New result document:** `performance_budget.summary/1` (a new member of the `ModuleResult` `oneOf`), served by the operation that 0.3.0 added. No new operation, request member, error code or violation code; no existing operation, member, code, status or limit changes. The contract is published whole; B14 implements the module with four of the eleven codes (`capture_invalid`, `capture_empty`, `captures_not_analyzed`, `frames_without_scene`) and the file-level members of the result document (the members of the rules and `thresholds` are `null`); B15 the other seven codes, the statistics, `thresholds` and the AI summary (`Module.aiReport` is `true` for `performance_budget` since B15). Fix within 0.5.0 (B15, before any consumer): the label of the new enum param is `values.capture_problem.*` (the frontend builds `values.<snake_case param>.<value>`), not `values.captureProblem.*`. `GET /version` answers `apiVersion` `0.5.0`. |
| 0.6.0 | 2026-12-17 | Minor, additive only (B20, with `docs/audio-cues.md` 0.1.1, approved 2026-12-17). **New finding codes** (module `audio_cues`, eight) and the twelve `Finding.params` they use (new enum param `logProblem`, declared apart from `sequenceProblem` and `captureProblem`). **New result document:** `audio_cues.summary/1` (a new member of the `ModuleResult` `oneOf`), served by the operation that 0.3.0 added. No new operation, request member, error code or violation code; no existing operation, member, code, status or limit changes (`moduleIds` of 0.4.0 already lets a run name `audio_cues`). The contract is published whole; B20 implements the module with three of the eight codes (`log_invalid`, `log_empty`, `logs_not_analyzed`) and the file-level members of the result document (the members of the rules and `thresholds` are `null`); B21 the other five codes, the statistics, `thresholds` and the AI summary (`Module.aiReport` is `true` for `audio_cues` since B21). `GET /version` answers `apiVersion` `0.6.0`. |
| 0.7.0 | 2026-12-18 | Minor, additive only (B25, with `docs/ui-contrast.md` 0.1.0, approved 2026-12-18). **New finding codes** (module `ui_contrast`, seven) and the thirteen `Finding.params` they use (new enum param `exportProblem`, declared apart from `logProblem`, `captureProblem` and `sequenceProblem`; new enums `visionMode` and `sizeClass`). **New result document:** `ui_contrast.summary/1` (a new member of the `ModuleResult` `oneOf`), served by the operation that 0.3.0 added. No new operation, request member, error code or violation code; no existing operation, member, code, status or limit changes (`moduleIds` of 0.4.0 already lets a run name `ui_contrast`). The contract is published whole; B25 implements the module with three of the seven codes (`export_invalid`, `export_empty`, `exports_not_analyzed`) and the file-level members of the result document (the members of the rules and `thresholds` are `null` for an `ok` export); B26 the other four codes, the statistics, `thresholds` and the AI summary (`Module.aiReport` is `true` for `ui_contrast` once B26 implements it). B26 implemented all of it with no change to a shape, a code, a limit or a status. `GET /version` answers `apiVersion` `0.7.0`. |
| 0.8.0 | 2026-12-18 | Minor, additive only (B27, with `docs/layout-stress.md` 0.1.1, approved 2026-12-18). **New finding codes** (module `layout_stress`, twelve) and the nineteen `Finding.params` they use: **thirteen new** (new enum param `layoutProblem`, declared apart from `exportProblem`, `logProblem`, `captureProblem` and `sequenceProblem` because a param name has one meaning and one set of values, and the pixel and permille params of the layout rules) and **six shared with `ui_contrast`** (`screenId`, `elementId`, `maxExports`, `exportsTotal`, `maxFindings`, `findingsTotal`, declared once in 0.7.0 and reused with the same type and meaning). **New result document:** `layout_stress.summary/1` (a new member of the `ModuleResult` `oneOf`), served by the operation that 0.3.0 added. No new operation, request member, error code or violation code; no existing operation, member, code, status or limit changes (`moduleIds` of 0.4.0 already lets a run name `layout_stress`). The contract is published whole; B27 implemented the module with three of the twelve codes (`export_invalid`, `export_empty`, `exports_not_analyzed`) and the file-level members of the result document (the members of the rules and `thresholds` are `null` for an `ok` export); B28 the other nine codes, the statistics, `thresholds` and the AI summary (`Module.aiReport` is `true` for `layout_stress` since B28). `GET /version` answers `apiVersion` `0.8.0`. |
| 0.9.0 | 2026-12-18 | Minor, additive only (B29, with `docs/session-stability.md` 0.1.1, approved 2026-12-18). **New finding codes** (module `session_stability`, nine) and the thirty `Finding.params` they use, all new: the enum params `sessionProblem` (declared apart from `exportProblem`, `logProblem`, `captureProblem`, `sequenceProblem` and `layoutProblem` because a param name has one meaning and one set of values), `resourceKind` and `notJudgedReason`, the string params `sessionPointer` and `resourceId`, and the integer params of the evidence, gap, step and growth rules (two families, bytes and items, because one name never changes its unit). **New result document:** `session_stability.summary/1` (a new member of the `ModuleResult` `oneOf`), served by the operation that 0.3.0 added. No new operation, request member, error code or violation code; no existing operation, member, code, status or limit changes (`moduleIds` of 0.4.0 already lets a run name `session_stability`). The contract is published whole; B29 implements the module with three of the nine codes (`log_invalid`, `log_empty`, `logs_not_analyzed`) and the file-level members of the result document (the members of the rules and `thresholds` are `null`); B30 the other six codes, the statistics, `thresholds` and the AI summary (`Module.aiReport` is `true` for `session_stability` in the contract and `false` in the running list until B30). `GET /version` answers `apiVersion` `0.9.0`. |

## Evolution rules

The contract version is independent of the application version (`VERSION`). `apiVersion` in `GET /version` equals `info.version` of the YAML; B2's contract test asserts both `apiVersion` and `version` (against `VERSION`).

| Kind | Changes | Version |
| --- | --- | --- |
| Clarification | Wording or examples only, no behavior change. | patch |
| **Not breaking** | New endpoints; new optional request members; new response members; new values of a response-only enum (for example `HealthStatus`, `Severity`, `RunStatus`); new error, violation or finding codes; new health checks; loosening a request constraint (a limit, or a pattern such as `LanguageTag`); loosening an ingestion limit. | minor |
| **BREAKING** | Removing or renaming an endpoint, member, enum value or code; changing a type, an HTTP status or the meaning of a code; making an optional request member required; tightening a request constraint (a limit, or a pattern such as `LanguageTag`); tightening an ingestion limit; removing, renaming or retyping a finding param. | major, new path prefix `/api/v2` (from 1.0.0, see below) |

**Before 1.0.** While the contract version is 0.x, a breaking change raises the minor (0.3.0) and keeps `/api/v1`. `/api/v2` starts with the first breaking change after 1.0.0.

**Client rules.** Clients ignore unknown response members and treat an unknown error, violation or finding code as a generic failure. Because new codes are a minor change, a client or generated deserializer must not throw on an unknown enum value, and a new value in any response-only enum (`HealthStatus`, `Severity`, `RunStatus`, `RunPhase`, `ModuleRunStatus`, `ModuleState`, the param enums) is not breaking for the same reason. A new value of a request enum (`InputKind`) would be a minor change only because it is additive. Because request constraints may be loosened in a minor version, clients accept any language string in responses, whatever the current pattern and length. Response schemas are therefore open in the YAML; request bodies are strict (see Conventions).

## Conventions

- **Base URL:** `http://127.0.0.1:<port>/api/v1`. Only `/api/v1/*` belongs to this contract. Framework endpoints (Quarkus `/q/*`: dev UI, health UI, metrics, OpenAPI UI) are outside it: B2 must disable them outside the dev profile, and in the dev profile they are reachable only on the same `127.0.0.1`-published port.
- **Binding:** in the packaged app the backend binds to `127.0.0.1` only. In the Docker development environment it listens on all interfaces inside its container and is published on the host only as `127.0.0.1:8080`. Port: `SHIPCHECK_PORT`; in the packaged app Electron chooses it (`DECISIONS.md` #17), 8080 in development.
- **Environment variables** (`DECISIONS.md` #23): `SHIPCHECK_PORT` (listen port), `SHIPCHECK_SESSION_TOKEN` (the session token), `SHIPCHECK_ALLOWED_ORIGINS` (comma-separated CORS origins) and `SHIPCHECK_ALLOWED_HOSTS` (comma-separated extra host names, without a port; see Host). Electron sets them as described in `docs/desktop.md` (D1); B2 lists them in `.env.example` and the backend README. The `desktop` profile also reads `SHIPCHECK_DATA_DIR` (set by Electron to `<userData>/data`, `DECISIONS.md` #25 point 7); it holds the embedded database and, where the operating system has no key store, the protected file of the AI key (decision 40); the run work folders are not there but under `shipcheck.work-dir` (Ingestion); and it is not part of the API. How the renderer learns the base URL and the token is defined by `docs/desktop.md` (D1). How a browser tab on `:4200` gets the token in development is for F1/D1 to document and is not defined here.
- **Authentication:** every request, health included, sends `Authorization: Bearer <session token>`; only a CORS preflight is exempt. The token is generated by Electron at start and passed to the backend in `SHIPCHECK_SESSION_TOKEN` (`SECURITY.md`, "Local backend"); in development it also comes from that variable. The development token must be generated locally and kept in the untracked `.env`; `.env.example` lists `SHIPCHECK_SESSION_TOKEN` without a value, and the backend (and Compose) refuse to start when it is unset. A fixed value in a versioned file would be a published secret. It has at least 256 bits from a CSPRNG, encoded as base64url (43+ characters), and is compared in constant time. The backend refuses to start if no token is configured. Missing token: 401 `auth.token_missing`; wrong token: 401 `auth.token_invalid`. Every 401 carries `WWW-Authenticate: Bearer`. A request without the token gets 401 `auth.token_missing` (with `WWW-Authenticate: Bearer`), and clients may use exactly that answer to probe whether a backend is listening before they send the token (the desktop supervisor does so); the token rule itself does not change.
- **Host:** the `Host` header must be `127.0.0.1` or `localhost` (any port), or a host listed in `SHIPCHECK_ALLOWED_HOSTS`. Entries in `SHIPCHECK_ALLOWED_HOSTS` are host names without a port and match the host part of the `Host` header only, ignoring the port (the Docker dev proxy sends e.g. `backend:8080` and the entry is `backend`); `127.0.0.1` and `localhost` always match with any port. Extra hosts exist only for the Docker development environment (e.g. the compose service name behind the dev-server proxy); the packaged app accepts only `127.0.0.1` and `localhost`. Otherwise 403 `request.host_not_allowed`.
- **CORS:** allowed origins come from `SHIPCHECK_ALLOWED_ORIGINS`, never `*`. Development default: `http://localhost:4200`. The packaged app's origin is set by `docs/desktop.md` (D1) and passed by Electron in the environment. An `OPTIONS` preflight from an allowed origin is answered before the token check and carries no data: 204 with `Access-Control-Allow-Origin` (the request origin), `Access-Control-Allow-Methods: GET, POST, PATCH, DELETE, OPTIONS`, `Access-Control-Allow-Headers: Authorization, Content-Type` and `Access-Control-Max-Age: 600`. A preflight from a disallowed origin gets 403 with an empty body (not an Error body) and no CORS headers, so the browser blocks the request. Every other response to a request from an allowed origin carries `Access-Control-Allow-Origin: <that origin>` and `Vary: Origin`; responses to requests from other origins get no CORS headers. `Location` is not exposed to browsers (`Access-Control-Expose-Headers` is not sent), so clients read the `id` in the body. The preflight is not modeled as an operation in the YAML.
- **Check order** (first failure wins): Host, CORS preflight, token, routing (404/405), body required but empty or absent (400 `request.malformed`; `PATCH /settings`, `POST /projects` and `POST /projects/{projectId}/runs` require a body, so a body-less one without `Content-Type` gets 400, not 415), media type (415; only the operations with a request body declare it, no `GET` or `DELETE` does), body size (413), JSON parse (400 `request.malformed`), validation of the body and of the query parameters (400 `validation.failed`), existence of the resources named in the path (404 `project.not_found`, `run.not_found`), checks of the local input (422 `input.*`), conflicts with the state of the resource (409 `run.in_progress`), then the work. Validation never looks at stored state, so the same request gets the same 400 whatever the database holds. An unauthenticated caller always gets 401, never 404 or 405. 404, 405 and 413 apply to every path. A 405 carries an `Allow` header listing the methods the path supports (RFC 9110), the same methods as `params.allowed`.
- **Before the gate:** a request that the HTTP server rejects before the application sees it gets the server's own plain 400: an empty body, no `code` and none of the headers the application adds (`Cache-Control`, CORS). It happens for an invalid percent-encoding in the path or the query (`%zz`, a lone `%`) and for a malformed request line or header, and it carries no data. Such an answer is not an `Error`, so a client treats a 400 without an `Error` body as a generic failure. The server also resolves the dot segments of the path before routing: `/api/v1/projects/.` is `/api/v1/projects` (the collection, a 200 list), and a path that climbs above a route (`..`, `%2e%2e`) names no route (404 `resource.not_found`). A path that names a resource by its id and contains a dot segment anywhere (`/projects/A/../B`, `/runs/./A`, `/runs/%2e/A`) names no resource, whatever the server made of it: 404 `resource.not_found`, so a request is never answered or deleted for an id other than the one the route was chosen for.
- **Caching:** every response, success or error, carries `Cache-Control: no-store`, because the packaged app keeps a persistent browser partition (`DECISIONS.md` #25), so no response is stored in the browser cache. A 204 carries it too.
- **Request limits:** body at most 64 KiB (65536 bytes); larger gives 413 `request.too_large`. Every request body of the contract is far smaller, because a build is never uploaded (see Ingestion).
- **Format:** requests and responses are UTF-8 JSON, member names in camelCase; `UPPER_CASE` enum values only for health status, lower snake case for the other enums of 0.2. `PATCH /settings` uses `application/merge-patch+json`; `POST /projects` and `POST /projects/{projectId}/runs` use `application/json`; media type parameters such as `; charset=utf-8` are accepted. Responses are always `application/json` (a 204 has no body). Unknown members in a request are rejected, not ignored; unknown members in a response are ignored by clients (Client rules).
- **Ids and timestamps:** every resource id is a lowercase hyphenated UUID (RFC 9562, version 7), assigned by the backend, never reused, opaque to clients. Only the canonical form, lowercase and hyphenated (`0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c11`), names a resource; a path id in capitals, with braces, without hyphens, as a URN or anything else names nothing: 404 of its resource, not 400. A timestamp is an RFC 3339 instant in UTC with milliseconds and a `Z` (`2026-12-15T14:03:22.418Z`); the UI shows it in the user's time zone.
- **Idempotency:** `GET`, `PATCH` and the effect of `DELETE` are idempotent (a second `DELETE` is a 404, which a client treats as done). `POST` creates a new resource on every call and there is no idempotency key; the UI prevents a double submit.
- **Create answers:** `POST /projects` answers 201 and `POST /projects/{projectId}/runs` answers 202, both with the new resource in the body and its URL in `Location`. `POST /runs/{runId}/modules/{moduleId}/ai-report` answers 202 with the `pending` report in the body and `Location: /api/v1/runs/{runId}/modules/{moduleId}/ai-report` (the report is addressed by its run and module, it has no id of its own).
- **No display text:** responses carry codes and parameters only. The frontend maps codes to text through `docs/i18n.md`. Codes are lowercase dot-separated (`group.name`) and never change meaning once released. Free text that appears in a response is data of the user or of an analyzed file (project names, paths, excerpts), shown as plain text. **The exceptions are three members, all data and none a message of ShipCheck's own interface:** `AiReportPreview.instruction` (the English instruction constant of the module, shown as it is because it is the exact text that would be sent to the user's AI server), `AiReportPreview.systemMessage` (the fixed English system message of the AI service, for the same reason) and `AiReport.text` (the plain-text answer of the user's AI server, data of a remote like a path is data of a file). A test asserts that `instruction` equals the string given to the `AiPrompt` that the request builds. Nothing else in the API is a sentence.
- **Untrusted text:** project names, `input.path`, artifact and finding paths, `evidence.excerpt` and the string params of findings are shown as plain text, never as HTML, and a path is never used to open a file. Each one is rendered in its own bidirectional isolate (for example a `<bdi>` element), so that a bidi control such as U+202E inside it cannot reorder the text around it; the frontend must do so and F2's tests cover it. The backend replaces control characters (Unicode category Cc) and lone surrogates in text taken from analyzed files (paths, excerpts and string params alike, in the sink of `docs/module-interface.md`) by U+FFFD, and keeps the text to its limit (path 1024 characters, excerpt 500, string param 1024) in one of two ways. The findings that the core builds itself (the `core` codes, whose path or params come from an entry name that a hostile input chose) are truncated to the limit, because the core must record that it skipped an entry whatever its name. The findings of a module are never truncated: the sink rejects a value over its limit and the module fails (`InvalidFindingException`), because a module that emits a path or an excerpt that long has a defect. It does not remove bidi controls from file-derived text, because they can be legitimate in a name or a file; a project name, which the user types, is the one text that is rejected when it contains one (`validation.invalid_characters`). The path of an input is not written to the log above DEBUG level.
- **Secrets:** the AI key is write-only. The session token and the `Authorization` header are treated the same way. None of them appears in a response, error body, log line or export, and error parameters never echo submitted values. The one exception is the member name in a violation `field` pointer (`validation.unknown_field`, e.g. `/ai/extra`), truncated to 128 characters.
- No endpoint redirects.

### Lists: paging, sorting, filters

- `limit` (integer, 1 to 200, default 50) and `offset` (integer, 0 to 1000000, default 0) page `GET /projects`, `GET /projects/{projectId}/runs`, `GET /runs/{runId}/findings` and `GET /runs/{runId}/artifacts`. The body is `{ "items": [...], "total": N, "limit": L, "offset": O }`: `total` counts every item that matches the filters, `limit` and `offset` repeat what was applied. `GET /modules` is complete and returns `{ "items": [...] }`.
- `sort` takes one value of a closed set per operation; a leading `-` means descending; ties are broken by `id`, so every order is total. Projects: `name`, `-name`, `createdAt`, `-createdAt` (default). Runs: no parameter, `createdAt` descending. Artifacts: `path` (default), `-path`, `sizeBytes`, `-sizeBytes`. Findings: `-severity` (default: critical first, then `code`, `location.path` with a missing path first, `location.line` with a missing line first, `id`), `severity` (info first), `code`, `-code`, `path`, `-path`. A `null` path or line sorts before every value in these orders, as it does in the canonical key of `docs/module-interface.md`, so a finding about a whole file comes before the findings about its lines. Strings sort by code point (ordinal), not by locale.
- A filter repeats its parameter and matches any of the values: `severity=high&severity=critical`. Findings accept `severity`, `moduleId`, `code` and `pathPrefix`; artifacts accept `pathPrefix`. `pathPrefix` is a case-sensitive string prefix, not segment-aware. A `moduleId` or `code` that is well formed but unknown matches nothing and is not an error, so a client keeps working across versions; a malformed one is `validation.invalid_value`.
- Unknown query parameters are ignored. An invalid value is `400 validation.failed` with one violation per parameter and the `field` `/query/<name>` (for example `/query/limit`): not an integer is `validation.invalid_type` with `expected` `integer`; out of range is `validation.out_of_range` with `min` and `max`; a value outside a closed set or a malformed `moduleId` or `code` is `validation.invalid_value`; an empty `pathPrefix` is `validation.empty`. A parameter that takes one value and is given twice is `validation.invalid_value`.
- Offsets are positions, not cursors: findings are appended while a run is processed, so the list of a `queued` or `running` run can shift between two requests. A terminal run never changes.

## Error format

Every non-2xx response (except the 503 body of `/health` and the empty 403 of a rejected CORS preflight) is:

```json
{
  "code": "validation.failed",
  "params": {
    "violations": [
      { "field": "/ai/baseUrl", "code": "validation.invalid_url", "params": {} }
    ]
  }
}
```

| Member | Type | Meaning |
| --- | --- | --- |
| `code` | string | Stable error code from the catalogue; the HTTP status is derived from it, never the other way round. |
| `params` | object | Interpolation values (numbers, strings, booleans, arrays). Always present, `{}` when empty. An open object: clients ignore members they do not know. |
| `params.violations` | array | Required (non-empty) when `code` is `validation.failed`: every problem found, each with a JSON Pointer `field`, a violation `code` and `params`. |

### Error codes

| Code | HTTP | Params | When |
| --- | --- | --- | --- |
| `auth.token_missing` | 401 | none | No `Authorization` header. Carries `WWW-Authenticate: Bearer`. |
| `auth.token_invalid` | 401 | none | Header present, token is not the session token. Carries `WWW-Authenticate: Bearer`. |
| `request.host_not_allowed` | 403 | none | `Host` is not an allowed host. |
| `request.malformed` | 400 | none | Body is missing, empty or not valid JSON. A missing or empty body where one is required is checked before the media type. |
| `request.unsupported_media_type` | 415 | `expected` (string) | Wrong content type on a request with a body: `application/merge-patch+json` expected for `PATCH /settings`, `application/json` for the two `POST` operations. Only operations with a request body can return it; no `GET` or `DELETE` declares it. A body-less request is `request.malformed`, not this. Parameters such as `charset=utf-8` are accepted. |
| `request.too_large` | 413 | `max` (integer, bytes) | Body over 64 KiB. |
| `validation.failed` | 400 | `violations` (array) | One or more body fields or query parameters are invalid. |
| `resource.not_found` | 404 | none | No such path (after the token check). |
| `method.not_allowed` | 405 | `allowed` (array of strings) | Path exists, method does not (after the token check). Carries an `Allow` header (RFC 9110) listing the same methods as `allowed`, comma-separated and in the same order, e.g. `Allow: GET, PATCH`. |
| `server.internal` | 500 | none | Unexpected failure, including a database failure on settings reads and writes and a key store failure while a key is written or cleared; details only in the local log, never in the response. |
| `project.not_found` | 404 | none | No project has this id, or the id is not the canonical lowercase hyphenated UUID. After validation (a request with an invalid body or query gets 400 first). |
| `run.not_found` | 404 | none | No run has this id, or the id is not the canonical lowercase hyphenated UUID. After validation. |
| `run.in_progress` | 409 | none | `DELETE` of a run that is `running`, or of a project that has a `running` run. A `queued` run is deleted (cancelled) without error. Try again once the run is `completed` or `failed`. |
| `input.not_found` | 422 | none | `POST /projects/{projectId}/runs`: the path does not exist (a dangling symbolic link included). |
| `input.not_readable` | 422 | none | The path exists but the backend may not read it (permissions). |
| `input.kind_mismatch` | 422 | `actualKind` (string: `folder`, `file`, `other`) | `kind` is `folder` but the path is not a directory, or `kind` is `zip` but the path is not a regular file. `actualKind` says what the path is; a pipe, device or socket is `other`. |
| `input.archive_unreadable` | 422 | none | `kind` is `zip` and the file is empty, is not a zip, or its end-of-central-directory record or central directory cannot be read. A damaged entry later, or an entry name that cannot be decoded, is a finding, not this error. |
| `module_run.not_found` | 404 | none | `GET` of the result or the AI report of a module: the run has no usable row for the module (the module did not take part, or its row is `skipped` or `failed`, or the module has no result or AI report), or `{moduleId}` is not a module id. Never a 400. After `run.not_found` in the check order. |
| `module_run.in_progress` | 409 | none | The module's row is `running`, or the run is still `queued` or `running` and the row does not exist yet. Ask again once the run has progressed. |
| `ai_report.not_found` | 404 | none | `GET` of the AI report of a run and module for which no report was requested. |
| `ai_report.in_progress` | 409 | none | `POST` of an AI report while a report of the same run and module is `pending`. |
| `ai.not_available` | 409 | `reason` (`disabled`, `not_configured`) | `POST` of an AI report while AI is off in the settings (`disabled`) or on without a base URL, model or key (`not_configured`). Nothing is sent and nothing is stored. |

422 is used only for a request that is well formed and valid but names local input the backend cannot use; the four `input.*` checks run in the order above and the first failure wins. They only stat the path (see Ingestion). Nothing is created when one fails. The four codes are an existence and kind oracle for a caller with the session token; that is accepted and listed in the residual risks of decision 23.

### Violation codes

A field yields at most one violation: the first failing check among type, emptiness, length, format (language, URL, path, characters), range or set and the plain-`http` policy. `settings.ai_incomplete` is a cross-field check evaluated only when the request has no other violation; if there are other violations, only those are returned. A violation `field` is a JSON Pointer into the request body; for a query parameter it is `/query/<name>`.

| Code | Params | When |
| --- | --- | --- |
| `validation.required` | none | A required member is absent: `/name` of `POST /projects`; `/input`, `/input/kind` or `/input/path` of `POST /projects/{projectId}/runs`. (The 0.1 settings have no required member.) |
| `validation.empty` | none | `ai.baseUrl`, `ai.model` or `ai.apiKey` is an empty string (use `null` to clear); `name` is empty or only whitespace after trimming; `input.path` is empty; the query parameter `pathPrefix` is empty; `moduleIds` is an empty array (0.4.0). |
| `validation.too_long` | `max` (integer) | String longer than its limit: `language` 35, `ai.baseUrl` 2048, `ai.model` 200, `ai.apiKey` 4096, `name` 120 (Unicode code points), `input.path` 4096; and, as items of an array, `moduleIds` 32 (0.4.0). |
| `validation.invalid_type` | `expected` (`string`, `boolean`, `object`, `integer`, `array`) | Wrong JSON type, including `null` for `language`, `ai.enabled`, `ai`, `name`, `input`, `input.kind`, `input.path` or `moduleIds` (`expected` `array`; an item of `moduleIds` that is not a string is at `/moduleIds/<i>`, `expected` `string`). A body that is not a JSON object: `field` `""`, `expected` `object`. `ai` or `input` that is not an object: `field` `/ai` or `/input`, `expected` `object`. A query parameter that is not a whole number: `/query/<name>`, `expected` `integer`. |
| `validation.unknown_field` | none | Member not defined by the contract. The member name appears in `field` (the only submitted text ever echoed), truncated to 128 characters. `PATCH /settings` reports at most 20 of them per request (0.2.3). |
| `validation.invalid_url` | none | `ai.baseUrl` is not an absolute `http` or `https` URL, or contains userinfo (`user:pass@`), a query string or a fragment, or fails the stricter parse of 0.2.3 (non-ASCII character, backslash, `@`, `?` or `#`, an underscore in the host, a port outside 1 to 65535, a numeric host that is not a plain dotted quad), or names a host that is never a valid place for the key: link-local, unspecified, multicast, metadata (see `PATCH /settings`). |
| `validation.insecure_url` | none | `ai.baseUrl` uses `http` on a non-loopback host, so the key would travel in clear. |
| `validation.invalid_language` | none | `language` does not match the pattern in the PATCH rules. |
| `settings.ai_incomplete` | `missing` (array of `baseUrl`, `model`, `apiKey`) | `ai.enabled` would be `true` while those values are not set after the merge. Only returned when there is no other violation. Always `field: "/ai/enabled"`, even when the cause is a cleared URL, model or key. |
| `validation.invalid_value` | none | A string outside a closed set: `input.kind` not `folder` or `zip`; a `sort` or `severity` value outside its set; a malformed `moduleId` or `code` filter; a single-value query parameter given twice; an item of `moduleIds` (0.4.0) that is malformed, is `core`, names a module that is not compiled into the backend, or repeats an earlier item (reported at the second occurrence, `/moduleIds/<i>`). |
| `validation.out_of_range` | `min`, `max` (integers) | A number outside its range, both bounds inclusive: `limit` 1 to 200, `offset` 0 to 1000000. |
| `validation.invalid_path` | none | `input.path` is not an absolute local path by the grammar of Ingestion: it has a control character, starts with two characters that are each `/` or `\` (a UNC or device path), is relative or drive-relative, lacks the form of its platform (`/...` on Linux, `X:\...` or `X:/...` on Windows) or has a `..` segment. |
| `validation.invalid_characters` | none | `ai.apiKey` has a character outside printable ASCII (`0x21` to `0x7E`) (0.2.3). `name` contains a character of the Unicode general categories Cc, Zl, Zp, Cs or Co, or a bidirectional control (U+061C, U+200E, U+200F, U+202A to U+202E, U+2066 to U+2069). Other format characters (the zero width joiner and non-joiner among them) and unassigned code points are accepted. |

### Param types

Params are typed by this table, by the named schemas in the YAML and by its examples, not by `oneOf` (see "Decisions for the owner", row 18).

| YAML schema | Type | Where |
| --- | --- | --- |
| `ParamViolations` | array of violations, at least one | `params.violations` of `validation.failed` |
| `ParamExpectedMediaType` | string | `params.expected` of `request.unsupported_media_type` |
| `ParamMaxBytes` | integer (65536) | `params.max` of `request.too_large` |
| `ParamAllowedMethods` | array of strings (same methods as the 405 `Allow` header) | `params.allowed` of `method.not_allowed` |
| `ParamActualKind` | string: `folder`, `file` or `other` | `params.actualKind` of `input.kind_mismatch` |
| `ParamReason` | string: `disabled` or `not_configured` | `params.reason` of `ai.not_available` |
| `ParamExpectedType` | string: `string`, `boolean`, `object`, `integer` or `array` (0.4.0) | violation `params.expected` of `validation.invalid_type` |
| `ParamMaxLength` | integer | violation `params.max` of `validation.too_long` (the limit, in characters, or in items of an array: `moduleIds` 32) and of `validation.out_of_range` (the largest value) |
| `ParamMinValue` | integer | violation `params.min` of `validation.out_of_range` |
| `ParamMissing` | array of `baseUrl`, `model`, `apiKey` | violation `params.missing` of `settings.ai_incomplete` |

## Resources

```text
project 1 ---- n run 1 ---- n artifact          (the inventory of the input)
                   |------- n finding           (code + params, emitted by a module)
                   |------- n run module        (which modules ran and how it ended)
module (compiled in; read-only list)
```

A **project** is a game under test: an id, a name and a creation time, plus the count and the latest of its runs. A **run** owns its input, a folder or a zip given by absolute local path, and is processed asynchronously. Its **artifacts** are the files that were read; its **findings** are what the modules found. A **module** is an analyzer compiled into the backend (`docs/module-interface.md`); the built-in module `core` ingests the input and reports on the run itself. There is no separate ingestion resource: one `POST /projects/{projectId}/runs` ingests and analyzes. Projects and runs are immutable after creation except for the progress of a run, and deleting one deletes what it owns.

### Run lifecycle

| `status` | Meaning | `phase` | `startedAt` | `finishedAt` |
| --- | --- | --- | --- | --- |
| `queued` | Accepted, waiting for the worker. One run is processed at a time, in the order of `createdAt`. | `null` | `null` | `null` |
| `running` | The worker is processing it. | `ingesting` (the input is inventoried and, for a zip, extracted), then `analyzing` (the engine is detected and the modules run) | set | `null` |
| `completed` | The pipeline reached its end. The findings can be severe, including a limit that stopped the ingestion. | `null` | set | set |
| `failed` | The pipeline did not reach its end: the backend stopped, the input disappeared, the ingestion exceeded its time budget, the work folder had no room, or an internal failure. Exactly one `core.run_failed` finding says which (`cause`). | `null` | set (`null` if it never started) | set |

Transitions: `queued` to `running` to `completed` or `failed`; `queued` to `failed` only when the backend stops. A terminal run never changes. When the backend starts, every run that is still `queued` or `running` becomes `failed` with `core.run_failed` and `cause` `interrupted` (its temporary folder is deleted too); the same happens when the backend is stopped during a run. `summary` and `modules` grow while the run is processed, so a client polls `GET /runs/{runId}` (one request per second is enough) until it is terminal. There is no push channel in 0.2. A `queued` run is cancelled by `DELETE /runs/{runId}` (204, and it never starts); a `running` run cannot be stopped, and its `DELETE` is 409 `run.in_progress`; a later cancel endpoint for a running run is an additive change. The worker's claim of a `queued` run and a `DELETE` are atomic, so whichever commits first wins: a run is never deleted while it is processed. The engine (`Run.engine`) is set when detection ends, `generic` when no engine is recognized.

### Ingestion

Ingestion is the first step of a run, done by `core` while `phase` is `ingesting`. It never executes, loads, parses beyond names and sizes, or modifies anything of the input.

**Input is given by path.** The backend runs on the same machine as the user, a build is large, every request body is limited to 64 KiB, and a multipart parser would be new attack surface; so a folder and a zip are both given as an absolute path, and nothing is uploaded or copied except what a zip needs to be extracted. The path must be readable by the backend's user. In the Docker development environment it is a path inside the backend container. Choosing the path with a native dialog needs the desktop preload API and is not part of wave 3 (decision 24); until then F2 offers a text field and strips one pair of surrounding quotation marks, which a path copied from a file manager often carries.

**Path grammar** (`validation.invalid_path`; text only, the file system is not touched). The platform is an injected parameter of the check, as `docs/desktop.md` does for its platform branches, so both branches run in the Linux test container; the packaged app passes the real one. A path is rejected when any rule matches, evaluated in this order:

| Order | Rule (every platform unless stated) |
| --- | --- |
| 1 | It contains NUL or another control character (Unicode category Cc). |
| 2 | Its first two characters are each `/` or `\`: `//server/share`, `\\server\share`, `//?/C:/x`, `\\.\pipe\x`. (A Windows path `\??\C:\x`, a bare `\foo` and the drive-relative `C:foo` fail rules 3 and 4.) |
| 3 | Linux: it does not start with `/`. |
| 4 | Windows: it does not start with a letter, `:` and then `\` or `/` (`X:\...`, `X:/...`). |
| 5 | A segment is `..`. Segments are split on `/`, and on Windows on `\` too (on Linux a backslash is an ordinary name character). |

A valid path is stored with `.` segments and repeated separators removed and no trailing separator (except the root), and with nothing else resolved. Windows is exercised only through this injected platform until the packaged-app compatibility runs of D3 and X4; `SECURITY.md` says so.

**Request-time checks** (422, before anything is created): the path exists (`input.not_found`), can be read (`input.not_readable`), is a directory for `folder` or a regular file for `zip` (`input.kind_mismatch`), and for a zip has a readable central directory (`input.archive_unreadable`). They only stat the path, following the links of the user's own path (a symbolic link as the root or anywhere on the way to it is the user's choice and is followed), and never open a pipe, device or other special file before its kind is known: the kind check comes before any open, a zip of size zero is `input.archive_unreadable` without being opened, and only a regular file is then opened. The stored `input.path` is the path as given, normalized by the grammar above. The input is read in place; if it changes while the run is processed, the result describes whatever was read.

**The worker checks again.** When it picks the run up, the worker repeats the kind and readability checks and, for a zip, opens the file once and reads the central directory and the entries from that one handle, so a file swapped after the request is not read by accident. A path that has vanished, changed kind or become unreadable, or a zip whose central directory can no longer be read (the file was replaced or damaged after the request), makes the run `failed` with `core.run_failed` and `cause` `input_unavailable`; it is not an error of the `POST`, which has already answered 202. What `input.archive_unreadable` and this cause call a readable central directory is the same: the end-of-central-directory record is the last one in the file whose comment length reaches exactly the end of the file (so a file with data appended is not readable, and a record inside a comment is not the end record unless its own comment length ends exactly where the file ends: a comment whose last 22 bytes are a record with a comment length of zero is read as that record, which is also how `java.util.zip` chooses it), the directory lies inside the file, and **every** record in it is well formed (the check reads the whole directory, record after record, without holding it in memory, and none of the entries' data); a problem inside one entry's data is not the archive's: it skips that entry as `unreadable` (rule 13). The markers `0xFFFF` (a count) and `0xFFFFFFFF` (a size or an offset) of the end record say "look in the zip64 record" only where a zip64 locator is there; without one they are the values themselves (an archive can hold 65535 entries without zip64).

**Folder.** Walked in place, depth first, in ordinal order of the relative path (so the result does not depend on the file system). Only entries below the root are never followed: a symbolic link, a Windows junction or any other reparse point is skipped (`core.entry_skipped`, `symlink`), and `InputFiles.open` of `docs/module-interface.md` refuses a link again when a file is opened, so an entry that became a link after the walk is not read. Anything that is neither a directory nor a regular file is skipped (`special_file`); a directory or file that cannot be listed or stat'ed is skipped (`unreadable`). Names are used as the file system gives them: rules 1 to 4 of the entry names below cannot occur in a folder listing or do not apply to it, so a legal Linux name such as `a:b.txt`, or `Foo.png` next to `foo.png`, is never skipped from a folder. The one exception is decided by the encoding, not by the rules: a name that the file system gave as bytes that are not text (Java shows each such byte as U+FFFD, and on Windows a lone surrogate) cannot be stored, because two different names would become the same path, so that entry is skipped as `invalid_name`, and so is a name that really contains U+FFFD, which cannot be told apart. A directory that is already one of those being walked (a loop, which only a bind mount or a hard-linked directory can make) is skipped as `symlink`; a mount point is an ordinary directory. Only names and sizes are read. Files are never opened for writing.

**Zip.** Read through the central directory, entries in directory order, and extracted into a folder of the run: `<work>/runs/<runId>`, where `<work>` is the configuration property `shipcheck.work-dir`. Its default is a subfolder of the operating system's temporary directory, not of the user's roaming data folder (`SHIPCHECK_DATA_DIR` is kept in backups and synchronized, a 20 GiB extraction must not be); the Docker development environment points it at the existing backend work volume. The folder is created owner-only (mode 0700 on Linux, the owner's access only on Windows). Every file is written as a regular, non-executable file at a path built from the validated name, and the backend verifies that the resolved path stays inside that folder. Directory entries are ignored (an entry is a directory when its name ends with `/` or `\`, when its Unix mode says directory, or, when it carries no Unix mode, when its MS-DOS attributes have the directory bit; it is ignored whatever data it has and is not an artifact, and no folder is created for it): the parent folders of the files that are extracted are created. No link, device or pipe is ever created. One backend owns a work folder: a second backend that shares the same work volume is not supported (the start-up cleanup of one would delete the folders of the runs of the other). A work folder that belongs to another user, that is a link or that others can write to is refused, and the default is a folder of the user (`<temporary directory>/shipcheck-<user>`). The folder is deleted when the run ends, whatever the outcome. A folder left by a crash is deleted when the backend starts: the cleanup runs in the background after the backend is ready, removes only folders of `<work>/runs/` that no active run uses, never follows a link, and does not delay readiness. Entries that are themselves archives are extracted as ordinary files and not opened. Entry names are UTF-8 when the entry says so (general-purpose flag bit 11) or when the bytes are valid UTF-8, otherwise CP437, the default of the zip specification; bytes that decode in neither way become U+FFFD and the entry is skipped as `invalid_name`, so a name charset never makes a zip `input.archive_unreadable`. CP437 gives every byte a character, so in practice only an entry flagged as UTF-8 whose bytes are not valid UTF-8 has an undecodable name (each invalid sequence shows as one U+FFFD), and a CP437 byte below 0x20 or 0x7F is a control character (rule 3). A zip entry whose Unix mode says symbolic link is skipped as `symlink`, and one that says device, pipe or socket as `special_file`. To read these flags (encryption, Unix mode, the encoding flag) the JDK's `java.util.zip` is not enough, so B4a reads the central directory with its own reader, which needs no dependency.

**Entry names.** A zip name first has every `\` replaced by `/` and one trailing `/` removed (a trailing `/` marks a directory, which is ignored). The first rule that matches decides:

| Order | Rule | Applies to | `skipReason` | Severity |
| --- | --- | --- | --- | --- |
| 1 | The name starts with `/`, or with a drive prefix (`C:`), or is a UNC path | zip | `absolute_path` | `high` |
| 2 | Any segment is `..` (a segment `.` is dropped) | zip | `path_traversal` | `high` |
| 3 | The name is empty; a segment is empty; the name contains a control character (Cc); a segment ends with a space or a `.`; a segment contains one of `: < > " \| ? *`; the part of a segment before its first `.`, without the spaces that end it, is, case-insensitively, `CON`, `PRN`, `AUX`, `NUL`, `COM0` to `COM9` or `LPT0` to `LPT9` (the superscript digits `¹ ² ³` also count as digits; the list is a best effort for the device names of Windows, not the list of any one version of it); or the name has bytes that could not be decoded | zip | `invalid_name` | `medium` |
| 4 | The name equals an earlier entry once both are normalized to Unicode NFC and lower-cased with the root locale; the first entry in directory order is kept | zip | `duplicate_name` | `medium` |
| 5 | The relative path is longer than the path limit (1024 characters) | folder, zip | `path_too_long` | `medium` |
| 6 | The path has more directory levels than the depth limit (64) | folder, zip | `too_deep` | `medium` |
| 7 | The entry is a symbolic link, junction or reparse point (zip: Unix mode link) | folder, zip | `symlink` | `low` |
| 8 | The entry is neither a directory nor a regular file: device, pipe, socket (zip: the same Unix modes) | folder, zip | `special_file` | `low` |
| 9 | The entry is encrypted (general-purpose flag bit 0) | zip | `encrypted` | `medium` |
| 10 | The compression method is neither stored (0) nor deflated (8) | zip | `unsupported_compression` | `medium` |
| 11 | The entry is larger than the file limit (8 GiB), by its header or by the bytes written | zip | `too_large` | `medium` |
| 12 | The entry has produced more than the ratio threshold (64 MiB) and its uncompressed bytes exceed the ratio limit (200) times its compressed bytes | zip | `ratio_exceeded` | `high` |
| 13 | Listing, reading or writing the entry fails | folder, zip | `unreadable` | `medium` |

Rules 1 to 4 are about the name and cannot occur in a folder listing (a file system never returns an absolute name or `..`, and on Linux `a:b.txt`, a trailing dot or `Foo.png` beside `foo.png` are legal), so a folder is never skipped on them; the one decision about the name of a folder entry is the one in "Folder" above (a name that is not text is skipped as `invalid_name`), which is not one of these rules. Rules 11 to 13 are discovered while the entry is written: the partial file is deleted and the entry skipped, and the bytes it did write count toward the aggregate byte limit, because they were written to disk. Rule 13 covers whatever stops one entry from being read and leaves the rest readable: data that is truncated or does not inflate, a size or CRC-32 that disagrees with what was written (a header that understates the size is `unreadable`, not `too_large`), data that overlaps another entry's or a local header outside the file, and a name that the file system refuses (a component longer than the file system's limit, or a name that is both a file and a folder of another entry). The path length of rule 5 counts Unicode code points, not bytes or UTF-16 units. The depth of rule 6 is the number of directory levels above the entry (`a/b/c.txt` is 2). A directory is skipped as one `too_deep` entry when the files directly in it would be deeper than the limit, that is when its own path has more than the limit's number of components; it is named by the directory and what is in it is not listed. The rules are the same on every operating system, so the same input gives the same findings everywhere. A skipped entry is not an artifact; it has one `core.entry_skipped` finding. The finding's `location.path` is the entry name as found (control characters replaced, cut at 1024 characters), the one place where a finding path need not be a valid inventory path (it names an entry that is not in the inventory), because the core builds these findings itself, through its own sink (it cuts a long name instead of rejecting it, see "Untrusted text"), and they do not pass the module sink; the exception is closed at both ends: a name that is absolute or contains `..` is never kept, and for `absolute_path` and `path_traversal` the path is `null`, since the reason already says what the entry was.

**Limits and budgets.** All of them are properties of the backend configuration (`application.properties`, set with a system property), not part of the supported environment variables (the four of `DECISIONS.md` #23 are the only ones that are: an environment variable of the matching name is neither supported nor a contract), so tests lower them, including the ratio threshold, and stay fast. The defaults below are the contract's numbers: loosening one is a minor change, tightening one is breaking. The properties were settled by B4a (the names below); two more tune memory and not behaviour: `shipcheck.ingest.listing-chunk` (default 10000, the names of a folder held at a time) and `shipcheck.ingest.batch-size` (default 500, the artifacts stored per batch). The work folder is `shipcheck.work-dir`.

| Limit | Kind | Applies to | Default | Property | Effect |
| --- | --- | --- | --- | --- | --- |
| Entries | aggregate | folder, zip | 200000 | `shipcheck.ingest.max-files` | Stops the ingestion: `core.files_limit_exceeded` (`maxFiles`). Counted over the entries seen: files and skipped entries, directories excluded. |
| Bytes written | aggregate | zip | 21474836480 (20 GiB) | `shipcheck.ingest.max-total-bytes` | Stops the ingestion: `core.bytes_limit_exceeded` (`maxBytes`). The entry being written is deleted and is not an artifact. |
| Path length | per entry | folder, zip | 1024 characters | `shipcheck.ingest.max-path-length` | The entry is skipped: `path_too_long`. |
| Depth | per entry | folder, zip | 64 levels | `shipcheck.ingest.max-depth` | The entry is skipped: `too_deep`. |
| Entry size | per entry | zip | 8589934592 (8 GiB) | `shipcheck.ingest.max-file-bytes` | The entry is skipped: `too_large`. |
| Compression ratio | per entry | zip | 200 | `shipcheck.ingest.max-compression-ratio` | The entry is skipped: `ratio_exceeded`. |
| Ratio threshold | per entry | zip | 64 MiB | `shipcheck.ingest.ratio-threshold-bytes` | The ratio is checked only once an entry has produced more than this. |
| Ingestion time | budget | folder, zip | 30 minutes | `shipcheck.ingest.timeout` | Wall clock from the start of `ingesting` to its end. When it passes, the worker stops, deletes the extracted folder and the run is `failed` with `core.run_failed` and `cause` `timeout`. |
| Free space | guard | zip | the declared sizes plus 1 GiB | `shipcheck.ingest.min-free-bytes` | Before extraction the usable space of the work folder's file store must cover the sum of the declared uncompressed sizes of the entries to extract (at most the byte limit) plus this reserve. Otherwise nothing is extracted and the run is `failed` with `core.run_failed` and `cause` `no_space`. A write that fails because the disk is full is the same cause. |

A folder is read in place, so the byte, entry-size and ratio limits and the free-space guard do not apply to it, and a large asset file is not a problem there. Headers can lie: the free-space guard bounds honest archives and the byte, entry-size and ratio limits bound dishonest ones.

**Incomplete input.** When an aggregate limit (entries or bytes) stopped the ingestion, the modules other than `core` are `skipped`: analyzing a partial inventory would report missing files that are only unread. The run is `completed` and the finding of that limit says why. A per-entry limit skips only that entry, with its finding, and the modules still run; an entry that was skipped is not in the inventory, which `docs/module-interface.md` tells module authors. An input with no readable file and no aggregate limit hit gets `core.input_empty` (medium); the modules still run and see an empty inventory.

**Findings are capped.** A run stores at most 1000 findings per code. When a module emits more, the 1000 that come first in the canonical order of `docs/module-interface.md` (path, line, code, params) are kept, so the choice does not depend on the order the module found them in, and one `core.findings_truncated` finding records the code, the cap and how many were dropped. The cap applies to the findings of `core` too: an archive with more than 1000 skipped entries stores the first 1000 `core.entry_skipped` in that order and one `core.findings_truncated` whose `findingCode` is `core.entry_skipped`. A module's findings are stored when the module ends, so the findings of a `running` run appear module by module; those of `core` are stored when the ingestion ends.

**Settled by the first implementation** (0.2.2; each point is a clarification of what 0.2.1 left open, with no change of a wire shape, a code, a status or a limit):

- **Path text.** A path with a lone surrogate (JSON can spell it as an escape such as `\ud800`) is `validation.invalid_path`: it is not text and cannot be stored. The parser hands the escape on and the path grammar refuses it (tested); the same character sent as raw bytes is invalid UTF-8 and `request.malformed`.
- **Request-time answers.** `input.not_readable` means the path exists and the backend may not use it; a directory needs both read and search permission (`r` and `x`) to count as readable. Any other failure of the stat (a component of the path that is not a directory, a loop of links, a name the file system cannot spell, a name that is too long) means the path names nothing: `input.not_found`. A zip of size zero is `input.archive_unreadable` without being opened. A path with a Windows separator is stored with the separators as written.
- **Start-up recovery.** The `POST` waits for it, at most 5 seconds, before it creates the run, and the recovery fails only runs created at or before the instant the backend started, so a run that the backend accepted is never taken for a left-over of the last process. Only the run that is in progress is failed `interrupted` when the backend stops; the runs that were `queued` stay so until the next start, which fails them `interrupted` (the sentence of "Run lifecycle", with one wording).
- **Rows of the modules and what a failed run keeps.** The row of `core` is `completed` when the ingestion ends and `failed` when it fails. A module is `skipped`, with no finding, when it is `unavailable`, when its `inputKinds` do not include the kind of the run, when `appliesTo` is false, or when the input is incomplete. A module's row is `failed` when it fails (with one `core.module_failed`) and when it was running as the backend stopped (then the run is `failed` with `interrupted` and no `core.module_failed` is written for the module). A failed run keeps what was stored before it failed: the artifacts of the inventory so far, the findings of `core` and the findings that modules stored when they ended.
- **Findings and the budget of a module.** The budget of 300 seconds is one for the module and the run: `appliesTo` and `analyze` draw on it together. The findings that a module emitted until its verdict (the end of its budget plus the grace) are kept, even when the module failed; what it emits later is dropped. A module that ignores a stop of the backend is abandoned after what is left of the backend's stop grace.
- **Limits of the queue.** There is no limit on queued runs in 0.2 and no error code for a full queue; a cap would be an additive change with a new code (for example `run.queue_full`) in a later minor version.
- **Configuration.** The properties are named `shipcheck.run.enabled`, `shipcheck.run.module-timeout`, `shipcheck.run.module-grace`, `shipcheck.run.stop-grace`, `shipcheck.run.poll-interval` and `shipcheck.work-dir`, besides the `shipcheck.ingest.*` of the table above. They are properties of the backend, not environment variables: the configuration library also reads an environment variable of the mapped name, which is neither supported nor a contract.

## Findings

A finding has a stable `code`, its `params`, a `severity`, a `location` and an `evidence`, and no display text.

```json
{
  "id": "0198f3c9-5e12-7d04-9a77-4c1d9f2a7b61",
  "runId": "0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30",
  "moduleId": "core",
  "code": "core.entry_skipped",
  "severity": "medium",
  "params": { "skipReason": "invalid_name" },
  "location": { "path": "Docs/notes:v2.txt", "line": null },
  "evidence": { "excerpt": null }
}
```

| Member | Type | Meaning |
| --- | --- | --- |
| `moduleId` | string | The module that emitted it, `^[a-z][a-z0-9_]{0,39}$`. Every code of a module starts with its id and a dot. |
| `code` | string | Member of `FindingCode`. |
| `severity` | string | `critical`, `high`, `medium`, `low` or `info`, deterministic: the same input gives the same severity. `critical`: the build cannot ship or the result cannot be trusted. `high`: a serious defect, or the analysis is incomplete. `medium`: should be fixed before release. `low`: minor. `info`: informative. An AI severity opinion, when it arrives (B9), is a separate member, never this one. |
| `params` | object | Interpolation values, per the rules below. |
| `location.path` | string or null | Path of the file the finding is about, relative to the input root, `/` separators; `null` for a finding about the run. Never used to open a file. A module's path is a normalized relative path (the sink refuses anything else). The one exception is `core.entry_skipped`, whose path is the entry name as found because the entry is not in the inventory; it is `null` for the reasons `absolute_path` and `path_traversal`, so an absolute or `..` form is never stored (see Ingestion). |
| `location.line` | integer or null | Line, from 1, for a text file. |
| `evidence.excerpt` | string or null | A short excerpt of the file (at most 500 characters), the only file content a finding carries and the only content the AI may receive. |

### Param naming rules

The same rules are in the YAML, in the description of the document. They bind every module (`docs/module-interface.md`) and are checked by a test that compares the module registry with the YAML.

1. A name matches `^[a-z][A-Za-z0-9]*$` and does not end in `Count` (reserved for the derived values of `docs/i18n.md`).
2. A name has one type and one meaning in the whole catalogue. It is declared once, under `Finding.params` in the YAML, and a different meaning needs a different name: a limit on entries and a limit on bytes are `maxFiles` and `maxBytes`, never one `max` whose unit depends on another param.
3. A value is a string, an integer, a number, a boolean or an array of those; never an object, never `null`. A param that does not apply is absent. The params a code lists in its catalogue row are all present for that code, because a message that uses an argument without a value fails (`docs/i18n.md`, "From API params to arguments"); a case that needs other params is another code, not an optional param, so every message is renderable from what it receives. The labels of enum params are used as words of the sentence (`{skipReason}`), never as the selector of a `select`, which would see the label and not the value.
4. A closed set of values is an `enum` of lower snake case values; the frontend labels it through `values.<param>.<value>`.
5. A string is data: an identifier, a code, a path relative to the input root, an enum value. At most 1024 characters. Never a sentence, never a secret, never file content (content goes only in `evidence.excerpt`).
6. A size is in bytes and a duration in milliseconds, and the name says so (`...Bytes`, `...Ms`). A date is a string with `format: date-time`. Prefer integers over floating point.
7. The path of the file a finding is about is `location.path`, not a param. A param holds another path only when the finding needs a second one.
8. Codes are `<moduleId>.<name>` or `<moduleId>.<group>.<name>`, lower snake case parts, matching `^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){1,2}$`; no code is a dot-prefix of another.
9. A released code never changes meaning, severities or required params. Adding an optional param, a code or a severity is minor; removing, renaming or retyping is breaking.

### `FindingCode` catalogue (module `core`)

`core` is the built-in module: it ingests the input and reports on the run and on the other modules. Its codes are the whole `FindingCode` enum in 0.2.0; B7 and B10 add theirs by a minor version. Every param listed is always present for its code.

| Code | Severity | Params | `location.path` | Emitted when |
| --- | --- | --- | --- | --- |
| `core.files_limit_exceeded` | `high` | `maxFiles` (integer) | `null` | The input has more entries than the entry limit and the ingestion stopped (see Ingestion). |
| `core.bytes_limit_exceeded` | `high` | `maxBytes` (integer) | `null` | The extraction of a zip would write more bytes than the byte limit and the ingestion stopped. |
| `core.entry_skipped` | by `skipReason`: `high` for `path_traversal`, `absolute_path` and `ratio_exceeded`; `medium` for `invalid_name`, `duplicate_name`, `path_too_long`, `too_deep`, `encrypted`, `unsupported_compression`, `too_large` and `unreadable`; `low` for `symlink` and `special_file` | `skipReason` (enum) | the entry name as found, sanitized; `null` for `absolute_path` and `path_traversal` | One entry was not read (see the entry rules). |
| `core.input_empty` | `medium` | none | `null` | The input has no readable file and no aggregate limit was hit. |
| `core.run_failed` | `critical` | `cause` (`interrupted`, `input_unavailable`, `internal`, `timeout`, `no_space`) | `null` | The run is `failed`. Exactly one per failed run. |
| `core.module_failed` | `high` | `module` (string), `cause` (`internal`, `timeout`) | `null` | A module raised an unexpected error or exceeded its time budget; the findings it had emitted stay. |
| `core.findings_truncated` | `low` | `findingCode` (string), `keptPerCode` (integer), `dropped` (integer) | `null` | A module emitted more than 1000 findings of one code in a run. |

| Param | YAML schema | Type | Meaning |
| --- | --- | --- | --- |
| `maxFiles` | `FindingParamMaxFiles` | integer | The entry limit that stopped the ingestion (200000 by default). |
| `maxBytes` | `FindingParamMaxBytes` | integer, bytes | The limit on the bytes an extraction may write, that stopped the ingestion (20 GiB by default). |
| `keptPerCode` | `FindingParamKeptPerCode` | integer | How many findings of the cut code were stored (1000). |
| `skipReason` | `FindingParamSkipReason` | enum `path_traversal`, `absolute_path`, `invalid_name`, `duplicate_name`, `symlink`, `special_file`, `encrypted`, `unsupported_compression`, `path_too_long`, `too_deep`, `too_large`, `ratio_exceeded`, `unreadable` | Why the entry was not read. |
| `cause` | `FindingParamCause` | enum `interrupted`, `input_unavailable`, `internal`, `timeout`, `no_space` | Why the run or the module failed. |
| `module` | `FindingParamModule` | string, a module id | The module that failed. |
| `findingCode` | `FindingParamFindingCode` | string, a finding code (not an enum) | The code whose findings were cut. |
| `dropped` | `FindingParamDropped` | integer | How many findings were not stored. |

`core.files_limit_exceeded` and `core.bytes_limit_exceeded` are two codes, not one `core.limit_exceeded` with optional params, so that each message is renderable from the params it always has (rule 3 above, decision 36).

### `FindingCode` catalogue (module `build_integrity`)

`build_integrity` compares the input with the build manifest that it carries (`docs/manifest.md`, which owns the rules, the limits and the examples). Its thirteen codes join the `FindingCode` enum in 0.3.0; B7 implements nine of them and B8 the other four (`file_hash_mismatch`, `broken_reference`, `hash_not_checked`, `hashing_limited`). Every param listed is always present for its code. `location.path` is an inventory path, with the wrapper folder of a zip if it has one. "By the entry's flags" means: `critical` when the manifest entry says `critical: true`, otherwise `high` when the entry is required and `medium` when it is optional.

| Code | Severity | Params | `location.path` | Emitted when |
| --- | --- | --- | --- | --- |
| `build_integrity.manifest_missing` | `high` | none | `null` | The input has no `shipcheck.manifest.json` at its root or one folder down, so nothing is checked. |
| `build_integrity.manifest_ambiguous` | `high` | `candidates` (array of strings), `candidatesTotal` (integer) | `null` | Two or more candidate manifests; `candidates` holds as many as fit in 100 items and 6000 bytes, `candidatesTotal` all of them. |
| `build_integrity.manifest_invalid` | `high` | `manifestProblem` (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `invalid_path`, `duplicate_path`, `unsupported_version`, `unreadable`, `more_problems`), `manifestPointer` (string) | the manifest (`location.line` for `syntax`) | The manifest was found and is not valid, or could not be read; none of it is used. |
| `build_integrity.file_missing` | `critical`, `high` | `fileGroup` (string) | the expected file | A required file of the manifest is not in the input. `critical` when the entry says `critical: true`. |
| `build_integrity.file_size_mismatch` | `critical`, `high`, `medium` | `fileGroup` (string), `expectedBytes` (integer), `actualBytes` (integer) | the file | The file is present with another size than the manifest declares. Severity by the entry's flags. |
| `build_integrity.file_hash_mismatch` | `critical`, `high`, `medium` | `fileGroup` (string), `expectedSha256` (string), `actualSha256` (string) | the file | The file has the declared size and another SHA-256. Severity by the entry's flags. |
| `build_integrity.file_case_mismatch` | `critical`, `high`, `medium` | `fileGroup` (string), `foundPath` (string) | the expected file | The expected path is absent and exactly one file matches it when letter case and Unicode normalisation form are ignored. Severity by the entry's flags. |
| `build_integrity.file_skipped` | `critical`, `high`, `medium` | `fileGroup` (string), `skipReason` (enum) | the expected file | The ingestion did not read the file, or a folder above it, and said why in `core.entry_skipped`. Severity by the entry's flags. |
| `build_integrity.unexpected_file` | `low` | none | the file | The manifest asks for unlisted files to be reported (`unexpected.report`) and the input has one that nothing explains. |
| `build_integrity.broken_reference` | `critical`, `high`, `medium` | `referenceTarget` (string) | the referring file | A file refers to a path that the input does not have. `high` when the target is required or not listed, `medium` when it is optional, raised from `high` to `critical` when the referring entry says `critical: true`. |
| `build_integrity.hash_not_checked` | `medium` | `fileGroup` (string) | the file | A file that declares a hash could not be read to be hashed. |
| `build_integrity.hashing_limited` | `medium` | `limitedBy` (`bytes`, `time`), `maxHashedBytes` (integer), `notChecked` (integer) | `null` | Hashing stopped at its byte budget or its time bound, and `notChecked` files were not hashed. |
| `build_integrity.skip_list_truncated` | `medium` | none | `null` | The list of entries that the ingestion skipped is itself incomplete and a "not found" of this module could be one of them. |

| Param | YAML schema | Type | Meaning |
| --- | --- | --- | --- |
| `fileGroup` | `FindingParamFileGroup` | string, `^[a-z][a-z0-9_]{0,39}$` | The group of the manifest entry (`default` when it has none). |
| `expectedBytes` | `FindingParamExpectedBytes` | integer, bytes | The size the manifest declares. |
| `actualBytes` | `FindingParamActualBytes` | integer, bytes | The size the input has. |
| `expectedSha256` | `FindingParamExpectedSha256` | string, 64 lowercase hexadecimal characters | The hash the manifest declares. |
| `actualSha256` | `FindingParamActualSha256` | string, 64 lowercase hexadecimal characters | The hash of the file. |
| `foundPath` | `FindingParamFoundPath` | string, an inventory path | The only file that matches the expected path apart from case and normalisation form. A second path, so a param (rule 7); `location.path` is the expected one. |
| `referenceTarget` | `FindingParamReferenceTarget` | string, an inventory path | The path that a reference points to, with the wrapper folder of a zip. A second path (rule 7). |
| `manifestProblem` | `FindingParamManifestProblem` | enum of 16 values (above) | Why the manifest is not valid; `more_problems` says that there were more than the 20 reported. |
| `manifestPointer` | `FindingParamManifestPointer` | string, at most 128 characters | RFC 6901 pointer to the wrong member of the manifest, or to the member that should exist; `""` for the whole document. |
| `candidates` | `FindingParamCandidates` | array of strings, at most 100 items and 6000 UTF-8 bytes | The paths of the manifests found, in ordinal order. |
| `candidatesTotal` | `FindingParamCandidatesTotal` | integer, at least 2 | How many manifests were found. Not named `...Count` (reserved for derived values). |
| `maxHashedBytes` | `FindingParamMaxHashedBytes` | integer, bytes | The hashing budget in force (8 GiB by default). |
| `notChecked` | `FindingParamNotChecked` | integer | How many files were not hashed because a limit was reached. |
| `limitedBy` | `FindingParamLimitedBy` | enum `bytes`, `time` | Which limit stopped the hashing. |
| `skipReason` | `FindingParamSkipReason` | the existing enum | Reused for `build_integrity.file_skipped`: one meaning and one value set in the whole catalogue (rule 2). |

Names say what they are about (`fileGroup`, `referenceTarget`, `manifestProblem`, `manifestPointer`) because a param name has one type and one meaning in the whole catalogue (rule 2): a generic `group` or `target` would be claimed by the next module. `candidates` and its two bounds exist because the sink accepts at most 8192 bytes of params.

### `FindingCode` catalogue (module `input_sequence`)

`input_sequence` reads the recordings of a player's devices that the input carries (`*.input-sequence.json`, `docs/input-sequence.md`, which owns the format, the rules, the limits and the examples). Its ten codes join the `FindingCode` enum in 0.4.0; B10 implemented the first three and B11 the other seven; the running module declares all ten. `location.path` is the recording (with the wrapper folder of a zip); `location.line` is `null` except for `sequence_invalid` with `sequenceProblem` `syntax`; the excerpt is always `null`. A recording that has a problem is not used, so the rules of B11 never run on it.

| Code | Severity | Params | `location.path` | Emitted when |
| --- | --- | --- | --- | --- |
| `input_sequence.sequence_invalid` | `high` | `sequenceProblem` (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `time_order`, `unsupported_version`, `unreadable`, `more_problems`), `sequencePointer` (string) | the recording | The recording cannot be used: a limit, a syntax or structure problem, or a file that could not be read (`unreadable`: the ingestion skipped it, or the read failed). One finding per problem, at most 20 and a `more_problems` marker. |
| `input_sequence.sequence_empty` | `medium` | none | the recording | The recording is valid and has no row in `events` or in `applied`. |
| `input_sequence.sequences_not_analyzed` | `medium` | `maxSequences` (integer), `sequencesTotal` (integer) | `null` | The input has more recordings than a run judges (6); the first six in ordinal order of the path were judged. |
| `input_sequence.dead_zone_large` | `medium`, `high` | `deviceId` (string), `controlName` (string), `deadZonePermille` (integer), `maxDeadZonePermille` (integer) | the recording | The game ignored a steady input larger than the limit in force; `high` above the severe limit (B11). |
| `input_sequence.dead_zone_small` | `medium` | `deviceId` (string), `controlName` (string), `leakPermille` (integer), `restNoisePermille` (integer) | the recording | The game turned resting noise into movement (B11). |
| `input_sequence.axes_dead_zone_mismatch` | `medium` | `deviceId` (string), `stickName` (string), `xDeadZonePermille` (integer), `yDeadZonePermille` (integer), `maxDeadZoneGapPermille` (integer) | the recording | The two axes of a stick have dead zones that differ by more than the limit (B11). |
| `input_sequence.axis_asymmetric` | `low` | `deviceId` (string), `controlName` (string), `reachPositivePermille` (integer), `reachNegativePermille` (integer), `maxAsymmetryPermille` (integer) | the recording | The control reached farther in one direction than in the other (B11). |
| `input_sequence.axes_range_mismatch` | `low` | `deviceId` (string), `stickName` (string), `xReachPermille` (integer), `yReachPermille` (integer), `maxAxisGapPermille` (integer) | the recording | The two axes of a stick reached different distances (B11). |
| `input_sequence.response_slow` | `medium`, `high` | `deviceId` (string), `controlName` (string), `responseP95Ms` (integer), `maxResponseMs` (integer) | the recording | The 95th percentile of the game's response time is over the limit; `high` above twice the limit (B11). |
| `input_sequence.input_ignored` | `high` | `deviceId` (string), `controlName` (string), `onsets` (integer), `unansweredOnsets` (integer), `maxUnansweredPermille` (integer) | the recording | The game did not answer a share of the presses that is at or above the limit (B11). |

| Param | YAML schema | Type | Meaning |
| --- | --- | --- | --- |
| `sequenceProblem` | `FindingParamSequenceProblem` | enum of 17 values (above) | Why the recording is not valid; `more_problems` says that there were more than the 20 reported; `unreadable` that the file was skipped or could not be read. |
| `sequencePointer` | `FindingParamSequencePointer` | string, at most 128 characters | RFC 6901 pointer to the wrong member of the recording, or to the member that should exist; `""` for the whole document (and for `unreadable`). |
| `maxSequences` | `FindingParamMaxSequences` | integer, at least 1 | How many recordings a run judges (6). |
| `sequencesTotal` | `FindingParamSequencesTotal` | integer, at least 7 | How many recordings the input has. Not named `...Count`. |
| `deviceId` | `FindingParamDeviceId` | string, `^[a-z][a-z0-9_]{0,31}$` | The id of the device in the recording. Data, shown as it is. |
| `controlName` | `FindingParamControlName` | string, `^[a-z][a-z0-9_]{0,31}$` | The name of the control. Data, shown as it is. |
| `stickName` | `FindingParamStickName` | string, `^[a-z][a-z0-9_]{0,31}$` | The label of the stick that two axes declare. |
| `deadZonePermille` | `FindingParamDeadZonePermille` | integer, 0 to 1000 | The dead zone that the recording proved (a lower bound), in permille of full scale. |
| `maxDeadZonePermille` | `FindingParamMaxDeadZonePermille` | integer, 1 to 1000 | The dead zone limit in force. |
| `leakPermille` | `FindingParamLeakPermille` | integer, 0 to 1000 | The largest resting input that the game turned into movement. |
| `restNoisePermille` | `FindingParamRestNoisePermille` | integer, 1 to 1000 | The resting noise limit in force. |
| `reachPositivePermille` | `FindingParamReachPositivePermille` | integer, 0 to 1000 | How far the control went in the positive direction. |
| `reachNegativePermille` | `FindingParamReachNegativePermille` | integer, 0 to 1000 | How far the control went in the negative direction. |
| `maxAsymmetryPermille` | `FindingParamMaxAsymmetryPermille` | integer, 1 to 1000 | The asymmetry limit in force. |
| `xReachPermille` | `FindingParamXReachPermille` | integer, 0 to 1000 | How far the X axis of the stick went. |
| `yReachPermille` | `FindingParamYReachPermille` | integer, 0 to 1000 | How far the Y axis of the stick went. |
| `maxAxisGapPermille` | `FindingParamMaxAxisGapPermille` | integer, 1 to 1000 | The limit in force of the difference between the reach of the two axes. |
| `xDeadZonePermille` | `FindingParamXDeadZonePermille` | integer, 0 to 1000 | The dead zone of the X axis. |
| `yDeadZonePermille` | `FindingParamYDeadZonePermille` | integer, 0 to 1000 | The dead zone of the Y axis. |
| `maxDeadZoneGapPermille` | `FindingParamMaxDeadZoneGapPermille` | integer, 1 to 1000 | The limit in force of the difference between the two dead zones. |
| `responseP95Ms` | `FindingParamResponseP95Ms` | integer, 1 to 500, milliseconds | The 95th percentile of the game's response time. |
| `maxResponseMs` | `FindingParamMaxResponseMs` | integer, 1 to 500, milliseconds | The response limit in force. |
| `onsets` | `FindingParamOnsets` | integer, at least 5 | How many presses and steps were measured. |
| `unansweredOnsets` | `FindingParamUnansweredOnsets` | integer, at least 1 | How many of them the game did not answer within 500 ms. |
| `maxUnansweredPermille` | `FindingParamMaxUnansweredPermille` | integer, 1 to 1000 | The share of unanswered presses, in permille, from which the finding is raised. |

Names say what they are about (`deviceId`, `controlName`, `stickName`) because a param name has one type and one meaning in the whole catalogue (rule 2): a generic `device` or `name` would be claimed by the next module. The limit in force is always a param beside the value it limits, so a finding explains itself when a project moved a threshold. The unit is in the name (`...Permille`, `...Ms`), and no name ends in `Count`. No param is an array or a float.

### `FindingCode` catalogue (module `performance_budget`)

`performance_budget` reads the performance captures of a play session that the input carries (`*.perf-capture.json`, `docs/performance-budget.md`, which owns the format, the rules, the limits and the examples). Its eleven codes join the `FindingCode` enum in 0.5.0; B14 implemented the first four and B15 the other seven; the running module declares all eleven. `location.path` is the capture (with the wrapper folder of a zip); `location.line` is `null` except for `capture_invalid` with `captureProblem` `syntax`; the excerpt is always `null`. A capture that has a problem is not used, so no rule runs on it. `firstFrameIndex` is the 0-based index in `frames` of the first frame of the stretch or event that the finding is about, and `startMs` is the time of that frame from the origin of the capture.

| Code | Severity | Params | `location.path` | Emitted when |
| --- | --- | --- | --- | --- |
| `performance_budget.capture_invalid` | `high` | `captureProblem` (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `time_order`, `unsupported_version`, `unreadable`, `more_problems`), `capturePointer` (string) | the capture | The capture cannot be used: a limit, a syntax or structure problem, or a file that could not be read (`unreadable`). One finding per problem, at most 20 and a `more_problems` marker. |
| `performance_budget.capture_empty` | `medium` | none | the capture | The capture is valid and has no frame. |
| `performance_budget.captures_not_analyzed` | `medium` | `maxCaptures` (integer), `capturesTotal` (integer) | `null` | The input has more captures than a run judges (6); the first six in ordinal order of the path were judged. |
| `performance_budget.frames_without_scene` | `low` | `unscopedFrames` (integer) | the capture | Some frames start before the first marker, so no budget applied to them. |
| `performance_budget.low_fps_sustained` | `medium`, `high` | `sceneId` (string), `minFps` (integer), `sustainMs` (integer), `lowFpsRuns` (integer), `longestLowFpsMs` (integer), `lowestFps` (integer), `firstFrameIndex` (integer), `startMs` (integer) | the capture | A scene averaged under its FPS budget over a 500 ms window for longer than the sustain time; `high` when the lowest FPS is under half the budget (B15). |
| `performance_budget.frame_spikes` | `medium`, `high` | `sceneId` (string), `spikeMs` (integer), `maxSpikes` (integer), `spikeFrames` (integer), `worstFrameMs` (integer), `firstFrameIndex` (integer), `startMs` (integer) | the capture | A scene has more frames over the spike limit than allowed; `high` from a worst frame of 500 ms (B15). |
| `performance_budget.draw_calls_over` | `medium`, `high` | `sceneId` (string), `maxDrawCalls` (integer), `drawCallsP95` (integer), `peakDrawCalls` (integer), `firstFrameIndex` (integer), `startMs` (integer) | the capture | The 95th percentile of the draw calls of a scene is over its ceiling; `high` when 50 percent over (B15). |
| `performance_budget.memory_over` | `medium`, `high` | `sceneId` (string), `maxMemoryBytes` (integer), `peakMemoryBytes` (integer), `firstFrameIndex` (integer), `startMs` (integer) | the capture | The memory of a scene went over its ceiling; `high` when 25 percent over (B15). |
| `performance_budget.memory_growth` | `medium`, `high` | `sceneId` (string), `maxGrowthBytesPerMinute` (integer), `growthBytesPerMinute` (integer), `memoryStartBytes` (integer), `memoryEndBytes` (integer), `firstFrameIndex` (integer), `startMs` (integer) | the capture | The memory of a scene grew within one visit faster than its limit; `high` over four times the limit (B15). |
| `performance_budget.capture_gap` | `medium` | `sceneId` (string), `gaps` (integer), `longestGapMs` (integer), `firstFrameIndex` (integer), `startMs` (integer) | the capture | Frames are missing inside one visit of a scene (a gap of more than 250 ms) (B15). |
| `performance_budget.scene_not_captured` | `medium` | `sceneId` (string) | the capture | A scene that the capture declares has no frame, so its budget was not checked (B15). |

New `Finding.params` of 0.5.0 (each declared once, typed by the YAML schema `FindingParam<Name>`; a param name has one meaning, so the closed set of `captureProblem` is its own enum although its values are those of `sequenceProblem`):

| Param | YAML schema | Type | Meaning |
| --- | --- | --- | --- |
| `captureProblem` | `FindingParamCaptureProblem` | enum of 17 values (above) | Why the capture is not valid; `more_problems` says that it has more problems than the 20 reported. |
| `capturePointer` | `FindingParamCapturePointer` | string, at most 128 characters | RFC 6901 pointer to the wrong member of the capture; `""` for the whole document. |
| `maxCaptures` | `FindingParamMaxCaptures` | integer, at least 1 | How many captures a run judges (6). |
| `capturesTotal` | `FindingParamCapturesTotal` | integer, at least 7 | How many captures the input has. |
| `unscopedFrames` | `FindingParamUnscopedFrames` | integer, at least 1 | How many frames start before the first marker. |
| `sceneId` | `FindingParamSceneId` | string, `^[a-z][a-z0-9_]{0,31}$` | The id of the scene in the capture. Data, shown as it is. |
| `minFps` | `FindingParamMinFps` | integer, 1 to 1000 | The FPS budget in force. |
| `sustainMs` | `FindingParamSustainMs` | integer, 0 to 600000, milliseconds | How long a stretch under the budget may last. |
| `lowFpsRuns` | `FindingParamLowFpsRuns` | integer, at least 1 | How many stretches under the budget counted. |
| `longestLowFpsMs` | `FindingParamLongestLowFpsMs` | integer, at least 0, milliseconds | The duration of the longest counting stretch. |
| `lowestFps` | `FindingParamLowestFps` | integer, 0 to 1000 | The lowest FPS of the counting stretches. |
| `firstFrameIndex` | `FindingParamFirstFrameIndex` | integer, at least 0 | The 0-based index in `frames` of the first frame the finding is about. |
| `startMs` | `FindingParamStartMs` | integer, at least 0, milliseconds | The time of that frame from the origin of the capture. |
| `spikeMs` | `FindingParamSpikeMs` | integer, 1 to 60000, milliseconds | The frame time over which a frame is a spike. |
| `maxSpikes` | `FindingParamMaxSpikes` | integer, at least 0 | How many spikes a scene may have. |
| `spikeFrames` | `FindingParamSpikeFrames` | integer, at least 1 | How many frames are spikes. |
| `worstFrameMs` | `FindingParamWorstFrameMs` | integer, at least 0, milliseconds | The longest frame. |
| `maxDrawCalls` | `FindingParamMaxDrawCalls` | integer, at least 0 | The draw-call ceiling in force. |
| `drawCallsP95` | `FindingParamDrawCallsP95` | integer, at least 0 | The 95th percentile of the draw calls. |
| `peakDrawCalls` | `FindingParamPeakDrawCalls` | integer, at least 0 | The largest draw-call count. |
| `maxMemoryBytes` | `FindingParamMaxMemoryBytes` | integer, at least 0, bytes | The memory ceiling in force. |
| `peakMemoryBytes` | `FindingParamPeakMemoryBytes` | integer, at least 0, bytes | The largest memory held. |
| `maxGrowthBytesPerMinute` | `FindingParamMaxGrowthBytesPerMinute` | integer, at least 0, bytes per minute | The growth limit in force. |
| `growthBytesPerMinute` | `FindingParamGrowthBytesPerMinute` | integer, at least 0, bytes per minute | The growth rate that was measured. |
| `memoryStartBytes` | `FindingParamMemoryStartBytes` | integer, at least 0, bytes | The median memory of the first tenth of the visit. |
| `memoryEndBytes` | `FindingParamMemoryEndBytes` | integer, at least 0, bytes | The median memory of the last tenth of the visit. |
| `gaps` | `FindingParamGaps` | integer, at least 1 | How many gaps there are. |
| `longestGapMs` | `FindingParamLongestGapMs` | integer, at least 0, milliseconds | The longest gap. |

### `FindingCode` catalogue (module `audio_cues`)

`audio_cues` reads the audio cue logs of a play session that the input carries (`*.audio-cues.json`, `docs/audio-cues.md`, which owns the format, the rules, the limits and the examples). Its eight codes join the `FindingCode` enum in 0.6.0; B20 implements the first three and B21 the other five. `location.path` is the log (with the wrapper folder of a zip); `location.line` is `null` except for `log_invalid` with `logProblem` `syntax`; the excerpt is always `null`. A log that has a problem is not used, so no rule runs on it. `firstOccurrenceIndex` is the 0-based index in `audioEvents` of the first occurrence of the cue that the finding is about (the first missed occurrence for `cue_never_covered` and `cue_sometimes_missed`, the first occurrence that lost its direction for `cue_direction_lost`), and `firstOccurrenceMs` is that occurrence's time from the origin of the log.

| Code | Severity | Params | `location.path` | Emitted when |
| --- | --- | --- | --- | --- |
| `audio_cues.log_invalid` | `high` | `logProblem` (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `time_order`, `unsupported_version`, `unreadable`, `more_problems`), `logPointer` (string) | the log | The log cannot be used: a limit, a syntax or structure problem, or a file that could not be read (`unreadable`). One finding per problem, at most 20 and a `more_problems` marker. |
| `audio_cues.log_empty` | `medium` | none | the log | The log is valid and has no audio event. |
| `audio_cues.logs_not_analyzed` | `medium` | `maxLogs` (integer), `logsTotal` (integer) | `null` | The input has more logs than a run judges (6); the first six in ordinal order of the path were judged. |
| `audio_cues.cue_without_alternative` | `high` | `cueId` (string), `occurrences` (integer) | the log | A cue that the game declares `gameplay` has no visual alternative (B21). |
| `audio_cues.cue_never_covered` | `high` | `cueId` (string), `windowMs` (integer), `occurrences` (integer), `firstOccurrenceIndex` (integer), `firstOccurrenceMs` (integer) | the log | Every occurrence of an essential cue that has a declared alternative had no alternative in time (B21). |
| `audio_cues.cue_sometimes_missed` | `medium`, `high` | `cueId` (string), `windowMs` (integer), `occurrences` (integer), `missed` (integer), `maxUncoveredPermille` (integer), `firstOccurrenceIndex` (integer), `firstOccurrenceMs` (integer) | the log | Some occurrences of an essential cue had no alternative in time, over the share allowed; `high` when more than half (B21). |
| `audio_cues.cue_direction_lost` | `medium`, `high` | `cueId` (string), `windowMs` (integer), `occurrences` (integer), `directionLost` (integer), `maxUncoveredPermille` (integer), `firstOccurrenceIndex` (integer), `firstOccurrenceMs` (integer) | the log | A directional essential cue had an alternative in time that did not say where the sound came from, over the share allowed; `high` when more than half (B21). |
| `audio_cues.cue_not_exercised` | `low` | `cueId` (string) | the log | An essential cue that has an alternative never played in the session, so its alternative was not checked (B21). |

New `Finding.params` of 0.6.0 (each declared once, typed by the YAML schema `FindingParam<Name>`; a param name has one meaning, so the closed set of `logProblem` is its own enum although its values are those of `sequenceProblem` and `captureProblem`):

| Param | YAML schema | Type | Meaning |
| --- | --- | --- | --- |
| `logProblem` | `FindingParamLogProblem` | enum of 17 values (above) | Why the log is not valid; `more_problems` says that it has more problems than the 20 reported. |
| `logPointer` | `FindingParamLogPointer` | string, at most 128 characters | RFC 6901 pointer to the wrong member of the log; `""` for the whole document. |
| `maxLogs` | `FindingParamMaxLogs` | integer, at least 1 | How many logs a run judges (6). |
| `logsTotal` | `FindingParamLogsTotal` | integer, at least 7 | How many logs the input has. |
| `cueId` | `FindingParamCueId` | string, `^[a-z][a-z0-9_]{0,39}$` | The id of the cue in the log. Data, shown as it is. |
| `windowMs` | `FindingParamWindowMs` | integer, 1 to 10000, milliseconds | The window in force for the cue: how far a visual event may be from the sound. |
| `occurrences` | `FindingParamOccurrences` | integer, at least 0 | How many times the cue occurs in the log. |
| `missed` | `FindingParamMissed` | integer, at least 1 | How many occurrences had no alternative in time. |
| `directionLost` | `FindingParamDirectionLost` | integer, at least 1 | How many occurrences had an alternative in time that did not convey the direction. |
| `maxUncoveredPermille` | `FindingParamMaxUncoveredPermille` | integer, 0 to 999, permille | The share of occurrences that may be missed or lose their direction before it is a finding. |
| `firstOccurrenceIndex` | `FindingParamFirstOccurrenceIndex` | integer, at least 0 | The 0-based index in `audioEvents` of the first occurrence the finding is about. |
| `firstOccurrenceMs` | `FindingParamFirstOccurrenceMs` | integer, at least 0, milliseconds | The time of that occurrence from the origin of the log. |

### `FindingCode` catalogue (module `ui_contrast`)

`ui_contrast` reads the UI exports of a build that the input carries (`*.ui-contrast.json`, `docs/ui-contrast.md`, which owns the format, the arithmetic, the rules, the limits and the examples). Its seven codes join the `FindingCode` enum in 0.7.0; B25 implemented the first three and B26 the other four (both are implemented). `location.path` is the export (with the wrapper folder of a zip); `location.line` is `null` except for `export_invalid` with `exportProblem` `syntax`; the excerpt is always `null`. An export that has a problem is not used, so no rule runs on it. A ratio is an integer in hundredths (447 is 4.47 to 1), rounded down, never up: `ratioHundredths` is the ratio in normal vision and `requiredHundredths` is the requirement of the element at the level in force (300, 450 or 700).

| Code | Severity | Params | `location.path` | Emitted when |
| --- | --- | --- | --- | --- |
| `ui_contrast.export_invalid` | `high` | `exportProblem` (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `unsupported_version`, `unreadable`, `more_problems`), `exportPointer` (string) | the export | The export cannot be used: a limit, a syntax or structure problem, or a file that could not be read (`unreadable`). One finding per problem, at most 20 and a `more_problems` marker. |
| `ui_contrast.export_empty` | `medium` | none | the export | The export is valid and has no `text` or `component` element to judge. |
| `ui_contrast.exports_not_analyzed` | `medium` | `maxExports` (integer), `exportsTotal` (integer) | `null` | The input has more exports than a run judges (4); the first four in ordinal order of the path were judged. |
| `ui_contrast.text_contrast_low` | `medium`, `high` | `screenId` (string), `elementId` (string), `ratioHundredths` (integer), `requiredHundredths` (integer), `sizeClass` (`normal`, `large`) | the export | A `text` element is below the requirement of its size class at the level in force; `high` under 3:1. |
| `ui_contrast.component_contrast_low` | `high` | `screenId` (string), `elementId` (string), `ratioHundredths` (integer), `requiredHundredths` (integer) | the export | A `component` element is under 3:1. |
| `ui_contrast.cvd_collapse` | `medium`, `high` | `screenId` (string), `elementId` (string), `visionMode` (`protanopia`, `deuteranopia`, `tritanopia`), `ratioHundredths` (integer), `simulatedRatioHundredths` (integer), `requiredHundredths` (integer) | the export | An element that passes in normal vision falls under its requirement as simulated for the mode; `high` under 2:1. |
| `ui_contrast.findings_truncated` | `medium` | `maxFindings` (integer), `findingsTotal` (integer) | the export | The export has more element findings than the 200 kept per export. |

New `Finding.params` of 0.7.0 (each declared once, typed by the YAML schema `FindingParam<Name>`; a param name has one meaning, so the closed set of `exportProblem` is its own enum although its values are those of `logProblem` without `invalid_reference` and `time_order`):

| Param | YAML schema | Type | Meaning |
| --- | --- | --- | --- |
| `exportProblem` | `FindingParamExportProblem` | enum of 15 values (above) | Why the export is not valid; `more_problems` says that it has more problems than the 20 reported. |
| `exportPointer` | `FindingParamExportPointer` | string, at most 128 characters | RFC 6901 pointer to the wrong member of the export; `""` for the whole document. |
| `maxExports` | `FindingParamMaxExports` | integer, at least 1 | How many exports a run judges (4). |
| `exportsTotal` | `FindingParamExportsTotal` | integer, at least 5 | How many exports the input has. |
| `screenId` | `FindingParamScreenId` | string, `^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$` | The id of the screen in the export. Data, shown as it is. |
| `elementId` | `FindingParamElementId` | string, same pattern | The id of the element in its screen. Data, shown as it is. |
| `ratioHundredths` | `FindingParamRatioHundredths` | integer, 100 to 2100 | The contrast ratio of the element in normal vision, times 100, rounded down. |
| `requiredHundredths` | `FindingParamRequiredHundredths` | integer, 300 to 700 (one of 300, 450, 700) | The requirement of the element at the level in force, times 100. |
| `simulatedRatioHundredths` | `FindingParamSimulatedRatioHundredths` | integer, 100 to 2100 | The contrast ratio of the element as simulated for the vision mode, times 100, rounded down. |
| `visionMode` | `FindingParamVisionMode` | enum `protanopia`, `deuteranopia`, `tritanopia` | The colour-vision deficiency whose simulation collapses the pair. |
| `sizeClass` | `FindingParamSizeClass` | enum `normal`, `large` | The size class of a text element (`docs/ui-contrast.md` 2.8). |
| `maxFindings` | `FindingParamMaxFindings` | integer, at least 1 | How many element findings are kept per export (200). |
| `findingsTotal` | `FindingParamFindingsTotal` | integer, at least 201 | How many element findings the export would have had. |

### `FindingCode` catalogue (module `layout_stress`)

`layout_stress` reads the layout exports of a build that the input carries (`*.layout-stress.json`, `docs/layout-stress.md`, which owns the format, the arithmetic, the rules, the limits and the examples). Its twelve codes join the `FindingCode` enum in 0.8.0; B27 implemented the first three and B28 the other nine. `location.path` is the export (with the wrapper folder of a zip); `location.line` is `null` except for `export_invalid` with `layoutProblem` `syntax`; the excerpt is always `null`. An export that has a problem is not used, so no rule runs on it. A layout is one screen at one resolution: `screenId` with `viewportWidthPx` and `viewportHeightPx` names it. Every box is an integer in the pixels of that layout; a part is an integer in permille (a part times 1000, rounded down and limited so that a figure never says "none" or "all" when it is not).

| Code | Severity | Params | `location.path` | Emitted when |
| --- | --- | --- | --- | --- |
| `layout_stress.export_invalid` | `high` | `layoutProblem` (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `unsupported_version`, `unreadable`, `more_problems`), `layoutPointer` (string) | the export | The export cannot be used: a limit, a syntax or structure problem, or a file that could not be read (`unreadable`). One finding per problem, at most 20 and a `more_problems` marker. |
| `layout_stress.export_empty` | `medium` | none | the export | The export is valid and has no element to judge (every element is `decor` or a non-interactive `container`). |
| `layout_stress.exports_not_analyzed` | `medium` | `maxExports` (integer), `exportsTotal` (integer) | `null` | The input has more exports than a run judges (4); the first four in ordinal order of the path were judged. |
| `layout_stress.element_offscreen` | `medium`, `high` | `screenId` (string), `viewportWidthPx` (integer), `viewportHeightPx` (integer), `elementId` (string) | the export | The box has no pixel in the viewport. `high` for an interactive element. |
| `layout_stress.element_outside_viewport` | `medium`, `high` | `screenId` (string), `viewportWidthPx` (integer), `viewportHeightPx` (integer), `elementId` (string), `outsideViewportPermille` (integer) | the export | Part of the box is outside the viewport. `high` for an interactive element with at least 500 permille lost. |
| `layout_stress.element_outside_safe_area` | `medium` | `screenId` (string), `viewportWidthPx` (integer), `viewportHeightPx` (integer), `elementId` (string), `outsideSafeAreaPermille` (integer) | the export | The element is inside the viewport but not wholly inside the safe area the layout declares. |
| `layout_stress.element_clipped` | `medium`, `high` | `screenId` (string), `viewportWidthPx` (integer), `viewportHeightPx` (integer), `elementId` (string), `clippedPermille` (integer) | the export | An ancestor's clip hides part of the box. `high` for an interactive element with at least 500 permille lost. |
| `layout_stress.interactive_overlap` | `medium` | `screenId` (string), `viewportWidthPx` (integer), `viewportHeightPx` (integer), `elementId` (string), `otherElementId` (string), `overlapPermille` (integer) | the export | Two interactive elements share at least 10 percent of the smaller visible region; `elementId` is the earlier of the pair. |
| `layout_stress.interactive_covered` | `high` | `screenId` (string), `viewportWidthPx` (integer), `viewportHeightPx` (integer), `elementId` (string), `coveringElementId` (string) | the export | The lower of two interactive elements has its whole visible region under the upper one; `elementId` is the covered one. |
| `layout_stress.target_too_small` | `medium`, `high` | `screenId` (string), `viewportWidthPx` (integer), `viewportHeightPx` (integer), `elementId` (string), `widthPx` (integer), `heightPx` (integer), `requiredPx` (integer) | the export | The shorter side of an interactive element's box is under the minimum of the level in force (24 or 44); `high` under half of it. |
| `layout_stress.text_overflow` | `medium`, `high` | `screenId` (string), `viewportWidthPx` (integer), `viewportHeightPx` (integer), `elementId` (string) | the export | The game reported that a text did not fit its box. `high` for an interactive text. |
| `layout_stress.findings_truncated` | `medium` | `maxFindings` (integer), `findingsTotal` (integer) | the export | The export has more element findings than the 200 kept per export. |

New `Finding.params` of 0.8.0 (each declared once, typed by the YAML schema `FindingParam<Name>`; the six params that `ui_contrast` declared in 0.7.0 (`screenId`, `elementId`, `maxExports`, `exportsTotal`, `maxFindings`, `findingsTotal`) are reused with the same type and meaning, their descriptions now name both modules):

| Param | YAML schema | Type | Meaning |
| --- | --- | --- | --- |
| `layoutProblem` | `FindingParamLayoutProblem` | enum of 16 values (above) | Why the export is not valid; its values are those of `exportProblem` plus `invalid_reference`, a `parent` that names no earlier element of the layout. |
| `layoutPointer` | `FindingParamLayoutPointer` | string, at most 128 characters | RFC 6901 pointer to the wrong member of the export; `""` for the whole document. |
| `viewportWidthPx` | `FindingParamViewportWidthPx` | integer, 1 to 32768, pixels | The width of the layout's viewport. |
| `viewportHeightPx` | `FindingParamViewportHeightPx` | integer, 1 to 32768, pixels | The height of the layout's viewport. |
| `otherElementId` | `FindingParamOtherElementId` | string, `^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$` | The later element of an overlapping pair. Data, shown as it is. |
| `coveringElementId` | `FindingParamCoveringElementId` | string, same pattern | The element that lies over the covered one. Data, shown as it is. |
| `outsideViewportPermille` | `FindingParamOutsideViewportPermille` | integer, 1 to 999, permille | The part of the box outside the viewport. |
| `outsideSafeAreaPermille` | `FindingParamOutsideSafeAreaPermille` | integer, 1 to 1000, permille | The part of the box outside the safe area. |
| `clippedPermille` | `FindingParamClippedPermille` | integer, 1 to 1000, permille | The part of the box outside the clip of its ancestors. |
| `overlapPermille` | `FindingParamOverlapPermille` | integer, 100 to 1000, permille | The shared region as a part of the smaller visible region. |
| `widthPx` | `FindingParamWidthPx` | integer, 1 to 1000000, pixels | The width of the box. |
| `heightPx` | `FindingParamHeightPx` | integer, 1 to 1000000, pixels | The height of the box. |
| `requiredPx` | `FindingParamRequiredPx` | integer, 24 or 44, pixels | The minimum target size of the level in force. |

### `FindingCode` catalogue (module `session_stability`)

`session_stability` reads the resource series that a build's long session wrote (`*.session-stability.json`, `docs/session-stability.md`, which owns the format, the arithmetic, the rules, the limits and the examples). Its nine codes join the `FindingCode` enum in 0.9.0; B29 implements the first three and B30 the other six. `location.path` is the log (with the wrapper folder of a zip); `location.line` is `null` except for `log_invalid` with `sessionProblem` `syntax`; the excerpt is always `null`. A log that has a problem is not used, so no rule runs on it. A resource is named by `resourceId`, data of the log. There are two families of growth codes, `bytes` and `items`, because one param name never changes its unit; a resource of unit `bytes` is judged by the first and a resource of unit `count` by the second. Every time is an integer in milliseconds, measured from the first sample of the log.

| Code | Severity | Params | `location.path` | Emitted when |
| --- | --- | --- | --- | --- |
| `session_stability.log_invalid` | `high` | `sessionProblem` (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `time_order`, `unsupported_version`, `unreadable`, `more_problems`), `sessionPointer` (string) | the log | The log cannot be used: a limit, a syntax or structure problem, a time that does not rise, or a file that could not be read (`unreadable`). One finding per problem, at most 20 and a `more_problems` marker. |
| `session_stability.log_empty` | `medium` | none | the log | The log is valid and has no sample at all. |
| `session_stability.logs_not_analyzed` | `medium` | `maxSessionLogs` (integer), `sessionLogsTotal` (integer) | `null` | The input has more logs than a run judges (3); the first three in ordinal order of the path were judged. |
| `session_stability.resource_not_judged` | `low` | `resourceId` (string), `notJudgedReason` (`too_short`, `too_few_samples`, `too_few_bins`), `analyzedMs` (integer), `minAnalyzedMs` (integer), `windowSamples` (integer), `minSamples` (integer), `binsFilled` (integer), `minBins` (integer) | the log | The resource has too little evidence for a trend after the warm-up: the first failing reason of the window length, the samples in it and the non-empty bins. |
| `session_stability.series_gap` | `low` | `resourceId` (string), `sampleGaps` (integer), `longestSampleGapMs` (integer), `firstGapMs` (integer), `maxGapMs` (integer) | the log | The window of the resource has at least one interval of more than 60000 ms between two samples. |
| `session_stability.bytes_step_up` | `low` | `resourceId` (string), `resourceKind` (`memory`, `gpu_memory`, `handles`, `threads`, `objects`, `other`), `stepBytes` (integer), `minStepBytes` (integer), `stepMs` (integer) | the log | A resource in bytes went up once, by at least ten minutes of its allowed growth, and stayed there. |
| `session_stability.items_step_up` | `low` | `resourceId` (string), `resourceKind` (`memory`, `gpu_memory`, `handles`, `threads`, `objects`, `other`), `stepItems` (integer), `minStepItems` (integer), `stepMs` (integer) | the log | The same for a resource in units. |
| `session_stability.bytes_leak_suspected` | `medium`, `high` | `resourceId` (string), `resourceKind` (`memory`, `gpu_memory`, `handles`, `threads`, `objects`, `other`), `trendBytesPerMinute` (integer), `maxTrendBytesPerMinute` (integer), `startBytes` (integer), `endBytes` (integer), `analyzedMs` (integer) | the log | A resource in bytes grows faster than its limit and neither stopped growing nor came back; `high` above four times the limit. |
| `session_stability.items_leak_suspected` | `medium`, `high` | `resourceId` (string), `resourceKind` (`memory`, `gpu_memory`, `handles`, `threads`, `objects`, `other`), `trendItemsPerMinute` (integer), `maxTrendItemsPerMinute` (integer), `startItems` (integer), `endItems` (integer), `analyzedMs` (integer) | the log | The same for a resource in units. |

New `Finding.params` of 0.9.0 (each declared once, typed by the YAML schema `FindingParam<Name>`; none of these names existed before, and `analyzedMs`, `stepMs` and the other times keep one meaning in every code that uses them):

| Param | YAML schema | Type | Meaning |
| --- | --- | --- | --- |
| `sessionProblem` | `FindingParamSessionProblem` | enum of 16 values (above) | Why the log is not valid; its values are those of `logProblem` without `invalid_reference`. |
| `sessionPointer` | `FindingParamSessionPointer` | string, at most 128 characters | RFC 6901 pointer to the wrong member of the log; `""` for the whole document. |
| `maxSessionLogs` | `FindingParamMaxSessionLogs` | integer, 1 or more | The number of logs a run judges. |
| `sessionLogsTotal` | `FindingParamSessionLogsTotal` | integer, 4 or more | The logs found. |
| `resourceId` | `FindingParamResourceId` | string, `^[a-z][a-z0-9_]{0,39}$` | The id of the resource, as the log declares it. Data, shown as it is. |
| `resourceKind` | `FindingParamResourceKind` | enum: `memory`, `gpu_memory`, `handles`, `threads`, `objects`, `other` | What the resource counts. |
| `notJudgedReason` | `FindingParamNotJudgedReason` | enum: `too_short`, `too_few_samples`, `too_few_bins` | The first of the three evidence rules the resource fails. |
| `analyzedMs` | `FindingParamAnalyzedMs` | integer, 0 to 2^40 - 1, milliseconds | The length of the window of the resource (after the warm-up). |
| `minAnalyzedMs` | `FindingParamMinAnalyzedMs` | integer, 900000, milliseconds | The minimum window length. |
| `windowSamples` | `FindingParamWindowSamples` | integer, 0 to 50000 | The samples in the window. |
| `minSamples` | `FindingParamMinSamples` | integer, 64 | The minimum samples in the window. |
| `binsFilled` | `FindingParamBinsFilled` | integer, 0 to 32 | The non-empty bins of the window. |
| `minBins` | `FindingParamMinBins` | integer, 24 | The minimum non-empty bins. |
| `sampleGaps` | `FindingParamSampleGaps` | integer, 1 or more | The intervals of more than 60000 ms between window samples. |
| `longestSampleGapMs` | `FindingParamLongestSampleGapMs` | integer, 60001 or more, milliseconds | The longest of them. |
| `firstGapMs` | `FindingParamFirstGapMs` | integer, 0 to 2^40 - 1, milliseconds | The time of the sample after the first gap, from the first sample of the log. |
| `maxGapMs` | `FindingParamMaxGapMs` | integer, 60000, milliseconds | The longest interval that is not a gap. |
| `stepBytes` | `FindingParamStepBytes` | integer, 1 to 2^53 - 1, bytes | The size of the step. |
| `minStepBytes` | `FindingParamMinStepBytes` | integer, 10 to 10 * 2^40, bytes | The smallest step that counts, ten minutes of the allowed growth. |
| `stepItems` | `FindingParamStepItems` | integer, 1 to 2^53 - 1, units | The size of the step. |
| `minStepItems` | `FindingParamMinStepItems` | integer, 10 to 10 * 2^40, units | The smallest step that counts. |
| `stepMs` | `FindingParamStepMs` | integer, 0 to 2^40 - 1, milliseconds | The time of the first bin that holds the new level, from the first sample of the log. |
| `trendBytesPerMinute` | `FindingParamTrendBytesPerMinute` | integer, 1 to 2^53 - 1, bytes per minute | The growth rate of the series. |
| `maxTrendBytesPerMinute` | `FindingParamMaxTrendBytesPerMinute` | integer, 1 to 2^40, bytes per minute | The limit in force. |
| `trendItemsPerMinute` | `FindingParamTrendItemsPerMinute` | integer, 1 to 2^53 - 1, units per minute | The growth rate of the series. |
| `maxTrendItemsPerMinute` | `FindingParamMaxTrendItemsPerMinute` | integer, 1 to 2^40, units per minute | The limit in force. |
| `startBytes` | `FindingParamStartBytes` | integer, 0 to 2^53 - 1, bytes | The level at the start of the window. |
| `endBytes` | `FindingParamEndBytes` | integer, 0 to 2^53 - 1, bytes | The level at the end of the window. |
| `startItems` | `FindingParamStartItems` | integer, 0 to 2^53 - 1, units | The level at the start of the window. |
| `endItems` | `FindingParamEndItems` | integer, 0 to 2^53 - 1, units | The level at the end of the window. |

## Endpoints

Examples below are a subset; the YAML has every response example (for instance `databaseDown`, `tokenMissing`, `tokenInvalid`, `hostNotAllowed`, `notFound`, `tooLarge`, `unsupportedMediaType`, `internal`, and the `validation.failed` variants).

| Operation | `operationId` | Success | Errors besides 401, 403, 405, 413, 500 |
| --- | --- | --- | --- |
| `GET /health` | `getHealth` | 200, 503 | 404 |
| `GET /version` | `getVersion` | 200 | 404 |
| `GET /settings` | `getSettings` | 200 | 404 |
| `PATCH /settings` | `updateSettings` | 200 | 400, 404, 415 |
| `GET /projects` | `listProjects` | 200 | 400, 404 |
| `POST /projects` | `createProject` | 201 | 400, 404, 415 |
| `GET /projects/{projectId}` | `getProject` | 200 | 404 `project.not_found` |
| `DELETE /projects/{projectId}` | `deleteProject` | 204 | 404 `project.not_found`, 409 |
| `GET /projects/{projectId}/runs` | `listRuns` | 200 | 400, 404 `project.not_found` |
| `POST /projects/{projectId}/runs` | `startRun` | 202 | 400, 404 `project.not_found`, 415, 422 |
| `GET /runs/{runId}` | `getRun` | 200 | 404 `run.not_found` |
| `DELETE /runs/{runId}` | `deleteRun` | 204 | 404 `run.not_found`, 409 |
| `GET /runs/{runId}/findings` | `listFindings` | 200 | 400, 404 `run.not_found` |
| `GET /runs/{runId}/artifacts` | `listArtifacts` | 200 | 400, 404 `run.not_found` |
| `GET /modules` | `listModules` | 200 | 404 |
| `GET /runs/{runId}/modules/{moduleId}/result` | `getModuleResult` | 200 | 404 `run.not_found`, 404 `module_run.not_found`, 409 `module_run.in_progress` |
| `GET /runs/{runId}/modules/{moduleId}/ai-report/preview` | `getAiReportPreview` | 200 | 404, 409 `module_run.in_progress` |
| `POST /runs/{runId}/modules/{moduleId}/ai-report` | `requestAiReport` | 202 | 400 `request.malformed`, 404, 409 |
| `GET /runs/{runId}/modules/{moduleId}/ai-report` | `getAiReport` | 200 | 404 |

The path parameter names `projectId`, `runId` and `moduleId` are part of the contract: the route templates of the backend must use exactly these names, because the contract test compares them with the YAML. A 405 on `/projects`, `/projects/{projectId}/runs` and `/runs/{runId}/modules/{moduleId}/ai-report` carries `Allow: GET, POST`; on `/projects/{projectId}` and `/runs/{runId}` it carries `Allow: GET, DELETE`; on the other paths `Allow: GET`.

### `GET /health`

Readiness check used by Electron to wait for the backend. Needs the token like every endpoint. Without it the answer is 401 `auth.token_missing` (with `WWW-Authenticate: Bearer`), which clients may use to probe whether a backend is listening before they send the token.

- 200: `{ "status": "UP", "checks": { "database": "UP" } }`
- 503: same shape with `status: "DOWN"` and the failing check `DOWN` (not an Error body), e.g. `{ "status": "DOWN", "checks": { "database": "DOWN" } }`.
- `checks.database` is always present. Later tasks may add checks (a minor change); clients ignore checks they do not know.
- Errors: 401, 403, 404, 405, 413, 500.

### `GET /version`

- 200: `{ "version": "0.1.0.0", "apiVersion": "0.9.0" }`. `version` is `MAJOR.MINOR.PATCH.BUILD` from the root `VERSION` file.
- Errors: 401, 403, 404, 405, 413, 500.

### `GET /settings`

- 200:

```json
{
  "language": "en",
  "ai": { "enabled": false, "baseUrl": null, "model": null, "apiKeyConfigured": false }
}
```

- Defaults on a fresh install: `language: "en"`, AI off (`DECISIONS.md` #9), nothing configured.
- The key is never returned; `apiKeyConfigured` says only whether one is stored. It comes from a flag stored with the settings in the database, so this operation never touches the key store, and a key store that is locked or missing cannot break the settings screen; a key store failure shows only when the key is used or written.
- A database failure while reading is `server.internal` (500); no other code.
- Errors: 401, 403, 404, 405, 413, 500.

### `PATCH /settings`

Content type `application/merge-patch+json` only (parameters such as `; charset=utf-8` are accepted), RFC 7396 rules: absent member = unchanged, `null` = clear where allowed. Body:

```json
{ "language": "pt-BR", "ai": { "enabled": true, "baseUrl": "https://api.example.com/v1", "model": "glm-4.6", "apiKey": "<api-key>" } }
```

| Member | Type | Rules |
| --- | --- | --- |
| `language` | string | Matches `^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$`: a lowercase language subtag of 2 or 3 letters followed by any number of hyphen-separated subtags of 2 to 8 ASCII letters or digits, the usual shapes being `language[-script][-region]` (`en`, `pt-BR`, `zh-Hant-TW`). Extension and private-use subtags are one-character singletons and are not accepted in 0.1. Not checked against the IANA registry. Max 35. `en` and `pt-BR` at least; which languages the UI offers is decided by `docs/i18n.md`. `null` is `validation.invalid_type`. |
| `ai` | object | Not nullable: `null` or any non-object is `validation.invalid_type` with `field` `/ai`, `expected` `object`. Unknown members are `validation.unknown_field`. |
| `ai.enabled` | boolean | `true` only if base URL, model and key are all set after the merge, else `settings.ai_incomplete`. `null` is `validation.invalid_type`. |
| `ai.baseUrl` | string or null | Non-empty (an empty string is `validation.empty`; use `null` to clear). Absolute URL, max 2048, with no userinfo (`user:pass@`), query string or fragment, else `validation.invalid_url`; the same code covers (0.2.3) a host that is link-local (`169.254.0.0/16`, `fe80::/10`), unspecified, multicast or a metadata host (see the changelog for the exact list), and the stricter parse (ASCII only, no backslash, `@`, `?` or `#`, no underscore in the host, a port from 1 to 65535, a numeric host only as a plain dotted quad). A private-network address (`10/8`, `172.16/12`, `192.168/16`, `fc00::/7`) is accepted on purpose: a model server on the local network is a normal setup, and `https` or loopback `http` still applies. The stored value is the string as sent. The rule exists so credentials and keys are not accidentally placed in the URL; it does not make the other free-text settings safe for secrets. `https`; `http` only for loopback hosts (`127.0.0.1`, `localhost`, `[::1]`, for local LLM servers), else `validation.insecure_url`. `null` clears. A value different from the stored one (compared as strings, `null` included) also clears the stored key, unless the request sets `ai.apiKey` (see below). |
| `ai.model` | string or null | Non-empty (an empty string is `validation.empty`; use `null` to clear). Max 200. `null` clears. |
| `ai.apiKey` | string or null | Non-empty (an empty string is `validation.empty`; use `null` to clear). Write-only, max 4096. Printable ASCII only (`0x21` to `0x7E`: no space, no control character, no non-ASCII), else `validation.invalid_characters` (0.2.3). `null` clears. Stored locally, never logged or returned. |

- The body must be a JSON object. A missing or empty body is 400 `request.malformed`, checked before the media type, so a body-less `PATCH` without `Content-Type` gets 400, not 415. Any other JSON value (array, string, number, boolean, `null`) is 400 `validation.failed` with one violation: `field` `""` (the root JSON Pointer), `validation.invalid_type`, `params` `{ "expected": "object" }`.
- An empty JSON object `{}` or `"ai": {}` is a no-op: 200 with the current settings. (A missing or empty body is not `{}`.)
- **A new address clears the key.** When `ai.baseUrl` changes (a different string, or `null`), the stored key is cleared and `apiKeyConfigured` becomes `false`, unless the same request sets a non-null `ai.apiKey`. So a key entered for one provider is never sent to another address by a later edit of the URL, and the user, not the backend, decides which key goes with which address. Sending the stored value again changes nothing. The cleared key counts for the next rule: an enabled AI whose address changed without a key in the request is `settings.ai_incomplete` with `missing` `["apiKey"]`, so the user sends `ai.apiKey` with the URL, or `ai.enabled: false`.
- `settings.ai_incomplete` is a cross-field check evaluated only when the request has no other violation, on the settings as they would be after the merge and after the clearing above; if there are other violations, only those are returned. Clearing a value that an enabled AI needs, without also sending `ai.enabled: false`, gives `settings.ai_incomplete`. To turn AI off and clear the key: `{ "ai": { "enabled": false, "apiKey": null } }`.
- 200: the full settings after the update (same body as `GET`, `application/json`).
- 400: `request.malformed` or `validation.failed` (all violations at once, at most one per field, except that `settings.ai_incomplete` is withheld while other violations exist; nothing saved).
- A database failure, or a key store failure while a key is written or cleared, is `server.internal` (500); nothing is saved from the user's point of view (B6 writes the key first and the flag last, and clears the flag first, so a failure never leaves a flag set with no key); no other code.
- Errors: 401, 403, 404, 405, 413, 415, 500.

### `GET /projects`

Query: `limit`, `offset`, `sort` (`name`, `-name`, `createdAt`, `-createdAt`; default `-createdAt`). 200:

```json
{
  "items": [
    {
      "id": "0198f3a0-11c4-7e22-a0b3-91d4c7e5f2a6",
      "name": "Moonlit Courier",
      "createdAt": "2026-12-14T09:12:40.105Z",
      "runCount": 0,
      "lastRun": null
    }
  ],
  "total": 1, "limit": 50, "offset": 0
}
```

`lastRun` is a complete run (the shape of `GET /runs/{runId}`) or `null`, so a project list needs no second request. Errors: 400, 401, 403, 404, 405, 413, 500.

### `POST /projects`

Body `application/json`, required: `{ "name": "Starfall" }`. Surrounding whitespace of `name` is removed (Unicode `White_Space`), then it must have 1 to 120 code points and no character of the categories Cc, Zl, Zp, Cs or Co and no bidirectional control (U+061C, U+200E, U+200F, U+202A to U+202E, U+2066 to U+2069). Other format characters, such as the zero width joiner and non-joiner that some scripts need, and unassigned code points are accepted; the UI renders the name in a bidi isolate (Conventions). Names are not unique and there is no rename in 0.2. 201 with the project (`runCount` 0, `lastRun` `null`) and `Location`. 400: `request.malformed` or `validation.failed` (`validation.required`, `validation.empty`, `validation.too_long`, `validation.invalid_characters`, `validation.invalid_type`, `validation.unknown_field`). Errors: 400, 401, 403, 404, 405, 413, 415, 500.

### `GET /projects/{projectId}` and `DELETE /projects/{projectId}`

`GET`: 200 with the project; 404 `project.not_found`. `DELETE`: 204 with no body and everything the project owns deleted (runs, artifacts, findings; its `queued` runs are cancelled with it); 404 `project.not_found`; 409 `run.in_progress` while any of its runs is `running`. Errors: 401, 403, 404, 405, 409 (`DELETE`), 413, 500.

### `GET /projects/{projectId}/runs`

Query: `limit`, `offset`. Runs of the project, newest first by `createdAt`. 200 with `{ items, total, limit, offset }`. Errors: 400, 401, 403, 404 `project.not_found`, 405, 413, 500.

### `POST /projects/{projectId}/runs`

Body `application/json`, required:

```json
{ "input": { "kind": "zip", "path": "/home/dev/builds/starfall-0.3.1.zip" } }
```

| Member | Type | Rules |
| --- | --- | --- |
| `input` | object | Required, not nullable, no unknown members. |
| `input.kind` | string | Required. `folder` (a directory, read in place) or `zip` (a zip file, extracted to a temporary folder). Another string is `validation.invalid_value`. |
| `input.path` | string | Required. An absolute path on the machine of the backend, 1 to 4096 characters, that follows the path grammar of Ingestion (no control character, not a UNC or device path, not drive-relative, no `..` segment), else `validation.invalid_path`. |
| `moduleIds` | array of strings | Optional (0.4.0). The modules the run is for, 1 to 32 distinct ids. Absent: every module that applies runs, as before. Present: a module that is not in the list gets a row with status `skipped` and is not run; `core` always runs and is never named; a module that is named and does not apply (no recording, an `unavailable` module) is `skipped` as usual, with no finding and no result. `null` or a non-array is `validation.invalid_type` at `/moduleIds` (`expected` `array`); `[]` is `validation.empty`; more than 32 items is `validation.too_long` (`max` 32); an item that is not a string is `validation.invalid_type` at `/moduleIds/<i>` (`expected` `string`); an item that does not match `^[a-z][a-z0-9_]{0,39}$`, is `core`, names a module that is not compiled into the backend, or repeats an earlier item (reported at the second occurrence) is `validation.invalid_value` at `/moduleIds/<i>`. The run keeps the list, so a run that was queued before a restart is processed with it; the run does not echo it (`GET /runs/{runId}` shows the modules that ran and the ones that were skipped). |

- 202 with the run in status `queued` (`startedAt` `null`, `modules` empty, zero counts) and `Location: /api/v1/runs/<id>` (settled by the first implementation). The client polls `GET /runs/{runId}`. Before it creates the run the backend waits for the recovery of its start-up (at most 5 seconds), so a run is never taken for one that the last process left (settled by the first implementation; "Settled by the first implementation" below).
- Order of the checks after the body is valid: the project exists (404 `project.not_found`), then the 422 checks of Ingestion (stat only). Nothing is created when one fails. Whatever is found later, including a path that vanished in between, is the worker's business and ends in a finding or a `failed` run, not in an error of this request.
- 400: `request.malformed` or `validation.failed` (`validation.required`, `validation.invalid_type`, `validation.invalid_value`, `validation.invalid_path`, `validation.too_long`, `validation.empty`, `validation.unknown_field`).
- 422: `input.not_found`, `input.not_readable`, `input.kind_mismatch`, `input.archive_unreadable`.
- Errors: 400, 401, 403, 404, 405, 413, 415, 422, 500.

### `GET /runs/{runId}` and `DELETE /runs/{runId}`

`GET`: 200 with the run; 404 `run.not_found`.

```json
{
  "id": "0198f3c9-4d02-7a10-8e55-2c9b7d6a1f30",
  "projectId": "0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c11",
  "status": "completed",
  "phase": null,
  "input": { "kind": "zip", "path": "/home/dev/builds/starfall-0.3.1.zip" },
  "engine": "generic",
  "createdAt": "2026-12-15T14:05:41.220Z",
  "startedAt": "2026-12-15T14:05:41.301Z",
  "finishedAt": "2026-12-15T14:05:58.907Z",
  "summary": { "artifacts": 1280, "findings": 3, "bySeverity": { "critical": 0, "high": 1, "medium": 2, "low": 0, "info": 0 } },
  "modules": [ { "moduleId": "core", "version": "0.1.0", "status": "completed", "findings": 3, "hasResult": false } ]
}
```

| Member | Meaning |
| --- | --- |
| `status`, `phase` | See "Run lifecycle". |
| `input` | `kind` and the normalized absolute `path`, as accepted. |
| `engine` | Id of the engine adapter chosen (`generic` when none is recognized), `null` until detection ends. An open set; clients show an unknown id as it is. |
| `summary` | `artifacts` (files in the inventory), `findings` (stored, markers included) and `bySeverity` (adds up to `findings`). Final once the run is terminal. |
| `modules` | One entry per module that took part, in the order they started, `core` first: `moduleId`, `version` (the version that ran, so an old run stays interpretable), `status` (`running`, `completed`, `skipped`, `failed`), `findings` and `hasResult` (0.3.0: the module's row has a stored result document, `GET /runs/{runId}/modules/{moduleId}/result`; always false for `core` and for a `skipped` or `failed` row). |

`DELETE`: 204 with no body, deleting the run with its artifacts and findings; a `queued` run is cancelled this way and never starts; 404 `run.not_found`; 409 `run.in_progress` only while it is `running`. Errors: 401, 403, 404, 405, 409 (`DELETE`), 413, 500.

### `GET /runs/{runId}/findings`

Query: `limit`, `offset`, `sort` (`-severity` default, `severity`, `code`, `-code`, `path`, `-path`), and the filters `severity`, `moduleId`, `code` (each repeatable) and `pathPrefix`. 200 with `{ items, total, limit, offset }`; each item is a finding as above. 400: `validation.failed` with `/query/<name>` fields. 404 `run.not_found`. Errors: 400, 401, 403, 404, 405, 413, 500.

### `GET /runs/{runId}/artifacts`

Query: `limit`, `offset`, `sort` (`path` default, `-path`, `sizeBytes`, `-sizeBytes`) and `pathPrefix`. 200:

```json
{
  "items": [ { "id": "0198f3c9-5a02-7001-8c10-7e3f5a0b2c02", "path": "Starfall.exe", "sizeBytes": 18874368 } ],
  "total": 1280, "limit": 1, "offset": 1
}
```

The inventory holds the regular files that were read: `path` relative to the input root with `/` separators, `sizeBytes` (for a zip, the bytes extracted). No hash and no classification in 0.2; a module that needs them adds them by a minor version. The inventory outlives the temporary folder of a zip. Errors: 400, 401, 403, 404 `run.not_found`, 405, 413, 500.

### `GET /modules`

200 with `{ "items": [...] }`, the complete list ordered by `id`, each `{ id, version, state, findingCodes, aiReport }`. `state` is `ready` or `unavailable` (the module failed its start-up self check, every run skips it and the local log says why). `findingCodes` are the codes the module declares. `aiReport` (0.3.0) says that the module can produce an AI report; it is `false` for `core` and `true` for `build_integrity` (implemented by B9) and for `input_sequence` (the AI summary, implemented by B11); it is `true` for `performance_budget` in the contract (0.5.0) and in the running list too (B15 implemented its AI summary); it is `true` for `audio_cues` in the contract (0.6.0) and in the running list too (B21 implemented its AI summary); it is `true` for `ui_contrast` in the contract (0.7.0) and in the running list too (B26 implemented its AI summary); it is `true` for `layout_stress` in the contract (0.8.0) and in the running list too (B28 implemented its AI summary); it is `true` for `session_stability` in the contract (0.9.0), and `false` in the running list until B30 implements its AI summary. `core` is always present.

```json
{ "items": [ { "id": "audio_cues", "version": "0.1.0", "state": "ready", "aiReport": true, "findingCodes": ["audio_cues.cue_direction_lost", "audio_cues.cue_never_covered", "audio_cues.cue_not_exercised", "audio_cues.cue_sometimes_missed", "audio_cues.cue_without_alternative", "audio_cues.log_empty", "audio_cues.log_invalid", "audio_cues.logs_not_analyzed"] },
            { "id": "build_integrity", "version": "0.1.0", "state": "ready", "aiReport": true, "findingCodes": ["build_integrity.broken_reference", "build_integrity.file_case_mismatch", "build_integrity.file_hash_mismatch", "build_integrity.file_missing", "build_integrity.file_size_mismatch", "build_integrity.file_skipped", "build_integrity.hash_not_checked", "build_integrity.hashing_limited", "build_integrity.manifest_ambiguous", "build_integrity.manifest_invalid", "build_integrity.manifest_missing", "build_integrity.skip_list_truncated", "build_integrity.unexpected_file"] },
            { "id": "core", "version": "0.1.0", "state": "ready", "aiReport": false, "findingCodes": ["core.bytes_limit_exceeded", "core.entry_skipped", "core.files_limit_exceeded", "core.findings_truncated", "core.input_empty", "core.module_failed", "core.run_failed"] },
            { "id": "input_sequence", "version": "0.1.0", "state": "ready", "aiReport": true, "findingCodes": ["input_sequence.axes_dead_zone_mismatch", "input_sequence.axes_range_mismatch", "input_sequence.axis_asymmetric", "input_sequence.dead_zone_large", "input_sequence.dead_zone_small", "input_sequence.input_ignored", "input_sequence.response_slow", "input_sequence.sequence_empty", "input_sequence.sequence_invalid", "input_sequence.sequences_not_analyzed"] },
            { "id": "layout_stress", "version": "0.1.0", "state": "ready", "aiReport": true, "findingCodes": ["layout_stress.element_clipped", "layout_stress.element_offscreen", "layout_stress.element_outside_safe_area", "layout_stress.element_outside_viewport", "layout_stress.export_empty", "layout_stress.export_invalid", "layout_stress.exports_not_analyzed", "layout_stress.findings_truncated", "layout_stress.interactive_covered", "layout_stress.interactive_overlap", "layout_stress.target_too_small", "layout_stress.text_overflow"] },
            { "id": "performance_budget", "version": "0.1.0", "state": "ready", "aiReport": true, "findingCodes": ["performance_budget.capture_empty", "performance_budget.capture_gap", "performance_budget.capture_invalid", "performance_budget.captures_not_analyzed", "performance_budget.draw_calls_over", "performance_budget.frame_spikes", "performance_budget.frames_without_scene", "performance_budget.low_fps_sustained", "performance_budget.memory_growth", "performance_budget.memory_over", "performance_budget.scene_not_captured"] },
            { "id": "session_stability", "version": "0.1.0", "state": "ready", "aiReport": true, "findingCodes": ["session_stability.bytes_leak_suspected", "session_stability.bytes_step_up", "session_stability.items_leak_suspected", "session_stability.items_step_up", "session_stability.log_empty", "session_stability.log_invalid", "session_stability.logs_not_analyzed", "session_stability.resource_not_judged", "session_stability.series_gap"] },
            { "id": "ui_contrast", "version": "0.1.0", "state": "ready", "aiReport": true, "findingCodes": ["ui_contrast.component_contrast_low", "ui_contrast.cvd_collapse", "ui_contrast.export_empty", "ui_contrast.export_invalid", "ui_contrast.exports_not_analyzed", "ui_contrast.findings_truncated", "ui_contrast.text_contrast_low"] } ] }
```

(`ui_contrast` is listed whole since B26: all seven codes and `aiReport` `true`. `layout_stress` is listed whole since B28: all twelve codes and `aiReport` `true`.)

The example above is the contract whole, and it is the same list as in `docs/api.openapi.yaml` (the contract tests compare them): `build_integrity` declares all thirteen codes, `input_sequence` all ten of its catalogue and `aiReport` is `true` for both. The running backend lists exactly this since B11: the contract tests no longer keep a pending set (B10 had listed `input_sequence` with its three structure codes and `aiReport` `false` until the seven codes of B11 and its AI summary were implemented). The modules of a run are chosen when the run starts (`moduleIds` of `POST /projects/{projectId}/runs`, 0.4.0); there is no setting that enables or disables a module. Since 0.5.0 B14 and B15 implemented `performance_budget` (all eleven codes, the AI summary): the pending sets of the contract tests were empty again. Since 0.6.0 B20 and B21 implement `audio_cues` (all eight codes and the AI summary, `aiReport` `true`): the pending sets of the contract tests are empty again. Since 0.7.0 B25 and B26 implement `ui_contrast` (all seven codes and the AI summary, `aiReport` `true`): the pending sets of the contract tests are empty again. Since 0.8.0 B27 and B28 implement `layout_stress` (all twelve codes and the AI summary, `aiReport` `true`): the pending sets of the contract tests are empty again. Since 0.9.0 B29 implements `session_stability` with three of its nine codes (`log_invalid`, `log_empty`, `logs_not_analyzed`) and B30 the other six and the AI summary: until B30 the contract tests keep a pending set (the six codes, and `aiReport` `true` in the contract against `false` in the running list). Errors: 401, 403, 404, 405, 413, 500.

### The paths of a module in a run: `/runs/{runId}/modules/{moduleId}/...`

The four operations below share these rules. The check order is: the run (404 `run.not_found`, including an id that is not the canonical UUID), then the module's row in the run, then the operation's own checks.

- A `moduleId` that is not `^[a-z][a-z0-9_]{0,39}$`, or that the run has no row for once it has finished, is **404 `module_run.not_found`**, never a 400 (as a malformed run id is a 404).
- A run that is `queued` or `running` whose row for the module does not exist yet or is `running` answers **409 `module_run.in_progress`**; the client polls the run and asks again. The explicit error list of an operation wins over this rule: `GET .../ai-report` never answers 409, so a run that is still `queued` or `running` with no report answers 404 `module_run.not_found` there (see `getAiReport`).
- A row that is `skipped` or `failed`, a module that has no result channel and a module that has no AI report are 404 `module_run.not_found`: a client reads `RunModule.hasResult` and `Module.aiReport` first.
- A 405 carries `Allow: GET` on `.../result` and `.../ai-report/preview`, and `Allow: GET, POST` on `.../ai-report`.

### `GET /runs/{runId}/modules/{moduleId}/result`

`getModuleResult`: 200 with the document that the module put for the run (`docs/module-interface.md`, "Output channels"), `{ runId, moduleId, moduleVersion, schema, document }`. `schema` names the document (`build_integrity.summary/1`); it is **not** a member of `document`. `ModuleResult` is a `oneOf` discriminated by `schema`, one named schema per known document (`BuildIntegrityResult`, whose `document` is `BuildIntegritySummary`, with the members of `docs/manifest.md` 5.2, and, since 0.4.0, `InputSequenceResult`, whose `document` is `InputSequenceSummary`). **Input Sequence (0.4.0):** `input_sequence.summary/1` with `document` `InputSequenceSummary`: one entry per recording that was judged (at most six; the file-level state `ok`, `empty` or `invalid`, the recording labels, the devices, the event counts, the duration, a 48-slot activity strip and up to eight controls with their sample counts), `sequencesTotal`, `sequencesAnalyzed` and `thresholds`. B10 puts every B11 statistic and `thresholds` as `null`; B11 fills them. The members, their meaning and the worst-case size are in `docs/input-sequence.md` 5.2. The new named schemas are `InputSequenceState`, `InputSequenceDeviceKind`, `InputSequenceControlType`, `InputSequenceThresholds`, `InputSequenceResponse`, `InputSequenceControl`, `InputSequenceDevice`, `InputSequenceEntry`, `InputSequenceSummary` and `InputSequenceResult`. Untrusted text (a path, a recording `name` or `profile`) is shown as plain text in a bidi isolate; a label that comes from a file has at most 120 code points, and a device id and a control name match `^[a-z][a-z0-9_]{0,31}$` and are data, not text. A module that has no recording gets no document.

**Performance Budget (0.5.0):** `performance_budget.summary/1` with `document` `PerformanceBudgetSummary` (`PerformanceBudgetResult` in the `oneOf`): `capturesTotal`, `capturesAnalyzed` (at most six), `thresholds` (the four `shipcheck.performance-budget.*` values) and one entry per capture judged: `path`, `state` (`ok`, `empty`, `invalid`), the labels `capture` (`null` when invalid), the declared `metrics`, `frames`, `markers`, `unscopedFrames`, `durationMs` and at most three `scenes` that have frames (`id`, `visits`, `frames`, `durationMs` and the members of the rules: `budget`, `frameTimeUs`, `lowFps`, `spikes`, `drawCalls`, `memory`, `gaps`, `strip`, each `null` only where the evidence is missing or the metric is absent), with `scenesOmitted`. The members, their meaning and the worst-case size (below 64 KiB, nesting of exactly 8 levels at `lowFps.spans`) are in `docs/performance-budget.md` 5.2. The new named schemas are `PerformanceBudgetState`, `PerformanceBudgetThresholds`, `PerformanceBudgetBudget`, `PerformanceBudgetFrameTime`, `PerformanceBudgetLowFps`, `PerformanceBudgetSpikes`, `PerformanceBudgetDrawCalls`, `PerformanceBudgetMemory`, `PerformanceBudgetGaps`, `PerformanceBudgetStrip`, `PerformanceBudgetCaptureLabels`, `PerformanceBudgetScene`, `PerformanceBudgetEntry`, `PerformanceBudgetSummary` and `PerformanceBudgetResult`. Untrusted text (a path, a capture `name`, `engine` or `hardware`) is shown as plain text in a bidi isolate; a scene id matches `^[a-z][a-z0-9_]{0,31}$` and is data. A module that has no capture gets no document.

**Audio Cues (0.6.0):** `audio_cues.summary/1` with `document` `AudioCuesSummary` (`AudioCuesResult` in the `oneOf`): `logsTotal`, `logsAnalyzed` (at most six), `thresholds` (the two `shipcheck.audio-cues.*` values) and one entry per log judged: `path`, `state` (`ok`, `empty`, `invalid`), the labels `log` (`null` when invalid), `declaredCues`, `declaredVisuals`, `audioEvents`, `visualEvents`, `flavorOccurrences`, `durationMs`, the `timeline` (two lists of 16 integers; `null` for `empty` and `invalid`) and at most twelve `cues` that the game declares `gameplay` (`id`, `directional`, `alternatives`, `occurrences`, and the members of the rules: `windowMs`, `covered`, `directionLost`, `missed`, `uncoveredMs`, filled for every cue of an `ok` log: 0 and `[]` for a cue with no occurrence), with `cuesOmitted`. The members, their meaning and the worst-case size (below 64 KiB, nesting of exactly 6 levels at `uncoveredMs`) are in `docs/audio-cues.md` 5.2. The new named schemas are `AudioCuesState`, `AudioCuesThresholds`, `AudioCuesLogLabels`, `AudioCuesTimeline`, `AudioCuesCue`, `AudioCuesEntry`, `AudioCuesSummary` and `AudioCuesResult`. Untrusted text (a path, a log `name`, `engine` or `build`) is shown as plain text in a bidi isolate; a cue id matches `^[a-z][a-z0-9_]{0,39}$` and is data. A module that has no log gets no document.

**UI Contrast (0.7.0):** `ui_contrast.summary/1` with `document` `UiContrastSummary` (`UiContrastResult` in the `oneOf`): `exportsTotal`, `exportsAnalyzed` (at most four), `thresholds` (the level in force and its three requirements, as integers) and one entry per export judged: `path`, `state` (`ok`, `empty`, `invalid`), the labels `export` (`null` when invalid), the sizes `screens`, `textElements`, `componentElements`, `exemptElements`, and the members of the rules: `failingText`, `failingComponent`, `collapsing` (a count per vision mode), `worstRatioHundredths`, `screenList` (at most eight screens, with `screensOmitted`) and `items` (at most twelve judged elements, with `itemsOmitted`), each with the composited colours as `#rrggbb`, the ratio, the requirement and, per vision mode, the simulated colours, ratio and `collapses`. The members of the rules are computed for an `ok` export (B26); for an `empty` or `invalid` export they are the final values (`0`, `[]`, and `null` for `worstRatioHundredths`). The members, their meaning and the worst-case size (below 64 KiB, nesting of exactly 7 levels at a vision mode of `simulated`) are in `docs/ui-contrast.md` 5.2. The new named schemas are `UiContrastState`, `UiContrastThresholds`, `UiContrastExportLabels`, `UiContrastCollapsing`, `UiContrastSimulatedPair`, `UiContrastSimulated`, `UiContrastItem`, `UiContrastScreen`, `UiContrastEntry`, `UiContrastSummary` and `UiContrastResult`. Untrusted text (a path, an export `name`, `engine` or `build`, a screen or element id) is shown as plain text in a bidi isolate; the colours are produced by the module and are the only strings a client may paint with. A module that has no export gets no document.

**Layout Stress (0.8.0):** `layout_stress.summary/1` with `document` `LayoutStressSummary` (`LayoutStressResult` in the `oneOf`): `exportsTotal`, `exportsAnalyzed` (at most four), `thresholds` (the level in force, the minimum target size and the overlap constant, as integers apart from `level`) and one entry per export judged: `path`, `state` (`ok`, `empty`, `invalid`), the labels `export` (`null` when invalid), the sizes `layoutsTotal`, `elementsTotal`, `judgedElements`, `interactiveElements`, `decorElements`, and the members of the rules: `failingElements`, `byRule` (a count of findings per rule: `offscreen`, `outsideViewport`, `outsideSafeArea`, `clipped`, `overlap`, `covered`, `tooSmall`, `textOverflow`), `layouts` (at most eight described layouts, those with a failing element first, each with `screenId`, `width`, `height`, `safeArea`, `judged`, `failing`, at most four `items` and `itemsOmitted`) and `layoutsOmitted`; an item is `{ id, kind, interactive, x, y, w, h, issueBits }` where `issueBits` is the sum of 1 `offscreen`, 2 `outsideViewport`, 4 `outsideSafeArea`, 8 `clipped`, 16 `overlap`, 32 `covered`, 64 `tooSmall`, 128 `textOverflow`. The members of the rules are computed for an `ok` export (B28); for an `empty` or `invalid` export they are the final values (`0`, eight zeros in `byRule`, `[]`). The members, their meaning and the worst-case size (below 64 KiB, nesting of exactly 7 levels at an item) are in `docs/layout-stress.md` 5.2. The new named schemas are `LayoutStressState`, `LayoutStressThresholds`, `LayoutStressExportLabels`, `LayoutStressByRule`, `LayoutStressSafeArea`, `LayoutStressItem`, `LayoutStressLayout`, `LayoutStressEntry`, `LayoutStressSummary` and `LayoutStressResult`. Untrusted text (a path, an export `name`, `engine` or `build`, a screen or element id) is shown as plain text in a bidi isolate; boxes are integers produced by the module. A module that has no export gets no document.

**Session Stability (0.9.0):** `session_stability.summary/1` with `document` `SessionStabilitySummary` (`SessionStabilityResult` in the `oneOf`): `logsTotal`, `logsAnalyzed` (at most three), `thresholds` (the two growth limits in force, `maxGrowthBytesPerMinute` and `maxGrowthItemsPerMinute`, integers; `null` until B30) and one entry per log judged: `path`, `state` (`ok`, `empty`, `invalid`), the labels `session` (`name`, `engine`, `build`, each a string or `null`; `null` when invalid), the sizes `declaredResources`, `samples`, `durationMs`, `warmupMs`, `resourcesOmitted`, and `resources` (at most twelve described resources). A resource is `{ id, kind, unit, samples, windowSamples, analyzedMs, binsFilled, gaps, longestGapMs }`, which B29 writes, and the members of the rules `maxGrowthPerMinute`, `trend` (`growing`, `step`, `recovered`, `plateau`, `stable`, `not_judged`), `startLevel`, `endLevel`, `peakLevel`, `ratePerMinute`, `tailRatePerMinute`, `stepSize`, `stepMs` and `series` (32 values, an empty bin is `null`), which are `null` until B30 (afterwards `null` only where `docs/session-stability.md` 4 says so). For an `empty` or `invalid` log `resources` is `[]`. The members, their meaning and the worst-case size (below 64 KiB, nesting of exactly 6 levels at `series`) are in `docs/session-stability.md` 5.2. The new named schemas are `SessionStabilityState`, `SessionStabilityTrend`, `SessionStabilityThresholds`, `SessionStabilityLabels`, `SessionStabilityResource`, `SessionStabilityEntry`, `SessionStabilitySummary` and `SessionStabilityResult`. Untrusted text (a path, a `name`, `engine` or `build`, a resource id) is shown as plain text in a bidi isolate; every number is an integer produced by the module. A module that has no log gets no document.

A client that does not know a `schema` shows nothing for the result and keeps the findings. The order of the members of `document` is not defined: the backend stores the document in a `jsonb` column, which does not keep the order of the members (the module's sink sorts them by name when it measures the document, the database does not keep that order), and a JSON object has no order that a client may rely on; the examples show the members in the order of the manifest document for reading only. The document exists when the module's row is `completed` and the module put one (`RunModule.hasResult`). Errors: 401, 403, 404 `run.not_found` or `module_run.not_found`, 405, 409 `module_run.in_progress`, 413, 500.

```json
{
  "runId": "019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f",
  "moduleId": "build_integrity",
  "moduleVersion": "0.1.0",
  "schema": "build_integrity.summary/1",
  "document": {
    "manifestState": "ok",
    "manifest": { "path": "shipcheck.manifest.json", "formatVersion": 1, "build": { "name": "Starfall", "version": "0.3.1", "platform": "windows-x64" } },
    "expected": 7,
    "statuses": { "ok": 2, "missing": 1, "optional_missing": 1, "size_mismatch": 1, "hash_mismatch": 1, "case_mismatch": 1, "skipped": 0, "unverified": 0 },
    "unexpectedChecked": true, "unexpected": 1, "brokenReferences": 2, "hashedBytes": 119,
    "groups": [ { "id": "audio", "expected": 2, "statuses": { "ok": 0, "missing": 1, "optional_missing": 0, "size_mismatch": 0, "hash_mismatch": 0, "case_mismatch": 1, "skipped": 0, "unverified": 0 } } ]
  }
}
```

### `GET /runs/{runId}/modules/{moduleId}/ai-report/preview`

`getAiReportPreview` (B9): 200 with what the next `POST` would send, as it would be sent, whatever the AI settings are and without contacting any server: `{ runId, moduleId, instructionId, instruction, systemMessage, language, facts, truncated }`. `instruction` and `systemMessage` are the two English constants that the "No display text" convention names as exceptions; `facts` are the facts that were kept after the caps of the AI service and `truncated` says that some were cut; `language` is `en` or `pt-BR` (`en` for any other tag in the settings). The system message shows the random marker of the data block as `<nonce>`. Errors: 401, 403, 404, 405, 409 `module_run.in_progress`, 413, 500.

### `POST /runs/{runId}/modules/{moduleId}/ai-report` and `GET` of the same path

`requestAiReport` (B9): no request body (a body that is present and not empty is 400 `request.malformed`). Answers 202 with the report `pending`; the client polls `getAiReport`. The reports are generated one at a time, in the order requested. The check order is token, body, run, module row (404 `module_run.not_found`, 409 `module_run.in_progress`), AI available (409 `ai.not_available` with `reason`), no report pending (409 `ai_report.in_progress`), then 202; a `ready` or `failed` report is replaced by the new `pending` one. A failing call is not an HTTP error: it ends the report `failed`.

`getAiReport` (B9): 200 with `{ runId, moduleId, instructionId, status, language, createdAt, finishedAt, text, failure, facts }`. `status` is `pending`, `ready` or `failed`; `text` is plain text of at most 4000 characters, `null` unless `ready`, never HTML and never followed or run; `failure` is `null` unless `failed`, else `{ status, cause }` with the lower-case `AiResult` status (`disabled`, `not_configured`, `unavailable`, `refused`, `timeout`) or `interrupted` (the report was `pending` when the backend stopped), and the lower snake case `AiResult` cause (`null` for `interrupted`); `facts` is `{ sent, truncated }`. The errors of `GET` are 404 only, in this order: `run.not_found`; `module_run.not_found` (the run has no `completed` row for the module, the module has no AI report, or the run is still `queued` or `running` and no report exists: the shared 409 `module_run.in_progress` rule of this section does not apply to this operation); `ai_report.not_found` (the module's row is `completed` and none was requested). A report that exists is served in any state of the run. The severity of a finding is never changed by a report. Deleting a run or a project that has a `pending` report is allowed (it is not `run.in_progress`): the delete removes the reports and stops the pending call. Errors of `POST`: 400, 401, 403, 404, 405, 409, 413, 500; of `GET`: 401, 403, 404, 405, 413, 500.

## Texts the frontend must provide

The frontend lane owns the locale files (`docs/i18n.md`); this lists what the new codes need, in `en` and `pt-BR`, in the task that consumes them (F2), so the i18n check (I18N-06) passes. Keys follow "API codes to keys" of `docs/i18n.md`. "Args" are the param names the message may use.

| Namespace | Keys | Args |
| --- | --- | --- |
| `errors` | `errors.project.not_found`, `errors.run.not_found`, `errors.run.in_progress`, `errors.input.not_found`, `errors.input.not_readable`, `errors.input.archive_unreadable` | none |
| `errors` | `errors.input.kind_mismatch` | `actualKind` (label through `values.actual_kind.*`) |
| `violations` | `violations.validation.invalid_value`, `violations.validation.invalid_path`, `violations.validation.invalid_characters` | none |
| `violations` | `violations.validation.out_of_range` | `min`, `max` (use `number`) |
| `findings` | `findings.core.files_limit_exceeded.title`, `.description` (and an optional `.remediation`) | `maxFiles` (`number` or `plural`) |
| `findings` | `findings.core.bytes_limit_exceeded.title`, `.description` (optional `.remediation`) | `maxBytes` (`number`; the message says the unit, bytes) |
| `findings` | `findings.core.entry_skipped.title`, `.description` (optional `.remediation`) | `skipReason` (the label of `values.skip_reason.*`, written as `{skipReason}` inside a sentence) |
| `findings` | `findings.core.input_empty.title`, `.description` (optional `.remediation`) | none |
| `findings` | `findings.core.run_failed.title`, `.description` (optional `.remediation`) | `cause` (the label of `values.cause.*`, written as `{cause}`) |
| `findings` | `findings.core.module_failed.title`, `.description` (optional `.remediation`) | `module`, `cause` (the label, as above) |
| `findings` | `findings.core.findings_truncated.title`, `.description` | `findingCode` (shown as it is), `keptPerCode`, `dropped` (`number` or `plural`) |
| `values` | `values.skip_reason.path_traversal`, `.absolute_path`, `.invalid_name`, `.duplicate_name`, `.symlink`, `.special_file`, `.encrypted`, `.unsupported_compression`, `.path_too_long`, `.too_deep`, `.too_large`, `.ratio_exceeded`, `.unreadable` | |
| `values` | `values.cause.interrupted`, `.input_unavailable`, `.internal`, `.timeout`, `.no_space` | |
| `values` | `values.actual_kind.folder`, `.file`, `.other` | |
| `values` | `values.expected.integer` (a new value of the existing `values.expected.*`) | |
| `errors` | `errors.module_run.not_found`, `errors.module_run.in_progress`, `errors.ai_report.not_found`, `errors.ai_report.in_progress` (0.3.0) | none |
| `errors` | `errors.ai.not_available` (0.3.0) | `reason` (label through `values.reason.*`, written as `{reason}`) |
| `values` | `values.reason.disabled`, `.not_configured` (0.3.0) | |
| `values` | `values.manifest_problem.syntax`, `.encoding`, `.too_large`, `.too_deep`, `.too_many_items`, `.too_long`, `.duplicate_key`, `.unknown_member`, `.missing_member`, `.wrong_type`, `.invalid_value`, `.invalid_path`, `.duplicate_path`, `.unsupported_version`, `.unreadable`, `.more_problems` (0.3.0) | |
| `values` | `values.limited_by.bytes`, `.time` (0.3.0) | |
| `findings` | `findings.build_integrity.manifest_missing.*`, `.unexpected_file.*`, `.skip_list_truncated.*` (0.3.0) | none |
| `findings` | `findings.build_integrity.manifest_ambiguous.*` | `candidates` (shown as paths), `candidatesTotal` (`number` or `plural`) |
| `findings` | `findings.build_integrity.manifest_invalid.*` | `manifestProblem` (the label), `manifestPointer` (as it is) |
| `findings` | `findings.build_integrity.file_missing.*`, `.hash_not_checked.*` | `fileGroup` |
| `findings` | `findings.build_integrity.file_size_mismatch.*` | `fileGroup`, `expectedBytes`, `actualBytes` (`number`; the message says the unit) |
| `findings` | `findings.build_integrity.file_hash_mismatch.*` | `fileGroup`, `expectedSha256`, `actualSha256` (as they are) |
| `findings` | `findings.build_integrity.file_case_mismatch.*` | `fileGroup`, `foundPath` |
| `findings` | `findings.build_integrity.file_skipped.*` | `fileGroup`, `skipReason` (label through the existing `values.skip_reason.*`) |
| `findings` | `findings.build_integrity.broken_reference.*` | `referenceTarget` |
| `findings` | `findings.build_integrity.hashing_limited.*` | `limitedBy` (label), `maxHashedBytes`, `notChecked` |
| `values` | `values.sequence_problem.syntax`, `.encoding`, `.too_large`, `.too_deep`, `.too_many_items`, `.too_long`, `.duplicate_key`, `.unknown_member`, `.missing_member`, `.wrong_type`, `.invalid_value`, `.duplicate_name`, `.invalid_reference`, `.time_order`, `.unsupported_version`, `.unreadable`, `.more_problems` (0.4.0) | |
| `validation` | the label of `expected` `array` where F2 labels the other four values of `ParamExpectedType` (0.4.0) | |
| `findings` | `findings.input_sequence.sequence_invalid.*` (0.4.0) | `sequenceProblem` (the label), `sequencePointer` (as it is; an empty pointer is replaced by the feature key `input_sequence.pointer_root`, "the whole recording", because the API sends `""` for the document as a whole and for `unreadable`) |
| feature | `input_sequence.pointer_root` (0.4.0) | none |
| `findings` | `findings.input_sequence.sequence_empty.*` (0.4.0) | none |
| `findings` | `findings.input_sequence.sequences_not_analyzed.*` (0.4.0) | `maxSequences`, `sequencesTotal` (`number`) |
| `findings` | `findings.input_sequence.dead_zone_large.*` (0.4.0) | `deviceId`, `controlName`, `deadZonePermille`, `maxDeadZonePermille` |
| `findings` | `findings.input_sequence.dead_zone_small.*` (0.4.0) | `deviceId`, `controlName`, `leakPermille`, `restNoisePermille` |
| `findings` | `findings.input_sequence.axes_dead_zone_mismatch.*` (0.4.0) | `deviceId`, `stickName`, `xDeadZonePermille`, `yDeadZonePermille`, `maxDeadZoneGapPermille` |
| `findings` | `findings.input_sequence.axis_asymmetric.*` (0.4.0) | `deviceId`, `controlName`, `reachPositivePermille`, `reachNegativePermille`, `maxAsymmetryPermille` |
| `findings` | `findings.input_sequence.axes_range_mismatch.*` (0.4.0) | `deviceId`, `stickName`, `xReachPermille`, `yReachPermille`, `maxAxisGapPermille` |
| `findings` | `findings.input_sequence.response_slow.*` (0.4.0) | `deviceId`, `controlName`, `responseP95Ms`, `maxResponseMs` (the message says milliseconds) |
| `findings` | `findings.input_sequence.input_ignored.*` (0.4.0) | `deviceId`, `controlName`, `onsets`, `unansweredOnsets`, `maxUnansweredPermille` |
| `values` | `values.capture_problem.syntax`, `.encoding`, `.too_large`, `.too_deep`, `.too_many_items`, `.too_long`, `.duplicate_key`, `.unknown_member`, `.missing_member`, `.wrong_type`, `.invalid_value`, `.duplicate_name`, `.invalid_reference`, `.time_order`, `.unsupported_version`, `.unreadable`, `.more_problems` (0.5.0) | |
| `findings` | `findings.performance_budget.capture_invalid.*` (0.5.0) | `captureProblem` (the label), `capturePointer` (as it is; an empty pointer is replaced by the feature key `performance_budget.pointer_root`, "the whole capture") |
| feature | `performance_budget.pointer_root` (0.5.0) | none |
| `findings` | `findings.performance_budget.capture_empty.*` (0.5.0) | none |
| `findings` | `findings.performance_budget.captures_not_analyzed.*` (0.5.0) | `maxCaptures`, `capturesTotal` (`number`) |
| `findings` | `findings.performance_budget.frames_without_scene.*` (0.5.0) | `unscopedFrames` (`number`) |
| `findings` | `findings.performance_budget.low_fps_sustained.*` (0.5.0) | `sceneId`, `minFps`, `sustainMs`, `lowFpsRuns`, `longestLowFpsMs`, `lowestFps`, `firstFrameIndex`, `startMs` |
| `findings` | `findings.performance_budget.frame_spikes.*` (0.5.0) | `sceneId`, `spikeMs`, `maxSpikes`, `spikeFrames`, `worstFrameMs`, `firstFrameIndex`, `startMs` |
| `findings` | `findings.performance_budget.draw_calls_over.*` (0.5.0) | `sceneId`, `maxDrawCalls`, `drawCallsP95`, `peakDrawCalls`, `firstFrameIndex`, `startMs` |
| `findings` | `findings.performance_budget.memory_over.*` (0.5.0) | `sceneId`, `maxMemoryBytes`, `peakMemoryBytes`, `firstFrameIndex`, `startMs` (the message says bytes, or F11 formats them) |
| `findings` | `findings.performance_budget.memory_growth.*` (0.5.0) | `sceneId`, `maxGrowthBytesPerMinute`, `growthBytesPerMinute`, `memoryStartBytes`, `memoryEndBytes`, `firstFrameIndex`, `startMs` |
| `findings` | `findings.performance_budget.capture_gap.*` (0.5.0) | `sceneId`, `gaps`, `longestGapMs`, `firstFrameIndex`, `startMs` |
| `findings` | `findings.performance_budget.scene_not_captured.*` (0.5.0) | `sceneId` |
| enum labels | `PerformanceBudgetState` (`ok`, `empty`, `invalid`) needs an `enumLabels` entry in the i18n check configuration (I18N-11) (0.5.0) | |
| `values` | `values.log_problem.syntax`, `.encoding`, `.too_large`, `.too_deep`, `.too_many_items`, `.too_long`, `.duplicate_key`, `.unknown_member`, `.missing_member`, `.wrong_type`, `.invalid_value`, `.duplicate_name`, `.invalid_reference`, `.time_order`, `.unsupported_version`, `.unreadable`, `.more_problems` (0.6.0) | |
| `findings` | `findings.audio_cues.log_invalid.*` (0.6.0) | `logProblem` (the label), `logPointer` (as it is; an empty pointer is replaced by the feature key `audio_cues.pointer_root`, "the whole log") |
| feature | `audio_cues.pointer_root` (0.6.0) | none |
| `findings` | `findings.audio_cues.log_empty.*` (0.6.0) | none |
| `findings` | `findings.audio_cues.logs_not_analyzed.*` (0.6.0) | `maxLogs`, `logsTotal` (`number`) |
| `findings` | `findings.audio_cues.cue_without_alternative.*` (0.6.0) | `cueId`, `occurrences` |
| `findings` | `findings.audio_cues.cue_never_covered.*` (0.6.0) | `cueId`, `windowMs`, `occurrences`, `firstOccurrenceIndex`, `firstOccurrenceMs` |
| `findings` | `findings.audio_cues.cue_sometimes_missed.*` (0.6.0) | `cueId`, `windowMs`, `occurrences`, `missed`, `maxUncoveredPermille`, `firstOccurrenceIndex`, `firstOccurrenceMs` |
| `findings` | `findings.audio_cues.cue_direction_lost.*` (0.6.0) | `cueId`, `windowMs`, `occurrences`, `directionLost`, `maxUncoveredPermille`, `firstOccurrenceIndex`, `firstOccurrenceMs` |
| `findings` | `findings.audio_cues.cue_not_exercised.*` (0.6.0) | `cueId` |
| enum labels | `AudioCuesState` (`ok`, `empty`, `invalid`) needs an `enumLabels` entry in the i18n check configuration (I18N-11) (0.6.0) | |
| `values` | `values.export_problem.syntax`, `.encoding`, `.too_large`, `.too_deep`, `.too_many_items`, `.too_long`, `.duplicate_key`, `.unknown_member`, `.missing_member`, `.wrong_type`, `.invalid_value`, `.duplicate_name`, `.unsupported_version`, `.unreadable`, `.more_problems` (0.7.0) | |
| `values` | `values.vision_mode.protanopia`, `.deuteranopia`, `.tritanopia`; `values.size_class.normal`, `.large` (0.7.0) | |
| `findings` | `findings.ui_contrast.export_invalid.*` (0.7.0) | `exportProblem` (the label), `exportPointer` (as it is; an empty pointer is replaced by the feature key `ui_contrast.pointer_root`, "the whole export") |
| feature | `ui_contrast.pointer_root` (0.7.0) | none |
| `findings` | `findings.ui_contrast.export_empty.*` (0.7.0) | none |
| `findings` | `findings.ui_contrast.exports_not_analyzed.*` (0.7.0) | `maxExports`, `exportsTotal` (`number`) |
| `findings` | `findings.ui_contrast.text_contrast_low.*` (0.7.0) | `screenId`, `elementId`, `ratioHundredths`, `requiredHundredths`, `sizeClass` (the label) |
| `findings` | `findings.ui_contrast.component_contrast_low.*` (0.7.0) | `screenId`, `elementId`, `ratioHundredths`, `requiredHundredths` |
| `findings` | `findings.ui_contrast.cvd_collapse.*` (0.7.0) | `screenId`, `elementId`, `visionMode` (the label), `ratioHundredths`, `simulatedRatioHundredths`, `requiredHundredths` |
| `findings` | `findings.ui_contrast.findings_truncated.*` (0.7.0) | `maxFindings`, `findingsTotal` (`number`) |
| module name | `modules.name.ui_contrast` (0.7.0): a translated description, as 0.5.1 says | |
| enum labels | `UiContrastState` (`ok`, `empty`, `invalid`) needs an `enumLabels` entry in the i18n check configuration (I18N-11) (0.7.0) | |
| `values` | `values.layout_problem.syntax`, `.encoding`, `.too_large`, `.too_deep`, `.too_many_items`, `.too_long`, `.duplicate_key`, `.unknown_member`, `.missing_member`, `.wrong_type`, `.invalid_value`, `.duplicate_name`, `.invalid_reference`, `.unsupported_version`, `.unreadable`, `.more_problems` (0.8.0) | |
| `findings` | `findings.layout_stress.export_invalid.*` (0.8.0) | `layoutProblem` (the label), `layoutPointer` (as it is; an empty pointer is replaced by the feature key `layout_stress.pointer_root`, "the whole export") |
| feature | `layout_stress.pointer_root` (0.8.0) | none |
| `findings` | `findings.layout_stress.export_empty.*` (0.8.0) | none |
| `findings` | `findings.layout_stress.exports_not_analyzed.*` (0.8.0) | `maxExports`, `exportsTotal` (`number`) |
| `findings` | `findings.layout_stress.element_offscreen.*` (0.8.0) | `screenId`, `viewportWidthPx`, `viewportHeightPx`, `elementId` |
| `findings` | `findings.layout_stress.element_outside_viewport.*` (0.8.0) | the four of `element_offscreen`, `outsideViewportPermille` (a part of a thousand: the message says it as a percentage with one decimal) |
| `findings` | `findings.layout_stress.element_outside_safe_area.*` (0.8.0) | the four of `element_offscreen`, `outsideSafeAreaPermille` |
| `findings` | `findings.layout_stress.element_clipped.*` (0.8.0) | the four of `element_offscreen`, `clippedPermille` |
| `findings` | `findings.layout_stress.interactive_overlap.*` (0.8.0) | the four of `element_offscreen`, `otherElementId`, `overlapPermille` |
| `findings` | `findings.layout_stress.interactive_covered.*` (0.8.0) | the four of `element_offscreen`, `coveringElementId` |
| `findings` | `findings.layout_stress.target_too_small.*` (0.8.0) | the four of `element_offscreen`, `widthPx`, `heightPx`, `requiredPx` (pixels) |
| `findings` | `findings.layout_stress.text_overflow.*` (0.8.0) | the four of `element_offscreen` |
| `findings` | `findings.layout_stress.findings_truncated.*` (0.8.0) | `maxFindings`, `findingsTotal` (`number`) |
| feature | `layout_stress.state.*` (`ok`, `empty`, `invalid`) and `layout_stress.issue.*` (the eight rules of `issueBits`: `offscreen`, `outside_viewport`, `outside_safe_area`, `clipped`, `overlap`, `covered`, `too_small`, `text_overflow`) (0.8.0) | none |
| module name | `modules.name.layout_stress` (0.8.0): a translated description, as 0.5.1 says | |
| enum labels | `LayoutStressState` (`ok`, `empty`, `invalid`) needs an `enumLabels` entry in the i18n check configuration (I18N-11) (0.8.0) | |
| `values` | `values.session_problem.syntax`, `.encoding`, `.too_large`, `.too_deep`, `.too_many_items`, `.too_long`, `.duplicate_key`, `.unknown_member`, `.missing_member`, `.wrong_type`, `.invalid_value`, `.duplicate_name`, `.time_order`, `.unsupported_version`, `.unreadable`, `.more_problems` (0.9.0) | |
| `values` | `values.resource_kind.memory`, `.gpu_memory`, `.handles`, `.threads`, `.objects`, `.other` and `values.not_judged_reason.too_short`, `.too_few_samples`, `.too_few_bins` (phrases that fit a sentence) (0.9.0) | |
| `findings` | `findings.session_stability.log_invalid.*` (0.9.0) | `sessionProblem` (the label), `sessionPointer` (as it is; an empty pointer is replaced by the feature key `session_stability.pointer_root`, "the whole log") |
| feature | `session_stability.pointer_root` (0.9.0) | none |
| `findings` | `findings.session_stability.log_empty.*` (0.9.0) | none |
| `findings` | `findings.session_stability.logs_not_analyzed.*` (0.9.0) | `maxSessionLogs`, `sessionLogsTotal` (`number`) |
| `findings` | `findings.session_stability.resource_not_judged.*` (0.9.0) | `resourceId`, `notJudgedReason` (the label), `analyzedMs`, `minAnalyzedMs` (milliseconds, shown as minutes), `windowSamples`, `minSamples`, `binsFilled`, `minBins` |
| `findings` | `findings.session_stability.series_gap.*` (0.9.0) | `resourceId`, `sampleGaps`, `longestSampleGapMs`, `firstGapMs`, `maxGapMs` (milliseconds) |
| `findings` | `findings.session_stability.bytes_step_up.*` (0.9.0) | `resourceId`, `resourceKind` (the label), `stepBytes`, `minStepBytes` (bytes), `stepMs` |
| `findings` | `findings.session_stability.items_step_up.*` (0.9.0) | `resourceId`, `resourceKind` (the label), `stepItems`, `minStepItems` (units), `stepMs` |
| `findings` | `findings.session_stability.bytes_leak_suspected.*` (0.9.0) | `resourceId`, `resourceKind` (the label), `trendBytesPerMinute`, `maxTrendBytesPerMinute`, `startBytes`, `endBytes` (bytes), `analyzedMs` |
| `findings` | `findings.session_stability.items_leak_suspected.*` (0.9.0) | `resourceId`, `resourceKind` (the label), `trendItemsPerMinute`, `maxTrendItemsPerMinute`, `startItems`, `endItems` (units), `analyzedMs` |
| feature | `session_stability.state.*` (`ok`, `empty`, `invalid`) and `session_stability.trend.*` (`growing`, `step`, `recovered`, `plateau`, `stable`, `not_judged`) (0.9.0) | none |
| module name | `modules.name.session_stability` (0.9.0): a translated description, as 0.5.1 says | |
| enum labels | `SessionStabilityState` (`ok`, `empty`, `invalid`) and `SessionStabilityTrend` (six values) need an `enumLabels` entry in the i18n check configuration (I18N-11) (0.9.0) | |

Labels of enums that are fields of a resource are ordinary keys of the feature namespace F2 chooses (`docs/i18n.md`, decision 12), with these value sets: finding `severity` (`critical`, `high`, `medium`, `low`, `info`), run `status` (`queued`, `running`, `completed`, `failed`), run `phase` (`ingesting`, `analyzing`), run module `status` (`running`, `completed`, `skipped`, `failed`), module `state` (`ready`, `unavailable`), input `kind` (`folder`, `zip`), `engine` (`generic` in 0.2; other ids are shown as they are) and the name of a module by id (`core`; an unknown id is shown as it is). `core.findings_truncated` has no `remediation`. Every message must be renderable from the params its code always has (Param naming rules, 3): a message never uses a param of another code, and the labels of `values.skip_reason.*` and `values.cause.*` are phrases that fit a sentence (for example "it is a symbolic link"), because `docs/i18n.md` hands a message the label, not the raw value, so a `select` on `skipReason` cannot work. Text that came from a file (a path, a module id, a finding code) is shown in a bidi isolate (Conventions, Untrusted text).

## Consequences for the implementation, and the plan

Informative; the tasks decide the details. The per-task file lists and test plans are in the B3 stage 1 report.

- `VersionResource.API_VERSION` becomes `0.2.0`; `ErrorCode` gains the seven codes with the statuses above; `CorsPolicy.ALLOW_METHODS` becomes `GET, POST, PATCH, DELETE, OPTIONS`.
- Order: B3 (model, module interface, read operations, the two deletes, `GET /modules`), then B4 in two commits (the ingestion core with the zip hardening, then the worker, the recovery and `POST /projects/{projectId}/runs`), B5 (the AI service behind an `AiConfigProvider` port with a fake), B6 (`/settings`, which binds the real provider), B12 (embedded PostgreSQL, no change to this contract). Until a task implements its operations, `OpenApiContractTest` lists them in `NOT_YET_IMPLEMENTED`, as it did for settings.
- **The commit that publishes this contract is red on purpose** for two checks, and the coordinator should expect it: the backend `OpenApiContractTest` (and the version, error-code and CORS tests that name 0.1.1 or the old method list) fails until B3 lands, and the frontend generated-files check (`api-generate --check`, `API_CONTRACT_VERSION`) and the i18n check I18N-06 fail until F2 regenerates the client and adds the texts of the previous section. Nothing else is affected.
- F2 regenerates the typed client from the YAML and adds the texts of the previous section.
- B12 changes nothing in this contract: the embedded database, the stdin lifeline and the exit code 69 belong to `docs/desktop.md`.

**0.3.0 (B7, B8, B9).** The `.*` of the 0.3.0 finding keys is `.title`, `.description` and an optional `.remediation`. The new top-level enum schemas (`BuildIntegrityManifestState`, `AiReportStatus`, `AiReportFailureStatus`, `AiReportFailureCause`) need an `enumLabels` entry each in the i18n check configuration (I18N-11); the file statuses are property names of `BuildIntegrityStatuses`, so F3 labels them as ordinary keys; `ParamReason`, `FindingParamManifestProblem` and `FindingParamLimitedBy` are labelled through `values.<param>.<value>`. Text from a file (a path, a group, a build name, a pointer) is shown in a bidi isolate; the AI report `text`, the preview `instruction` and `systemMessage` and the fact values are data, not messages.

- B7 implements `GET /runs/{runId}/modules/{moduleId}/result`, `RunModule.hasResult`, the module `build_integrity` and its nine codes; B8 (done) implements the other four codes (the registry test has no pending code left); B9 (done) implements the three AI operations (`PendingContract.OPERATIONS` is empty, they are in `OpenApiContractTest.IMPLEMENTED`, and `Module.aiReport` is `true` for `build_integrity` in the running backend).
- **The commit that publishes the merged contract is red on purpose** for the frontend checks: the generated client check (`api-generate --check`, `API_CONTRACT_VERSION`) and the i18n check I18N-06 stay red until F3 regenerates the client and adds the texts above.
- F3 shows totals, per-group counts and the findings list; it does not show a table of every expected file (`docs/manifest.md`, BI-9).

**0.4.0 (B10, B11).** The `.*` of the 0.4.0 finding keys is `.title`, `.description` and an optional `.remediation`. A permille is an integer and the API keeps it so (no floats): a message states the number with its unit ("per thousand"), or F4 adds a formatting helper that shows a percentage; F4 decides. The new top-level enum schemas `InputSequenceState`, `InputSequenceDeviceKind` and `InputSequenceControlType` need an `enumLabels` entry each in the i18n check configuration (I18N-11); `FindingParamSequenceProblem` is a param enum labelled through `values.sequence_problem.*`. Text from a file (a path, a recording name or profile, a device id, a control name) is shown in a bidi isolate; the AI summary `text`, the preview `instruction` and `systemMessage` and the fact values are data, not messages.

- B10 implements the merge, `moduleIds` (the validation of `StartRun`, the column `analysis_run.module_ids` of migration V6, the per-run module selection of the core), the module `input_sequence` with its three structure codes (`sequence_invalid`, `sequence_empty`, `sequences_not_analyzed`) and the document `input_sequence.summary/1` with every B11 statistic and `thresholds` `null`. B11 implemented the other seven codes, the statistics, `thresholds` and `Module.aiReport` `true` for `input_sequence` (`PendingContract.CODES` and `PendingContract.AI_REPORT_MODULES` listed them until then and are empty now).

**0.5.0 (B14, B15).** The `.*` of the 0.5.0 finding keys is `.title`, `.description` and an optional `.remediation`. The labels of `captureProblem` are the keys `values.capture_problem.<value>` (the frontend builds `values.<snake_case param>.<value>`, as for `values.sequence_problem.*`); a time, a count, a byte size and a frame index are integers and the message states the unit (the unit is in the param name: `...Ms`, `...Bytes`, `...BytesPerMinute`, `...Fps`). Scene ids, paths and labels come from the capture: bidi isolate, plain text. B14 implemented the module with four of the eleven codes and the file-level result; B15 implemented the other seven codes (`low_fps_sustained`, `frame_spikes`, `draw_calls_over`, `memory_over`, `memory_growth`, `capture_gap`, `scene_not_captured`), the statistics and `thresholds` of the document and `Module.aiReport` `true` for `performance_budget` (`PendingContract.CODES` and `PendingContract.AI_REPORT_MODULES` are empty again).
- **The commit that publishes the merged contract is red on purpose** for the frontend checks: the generated client check (`api-generate --check`, `API_CONTRACT_VERSION`) and the i18n check I18N-06 stay red until F4 regenerates the client and adds the texts above. F4 (not F2) carries the choice of modules in the new-run form.

**0.6.0 (B20, B21).** The `.*` of the 0.6.0 finding keys is `.title`, `.description` and an optional `.remediation`. The labels of `logProblem` are the keys `values.log_problem.<value>` (the frontend builds `values.<snake_case param>.<value>`, as for `values.capture_problem.*`); a time, a count and a share are integers and the message states the unit (the unit is in the param name: `...Ms`, `...Permille`). Cue ids, paths and labels come from the log: bidi isolate, plain text. B20 implemented the module with three of the eight codes and the file-level result; B21 implemented the other five codes (`cue_without_alternative`, `cue_never_covered`, `cue_sometimes_missed`, `cue_direction_lost`, `cue_not_exercised`), the statistics, `timeline` and `thresholds` of the document and `Module.aiReport` `true` for `audio_cues` (`PendingContract.CODES` and `PendingContract.AI_REPORT_MODULES` are empty again).
- **The commit that publishes the merged contract is red on purpose** for the frontend checks: the generated client check (`api-generate --check`, `API_CONTRACT_VERSION`) and the i18n check I18N-06 stay red until F13 regenerates the client and adds the texts above.

**0.7.0 (B25, B26).** The `.*` of the 0.7.0 finding keys is `.title`, `.description` and an optional `.remediation`. The labels of `exportProblem`, `visionMode` and `sizeClass` are the keys `values.<snake_case param>.<value>`; a ratio is an integer in hundredths and the message states it (a client divides by 100 to show 4.47, it never re-derives it); ids, paths and labels come from the export: bidi isolate, plain text. B25 implemented the module with three of the seven codes and the file-level result; B26 implemented the other four codes (`text_contrast_low`, `component_contrast_low`, `cvd_collapse`, `findings_truncated`), the statistics, `screenList`, `items` and `thresholds` of the document and `Module.aiReport` `true` for `ui_contrast` (`PendingContract.CODES` and `PendingContract.AI_REPORT_MODULES` are empty again).
- **The commit that publishes the merged contract is red on purpose** for the frontend checks: the generated client check (`api-generate --check`, `API_CONTRACT_VERSION`) and the i18n check I18N-06 stay red until F15 regenerates the client and adds the texts above.

**0.8.0 (B27, B28).** The `.*` of the 0.8.0 finding keys is `.title`, `.description` and an optional `.remediation`. The label of `layoutProblem` is the key `values.layout_problem.<value>`; pixels are integers in the pixels of the layout the finding names, a permille is an integer and the message states it (a client divides by 10 to show a percentage, it never re-derives it); ids, paths and labels come from the export: bidi isolate, plain text. B27 implements the module with three of the twelve codes and the file-level result; B28 the other nine codes (`element_offscreen`, `element_outside_viewport`, `element_outside_safe_area`, `element_clipped`, `interactive_overlap`, `interactive_covered`, `target_too_small`, `text_overflow`, `findings_truncated`), the statistics, `layouts` and `thresholds` of the document and `Module.aiReport` `true` for `layout_stress` (`PendingContract.CODES` and `PendingContract.AI_REPORT_MODULES` hold them until then).
- **The commit that publishes the merged contract is red on purpose** for the frontend checks: the generated client check (`api-generate --check`, `API_CONTRACT_VERSION`) and the i18n check I18N-06 stay red until F16 regenerates the client and adds the texts above.

**0.9.0 (B29, B30).** The `.*` of the 0.9.0 finding keys is `.title`, `.description` and an optional `.remediation`. The labels of `sessionProblem`, `resourceKind` and `notJudgedReason` are the keys `values.session_problem.<value>`, `values.resource_kind.<value>` and `values.not_judged_reason.<value>`; byte params are integers in bytes (a client formats them in KiB, MiB or GiB, it never re-derives them), a time is an integer in milliseconds, a rate is an integer per minute; resource ids, paths and labels come from the log: bidi isolate, plain text. B29 implements the module with three of the nine codes and the file-level result; B30 the other six codes (`resource_not_judged`, `series_gap`, `bytes_step_up`, `items_step_up`, `bytes_leak_suspected`, `items_leak_suspected`), the statistics, `series` and `thresholds` of the document and `Module.aiReport` `true` for `session_stability` (`PendingContract.CODES` and `PendingContract.AI_REPORT_MODULES` hold them until then).
- **The commit that publishes the merged contract is red on purpose** for the frontend checks: the generated client check (`api-generate --check`, `API_CONTRACT_VERSION`) and the i18n check I18N-06 stay red until F17 regenerates the client and adds the texts above.

## Decisions for the owner

Choices the documents did not fix. Each is easy to change before approval. Rows 1 to 19 were settled for 0.1; rows 20 onward are the choices of 0.2.0, each stating the recommended default that the draft implements; the rows marked SETTLED (24, 26, 35, 36, 40) were settled by the owner after the first draft and the text above them already follows the settlement.

| # | Choice | Alternatives |
| --- | --- | --- |
| 1 | Base path `/api/v1`; the first breaking change after 1.0.0 introduces `/api/v2`, and before 1.0.0 a breaking change raises the minor and keeps `/api/v1`. | No prefix; header-based versioning. |
| 2 | Token sent as `Authorization: Bearer <token>`. | Custom header `X-ShipCheck-Token`. |
| 3 | `/health` also requires the token. | Open health endpoint (reachable by any local process). |
| 4 | `PATCH /settings` accepts only `application/merge-patch+json` (RFC 7396); `ai.apiKey` is write-only, `null` clears. | Plain `application/json` merge; `PUT`; separate key endpoint. |
| 5 | An empty JSON object `{}` in `PATCH` is a no-op returning 200; a missing or empty body is `request.malformed`; a body that is not an object is `validation.failed`. | Reject `{}` (`validation.required`). |
| 6 | Nested settings shape (`language`, `ai.{enabled,baseUrl,model}`). | Flat shape. |
| 7 | Validation: status 400, all problems in `params.violations` with JSON Pointer fields. | 422; one error per response. |
| 8 | Languages are BCP 47-like tags checked for well-formedness only (max 35); extensions and private use are not accepted in 0.1. | Fixed allowlist in the backend. |
| 9 | Enabling AI requires URL, model and key (`settings.ai_incomplete`, field `/ai/enabled`). | Allow it and fail at first use. |
| 10 | `ai.baseUrl` must be `https`; `http` only on loopback hosts. | Allow any `http` with a warning in the UI. |
| 11 | Unknown request members are rejected. | Ignore them. |
| 12 | Body limit 64 KiB (413 `request.too_large`). | Another limit; none. |
| 13 | Allowed CORS origins and extra Host values come from configuration (`SHIPCHECK_ALLOWED_ORIGINS`, `SHIPCHECK_ALLOWED_HOSTS`; dev origin `http://localhost:4200`, extra hosts only for Docker dev). | Hard-coded lists. |
| 14 | Health uses `UP`/`DOWN`, 503 when DOWN, body is not an Error. | Always 200; Quarkus `/q/health` shape. |
| 15 | In the Docker development environment the backend listens on all interfaces inside its container and is published on the host only as `127.0.0.1:8080`; the packaged app binds `127.0.0.1` only. | Bind `127.0.0.1` inside the container too (then the published port cannot reach it without host networking). |
| 16 | Extra `Host` values from configuration exist only for the Docker development environment; the packaged app accepts only `127.0.0.1` and `localhost`. | Accept only `127.0.0.1` and `localhost` in development too (the dev-server proxy would have to rewrite `Host`). |
| 17 | Response enums (`HealthStatus`, `ErrorCode`, `ViolationCode`, `FindingCode`, the param enums) stay in the YAML for typed clients, but new codes and new values of any response-only enum are a minor change, not breaking, so the F1 generator/deserializer must not throw on an unknown enum value. | Drop the enums (plain strings, codes documented only here). |
| 18 | `params` are typed by documentation, the named schemas and the examples, not by `oneOf`, because the F1 generator is not chosen yet; revisit then. (F1 chose `openapi-typescript`; revisit when a code needs per-code typing.) | `oneOf` per code now (a discriminated union). |
| 19 | An empty string for `ai.baseUrl`, `ai.model` or `ai.apiKey` is rejected (`validation.empty`, use `null` to clear); `ai.baseUrl` must not contain userinfo, a query string or a fragment (`validation.invalid_url`). | Treat an empty string as `null`; accept and strip credentials, query and fragment. |
| 20 | **Version 0.2.0**: everything in this draft is additive (new endpoints, codes and enum values, one wider CORS header), so by the evolution rules it is a minor, not a patch and not a major. | 0.1.2 (the rules reserve patches for clarifications); 0.3.0 (nothing is breaking). |
| 21 | **Model:** project, then run, then artifacts and findings. A run owns its input and one `POST /projects/{projectId}/runs` ingests and analyzes; there is no ingestion resource. Run ids are global, so `GET /runs/{runId}` needs no project id. | `POST /ingestions` then `POST /runs`; runs nested under projects only. |
| 22 | **Ids:** UUID version 7, assigned by the backend, opaque; only the canonical lowercase hyphenated form names a resource, any other path id is a 404 of its resource. | Sequential integers; 400 for a malformed id; accept any UUID spelling. |
| 23 | **Input by absolute local path**, folder and zip alike; a zip is not uploaded (a build is gigabytes, the 64 KiB body limit applies to every request, the file is already on this machine, and a multipart parser is new attack surface). The path follows the grammar of Ingestion (platform injected; `//`, `\\`, drive-relative and `..` rejected on every platform); the 422 checks only stat, and the worker re-checks and opens a zip once. **Residual risks, for `SECURITY.md` to record with B4, stated plainly.** A caller that holds the session token can use the backend as (1) a read primitive: names and sizes of any tree its user can read and, once a module reads content, short excerpts of it; (2) an existence and kind oracle for any path, through the distinct codes `input.not_found`, `input.not_readable`, `input.kind_mismatch` and `input.archive_unreadable`; (3) a disk-write primitive: a zip is extracted, up to the limits, into the work folder. It is reachable from a compromised renderer, which holds the token; a caller that holds the token and runs as the same user could read the files directly, but a renderer is the one component that is not otherwise given the file system. Mitigations that exist: the token, binding to `127.0.0.1`, the limits and the free-space guard, an owner-only work folder, a symbolic link below the root never followed, no execution, and the cleanup of leftover folders at start. | Multipart upload; copying the input into the app's data folder; a path that must be inside folders the user chose through the native picker (D4). |
| 24 | **No native folder or file picker in wave 3. SETTLED by the owner:** the coordinator opens D4 (desktop preload `pickFolder` and `pickFile`, an amendment of `docs/desktop.md`) in wave 4. Until then F2 uses a text field and strips one pair of surrounding quotation marks from what the user pastes. In the Docker development environment a path is inside the backend container, so X2 must mount its fixtures. | Add the picker to D2 now. |
| 25 | **Runs are asynchronous:** 202 with the run `queued`, one worker, first come first served, statuses `queued`, `running`, `completed`, `failed`, and polling of `GET /runs/{runId}` about once a second. No push channel. | A synchronous `POST` (it would hold a request for minutes); server-sent events. |
| 26 | **SETTLED by the owner. Cancel before start only.** `DELETE` of a `queued` run is 204 and the run never starts; `DELETE` of a `running` run, or of a project that has one, is 409 `run.in_progress`. The worker's claim and the delete are atomic. A restart turns active runs into `failed` (`core.run_failed`, `interrupted`). Work is bounded by the ingestion limits, an overall ingestion wall-clock budget (property `shipcheck.ingest.timeout`, 30 minutes, failing the run with `core.run_failed` and `cause` `timeout`) and the module time budget; the causes of `core.run_failed` are `interrupted`, `input_unavailable` (the worker's re-check of the input failed), `internal`, `timeout` and `no_space`. A cancel endpoint for a running run stays a later additive change. | `POST /runs/{runId}/cancel` now (the worker needs cooperative stop points anyway, for shutdown); 409 for every active run, a `queued` one included. |
| 27 | **Lists:** `limit` and `offset` with `total` (default 50, max 200), closed `sort` sets with a total order, repeated filter parameters, unknown query parameters ignored. | Cursor paging; rejecting unknown parameters. |
| 28 | **Status codes:** 400 for syntax and schema errors of the body and of the query; 404 for a missing resource; 409 for a state conflict; 422 only for a valid request whose local input is unusable. The order is fixed (Check order). Query violations use `field` `/query/<name>`. | 422 for all validation (rejected in row 7). |
| 29 | **Violation codes:** `validation.invalid_value`, `validation.out_of_range` (`min`, `max`), `validation.invalid_path`, `validation.invalid_characters` are new; `validation.required` is now used; `expected` gains `integer`. | Reuse `validation.empty` and `validation.invalid_type` for these cases. |
| 30 | **Project:** a name only (1 to 120 code points, not unique), no rename, no description, no engine hint. The name rejects only bidirectional controls and the categories Cc, Zl, Zp, Cs and Co, so the zero width joiner and non-joiner stay valid; the UI shows it in a bidi isolate. | Unique names; `PATCH /projects/{projectId}`; reject every format character (breaks Persian, Indic and emoji names). |
| 31 | **Idempotency:** none beyond HTTP semantics. `POST` is not idempotent, a second `DELETE` is a 404. | An `Idempotency-Key` header with a server-side store. |
| 32 | **Finding shape:** `code`, `params`, one severity of five (`critical` to `info`) that is deterministic, `location` (`path`, `line`), `evidence.excerpt` (500 characters), no timestamp, the file path never a param. An AI severity or report is a later, separate member. | Free-form `details`; severity per code only. |
| 33 | **Module `core`:** owns seven codes (`files_limit_exceeded`, `bytes_limit_exceeded`, `entry_skipped`, `input_empty`, `run_failed`, `module_failed`, `findings_truncated`); a module's codes start with its id; `core` is listed by `GET /modules` and is the first entry of every run's `modules`. | Ingestion findings under a separate `ingest` namespace owned by no module. |
| 34 | **Findings are capped** at 1000 per code per run, with one `core.findings_truncated` marker. | No cap; a cap per run. |
| 35 | **SETTLED by the owner. Per-entry limits skip the entry; only aggregate limits stop the ingestion.** The per-entry limits (path length, depth, entry size, compression ratio) skip that entry with `core.entry_skipped` (reasons `path_too_long`, `too_deep`, `too_large`, `ratio_exceeded`), and the modules still run. The aggregate limits (entries, bytes written) stop the ingestion, keep the artifacts read so far, mark the input incomplete (the other modules are `skipped`) and leave the run `completed` with `core.files_limit_exceeded` or `core.bytes_limit_exceeded`. | A limit of either kind fails the run; every limit stops the ingestion; analyze the partial inventory. |
| 36 | **SETTLED by the owner. Limits are backend configuration properties, not environment variables**, the ratio threshold (64 MiB) included, so tests stay fast. Proposed numbers (the table in Ingestion): 200000 entries, depth 64, path 1024 characters, 20 GiB written, 8 GiB per entry, ratio 200 once an entry passes 64 MiB; a folder has only the entries, path and depth limits. A free-space guard before extraction (declared sizes plus a 1 GiB reserve) fails the run with `core.run_failed` and `cause` `no_space`. **Drafting consequence, for the owner to confirm:** one `core.limit_exceeded` with the unit as an optional param cannot be rendered, because `docs/i18n.md` fails a message that uses an argument with no value and gives a `select` the label instead of the raw value; so the aggregate limit is two codes, each with one always-present param (`maxFiles`, `maxBytes`), and the truncation marker's `max` is `keptPerCode`. | Other numbers; limits that depend on free disk space; one `core.limit_exceeded` with `maxFiles` and `maxBytes` both optional and a message that shows neither number; one code with a `limit` enum and `max` (the first draft; its message cannot select on the enum). |
| 37 | **Artifacts** carry a path and a size only: no hash and no classification in 0.2. A module that needs them (B7 for its manifest) adds them by a minor version. | SHA-256 of every file at ingestion; a `role` per artifact. |
| 38 | **Modules:** `GET /modules` is read-only; modules are compiled in and no plugin is loaded from disk; every `ready` module runs on every run; the engine is detected automatically and `Run.engine` is an open string; only the `generic` adapter ships with B3. No enable, disable, per-run choice or engine override in 0.2 (0.4: a per-run list of modules, `moduleIds`, decision IS-2 of `docs/input-sequence.md` and row 58 below; still no enable or disable). | Toggle (`PATCH /modules/{moduleId}`); engine override on `POST`. |
| 39 | **CORS:** the preflight answers `Access-Control-Allow-Methods: GET, POST, PATCH, DELETE, OPTIONS`; `Location` is not exposed, clients read the body. | Expose `Location`; allow per-request methods. |
| 40 | **Settings (B6). SETTLED by the owner on the key.** The 0.1.1 shapes are implemented unchanged, with two rules of behavior: (a) changing `ai.baseUrl` (a different string, `null` included) clears the stored key unless the same request sets `ai.apiKey`, and the cleared key counts for `settings.ai_incomplete`; (b) `apiKeyConfigured` comes from a flag stored with the settings in the database, so `GET /settings` never touches the key store, and a key store failure shows only when a key is used or written (`server.internal`, nothing saved). B6 stores the key with a secret store of the operating system where a library allows it, chosen after a spike that reports the license of the library and of every transitive dependency (candidates such as JNA and a D-Bus binding are LGPL or dual-licensed, which `AGENTS.md` allows only with approval in `DECISIONS.md`) and records the choice in `docs/testing.md`; otherwise in a protected local file under `SHIPCHECK_DATA_DIR`. Wording that must not be overstated: `SECURITY.md` line 62 says "encrypted with the operating system's keystore where available"; B6 amends it to what the code and the tests prove, and says plainly that the fallback file protects against other users and offline copies of the disk, not against a process of the same user. No new error code. A "test the AI connection" endpoint and a preview of "what will be sent" (`SECURITY.md`, AI) belong to B9, the first task that sends anything, as additive changes. | Refuse to store a key without a keystore (new code `settings.key_store_unavailable`); keep the key in memory for the session; clear the key only when the origin (scheme, host, port) changes rather than on any change of the string. |
| 41 | **B12:** no change to the REST contract. This file only mentions `SHIPCHECK_DATA_DIR`; the lifecycle (stdin lifeline, exit 69, orphan PostgreSQL) stays in `docs/desktop.md` and `DECISIONS.md` #25. | Document the lifecycle here too. |
| 42 | **Retention:** none. Projects and runs stay until the user deletes them. | Keep only the last N runs per project. |
| 43 | **Name rules follow the source.** For a zip, rules 1 to 4 of the entry names apply (absolute, `..`, Windows-invalid or reserved names, case and Unicode collisions), and symbolic-link and special Unix modes are skipped. For a folder they do not apply: a legal Linux name such as `a:b.txt`, or `Foo.png` beside `foo.png`, is never skipped, and rules 1 and 2 cannot occur in a listing. Zip names are UTF-8 with a CP437 fallback; a charset never makes a zip unreadable. B4 may use Apache Commons Compress (Apache-2.0) for the flag bits. | The same rules for folders (skips legal Linux names, and a game with `Foo.png` and `foo.png` is a real case); fail the zip on an undecodable name. |
| 44 | **Work folder:** the property `shipcheck.work-dir`, default a subfolder of the operating system's temporary directory (not the roaming `SHIPCHECK_DATA_DIR`), created owner-only; the Docker development environment points it at the backend work volume; the cleanup of leftover folders at start runs in the background after readiness. | A folder below `SHIPCHECK_DATA_DIR` (backed up and synchronized, so a 20 GiB extraction would be); cleanup before readiness (delays the start by the size of the leftovers). |
| 45 | **`core.entry_skipped` path:** the entry name as found (sanitized, cut at 1024), the one finding path that need not be a valid inventory path because the entry is not in the inventory and the core, not a module sink, builds it; `null` for `absolute_path` and `path_traversal`, so an absolute or `..` form is never stored. | Always the name as found, `..` included (the first draft); always `null` (loses which entry). |
| 46 | **Untrusted text is rendered in a bidi isolate.** The backend replaces Cc controls in every file-derived string (path, excerpt, string params) and leaves bidi controls alone, because they can be legitimate; the UI isolates each such text. | The backend strips or rejects bidi controls in file-derived text (alters names and excerpts, which are evidence). |
| 47 | **B5 and B6 order:** B5 defines an `AiConfigProvider` port with a fake implementation for its tests; B6 binds the real one (settings and key store). The two tasks need no common time. | Run B6 first; let B5 read the settings tables directly. |
| 48 | **Version 0.3.0 (minor), published whole**, implemented in B7 (result channel, `build_integrity`, nine codes), B8 (four codes) and B9 (three AI operations) behind pending sets in the contract tests. | 0.2.4 per task; three small minors. |
| 49 | **The module result is a generic endpoint** with a `schema`-discriminated document; B10 reuses it. | A Build Integrity specific endpoint; the diff as findings only. |
| 50 | **The AI report is on demand, asynchronous** (202 and polling), queued and previewable; the F3 view shows totals, per-group counts and findings, not a table of every file (`docs/manifest.md`, BI-9). | Synchronous `POST`; an automatic report at the end of every run; a per-file status table now. |
| 51 | **The preview returns the English `instruction` and `systemMessage` as data**; the convention "no display text" names the three exceptions, with a test that the preview equals what is sent. | Return only `instructionId` and facts. |
| 52 | **AI unavailable at `POST` is a 409** (`ai.not_available`, `reason`); a failing call is a `failed` report. | Always 202 and a `failed` report. |
| 53 | **No `input.*` or `validation.*` code is added**; a bad manifest is a finding. | `input.manifestPath` (additive later). |
| 54 | **No endpoint to delete a report**; a delete of the run cancels a pending one. | `DELETE .../ai-report`; `run.in_progress` while a report is pending. |
| 55 | **A running module is `409 module_run.in_progress`**; a malformed or unknown `moduleId` is `404 module_run.not_found`. | A running module is a 404. |
| 56 | **Version 0.4.0 (minor), published whole** (A1), implemented in B10 (the merge, `moduleIds`, the module, three codes) and B11 (seven codes, statistics, AI summary) behind pending sets in the contract tests. | 0.3.1 per task; two small minors. |
| 57 | **No new operation** (A2): the result and the AI summary reuse the generic operations of 0.3.0 by module id. | A module-specific endpoint; a paged series endpoint now. |
| 58 | **`moduleIds` is a positive list** (A3, accepted 2026-12-15): validated with the existing violation codes, stored on the run for the worker, not echoed in `Run`; `ParamExpectedType` gains `array`. | A list of modules to leave out; an echo in `Run`; a new violation code for an unknown module; `422 module.not_found`. |
| 59 | **A malformed, `core`, unknown or repeated module id is `400 validation.invalid_value` at the item** (A4), as a malformed `moduleId` filter is today. | `404`; ignore an unknown id. |
| 60 | **Twenty-five new params**, each with one meaning and the limit in force beside every measured value; no array and no float param (A5). | Fewer params; a shared generic `name` param (breaks rule 1). |
| 61 | **Permille values are integers 0 to 1000**; the frontend decides how to show a percentage (A6). | A percentage with decimals (a float); a rounded `Percent` suffix. |
