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

### Changed
- `ROADMAP.md` items mapped to task IDs.
- Copyright holder set to TRENTIN SOLUCOES EM SOFTWARE LTDA - ME.
- Decisions recorded: embedded PostgreSQL in the packaged app, jlink'd JRE, backend port chosen by Electron; JDK 27.0.1.1 and Maven; English and Portuguese UI with i18n for more languages; direct OpenAI-compatible AI with the user's own key; engine-agnostic inputs (zip first); free, Linux and Windows only; four-part versions; no GPL/AGPL dependencies; UI with Tailwind CSS, Font Awesome Free (`fas fa-*`) and AOS.

### Security
- `SECURITY.md` rewritten: vulnerability reporting, threat model and per-task security requirements.

## [0.1.0.0] - 2026-12-14

### Added
- Initial planning and specification.
