# Changelog

All notable changes to this project are documented here. Format based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Versions use `MAJOR.MINOR.PATCH.BUILD` (see "Versioning" in `AGENTS.md`).

## [Unreleased]

### Added
- Official name: ShipCheck.
- Gamer/indie visual identity (bold, angular icon).
- Sample website page in `site/` (out of scope for this project).
- Multi-agent orchestration: lanes, contracts, waves and task IDs in `AGENTS.md`; `DECISIONS.md`; Claude Code subagents in `.claude/` (one implementer per lane, explorer, test-runner, reviewer).
- Testing doctrine and programme (`docs/testing.md`): twelve layers, 80% coverage gate of lines, methods and classes.
- Project-level Claude Code skills (Quarkus, Angular, Electron, PostgreSQL, Playwright) in `.claude/skills/`, pinned in `skills-lock.json`.
- `CONTRIBUTING.md` and `.gitignore`.
- `README.md` rewritten and `README.pt-BR.md` added, with badges, features, stack, AI setup and architecture.
- X0: folder skeleton (`backend/`, `frontend/`, `desktop/`, `infra/`), root `Makefile` (`test`, `test-all`, `ci-test`, `config`, `lint-workflows`, `version`, `up`, `down`, lane targets that delegate to `<lane>/Makefile`), Compose project `shipcheck` with internal-only PostgreSQL 19.0, `actionlint` through Docker, `.env.example` and `VERSION` (`0.1.0.0`).
- X5: `.gitattributes` keeps LF in the repository and the working tree (CRLF only for `*.bat`, `*.cmd`, `*.ps1`), binaries marked; tracked files converted to LF in the working tree.
- B1: `docs/api.md` and `docs/api.openapi.yaml` 0.1.0 (approved 2026-12-15, one version for both files): health, version, settings and the error format with stable codes and parameters; evolution and client rules, complete examples for every response, OpenAPI lint with `redocly/cli` 2.92.0 recorded in `docs/testing.md`.
- Backend environment variables fixed in `DECISIONS.md` #23 (`SHIPCHECK_PORT`, `SHIPCHECK_SESSION_TOKEN`, `SHIPCHECK_ALLOWED_ORIGINS`, `SHIPCHECK_ALLOWED_HOSTS`).
- X1: CI workflows per lane plus infra and licenses (path filters, SHA-pinned actions, read-only token, `make` targets only; a `v<version>` tag runs all of them), `make license-check` (fails on GPL/AGPL and on unapproved LGPL/MPL/EPL, approvals read from `DECISIONS.md`), `make notices` and `make notices-check` for `THIRD_PARTY_NOTICES.md`, the optional lane target `licenses` (`DECISIONS.md` #24), the `infra-tools` Compose service (`python:3.15.3-alpine3.25`) and `make test-infra`.
- F1 stage 1: `docs/i18n.md` 0.1.0 (approved 2026-12-15): runtime ICU messages, locale files and build path, key naming, code-to-text mapping, language flow, the `i18n check` rules and the desktop key list.
- D1 stage 1: `docs/desktop.md` 0.1.0 (approved 2026-12-15): process model, two-phase health polling, `app://shipcheck` origin and CSP, shutdown and crash policy, menus from the locale files, logging, 21 contract points and who asserts them.
- `docs/api.md` and `docs/api.openapi.yaml` 0.1.1: `Cache-Control: no-store` on every response and `SHIPCHECK_ALLOWED_HOSTS` entries matched by host name only.
- Decisions #24 (dependency inventory and license approvals) and #25 (F1/D1 reconciliation); task X6 (security scanners) added.
- B2: Quarkus 4.0.2 backend on JDK 27.0.1.1 and Maven 3.10.3, built and tested in Docker (`make test-backend`, JaCoCo gate of 80% lines, methods and classes): `GET /api/v1/health` and `/api/v1/version`, a request gate (Host, CORS, session token, body limits, fixed check order), the single error format with stable codes, Flyway baseline migration against PostgreSQL, the `desktop` profile rules of `DECISIONS.md` #25 (exit 78 before serving, mandatory `SHIPCHECK_PORT`, SIGTERM within the grace period, JSON-lines UTF-8 log) and the `licenses` target.
- D1: Electron 45.7.0 shell that loads the Angular production build under `app://shipcheck` with a strict CSP, an allowlisted preload API (`window.shipcheckDesktop`), menus and dialogs from the frontend locale files (`en`, `pt-BR`) plus the bootstrap catalogue `desktop/locales/` for fatal dialogs, a single-instance lock, a log with token redaction, `docs/desktop.md` 0.1.1 (three behavior points ratified, `DECISIONS.md` Approvals) and the `licenses` target. The backend supervisor is a stub until D2. Headless tests (xvfb) in Docker: `make test-desktop` (448 unit and 64 Electron tests, coverage gate lines 99.65%, functions 98.74%).
- F1: Angular 22 UI base (zoneless, standalone, signals) with Tailwind CSS on the `logos/cores.css` tokens, Font Awesome Free and AOS bundled locally; i18n per `docs/i18n.md` 0.1.1 (ICU messages, `en` and `pt-BR`, runtime switch, `setLanguage` on every change) with the `i18n check` (I18N-01 to I18N-10) in `make test-frontend`; an API client typed from `docs/api.openapi.yaml` that never throws on unknown values, with a mocked API built from the YAML examples; a backend status screen; a dev-server proxy that adds the session token on the server side; a production build proved under the strict CSP of `docs/desktop.md` 5.3; axe (WCAG 2.1 A and AA) on the shell and the status panel in both languages; `make -C frontend test|build|version|licenses` (203 Angular, 206 tools and 23 browser tests, coverage lines 99.79% and 99.63%).
- X2, first stage: the integrated environment. `make env` (a local `.env` with a generated session token), `make up` (PostgreSQL internal, backend and Angular dev server on 127.0.0.1 only; `FRONTEND=0` for the backend alone), `make smoke` (HTTP checks of the real backend and the dev proxy, published-port check and log scan; every step runs to the end), `make down` (removes only the backend, dev-server and postgres containers), a preflight of the token and ports, and `make check-stack` on the merged Compose configuration (part of `check-infra`). The Electron `external` run is the second stage.
- D2: the Electron shell starts and supervises the backend (per-run token, free loopback port, `packaged`, `spawn-dev` and `external` modes, two-phase health wait, early-exit retry and crash restart policy, stdin lifeline and stop ladder with tree kill, `backend.log`), tested against a fake backend (`make test-desktop`: 748 unit and 110 Electron tests, coverage lines 99.74%); `docs/desktop.md` 0.1.2 (restart keeps its port unless the last failure was a foreign server, external mode re-checks readiness on restart).
- B3 stage 1: `docs/api.md` and `docs/api.openapi.yaml` 0.2.0 (approved 2026-12-15, additive over 0.1.1): projects, analysis runs, artifacts, findings and modules, ingestion of a folder or zip by absolute local path with limits, seven `FindingCode` values, the settings write rules; `docs/module-interface.md` `moduleApi` 0.1.0 (analyzer modules, engine adapters, sandbox rules). Task D4 (native folder and zip picker) added to wave 4.
- Decisions #26 (EPL-2.0 approved for seven Jakarta API jars and Parsson), #27 (PostgreSQL 19 accepted for B2) and #28 (MPL-2.0 for dev-only axe and lightningcss).
- F2: base UI on `docs/api.openapi.yaml` 0.2.0, tested against the mocked API: projects (paged, sorted list, create with the name checks, delete with a confirmation dialog), runs (start from a typed or pasted absolute path, polling of a queued or running run until it ends, cancel of a queued run, delete), run results (summary, modules, findings with severity, module, code and path-prefix filters, sort and paging) and settings (AI on or off, base URL, model, write-only key, language), all texts in `en` and `pt-BR`. Untrusted text is plain text in a bidi isolate; the AI key and the session token stay out of the page, storage and URL. New check rule I18N-11 (every enum value the UI shows has a label); `docs/i18n.md` 0.2.0.

### Changed
- `docs/i18n.md` 0.2.0 (additive, with F2): the `i18n check` rule I18N-11 and the `enumLabels`, `extra` and `enumExempt` entries of `i18n.check.json`.
- Initial bundle budget of the frontend: warning raised from 400 kB to 450 kB (437.5 kB measured; the error stays at 600 kB); F5 re-lowers it after trimming the Font Awesome stylesheet.
- `ROADMAP.md` items mapped to task IDs.
- Copyright holder set to TRENTIN SOLUCOES EM SOFTWARE LTDA - ME.
- Decisions recorded: embedded PostgreSQL in the packaged app, jlink'd JRE, backend port chosen by Electron; JDK 27.0.1.1 and Maven; English and Portuguese UI with i18n for more languages; direct OpenAI-compatible AI with the user's own key; engine-agnostic inputs (zip first); free, Linux and Windows only; four-part versions; no GPL/AGPL dependencies; UI with Tailwind CSS, Font Awesome Free (`fas fa-*`) and AOS.

### Fixed
- `infra.yml` also runs when `backend/docker-compose.backend.yml` or `frontend/docker-compose.yml` change.
- A restart of the backend that failed again with the same code never reached the page (the supervisor now emits `starting` on every restart).
- A second quit trigger (signal, `app.quit()`) during the stop ladder could skip the kill step; it is now ignored until the ladder ends.

### Security
- `SECURITY.md` rewritten: vulnerability reporting, threat model and per-task security requirements.
- B1: API requirements recorded in `SECURITY.md` (write-only AI key, `https` base URL except loopback, token and Host checks) with the Docker-development exceptions stated explicitly. They are requirements, not yet proved by code or tests.
- B2: the backend answers 401 without the session token (compared through SHA-256 digests in constant time), rejects a foreign `Host` and any origin but the configured ones, sets `Cache-Control: no-store` on every response it produces, and logs neither the token nor the database password; in the `desktop` profile it exits 78 on an invalid token, port or origin list before serving, and listens on `127.0.0.1` only.
- D1: the desktop window runs with `contextIsolation`, `sandbox: true` and `nodeIntegration: false` on its own session, under a CSP with a per-response nonce and no `unsafe-inline` or `unsafe-eval`; the preload API is six frozen members with a sender check on every IPC handler; all permissions are denied; requests are limited to `app://shipcheck` and the backend's `/api/v1`; navigation and `window.open` are blocked, and the developer tools are refused when packaged. The OS-level sandbox is not proved in Docker.
- F1: the session token is in no file of the production build (the build check fails when the token is set and found) and in no file the dev server serves; the dev proxy replaces any `Authorization` header the browser sends; API calls use `cache: no-store`, `credentials: omit`, `redirect: error` and no referrer; the build has no inline script or style and runs under the CSP without `unsafe-inline` or `unsafe-eval`; templates may not bind `[innerHTML]` or `[outerHTML]`.

## [0.1.0.0] - 2026-12-14

### Added
- Initial planning and specification.
