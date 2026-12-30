# AGENTS.md – ShipCheck

Rules for every agent working on this repository, and how several agents work on it in parallel.

## Objective

Modular desktop application (Electron + Angular + local Quarkus) for indie game QA. Name: **ShipCheck**. MIT license. Product details in `docs/SPEC.md`; phases in `ROADMAP.md`.

## Principles

- Modularity: a core plus pluggable analyzer modules.
- Deterministic rules first; AI only for natural language, always optional.
- Tests are required for every behavior change.
- Desktop-first and local: the backend listens only on localhost.

## Skills

Installed at project level in `.claude/skills/`, pinned by commit in `skills-lock.json` (restore with `npx skills install`). The skill runs only in Claude Code; product code still runs only in Docker.

| Area | Skill | Source | Lanes |
| --- | --- | --- | --- |
| Quarkus (REST, CDI; the skill's Panache parts do not apply, `DECISIONS.md` #29) | `quarkus-patterns` | affaan-m/ecc | B |
| Quarkus testing (JUnit 5, REST Assured, JaCoCo) | `quarkus-tdd` | affaan-m/ecc | B |
| Quarkus hardening (validation, CORS, headers, CVE scan) | `quarkus-security` | affaan-m/ecc | B |
| Modern Angular (signals, components, testing) | `angular-developer` | angular/angular (official) | F |
| Electron + packaging | `electron-development` | Mindrally/skills | D |
| Relational modeling | `postgresql-table-design` | wshobson/agents | B |
| E2E, Electron and accessibility tests | `playwright-best-practices` | currents-dev | X, F, D |

Skills are guidance, below this file in precedence. ShipCheck is a single-user local app: ignore their Apache Camel, messaging, JWT/OIDC, roles, Vault and cloud-native parts; authentication here is the per-session token of `SECURITY.md`.

## Precedence

1. The current request from the project owner.
2. `DECISIONS.md`.
3. This file.
4. `docs/SPEC.md` and `ROADMAP.md`.

## Repository layout (monorepo, one lane per folder)

```text
backend/    Quarkus (REST, JDBC, RestClient), migrations, analyzer modules        lane B
frontend/   Angular UI                                                           lane F
desktop/    Electron shell, backend lifecycle, electron-builder packaging        lane D
infra/      Docker Compose, root Makefile targets, CI workflows, fixtures env    lane X
exporters/  engine exporters: Godot and Unity plugins that write the module inputs   lane E
docs/       SPEC, candidate modules, contracts (api.md, module-interface.md, ...)  owned per contract
logos/      brand assets, read-only; D3 takes the app icon from here                 no lane
site/       OUT OF SCOPE: a sample page only, not part of this project               no lane
```

**`site/` is not built in this project.** It is a throwaway sample. No task, lane or agent reads, edits, builds, tests, lints or reviews it, and no search includes it. Reading it is blocked in `.claude/settings.json`. If a request seems to need it, stop and ask.

Root files (`README.md`, `CHANGELOG.md`, `ROADMAP.md`, `SECURITY.md`, `AGENTS.md`, `DECISIONS.md`) are edited by the coordinator, or by an implementer only for the lines its own task requires (CHANGELOG entry, ROADMAP checkbox).

## Roles

| Role | How many | Does | Does not |
| --- | --- | --- | --- |
| Coordinator (main session) | 1 | Assigns tasks, checks dependencies, takes questions to the owner, updates `DECISIONS.md`, verifies integration, closes the wave | Write product code |
| Implementer | at most 1 per lane | One task at a time, only inside its lane folder (`backend-implementer`, `frontend-implementer`, `desktop-implementer`, `infra-implementer`, `exporters-implementer`) | Edit another lane or a contract it does not own; commit |
| Reviewer | 1 per finished task | Checks the diff against the acceptance criteria and this file (`.claude/agents/reviewer.md`) | Change files |

- Subagents in `.claude/agents/` load directly from this folder: one implementer per lane (Sonnet, preloaded with the lane's skills), `explorer` (find code), `test-runner` (run tests, summarize failures), `reviewer` (review the diff). The coordinator delegates a task with the "Delegation template" to the implementer of that lane, never to a generic agent.
- No `git worktree`: lanes share one working tree and one Compose project. Lanes never touch each other's folders, so parallel work does not conflict.
- Commits are made by the coordinator, one per task, after review, on branch `dev` (`DECISIONS.md` #19), so parallel lanes never race on the index. Implementers do not run `git add` or `git commit`.

## Contracts

A contract has one owner. Consumers read it (read-only) and **never invent** what is missing.

| Contract | Owner | Where | Consumers | Ready at |
| --- | --- | --- | --- | --- |
| REST API (OpenAPI 3.1) | backend | `docs/api.md` + `docs/api.openapi.yaml` (one version) | frontend, desktop | B1 (0.1), then each wave that adds endpoints |
| Analyzer module interface | backend | `docs/module-interface.md` | backend modules | B3 |
| Build manifest format | backend | `docs/manifest.md` | backend, fixtures | B7, approved by the owner |
| Input sequence format | backend | `docs/input-sequence.md` | backend, frontend | B10, approved by the owner |
| Desktop ↔ backend lifecycle (port, health, shutdown) | desktop | `docs/desktop.md` | backend, infra, frontend (preload API) | D1 |
| i18n (locales, key naming, locale files, finding/error codes → text, adding a language) | frontend | `docs/i18n.md` | backend (codes), desktop (menus), infra (test mount) | F1, approved 2026-12-15 (`DECISIONS.md` "Approvals") |
| Engine exporters (what each plugin writes, settings, testing, distribution) | exporters | `docs/exporters.md` | infra (Makefile entry, workflow, round trip, release assets) | B31, approved 2026-12-19 (`DECISIONS.md` #51-#54) |
| Environment variables and ports | each lane | `.env.example` (root) + lane README | infra | with each lane's base task |

Change to an approved contract: the implementer **stops** and tells the coordinator, who asks the owner. Only the contract owner edits it; a change bumps its version and the coordinator opens follow-up tasks for consumers.

## Tasks

| ID | Lane | Task | Roadmap |
| --- | --- | --- | --- |
| X0 | infra | Folder skeleton, `.env.example`, root `Makefile`, Compose project `shipcheck` with PostgreSQL (internal only), `actionlint` via Docker, `VERSION` file (`0.1.0.0`) and `make version` (git repository, `.gitignore` and `CONTRIBUTING.md` already exist) | Phase 0 |
| B1 | backend | `docs/api.md` 0.1: health, version, settings; error format with stable codes and parameters, no display text (draft shown to the owner before approval) | Phase 0 |
| B2 | backend | Quarkus base in Docker (JDK 27.0.1.1, Maven), health checks, DB connection, migrations, `make test-backend`; the four environment variables (`DECISIONS.md` #23) and the desktop-profile rules of #25 point 7 (exit 78 before serving any request, mandatory `SHIPCHECK_PORT`, exact origin `app://shipcheck`, SIGTERM within the grace period, `Cache-Control: no-store`); `licenses` target (#24) | Phase 0 |
| F1 | frontend | Angular base in Docker, Tailwind CSS with the theme from `logos/cores.css`, Font Awesome Free (`fas fa-*`) and AOS bundled locally, i18n foundation (`docs/i18n.md`, `en` and `pt-BR`, runtime switch, missing-key check), API client typed from `docs/api.openapi.yaml`, mocked API, `make test-frontend`; production build in `frontend/dist/shipcheck/browser/` that passes the strict CSP of `docs/desktop.md`, starter menu, dialog, backend, startup and `fallback.backend` keys in `en` and `pt-BR` (the `startup.*` keys are used literally by the backend status screen, so they need no allow-list entry), dev proxy with the token, optional `build` and `licenses` targets in `frontend/Makefile` (`DECISIONS.md` #24, #25) | Phase 0 |
| D1 | desktop | Electron shell loading the Angular build, `docs/desktop.md`, menus from the i18n locale files, headless tests (xvfb) in Docker, `make test-desktop`; desktop-owned bootstrap catalogue `desktop/locales/` with a parity test, `make -C frontend build` mounted read-only into the test container and copied inside it (the host copy into a git-ignored `desktop/renderer` is D3's, for packaging), `licenses` target (`DECISIONS.md` #24, #25) | Phase 0 |
| X1 | infra | CI workflow per lane (path filters), validated with `actionlint`; license check (no GPL/AGPL) and `make notices` → `THIRD_PARTY_NOTICES.md` | Phase 0 |
| X5 | infra | `.gitattributes`: LF in repository and working tree, CRLF only for Windows scripts, binaries marked; working tree converted to LF (`DECISIONS.md` #20) | Phase 0 |
| X6 | infra | Security scanners: `make security` (dependency audit, secret scan, static analysis) over the lane lockfiles once they exist, run in CI; moves the matching items of `SECURITY.md` "Supply chain" to "What is proved" | Phase 1 |
| B3 | backend | Base data model (project, analysis run, artifact, finding, module) + module interface with per-engine adapters in `docs/module-interface.md`; findings carry code + parameters; the `FindingCode` enum and its param naming rules are published in `docs/api.openapi.yaml` (contract bump, `docs/i18n.md`) | Phase 1 |
| B4a | backend | Generic ingestion core: plain folders and zip into an analysis run's inventory (hardened zip reader, extraction, limits, causes, memory bounds); `docs/api.md` 0.2.1 clarifications; no endpoint, no worker | Phase 1 |
| B4b | backend | Run worker (queued, running, completed or failed), recovery of interrupted runs at start, `POST /projects/{id}/runs` with the `input.*` errors, cancellation, the dev work volume | Phase 1 |
| B5 | backend | `AiAnalysisService` + RestClient (OpenAI-compatible chat completions: base URL, model, user's key; answer in the UI language), can be disabled, fake client in tests | Phase 1 |
| B6 | backend | Local settings (AI on/off, base URL, model, key stored locally, never logged; UI language) | Phase 1 |
| B12 | backend | `desktop` profile: start/stop embedded PostgreSQL (bundled binaries, free port on 127.0.0.1, app-data folder, generated credentials, migrations on start); port and token from environment; stdin EOF as the stop request, exit 69 on database failure, a live orphan PostgreSQL stopped or refused, `SHIPCHECK_DATA_DIR` (`DECISIONS.md` #25 point 7) | Phase 1 |
| F2 | frontend | Base UI: projects, runs, findings list, settings | Phase 1 |
| D2 | desktop | Start/stop the backend from Electron, wait for health (two-phase), clean shutdown; the lifecycle checks CP4, CP10 and CP17-21 of `docs/desktop.md` against a fake backend in the desktop container (`DECISIONS.md` #25 point 5); registers the generated token with the logger (`Logger.addSecret`) and emits `starting` on every restart | Phase 1 |
| D2b | desktop | Headless `external` entry for the integrated stack: `make -C desktop external` runs the real Electron under Xvfb in the stack's Compose network and exits 0 only when the shell is `ready` and the page's own health call from `app://shipcheck` got 200 (CP5 and CP7 with the real UI); distinct exit codes name the reason, the token is never printed; `docs/desktop.md` 0.1.3. X2 stage 2 wires it to the real backend | Phase 1 |
| X2 | infra | Integrated environment: `make up`, `make smoke`, `make down`; includes `backend/docker-compose.backend.yml` and fails early when `SHIPCHECK_SESSION_TOKEN` is unset; the Electron `external` run (`docs/desktop.md`) | Phase 1 |
| B7 | backend | Build Integrity: `docs/manifest.md` 0.1.0 + manifest discovery, parse, per-file status and unexpected files; the module result channel (`docs/module-interface.md` 0.1.4: `context.results()`, `skippedEntries()`) with `GET .../result` and its migration; merges REST 0.3.0 into `docs/api.md` + `docs/api.openapi.yaml` behind pending sets (draft merged into `docs/api.md`) | Phase 2 |
| B8 | backend | Build Integrity: deterministic rules (SHA-256 hashing with budget and time limit, broken references) | Phase 2 |
| B9 | backend | Build Integrity: AI report (on demand, previewed, asynchronous, plain text): `ai_report` storage, queue worker, preview method in the `ai` package, enrichment SPI, the AI report endpoints | Phase 2 |
| F3 | frontend | Build Integrity UI: totals, per-group status counts and findings (not a table of every expected file, `docs/manifest.md` BI-9), AI report with preview; picker wired into the new-run form after D4 (committed) | Phase 2 |
| X3 | infra | Sample builds (complete and broken, generated by script from `docs/manifest.md` 8) + smoke of the full Build Integrity flow | Phase 2 |
| D4 | desktop | Native folder and zip picker: `pickFolder` and `pickFile` added to the preload allowlist (amends `docs/desktop.md`, which the owner approves: the frozen API grows from six to eight members), IPC handlers with the sender check, system dialog with labels from the locale files, only the chosen path returned to the renderer; tests in the desktop container | Phase 2 |
| B10 | backend | Input Sequence: `docs/input-sequence.md` 0.1.0 + REST 0.4.0 (merged into `docs/api.md` behind pending sets) + `docs/module-interface.md` 0.1.6 + optional `moduleIds` on `POST .../runs` (core, REST, migration; settles BI-12) + discovery, strict parse and structure findings (3 of the 10 codes) and the nullable result | Phase 3 |
| B11 | backend | Input Sequence: rules (dead zone, axis consistency, response) + AI summary | Phase 3 |
| F4 | frontend | Input Sequence: timeline and curve charts; module choice (`moduleIds`) in the new-run form; client regenerated for REST 0.4.0 and the frontend text rows of `docs/api.md` 0.4.0 | Phase 3 |
| D3 | desktop | Packaging with electron-builder in Docker: Linux (AppImage, deb) and Windows (NSIS) with jlink'd JRE 27, backend fast-jar and embedded PostgreSQL binaries; unsigned, no auto-update, SHA-256 checksums; version from `VERSION`; the package ships Electron's `LICENSES.chromium.html` and credits Chromium and its bundled components in `THIRD_PARTY_NOTICES.md` | Phase 4 |
| X4 | infra | Release workflow (tag → installers) | Phase 4 |
| F5 | frontend | UX polish and accessibility pass | Phase 4 |
| F6 | frontend | Byte sizes below 1 KB read "119 bytes", not "119 byte", in `en` and `pt-BR` (seen in the X8 run) | Phase 4 |
| F7 | frontend | A page status message (for example "Preview open…" of the AI report preview) no longer survives navigation to another page (found by the X9 ui-tester) | Phase 4 |
| F8 | frontend | Five more UI languages: `es`, `ja`, `ko`, `zh-CN` and `zh-TW` (locale files, manifest entries, `docs/i18n.md` Tags table; `docs/i18n.md` "Adding a language"); module names follow pt-BR; the zh tag-resolution limitation documented | Phase 4 |
| D5 | desktop | Windows smoke of the NSIS installer: `desktop/scripts/smoke-windows.ps1` (Windows PowerShell 5.1) installs per-user into its own work folder, checks the layout, runs the bundled backend and the real `ShipCheck.exe` against the API, checks loopback-only listening and a clean stop and uninstall; refuses to run beside an existing install | Phase 4 |
| D6 | desktop | The Linux `.deb` declares the ALSA library (`libasound2t64 \| libasound2`): on a clean Ubuntu 24.04 the app failed with `libasound.so.2` missing (found by hand in a WSL2 VM); unit test pins the exact Depends and Recommends, the packaging check reads them back from the built `.deb` | Phase 4 |
| D7 | desktop | The desktop bootstrap catalogue `desktop/locales/` gains `es`, `ja`, `ko`, `zh-CN` and `zh-TW` (`dialog.fatal.*`, `docs/i18n.md` step 6); the parity test covers every file and a functional test proves every tag of the built frontend manifest has its file; `docs/desktop.md` 0.2.4 | Phase 4 |
| X7 | infra | A `windows-2025` job that runs the D5 smoke against the NSIS installer of the Linux packaging job (release and on demand), logs uploaded on failure | Phase 4 |
| X11 | infra | The Security workflow no longer fails on the D6 Debian package names: `infra/security/gitleaks.toml` allows `regexTarget = "match"` (the whole rule match, exact, anchored, at least 16 characters, one exact file) as the only alternative to the secret target; three such allowlists hide `libsecret-1-0', 'libasound2t64 `; the selftest plants each match beside a different secret | Phase 4 |
| X11b | infra | The X11 documentation lines of `AGENTS.md` and `CHANGELOG.md` quote the same Debian package text and are allowlisted the same way (`regexTarget = "match"`, one exact file each), so the tree and history scans report nothing | Phase 4 |
| X12 | infra | The e2e language switch (test 91) goes through every language of the frontend build's `locales/index.json` (read from the build, not listed in the test): `html[lang]`, the projects and settings headings and the header links against each locale file, one screenshot per language, back to English | Phase 4 |
| X13 | infra | `infra/README.md` says the e2e runs on GitHub (X10); a test fails when the e2e spec lists languages instead of reading the build's manifest | Phase 4 |
| F9 | frontend | Script-aware tag resolution for Chinese: `zh-Hant`, `zh-HK`, `zh-MO` and `zh-Hant-*` resolve to `zh-TW`, `zh-Hans`, `zh-SG`, `zh-MY` and plain `zh` to `zh-CN`; `docs/i18n.md` 0.5.0 | Phase 4 |
| F10 | frontend | Translation review of `es`, `ja`, `ko`, `zh-CN` and `zh-TW` by a reviewer per language: wrong terms, unnatural phrasing and inconsistent module names fixed in the locale files | Phase 4 |
| D8 | desktop | The desktop resolver (`desktop/src/main/i18n/tags.ts`) follows the script-aware step for Chinese of `docs/i18n.md` 0.5.0, so the menus and the fatal dialog pick the same language as the page | Phase 4 |
| D9 | desktop | The Windows package turns on the Electron fuse `EnableEmbeddedAsarIntegrityValidation` (hash of the `app.asar` header embedded in `ShipCheck.exe`); the packaging check reads it back; Linux stays off (not supported by Electron) | Phase 4 |
| D10 | desktop | `make -C desktop package` rebuilds the backend package image from the current `backend/` (a cached no-op when unchanged) instead of reusing a stale one, and `package-check` fails when the backend jar in a package does not carry the version of `VERSION` (a local 0.3.0.0 installer shipped a 0.1.0.0 backend from an old image) | Phase 4 |
| B13 | backend | Performance Budget: `docs/performance-budget.md` 0.1.0 draft (capture file format, budget definition, deterministic rules, findings, result document, AI summary, limits, samples, decisions for the owner), shown to the owner before any code; module 3 of `docs/modules.md` | Phase 5 |
| B14 | backend | Performance Budget, format and parse (`docs/performance-budget.md` section 11 "P1"): the document's status set to approved; REST 0.5.0 merged into `docs/api.md` + `docs/api.openapi.yaml` (the eleven codes, param schemas, `PerformanceBudgetSummary` in `ModuleResult`); the module bean, discovery PB1, `selfCheck`, strict parse PB2 on `SafeJson`, model PB3, the four structure codes, the result document with statistics and `thresholds` `null`; golden, parser, hostile, memory, discovery and result-size tests | Phase 5 |
| B15 | backend | Performance Budget, rules and AI summary (P2 + P3): PB4 to PB8 and their seven codes and severities, the four properties, the statistics and `thresholds` of the result document, the sample captures as golden files (sizes and hashes into 8.2, the hand-worked numbers of section 8 confirmed or patched); the `ReportEnricher`, facts and instruction `performance_budget.report/1`, `aiReport` true | Phase 5 |
| B16 | backend | The SIGTERM acceptance test (`B2AcceptanceIT`, "stops within the grace and logs the stop") no longer flakes under load: it failed on GitHub CI (main, 815d5e8) and locally with "stopped in" missing from stdout; root cause found and fixed without loosening what it proves | Phase 5 |
| B17 | backend | A Performance Budget capture over 8 MiB inside a highly compressed zip (about 1000:1) was reported as `unreadable` with `core.entry_skipped` and `core.input_empty` instead of the `too_large` of `docs/performance-budget.md` 8.6 (found by X14 stage 2); root cause found, behavior and documents made to agree, regression test named after it | Phase 5 |
| B18 | backend | The memory test `InputSequenceMemoryTest` "an object of hundreds of thousands of unique names ... read and forgotten" no longer fails with `OutOfMemoryError` in its sized heap: it failed once on GitHub CI (main, 4df0420) while the same commit passed on dev; root cause found and fixed without raising the heap or weakening what it proves | Phase 5 |
| B19 | backend | Audio Cues: `docs/audio-cues.md` 0.1.0 draft (event log format, cue and visual event matching, the definition of an essential cue, deterministic rules, findings, result document, AI summary, limits, samples, decisions for the owner), shown to the owner before any code; module 2 of `docs/modules.md` | Phase 5 |
| B20 | backend | Audio Cues, format and parse (`docs/audio-cues.md` section 11 "A1"): the document's status set to approved; REST 0.6.0 merged into `docs/api.md` + `docs/api.openapi.yaml` (the eight codes, param schemas, `AudioCuesSummary` in `ModuleResult`); the module bean, discovery AC1, `selfCheck`, strict parse AC2 on `SafeJson`, model AC3, the three structure codes, the result document with statistics and `thresholds` `null`; golden, parser, hostile, memory, discovery and result-size tests | Phase 5 |
| B21 | backend | Audio Cues, rules and AI summary (A2 + A3): AC4 to AC7 and their five codes and severities, the two properties, the statistics, `timeline` and `thresholds` of the result document, the sample logs as golden files (sizes and hashes of 8.2 and the hand-worked numbers of 8.3 and 8.4 confirmed or patched); the `ReportEnricher`, facts and instruction `audio_cues.report/1`, `aiReport` true | Phase 5 |
| B22 | backend | UI Contrast: `docs/ui-contrast.md` 0.1.0 draft (input format, WCAG contrast and color-vision rules, findings, result document, AI summary, limits, samples, decisions for the owner), shown to the owner before any code; module 6 of `docs/modules.md` | Phase 5 |
| B23 | backend | Layout Stress: `docs/layout-stress.md` 0.1.0 draft (layout export format with element boxes per resolution, visibility, overflow and overlap rules, findings, result document, AI summary, limits, samples, decisions for the owner), shown to the owner before any code; module 7 of `docs/modules.md` | Phase 5 |
| B24 | backend | Session Stability: `docs/session-stability.md` 0.1.0 draft (long-session resource series format, growth and trend rules, findings, result document, AI summary, limits, samples, decisions for the owner; what it adds to the memory rules of Performance Budget), shown to the owner before any code; module 8 of `docs/modules.md` | Phase 5 |
| B31 | backend | Engine exporters: `docs/exporters.md` 0.1.0 draft (engine plugins that write the input files of every module from a game project or a play session: which engines and versions, what each exporter writes and how it maps to the approved formats, editor and runtime parts, where the code lives and which lane owns it, licences, how it is tested in Docker, versioning against the formats, distribution, security, decisions for the owner), shown to the owner before any code; phase 6 of `ROADMAP.md` | Phase 6 |
| B32 | backend | The acceptance tests no longer lose the port they picked: `BackendProcess.freePort()` takes a port of the kernel's ephemeral range, closes the socket and only then starts the backend, so another socket can take it first (`B2AcceptanceIT` failed once on GitHub CI, PR #53, run 52562636910 attempt 1, with `Port 41195 seems to be in use`); the cause fixed without a blind rerun of the test or a weaker assertion, regression test named after the bug | Phase 7 |
| F11 | frontend | Performance Budget UI (P4): client regenerated for REST 0.5.0; per-scene cards, the low-FPS heatmap from `lowFps.spans`, the frame-time timeline from `strip`, the budget beside each number, findings with first frame and time, the AI summary with its preview; texts of the new codes and params in every shipped locale | Phase 5 |
| F12 | frontend | The `project-page.spec.ts` test "sends the path without the quotes ... keeps asking until it ends" no longer flakes under load (it asserts a transient announcer message that the 5 ms poll can replace first); root cause fixed without weakening what it proves | Phase 5 |
| F13 | frontend | Audio Cues UI (A4): client regenerated for REST 0.6.0; per-cue cards with the counts, the timeline with the uncovered times highlighted, the window and direction beside each cue, findings with first occurrence and time, the AI summary with its preview; texts of the new codes and params in every shipped locale, module name translations reviewed per language | Phase 5 |
| F14 | frontend | Translation review of the Audio Cues texts of F13 in `es`, `ja`, `ko`, `zh-CN` and `zh-TW` by a reviewer per language (the `audio_cues.*`, `findings.audio_cues.*`, `values.log_problem.*` and module name keys), the same way as F10; the coordinator applies the same review to the Audio Cues section of the five translated READMEs | Phase 5 |
| X14 | infra | Performance Budget samples and end-to-end (P5): `make samples` writes `perf-complete`, `perf-broken` and the wrapped zip by script from section 8.2 (and the invalid documents of 8.6); the sample expectations, the smoke of the full flow, the e2e runs on the new samples with the expected codes and screenshots, the MCP scenario regenerated | Phase 5 |
| X15 | infra | Audio Cues samples and end-to-end (A5): `make samples` writes `audio-complete`, `audio-broken` and the wrapped zip by script from section 8.2 (and the invalid documents of 8.6); the sample expectations, the smoke of the full flow, the e2e runs on the new samples with the expected codes and screenshots, the MCP scenario regenerated | Phase 5 |
| B25 | backend | UI Contrast, format and parse (`docs/ui-contrast.md` section 11 "U1"): the document's status set to approved; REST 0.7.0 merged into `docs/api.md` + `docs/api.openapi.yaml` (every code of the module, param schemas, the summary schema in `ModuleResult`); the module bean, discovery, `selfCheck`, strict parse on `SafeJson`, model, the structure codes, the result document with the rule statistics `null`; golden, parser, hostile, memory, discovery and result-size tests | Phase 5 |
| B26 | backend | UI Contrast, rules and AI summary (U2 + U3): the WCAG contrast rules, the colour-vision collapse and the truncation marker, their codes and severities, the properties, the statistics and `thresholds` of the result document, the sample files as golden files (sizes and hashes of 8.2 and the hand-worked numbers of section 8 confirmed or patched); the `ReportEnricher`, facts and instruction `ui_contrast.report/1`, `aiReport` true | Phase 5 |
| F15 | frontend | UI Contrast UI (U4): client regenerated for REST 0.7.0; per-screen cards with each element beside the required ratio, the colour-vision simulation swatches from the result document (never recomputed), "not judged" for null statistics, findings with their place, the AI summary with its preview; texts of the new codes and params in every shipped locale, module name translations reviewed per language | Phase 5 |
| X16 | infra | UI Contrast samples and end-to-end (U5): stage 1 `make samples` writes the samples of section 8.2 by script (complete and broken exports, the wrapped zip and the invalid and hostile documents of 8.6) with their expectations; stage 2 the smoke of the full flow, the e2e runs on the new samples with the expected codes and screenshots, the MCP scenario regenerated, the document in the infra and e2e path filters | Phase 5 |
| B27 | backend | Layout Stress, format and parse (`docs/layout-stress.md` section 11 "L1"): the document's status set to approved; REST 0.8.0 merged into `docs/api.md` + `docs/api.openapi.yaml` (every code of the module, param schemas, the summary schema in `ModuleResult`); the module bean, discovery, `selfCheck`, strict parse on `SafeJson`, model, the structure codes, the result document with the rule statistics `null`; golden, parser, hostile, memory, discovery and result-size tests | Phase 5 |
| B28 | backend | Layout Stress, rules and AI summary (L2 + L3): the position, clip, overlap, target-size and text-overflow rules and the truncation marker, their codes and severities, the properties, the statistics and `thresholds` of the result document, the sample files as golden files (sizes and hashes of 8.2 and the hand-worked numbers of section 8 confirmed or patched); the `ReportEnricher`, facts and instruction `layout_stress.report/1`, `aiReport` true | Phase 5 |
| F16 | frontend | Layout Stress UI (L4): client regenerated for REST 0.8.0; per-layout cards with the viewport, the safe area and the failing elements drawn to scale, the rule counts, "not judged" for null statistics, findings with their place, the AI summary with its preview; texts of the new codes and params in every shipped locale, module name translations reviewed per language | Phase 5 |
| X17 | infra | Layout Stress samples and end-to-end (L5): stage 1 `make samples` writes the samples of section 8.2 by script (complete and broken layouts, the wrapped zip and the invalid and hostile documents of 8.6) with their expectations; stage 2 the smoke of the full flow, the e2e runs on the new samples with the expected codes and screenshots, the MCP scenario regenerated, the document in the infra and e2e path filters | Phase 5 |
| B29 | backend | Session Stability, format and parse (`docs/session-stability.md` section 11 "S1"): the document's status set to approved; REST 0.9.0 merged into `docs/api.md` + `docs/api.openapi.yaml` (every code of the module, param schemas, the summary schema in `ModuleResult`); the module bean, discovery, `selfCheck`, strict parse on `SafeJson`, model, the structure codes, the result document with the rule statistics `null`; golden, parser, hostile, memory, discovery and result-size tests | Phase 5 |
| B30 | backend | Session Stability, rules and AI summary (S2 + S3): the binned Theil-Sen growth, step removal, plateau and recovery, gap and evidence rules, their codes and severities, the properties, the statistics and `thresholds` of the result document, the sample files as golden files (sizes and hashes of 8.2 and the hand-worked numbers of section 8 confirmed or patched); the `ReportEnricher`, facts and instruction `session_stability.report/1`, `aiReport` true | Phase 5 |
| F17 | frontend | Session Stability UI (S4): client regenerated for REST 0.9.0; per-resource cards with the growth rate beside its limit, the 32-slot trend series, steps and gaps marked, "not judged" for null statistics, findings with their place, the AI summary with its preview; texts of the new codes and params in every shipped locale, module name translations reviewed per language | Phase 5 |
| X18 | infra | Session Stability samples and end-to-end (S5): stage 1 `make samples` writes the samples of section 8.2 by script (complete and broken session logs, the wrapped zip and the invalid and hostile documents of 8.6) with their expectations; stage 2 the smoke of the full flow, the e2e runs on the new samples with the expected codes and screenshots, the MCP scenario regenerated, the document in the infra and e2e path filters | Phase 5 |
| F18 | frontend | Translation review of the UI Contrast, Layout Stress and Session Stability texts of F15, F16 and F17 in `es`, `ja`, `ko`, `zh-CN` and `zh-TW` by a reviewer per language (the `ui_contrast.*`, `layout_stress.*`, `session_stability.*`, `findings.<module>.*`, value and module name keys those tasks added), the same way as F14; the coordinator applies the same review to the sections of the five translated READMEs for these modules | Phase 5 |
| X19 | infra | The lane `exporters` in the root `Makefile` list (`DECISIONS.md` #51), `.github/workflows/exporters.yml` (path filters `exporters/**` and the seven format documents, `actionlint`), pinned by the workflow tests; `.env.example` and the lane README entries if any. No product code | Phase 6 |
| E1 | exporters | Lane base (`docs/exporters.md` section 11): the document's status set to approved; `exporters/Makefile` (`test`, `version`, `licenses` printing an empty inventory), the pinned Godot image, the conformance vectors (the samples of each section 8.2; the SHA-256 pin test covers the six module formats, the manifest is compared as parsed content), the GDScript model, validator, canonical writer and file sink for all seven formats, unit tests, README; `docs/testing.md` "Tools" lines; the coverage tool settled (`DECISIONS.md` #52) | Phase 6 |
| E2 | exporters | Godot runtime session core (start, stop, command-line switch, bounded buffers, spool, rollover, the release-build guard), the limit and memory tests with a synthetic session; Performance capture on top of it (frame sampler, scene markers from a table, the budget copy) | Phase 6 |
| E3 | exporters | Godot build manifest: the settings, the walk and hashing, the export hook or the command (to be checked), tests on a fixture build folder | Phase 6 |
| E4 | exporters | Godot session stability and input sequence (the timer and counters; the event capture, the `applied` mapping), tests with synthetic events and a synthetic clock | Phase 6 |
| E5 | exporters | Godot audio cues (the cue and visual calls, the catalogue table, the direction helper, quiet-point rollover) | Phase 6 |
| E6 | exporters | Godot UI contrast and layout stress (the editor plugin and the headless command, the marks and the class table of EX-7, the omission reporting, the resolution matrix); the headless layout check of `docs/exporters.md` 3.2 first, stop and ask if it does not work | Phase 6 |
| E7 | exporters | Godot fixture project with intentional defects and its expectations (the input of X20), the plugin packaged as `shipcheck-godot-<version>.zip`, the README for developers (install, settings, limits, what is not proved) | Phase 6 |
| X20 | infra | Exporter round trip: the fixture's output written to the stack's samples volume and `make smoke-exporters` (the `infra/scripts/smoke_*.py` pattern) runs each module on it and compares findings and result documents with the fixture's expectations; the e2e untouched | Phase 6 |
| X21 | infra | The release workflow (X4) attaches the exporter assets and their checksums | Phase 6 |
| X22 | infra | The release workflow also attaches the Unity package `shipcheck-unity-<version>.tgz` of E9 and its checksum (never half a release), the release notes name it without a supported Unity version (EX-4); the Exporters workflow step names both engines; `__pycache__/` and `*.pyc` in the secret-scan local list, which X20 left red in the Infra workflow | Phase 6 |
| X23 | infra | The release notes carry every CHANGELOG section since the last published release (a red tag's changes are not lost, as with 0.7.0.0): published releases listed with the job's read-only token in an own container, fail closed | Phase 6 |
| X24 | infra | `make check-builds` in `check-infra`: every Compose service of the repository that names a locally built `shipcheck*` image has a `build:` section (the class of the E11 bug), with a selftest | Phase 6 |
| X25 | infra | `make check-builds` decides by an allowlist of pulled repositories (`infra/pulled-images.txt`, kept in step by `check-builds-list`) or a digest, not by the `shipcheck` name | Phase 6 |
| X26 | infra | Godot 3.x in CI and release: the Exporters workflow runs `exporters/godot3`, `make smoke-exporters` also takes the godot3 fixture, the release attaches `shipcheck-godot3-<version>.zip` and its checksum and the notes name it | Phase 7 |
| X27 | infra | The Exporters workflow runs the Unreal tests; `make smoke-exporters` also runs the scripted Unreal fixture through the backend; the release workflow attaches `shipcheck-unreal-<version>.zip` and its checksum (never half a release); the release notes carry the label; path filters, workflow tests, the secret-scan and `check-builds` lists follow. No product code. | Phase 7 |
| E8 | exporters | Unity Core in C# over the same conformance vectors: `dotnet test` image, coverlet, class-rule script; the model, validator, writer, sink and capture logic | Phase 6 |
| E9 | exporters | Unity seam: the editor part (manifest postprocess, UI exports), the runtime part, the UPM package, the stubs for the compile check; creates `docs/manual-tests.md` with the Unity checklist; README labelled as in EX-4 (`DECISIONS.md` #52) | Phase 6 |
| E10 | exporters | The Unity Core memory tests no longer follow the runner's GC budget: they measured `GC.GetTotalMemory(false)` (garbage not yet collected) and failed on GitHub (Exporters, dev, 6060703, 106 MB against 96 MiB); live heap after a collection, limits unchanged, a kept-rows fault injection still fails | Phase 6 |
| E11 | exporters | `make -C exporters package-unity` and the `.meta` service build their image on a machine without it (the v0.7.0.0 release runner failed with "pull access denied for shipcheck-exporters-dotnet"); `make -C exporters test` checks that every service using a locally built image has a build section | Phase 6 |
| E12 | exporters | The Unity Core memory test also catches a small per-row leak (live heap growth between the two halves of the session, a 16-byte-per-row injection shown red; limits unchanged); the `Direction2D` and `Direction3D` axis flips move into tested pure Core functions | Phase 6 |
| E13 | exporters | `exporters-version` runs as the host user instead of root, and `make -C exporters check-compose` fails when an exporters service lacks no network, a read-only root, `cap_drop: ALL` or `no-new-privileges` | Phase 6 |
| E14 | exporters | Godot 3.x design: `docs/exporters.md` 0.2.0 section 12 (target 3.6.3, language and engine differences verified by probes, layout, drift control, coverage, fixture, package, limits, decisions EX-17 to EX-24), approved as `DECISIONS.md` #55 | Phase 7 |
| E15 | exporters | Godot 3.x base (`exporters/godot3/`): pinned 3.6.3 headless image and Compose service, ported test runner and line counter, own exact JSON reader, the core outside captures and UI, conformance (384 invalid cases) and parity tests against the 4.8 messages | Phase 7 |
| E16 | exporters | Godot 3.x runtime captures: 64-bit spool, switches after `--`, release guard, performance, stability, input and audio cues, with limit and memory tests | Phase 7 |
| E17 | exporters | Godot 3.x editor part: UI contrast and layout stress, manifest hook and command, the fixture and its expectations, `shipcheck-godot3-<version>.zip`, README, the full-`core/` gate | Phase 7 |
| E18 | exporters | In both Godot trees, the grammars anchored with `$` no longer accept a trailing line feed (`"#aabbcc\n"` passed the colour grammar), and the 4.8 test runner cannot hang on a runtime error in `_run` (untyped exit code, a `timeout` around each run), as the godot3 runner after the E15 review; the 4.8 `stability_capture.gd` keeps the real error of a failed spool open instead of `FAILED` (found by the E16 review in the godot3 port) | Phase 7 |
| E19 | exporters | Unreal Engine 5 design: `docs/exporters.md` 0.3.0 section 13 (the owner's request reverses "Unreal not planned" of EX-1 / `DECISIONS.md` #54: target version, an engine-free C++ core tested in Docker against the conformance vectors, the UE seam and how far it can be proved without an Epic account, the EULA boundary for stubs, layout, captures, editor part, fixture, package, limits, decisions for the owner), shown to the owner before any code | Phase 7 |
| E20 | exporters | Unreal base: `exporters/unreal/` with the Dockerfile (the pinned `gcc` image, doctest by SHA-256), the Compose service (E11 and E13 checks), the Makefile steps, the own gate program (class rule, its own tests), the conformance run over the shared vectors (SHA-256 pins of the six module formats, the manifest as parsed content, the 384 invalid cases with their codes) and the parity tests against the 4.8 and 3.x messages, limits and public names read as text; the core outside the captures and the UI (model, validator, writers of the seven formats, sink, SHA-256, text, messages); a second compile at C++20 and, if the image allows, Clang with libc++; the `docs/testing.md` "Tools" lines; 80% on what exists. | Phase 7 |
| E21 | exporters | Unreal core captures: session, spool, rollover, bounded buffers, the injected clock, performance, stability, input (raw and `applied`), audio cues, the direction function, the release-guard decision logic, the switch parser; the limit tests, the live-bytes memory test and its two fault injections. | Phase 7 |
| E22 | exporters | Unreal core build and UI: the manifest walk over `std::filesystem` and the hashing, the UI core over a scene description (colours, marks, class table as data, contrast and layout builders, caps, omission reporting, the resolution matrix); the gate over the whole core. | Phase 7 |
| E23 | exporters | Unreal seam: the plugin descriptor and three modules, the runtime subsystem, sampler, input processor and Blueprint library, the editor commandlet and UI export, the stubs, `LEDGER.md` and the boundary scans (13.3), the source scans (13.9), the fake host and the guard tests, the compile against the stubs with warnings as errors for the define sets; **creates the Unreal section of `docs/manual-tests.md`**; the headless-layout question of 13.6 answered or asked. | Phase 7 |
| E24 | exporters | Unreal fixture and package: the scripted session and scene description, `dist/fixture-unreal/` and expectations (the non-UI ones asserted equal to the Godot 4.8 fixture), `make package-unreal`, the README labelled as in EX-39, the content test of the zip. | Phase 7 |
| E25 | exporters | The Godot 4.8 and Godot 3.x manifest walks refuse a FIFO, socket or device in the build folder as `exporter.file_unreadable` before any `ignore` or list subset, as the Unreal walk of E22 does (found by the E22 review; the open already failed fast, but an ignored or unlisted entry was dropped silently); the Unity walk refuses a socket, and a FIFO there is a documented limit (no managed API tells it from an empty file without opening it); a regression test per tree named after the bug | Phase 7 |
| E26 | exporters | Ren'Py design: `docs/exporters.md` 0.4.0 section 14 (target Ren'Py 8.6.2, Python 3; which of the seven formats fit a visual novel and which are left out, each with its Ren'Py source verified by probes in a pinned SDK image; an engine-free Python core tested in Docker against the conformance vectors and the Ren'Py seam run headless in the real SDK; layout, captures, editor-less export of screens, the release guard (`config.developer`), fixture, package, limits, licences, decisions for the owner), shown to the owner before any code; `ROADMAP.md` phase 7 | Phase 7 |
| E27 | exporters | Ren'Py base: `exporters/renpy/` with the two Dockerfiles and Compose services (E11 and E13 checks; the SDK by SHA-256, Xvfb), the Makefile steps, the core outside captures and UI (model, validator, writers of the seven formats, sink, SHA-256, text, messages, the manifest walk with the non-regular-file refusal of E25), the conformance run over the shared vectors (SHA-256 pins, the manifest as parsed content, the 384 invalid cases), parity with the 4.8, 3.x and Unreal messages, limits and public names, the AST tests (integers only, allowed imports, security scan), level 2 in the engine's own Python, `lint` and `compile` of an empty seam, the coverage gate and its class rule; the `docs/testing.md` "Tools" lines; 80% on what exists. | Phase 7 |
| E28 | exporters | Ren'Py runtime captures: session, spool, rollover, bounded buffers, the injected clock, the audio callback and its queue, session stability (the periodic sampler and the kinds of 14.11 item 7), the release guard, the command and the switches, the exclusion line; limit and live-memory tests (`tracemalloc`) with the two fault injections of E12; level 4 testcases for audio and stability; the rollback and reload checks of 14.11 item 8. | Phase 7 |
| E29 | exporters | Ren'Py manifest and UI: the `shipcheck_manifest` command over a built folder, the screen walk, the class table as data, the contrast and layout builders, the resolution matrix, the omission reporting, the `testcase shipcheck_export_ui`; the question of 14.6 (the matrix against a real window) answered or asked (answered: Ren'Py lays out only at the virtual size, so layout is exported at that size and at sizes the developer sets at init, `DECISIONS.md` #58). | Phase 7 |
| E30 | exporters | Ren'Py fixture and package: the small visual novel and its expectations (the non-UI ones asserted equal to the Godot 4.8 fixture where the data are the same), `dist/fixture-renpy/`, level 5, `make package-renpy`, the README labelled as EX-47, the content test of the zip, **the Ren'Py section of `docs/manual-tests.md`**, the `CHANGELOG.md` and `ROADMAP.md` lines. | Phase 7 |
| X28 | infra | The Exporters workflow runs the Ren'Py tests; `make smoke-exporters` also takes `/samples/exporters-renpy`; the release workflow attaches `shipcheck-renpy-<version>.zip` and its checksum (never half a release) and the notes carry the label; path filters, workflow tests, the secret-scan and `check-builds` lists follow. No product code. | Phase 7 |
| E31 | exporters | Cross-tree follow-ups of the Ren'Py reviews (E27, E28): the Godot 4.8, Godot 3.x, Unity and Unreal manifest walks apply `ignore`, the list subset and the file limit while enumerating, keeping only the names listed, with the non-regular-file refusal still first, and each tree gets a memory test over a large ignored tree (today every walk keeps every name before filtering); the shared `exporter.write_failed` text no longer promises that no partial file is left, and a cleanup that fails is reported, as Ren'Py's `exporter.cleanup_failed` does; the shared `exporter.event_dropped` text also covers dropped audio records (`queue_full`); parity holds across the five trees; `make -C exporters help` no longer fails with a shell syntax error on the Unity line (the `(C#, ...)` in its echo, found during E30); the Ren'Py fixture's UI expectations move from `basis: "derived"` to backend-confirmed, as X28's `make exporters-check-renpy` confirmed every figure | Phase 7 |
| E32 | exporters | Ren'Py defects found by the first run of `docs/manual-tests.md` section 4 on Windows 11 (Ren'Py 8.6.2 SDK, the SDK's `the_question` as the game, NVIDIA GPU, a real audio device; run from the command line on 2026-12-24 at the owner's request): `lint` reports `seam.rpy:13 The init priority (1000) is not in the -999 to 999 range` (R1); the UI export of the default template's `preferences` screen is refused whole by `exporter.id_too_long` (path ids of 117 characters, from nodes inside a `Viewport` that 14.6 says are omitted as `scrolled`) (R9); the export of the template's modal `confirm` screen hangs until the testcase's 120 s timeout with no message, and the quit then logs `exporter.internal_error` (`QuitException`) (R9); a successful `shipcheck_manifest` writes no log line, though R4 expects one (R4); `exporter.destination_refused` says "is outside the chosen folder" for a folder under `game/` (R4); the first play of a looped music file gives two audio rows 31 to 47 ms apart (R6, R8); the level 3 `lint` check fails on any line that names `shipcheck`; the run's line in the table of 4.6 | Phase 7 |
| E33 | exporters | Ren'Py compact element ids (`DECISIONS.md` #59, EX-54): the UI export derives an element's id from its render path without the structure-only segments, keeps the full path as the `ui_marks` key, never cuts an id and refuses a collision with a stated code; the default template's `preferences` screen exports without marks (level 4 on the SDK's template screens, the `skip` workaround of E32 still works); `docs/exporters.md` 14.6, the README, `docs/manual-tests.md` R9 | Phase 7 |
| E34 | exporters | The Unreal test image fetches doctest with `curl --retry` like the Godot and Ren'Py images: twice on 2026-12-24 a 503 from `raw.githubusercontent.com` failed CI (PR #29 Exporters, PR #31 Stack, `fixture-unreal`); `make -C exporters test` fails when a `curl` in an exporters Dockerfile has no `--retry` | Phase 7 |
| E35 | exporters | Follow-ups of the E33 review on PR #31 (merged before the two findings were answered): an empty mark `id` (`""`) is `exporter.mark_invalid` with its path and key, also on a structure node, as #59 says; the level 4 `template_preferences_skip` check no longer passes when the `skip` is ignored (it looked for `Viewport.0/` in compact ids, which never hold it) | Phase 7 |
| E36 | exporters | The curl `--retry` check of E34 (`exporters/tools/check-curl-retry.sh`) fails closed on a plain form instead of reading shell grammar (the reviews of PRs #34 and #35 found ways past each parser): every RUN instruction of a Dockerfile under `exporters/` (any case, `ONBUILD`, `--mount` flags stripped, comment lines in a continuation dropped) must be a shell-form chain of `&&`, `||`, `;` and `\|` over plain words, `${NAME}` strings, single-quoted literals and `>`/`>>` to one word, whether or not it mentions curl; anything else (JSON form, here-documents, substitutions) is red by design; curl may appear only as a command name or a package to install; the last literal `--retry N` decides; a partial scan (failed `find`, missing root, unreadable Dockerfile) fails | Phase 7 |
| E37 | exporters | Follow-ups of the second review of promotion PR #34 on the curl check (`exporters/tools/check-curl-retry.sh`): a symlinked Dockerfile fails the scan instead of being skipped; a redirection target goes through the same word rule as any other word (`> curl` is red); `-K` / `--config` on a curl command is red (it can override the checked retry); a non-default `# escape=` parser directive is red; a here-document on any other instruction (`COPY <<EOF`, `ADD <<EOF`) fails closed instead of having its body read as instructions | Phase 7 |
| E38 | exporters | Follow-ups of the third review of promotion PR #34 on the curl check (`exporters/tools/check-curl-retry.sh`): a symlinked directory under the scan root fails the scan instead of hiding its Dockerfiles; after a here-document on a non-RUN instruction the rest of that file is not read, so its payload is never dispatched as a RUN and the only diagnostic is the here-document one (the selftest checks the message, not only the verdict); the `COPY heredoc` and `COPY << joined` cases are red only through the rule they name; `>> curl` is a red case | Phase 7 |
| E39 | exporters | Follow-up of the fourth review of promotion PR #34 on the curl check (`exporters/tools/check-curl-retry.sh`): a curl argument that is not the value of a known option and whose expansion can start with `-` (its first unquoted character is `$` or `*`, as in `ARG OPT=--retry` then `curl --retry 1 "$OPT" 0 url`) is red, so no expansion can bring in a later option | Phase 7 |
| E40 | exporters | Follow-up of the fifth review of promotion PR #34 on the curl check (`exporters/tools/check-curl-retry.sh`): an unquoted glob in any word of a curl command is red, also when that word is the value of a value-taking option (`curl --retry 1 -o * url` can expand to `-o --a --retry 0`), in short options, short clusters and long options; quoted values such as `-o "${DEST}"` stay green | Phase 7 |
| E41 | exporters | The download `curl` of every exporters image (`exporters/unreal/Dockerfile` doctest, `exporters/godot/Dockerfile` and `exporters/godot3/Dockerfile` Godot, `exporters/renpy/Dockerfile.sdk` SDK) waits long enough for a short outage: on 2026-12-25 four 503 from `raw.githubusercontent.com` within about 7 s failed CI with `--retry 3` (PR #38); a wider retry window, the same in the four files, and `make -C exporters check-compose` still green | Phase 7 |
| E42 | exporters | The Ren'Py level 4 check `auto` (the SDK run of `make -C exporters test-renpy`) no longer times out: on GitHub CI (promote/E34, 65039a5, run 51834110827, attempt 1) it ended with `the engine run timed out (status 124)` after 100 s with no other output, while every other level 4 check passed and the rerun passed; root cause found and fixed without raising the timeout or weakening what the check proves, regression test named after the bug, and a timed-out engine run prints what it had written so far | Phase 7 |
| E43 | exporters | Follow-ups of the last CodeRabbit round on PR #42 (merged before they were answered): the guard watcher of `exporters/renpy/tools/test-xvfb-exec.sh` no longer outlives a test that exits with a guard open (the EXIT trap stops it and reaps the tagged processes; a test sends TERM during a guarded case and checks that everything ends within seconds); a signal-target test proves that after the command is reaped `xvfb-exec.sh` never signals its pid directly | Phase 7 |
| E44 | exporters | Follow-up of the CodeRabbit review of promotion PR #45: in `exporters/renpy/tools/test-xvfb-exec.sh` an outer test stopped during case 11's waits (`wait_file`, `wait "$inner"`) no longer leaves the nested run, its watcher, launcher, server and command alive until the nested watchdog expires; the outer EXIT cleanup stops and reaps the nested run whether or not a guard is open, with a test that interrupts the outer run in those waits | Phase 7 |
| E45 | exporters | Follow-up of the CodeRabbit review of promotion PR #48: in `exporters/renpy/tools/test-xvfb-exec.sh` a fixture launch stopped by TERM after its fork and before its exec no longer escapes the cleanup (its inherited environment hides it from the fixture-mark scan, and it then execs and leaves `sleep 60` running); each fixture launch registers its pid and start time in its own record with TERM deferred until then, the EXIT cleanup reaps from that record, kept apart from `nested_pids` and `nested_marks` so case 14 still proves the start-time check; a test sends TERM between the fork and the exec | Phase 7 |
| E46 | exporters | The Ren'Py level 4 scenarios run once: the `start` label of `exporters/renpy/tests/engine/game/level4.rpy` jumps to the scenario and the testcase of `tests.rpy` jumps to it again, so `l4_audio` started twice in every run, and when the second jump came more than 0.7 s after the first the visual call was recorded twice (`the visual call is one row` failed once in a local `make -C exporters test-renpy` during E45); one entry per scenario, and the check fails when a scenario was entered more than once | Phase 7 |
| E47 | exporters | Case 9 of `exporters/renpy/tools/test-xvfb-exec.sh` (the authorisation cookie, real Xvfb) failed once as `authorisation: ''` in a slow local run during E45, with the launcher's stderr thrown away: the failure message now carries the exit status, the stderr and the launcher's log; the failure did not reproduce under load, so its cause is not known and no limit or retry was changed | Phase 7 |
| E48 | exporters | MonoGame / FNA design: `docs/exporters.md` 0.5.0 section 15 (which framework and version is the target and whether one package serves both, how much of the Unity C# core can be shared and how drift is stopped, each of the seven formats with its framework source verified by probes in a pinned container, what a framework without a scene editor or a UI system cannot export by itself, the seam run for real under Xvfb with a software renderer if the probe allows, the release guard, fixture, package, limits, licences, decisions for the owner), shown to the owner before any code; `ROADMAP.md` phase 7 | Phase 7 |
| E49 | exporters | MonoGame / FNA: Base: `exporters/xna/`, the MonoGame test image (with the 8.0 runtime) and Compose service, the linked Core library, the manifest tool, level 1, level 2 for the MonoGame projects (the FNA compile comes with E52), the coverage gate, `docs/testing.md` "Tools" lines. Nothing under `unity/` changes (`docs/exporters.md` section 15, `DECISIONS.md` #60) | Phase 7 |
| E50 | exporters | MonoGame / FNA: MonoGame runtime seam: `ShipCheckSession`, performance with draw calls and memory, stability, input with axes and named applied values, audio cues, the opt-in guard, switches, the lock, the message overrides, level 3 on a minimal test game that E50 adds and E51 grows into the fixture game (`docs/exporters.md` section 15, `DECISIONS.md` #60) | Phase 7 |
| E51 | exporters | MonoGame / FNA: Fixture game and expectations for the five non-UI formats, `make package-monogame`, level 5, README with the label, the manual-test section (`docs/exporters.md` section 15, `DECISIONS.md` #60) | Phase 7 |
| E52 | exporters | FNA: the pinned source build of the native libraries in its image, `ShipCheck.FNA.csproj`, levels 2, 3 and 5 on FNA; updates `package-monogame`, the README, the label and the release note text (`docs/exporters.md` section 15, `DECISIONS.md` #60) | Phase 7 |
| E53 | exporters | MonoGame / FNA: Marks API for UI contrast and layout stress, its fixture screens and expectations (EX-60 (a) only); an element with an empty box is hidden by the Core, so an empty clip cannot be exported: document it and test what happens to its children (PR #56); updates `package-monogame`, the README and the release note text (`docs/exporters.md` section 15, `DECISIONS.md` #60) | Phase 7 |
| E54 | exporters | A full disk no longer throws into the game from the shared C# Core (found by the E50 review): `Capture/Spool.cs` catches a failed `Write`, but the last partial block stays in the `FileStream` buffer and the `Seek` of `Rewind` throws `IOException` out of the capture's stop or rollover; the Core reports it as its other write failures and the other captures still finish, with a regression test on a full filesystem; the same case checked in the Godot 4.8, Godot 3.x, Unreal and Ren'Py spools; and the Unity log line no longer repeats the message code (`RecorderBackend.Line` adds it to a text that starts with it); and the follow-ups of the CodeRabbit review of PR #58 in `exporters/xna/`: the handle of a dropped capture is released, a data folder with a NUL and an out-of-range `joy_device` are refused, a call that reaches the segment cap ends the session at once, an inserted message value is not substituted again, `DirectionOf` takes a null | Phase 7 |
| E55 | exporters | Cross-tree follow-ups of E54, each first confirmed by a run: `joy_device` past 32 bits is refused in Unreal (a `static_cast<int>` makes 4294967296 pad 0) and in the two Godot trees as the C# Core does since E54; a message value that looks like a placeholder is not substituted again in the two Godot trees (`String.format`); a `folder` option with a NUL in the Unity `Recorder` is refused instead of throwing into the game, and the same in the other trees (Ren'Py's `start(out=...)` confirmed); button, axis and key codes past 32 bits checked the same way; the null cases of the MonoGame `DirectionOf` get a test named after the bug (PR #59); a regression test per confirmed defect, parity across the trees | Phase 7 |
| E56 | exporters | Godot 3.x: a source code or `joy_device` within 32 bits that the engine reads as another control is refused (found by the E55 review with probes on 3.6.3): `joy_device` 4096 or 8192 reads pad 0, `mouse_button` 33 or 65 reads button 1, `joy_button` 1048578 on pad 0 reads button 2 of pad 1; an upper bound per source taken from the engine's real limits, each confirmed by a run, the E55 "at the limit" assertions moved to those bounds, a regression test named after the bug; the other trees checked for the same case | Phase 7 |
| E57 | exporters | `make -C exporters version` no longer skips a version file in silence: during the 0.10.4.0 release, run from a temporary clone, Docker answered `Input/output error` for the mounted `Core/Version.h` of the Unreal core, and `set-version.sh` (`[ -f ... ]`) left the old version and exited 0; a mounted target that is missing or unreadable ends the command with its name and a non-zero status before anything is written, with a test shown red first | Phase 7 |
| X29 | infra | MonoGame / FNA: After E51 (the workflow already runs the MonoGame tests from E49 on, through `make -C exporters test`): `make smoke-exporters` takes the fixture's folder (five formats); the release attaches `shipcheck-monogame-<version>.zip` and its checksum (never half a release), notes with the label; path filters, workflow tests, secret-scan and `check-builds` lists (`docs/exporters.md` section 15, `DECISIONS.md` #60) | Phase 7 |
| X30 | infra | MonoGame / FNA: After E52 and E53 (or after each, if they ship apart; the FNA tests run in the workflow from E52 on): after E52 the smoke also takes the FNA fixture's folder (five formats), after E53 the two UI files of every fixture that exists then, and with both shipped seven formats on both fixtures; the release notes' label follows each time (`docs/exporters.md` section 15, `DECISIONS.md` #60) | Phase 7 |
| D10b | desktop | The D10 sentence of `docs/desktop.md` no longer reads as a sandbox claim, which the smoke-windows content test forbids (Desktop CI red on c2b0bcd) | Phase 4 |
| X8 | infra | End-to-end UI test against the integrated stack: `make samples` also writes Input Sequence recordings (valid and broken, by script from `docs/input-sequence.md`); `make e2e` drives the real Electron UI (Playwright, Xvfb, `app://shipcheck`) against the real backend through every screen (projects, new run on each sample with each module, Build Integrity and Input Sequence results, settings with AI off, language switch), checks the findings shown against the expected codes, saves screenshots under `infra/reports/e2e/` | Phase 4 |
| X9 | infra | Test-only MCP for driving the screens: `make e2e-mcp` starts the real Electron UI under Xvfb in a test container of the integrated stack with Chromium remote debugging reachable only inside the Compose network, and the pinned official Playwright MCP server (stdio, in Docker, `--cdp-endpoint`) attached to it; `infra/e2e/mcp.json` loads it only on request (`claude --mcp-config infra/e2e/mcp.json`), never in the packaged app, the release or a default config; a scenario file `infra/e2e/scenarios/full-flow.md` lists every step with the expected result taken from the sample expectations of X8, generated from the same expectations as X8 (`e2e_plan()`) and checked for freshness by a test; a `ui-tester` subagent (`.claude/agents/ui-tester.md`, model Haiku, only the MCP tools and Read) runs that scenario through the MCP and reports pass or fail per step with screenshots; the tester works as a user: it reads the screen (screenshots and the accessibility tree), clicks visible labels and fills the forms, never calls the API; a view-only live view of the app page (own MJPEG viewer over the Chromium screencast, no VNC server: every VNC server for X is GPL) on `127.0.0.1:6080` lets the owner watch the run in a browser | Phase 4 |
| X10 | infra | CI job for `make e2e`: a workflow (pushes to `dev` and `main`, pull requests, on demand) that builds the frontend and the desktop image, generates the samples, starts the stack with `E2E_DB=1 EXTERNAL=1 FRONTEND=0`, runs `make e2e` without pauses or video, uploads the screenshots and the report on failure, and takes the stack down; validated with `actionlint` and pinned by the workflow tests | Phase 4 |

New tasks get the next free ID in their lane and are added here by the coordinator.

## Waves

Within a cell, tasks run sequentially in the order written. Cells in the same wave run in parallel. Approval happens **at the end of each wave**.

| Wave | backend | frontend | desktop | infra |
| --- | --- | --- | --- | --- |
| 0 (alone) | — | — | — | X0 |
| 1 | B1 | — | — | X5 |
| 2 | B2 | F1 | D1 | X1 |
| 3 | B3, B4a, B4b, B5, B6, B12 | F2 | D2, D2b | X2, X6 |
| 4 | B7, B8, B9 | F3 | D4 | X3 |
| 5 | B10, B11 | F4 | — | — |
| 6 | — | F5 | D3 | X4 |
| 7 | — | — | D5 | X7 (after D5) |
| 8 | — | F6, F7, F8 | D6, D7 | X8, X9, X10, X11, X12 |
| 9 | — | F9, F10 | D9, D8 (after F9), D10, D10b | X11b, X13 |
| 10 | B13, B14, B15, B16, B17, B18 | F11 (after B14), F12 | — | X14 (after B15 and F11) |
| 11 | B19, B20, B21 | F13 (after B20) | — | X15 (stage 1 after B19; stage 2 after B21 and F13) |
| 12 | — | F14 | — | — |
| 13 | B22, B23, B24 (drafts only, each shown to the owner before any code) | — | — | — |
| 14 | B25, B26 | F15 (after B25) | — | X16 (stage 1 now; stage 2 after B26 and F15) |
| 15 | B27, B28 | F16 (after B27) | — | X17 (stage 1 now; stage 2 after B28 and F16) |
| 16 | B29, B30 | F17 (after B29) | — | X18 (stage 1 now; stage 2 after B30 and F17) |
| 17 | — | F18 | — | — |
| 18 | B31 (draft only, shown to the owner before any code) | — | — | — |
| 19 | — | — | — | X19 (after E1); exporters: E1 |
| 20 | — | — | — | exporters: E2, E3 |
| 21 | — | — | — | exporters: E4, E5, E6 |
| 22 | — | — | — | X20 (after E7), X21; exporters: E7 |
| 23 | — | — | — | X22 (after E9); exporters: E8, E9, E10, E11 |
| 24 | — | — | — | X23, X24, X25; exporters: E12, E13 |
| 25 | — | — | — | X26 (after E17); exporters: E14, E15, E16, E17, E18 |
| 26 | — | — | — | exporters: E19 (draft only, shown to the owner before any code) |
| 27 | — | — | — | X27 (after E24); exporters: E20, E21, E22, E23, E24, E25 |
| 28 | — | — | — | exporters: E26 (draft only, shown to the owner before any code) |
| 29 | — | — | — | X28 (after E30); exporters: E27, E28, E29, E30, E31 |
| 30 | B32 | — | — | exporters: E32, E33, E34, E35, E36, E37, E38, E39, E40, E41, E42, E43, E44, E45, E46, E47 |
| 31 | — | — | — | exporters: E48 (draft only, shown to the owner before any code) |
| 32 | — | — | — | X29 (after E51), X30 (after E52 and E53); exporters: E49, E50, E54, E55, E56, E51, E57, E52, E53 |

Dependencies not visible in the table:

- **B1 blocks everything that calls the API.** Wave 2 starts only after `docs/api.md` 0.1 is approved.
- **F1 starts with `docs/i18n.md`**, shown to the owner before the code; D1 reads its locale files.
- **F1 and D1** use the mocked API; the coordinator checks them against the real B2 at the end of wave 2.
- **F2** needs the `docs/api.md` version published in the B3/B4 plan, approved before implementing.
- **X2** needs B2, F1 and D1 committed.
- **B7 and B10**: the format document is shown to the owner before any code.
- **D4 and F3**: D4 first shows the amended `docs/desktop.md` (preload API) to the owner; F3 wires the picker into the new-run form only after D4 is committed. Until then F2's text field (surrounding quotes stripped) is the only way to give a path.
- **B2, B12, D2, D3** follow `DECISIONS.md` #15–#17 (embedded PostgreSQL, jlink'd JRE, free port chosen by Electron). D2 runs with the dev profile until B12 is committed; the coordinator checks D2 + B12 together at the end of wave 3.

## Task cycle

1. **Entry:** the coordinator confirms dependencies are committed and the tree is clean for that lane (`git status -- <lane>/`).
2. **Plan:** the implementer lists the files it will create or change. Ambiguity or a new contract: stop and return the question. Otherwise implement.
3. **Implementation:** tests with the code; everything in Docker.
4. **Verification:** the lane's `make test-<lane>` passes; workflows validated with `actionlint`.
5. **Review:** the reviewer checks the diff. Problems go back to the implementer.
6. **Commit (coordinator):** `<ID>: <summary>`, with the task's CHANGELOG line and ROADMAP checkbox. No `push`.
7. **Report:** what was done, how to test, test output, open items and questions.

## End of wave

The coordinator:

1. runs `make test` (all lanes changed in the wave);
2. checks contracts between producer and consumer (from X2 on, `make up` and `make smoke`);
3. presents the wave summary, stating failures and blocked items plainly;
4. **waits for approval** before opening the next wave.

A blocked task does not stop the other lanes. The wave closes only with everything done or the block accepted by the owner.

## Docker (everything runs in Docker)

- Nothing is installed or run on the host besides Docker, Docker Compose, git, GNU make 4.2 or newer (it runs the root `Makefile`) and Claude Code: no JDK, Maven, Node, npm or Electron on the machine.
- One Compose project, name `shipcheck`; each lane has its own services and Make targets (`make test-backend`, `make test-frontend`, `make test-desktop`). A lane plugs in through its own `<lane>/Makefile` (targets `test` and `version`, plus the optional `licenses` and `build` targets of `DECISIONS.md` #24 and #25), never by editing the root `Makefile` (`DECISIONS.md` #21).
- Electron is tested headless (xvfb) inside a container. Running the real desktop app is done from a packaged build (D3), not from source on the host.
- Never touch containers, volumes or images of other projects (including QuantoFica). Never use `docker system prune`, `docker volume prune`, or `docker stop` on containers the task did not create.
- PostgreSQL is not published on the host (port 5432 is taken on this machine). Published ports: backend 8080, frontend dev server 4200; override in the local `.env` (not versioned) if needed, without changing repository defaults.
- When the task ends, run `make down` for what the task started.

## Rules for all agents

- Code, identifiers, commits and documentation in English.
- No user-facing text in code (ShipCheck's own UI; the engine exporter plugins are English, `DECISIONS.md` #53): every string is an i18n key present in every shipped locale (`en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`; `frontend/src/locales/index.json`, `docs/i18n.md`). The backend sends codes and parameters, never display text. By design not translated: language autonyms and the development-only menu items; the desktop's `dialog.fatal.*` strings live in its own bootstrap catalogue `desktop/locales/` (`DECISIONS.md` #25).
- Versions: JDK 27.0.1.1, Maven; everything else the latest stable release when the task starts, pinned and recorded (`DECISIONS.md` #6).
- Dependencies: no GPL or AGPL; LGPL, MPL or EPL only with approval in `DECISIONS.md`.
- Free product: no accounts, payments, paid services or bundled keys. Linux and Windows only.
- UI: Tailwind CSS for styling (no other CSS framework or component kit), Font Awesome Free `fas fa-*` icons, AOS for animations; all bundled locally, never from a CDN (`DECISIONS.md` #18).
- No key or secret in a versioned file or in logs. AI keys live only in local settings.
- The backend binds to `127.0.0.1` only. Analyzing a build never executes its binaries.
- AI calls are optional and can be disabled; every AI feature has a deterministic result without it.
- Every task meets the requirements in `SECURITY.md` that name it, with tests.
- Ambiguous requirement: stop and ask, do not assume.
- No external action (push, publish, release, paid service) without an explicit request.

## Delegation template

```text
Lane: <backend | frontend | desktop | infra>. Task: <ID>.
Read, in order: ./AGENTS.md, ./DECISIONS.md, the task's row and the docs it names.
Write only inside <lane>/ (plus the CHANGELOG/ROADMAP lines of this task). Contracts you may read: <paths>.
Dependencies already committed: <IDs and hashes>.
Follow the "Task cycle" up to step 5. Do not commit or push.
If you need a decision or a change in another lane or contract, stop and return the question.
Answer with: changed files, test commands and results, open items.
```

## Testing doctrine

Same doctrine as QuantoFica (decided there on 2026-12-08, trimmed 2026-12-09, item 5 on 2026-12-11). Before handing off, only the essentials; the full check is GitHub CI on the tag. Layers, tools and the coverage gate are in `docs/testing.md`.

**Coverage rule** (for the engine exporters it applies to the engine-free core, `DECISIONS.md` #52)**:** every change keeps coverage at or above **80% of lines, methods and classes** (`make coverage`: backend with JaCoCo, frontend and desktop with the runner's coverage), and updates the test layers it touches (`docs/testing.md`). A class counts as covered only if at least one method ran and at least 80% of its methods were fully executed. A bug fix brings a regression test named after the bug.

1. **Before handing off, only the essentials of what changed.** Lint, typecheck and the tests of the touched area (file, group or lane). Docs or text only: lint and content tests. Failed? Fix every failure at once (root cause; never lower a threshold or disable a rule) and rerun only what failed.
2. **Full local pass only when touching CI, Docker or dependencies**, or for a large feature. Then run every workflow step once to the end, without stopping at the first error (a script that records exit code, duration and log per step; e2e without `--bail` or fail-fast).
3. **GitHub CI on the tag is the full gate** (once the owner creates the remote). If it fails, fix it and release a fix version (next patch) instead of holding the push for hours.
4. **Image built once.** `docker compose build` once per task; afterwards `run` without `--build`. Images and dependencies (Maven, npm caches in volumes) are not rebuilt at every step.
5. **Free resources.** Local tests run without CPU or memory limits (no `--cpus` or `--memory` to imitate the runner). In the full pass of item 2, check the bind mount owned by a user different from the container's (uid 1001 on the GitHub runner). Time versus `timeout-minutes`, and anything else only GitHub can prove, goes in the report.
6. **Changed content or UI? Find what tests it first.** `grep` texts, selectors and removed data in tests, e2e, smoke scripts, `docs/` and visual baselines; fix them together.
7. **Visual baselines** only when the UI changes; regenerate once, at the end, and check them by opening the images.
8. **Healthy Docker.** At most 2 heavy agents on the daemon at once; only one per lane. Use `timeout` on commands and kill only your own processes. `Dead` containers or a slow daemon: stop and tell the coordinator, without retrying (each try makes it worse).
9. **When done:** stop only what your task started (`make down` or the lane's services).

## Versioning

- Version format `MAJOR.MINOR.PATCH.BUILD`, starting at `0.1.0.0`. The single source is the root `VERSION` file; `make version` propagates it.
- `MAJOR`: incompatible change of data, settings or a public contract (after 1.0.0.0). `MINOR`: new module or feature. `PATCH`: fixes. `BUILD`: rebuild or packaging-only change with the same code behavior (also used for a fix release of a red tag).
- Where four parts are not allowed: npm `package.json` takes the first three parts (`0.1.0`); electron-builder takes the full version as `buildVersion` (Windows file version); Maven uses all four.
- Tags `v<version>` (e.g. `v0.1.0.0`) are created by the coordinator only when the owner asks; a tag triggers the release workflow (X4). `CHANGELOG.md` gets a section `[<version>] - <date>` from `[Unreleased]` at that moment.

## Project documents (keep current)

- Every task that changes behavior, a contract, a dependency or security posture adds a line to `CHANGELOG.md` under `[Unreleased]` (Added, Changed, Fixed, Security).
- Finishing a task checks its item in `ROADMAP.md`.
- A security-relevant change (localhost binding, key storage, build file handling, AI toggle) updates `SECURITY.md`. `SECURITY.md` only claims what code and tests prove.
- A lockfile change runs `make notices` and commits `THIRD_PARTY_NOTICES.md` with it.
- `README.md` and its translations (`README.pt-BR.md`, `README.es.md`, `README.zh-CN.md`, `README.zh-TW.md`, `README.ja.md`, `README.ko.md`) say the same thing: a change to one changes all of them in the same task, and each lists every language at the top. Versions and commands quoted in the READMEs and this file must stay true; the READMEs only claim what exists, planned items are marked as planned.
