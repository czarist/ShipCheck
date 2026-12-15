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

### Changed
- `ROADMAP.md` items mapped to task IDs.
- Copyright holder set to TRENTIN SOLUCOES EM SOFTWARE LTDA - ME.
- Decisions recorded: embedded PostgreSQL in the packaged app, jlink'd JRE, backend port chosen by Electron; JDK 27.0.1.1 and Maven; English and Portuguese UI with i18n for more languages; direct OpenAI-compatible AI with the user's own key; engine-agnostic inputs (zip first); free, Linux and Windows only; four-part versions; no GPL/AGPL dependencies; UI with Tailwind CSS, Font Awesome Free (`fas fa-*`) and AOS.

### Security
- `SECURITY.md` rewritten: vulnerability reporting, threat model and per-task security requirements.
- B1: API requirements recorded in `SECURITY.md` (write-only AI key, `https` base URL except loopback, token and Host checks) with the Docker-development exceptions stated explicitly. They are requirements, not yet proved by code or tests.

## [0.1.0.0] - 2026-12-14

### Added
- Initial planning and specification.
