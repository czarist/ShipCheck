# Decisions

Decisions made by the project owner on conflicts and gaps in `AGENTS.md`, `docs/SPEC.md` and `ROADMAP.md`. `AGENTS.md` already reflects what is recorded here.

## 2026-12-14 — before X0

| # | Topic | Decision | Tasks |
| --- | --- | --- | --- |
| 1 | Layout | Monorepo with one lane per folder (`backend/`, `frontend/`, `desktop/`, `infra/`), at most one implementer per lane, no `git worktree`. | all |
| 2 | Environment | Everything runs in Docker, Electron included (headless with xvfb for tests). No JDK, Node or Electron on the host. The real app is run from a packaged build. | all |
| 3 | Orchestration | Same model as QuantoFica: coordinator + one implementer per lane + reviewer, waves approved at the end, contracts with a single owner. | all |
| 4 | Commits | The coordinator commits, one commit per task (`<ID>: <summary>`), after review. No push. | all |
| 5 | Website | Out of scope. `site/` is only a sample; no lane owns it and no agent reads or changes it. | — |
| 6 | Versions | **JDK 27.0.1.1** and **Maven**. Everything else (Quarkus, Angular, Electron, electron-builder, Node, PostgreSQL, test tools) uses the **latest stable release** (GA, not RC) at the moment the task that introduces it starts; the task pins the exact version (image tag, lockfile) and records it in `docs/testing.md` "Tools". Upgrades later are their own tasks. Risk to watch in B2: JDK 27 is not an LTS; if the latest Quarkus does not support it, stop and ask. | X0, B2, F1, D1 |
| 7 | Package manager and JS layout | npm. `frontend/` and `desktop/` each have their own `package.json` and lockfile (no root workspace). `desktop/` consumes the frontend's production build as an artifact; it never imports frontend source. | F1, D1, D3 |
| 8 | Languages | UI default **English**, plus **Portuguese (pt-BR)** from the start. i18n is designed for more languages: contract `docs/i18n.md` (owner: frontend). Runtime language switch without restart. Backend returns stable codes and parameters for findings and errors, never display text; the frontend translates. AI reports are requested in the user's UI language. Electron menus and dialogs use the same locale files. Repository documents stay in English only, except the README: `README.md` (English) and `README.pt-BR.md` say the same thing and change together; a new UI language may add its own README. | F1, B1, B3, B9, B11, D1 |
| 9 | AI | Direct call, OpenAI-compatible API (chat completions). The user configures base URL, model and their **own** API key (the owner expects GLM). No proxy, no LiteLLM, no bundled key. AI is off until configured. | B5, B6 |
| 10 | Engines and inputs | Engine-agnostic: support as many engines as possible through per-engine adapters behind the module interface; no engine is required. MVP archive format: **zip** (plus plain folders); other formats are discovered and added later as tasks. | B3, B4, B7 |
| 11 | Distribution | Completely free. No accounts, no payments, no paid services; the user brings their own AI subscription. Platforms: **Linux and Windows** only (no macOS). No paid code-signing certificate, so no auto-update: new versions are downloaded manually. | D3, X4 |
| 12 | Versioning | Four-part version `MAJOR.MINOR.PATCH.BUILD`, starting at **0.1.0.0** (see "Versioning" in `AGENTS.md`). | all |
| 13 | Licenses of dependencies | Project is MIT. No GPL or AGPL dependencies. LGPL, MPL and EPL only with the coordinator's approval recorded here. `THIRD_PARTY_NOTICES.md` is generated (`make notices`) and committed whenever a lockfile changes. | X1, all |
| 14 | Repository | Public, open source. `CONTRIBUTING.md` in the root. `.claude/` (settings, agents, skills) and `skills-lock.json` are versioned; `.claude/settings.local.json` is not. The owner creates the GitHub remote. | X0 |

| 15 | Database in the packaged app (was Q1) | **Embedded PostgreSQL**, same major version as development: the backend's `desktop` profile starts bundled PostgreSQL binaries (Linux and Windows) on `127.0.0.1` with a free port, data in the user's app-data folder, credentials generated per installation, clean stop with the app. One engine everywhere, so no SQL dialect drift and no dual testing. H2 and SQLite rejected (dialect differences, weaker PostgreSQL compatibility). Cost accepted: about 30–40 MB more per installer and about 1 s more at start. | B2, B12, D2, D3 |
| 16 | Java runtime in the package (was Q2) | **jlink'd JRE** from JDK 27.0.1.1 + Quarkus in JVM mode (fast-jar). The Windows runtime is produced from Linux with the Windows JDK's jmods, so packaging stays in Docker. Native image rejected for now: a Windows native build needs a Windows host, and GraalVM support for a non-LTS JDK lags. Can be revisited as its own task. | B2, D3 |
| 17 | Backend port (was Q4) | **Free port chosen by Electron at start**, on `127.0.0.1`, passed to the backend with the session token (environment variables); on bind failure Electron retries with a new port. Development keeps 8080. | D1, D2, B2 |

| 18 | UI libraries | **Tailwind CSS** (latest stable) for all styling, theme tokens taken from `logos/cores.css` (dark background, neon cyan/emerald accents); **Font Awesome Free** icons with the `fas fa-*` classes (solid style; `fab` only for brand logos); **AOS** (Animate On Scroll) for entrance animations. All bundled from npm, no CDN (the app works offline and the CSP allows only local files). AOS is disabled under `prefers-reduced-motion` and is refreshed on route changes; animations never delay content or interaction. Icons are decorative (`aria-hidden="true"`) unless they carry meaning, then they get a translated label. Licenses approved: Font Awesome Free (icons CC BY 4.0, fonts SIL OFL 1.1, code MIT), credited in `THIRD_PARTY_NOTICES.md`; Tailwind and AOS are MIT. | F1, F2–F5 |

## 2026-12-15 — end of wave 0

The owner approved wave 0 and asked the coordinator to choose these points.

| # | Topic | Decision | Tasks |
| --- | --- | --- | --- |
| 19 | Branches | Work happens on branch `dev`, created from `main` at the X0 commit. Coordinator commits go to `dev`; `main` receives a merge only when the owner asks. No push. | all |
| 20 | Line endings | `.gitattributes` keeps LF in the repository and the working tree (`* text=auto eol=lf`), CRLF only for Windows scripts (`*.bat`, `*.cmd`, `*.ps1`), binaries marked `binary`. Reason: this host has `core.autocrlf=true`, which checks files out as CRLF, and CRLF files break inside Linux containers through bind mounts. New task X5. | X5, all |
| 21 | Lane Makefiles (from X0) | A lane plugs into the root `Makefile` by creating `<lane>/Makefile` with at least `test` and `version` (`version` receives `SHIPCHECK_VERSION`). Lanes never edit the root `Makefile`; `make test-<lane>` skips while the lane Makefile is absent. A lane's first task removes its `.gitkeep`. | B2, F1, D1 |
| 22 | PostgreSQL major | Development is pinned to PostgreSQL 19.0 (X0). B2 and B12 check that Quarkus, the JDBC driver and the embedded binaries support 19; if any does not, they stop and the coordinator brings the fallback to the latest 18.x to the owner. | B2, B12 |
| 23 | Backend environment variables (from wave 2) | The backend takes these four settings only from environment variables, so Electron (D1, D2) and the Docker development environment (B2) agree before either is written: `SHIPCHECK_PORT` (listen port; 8080 in development), `SHIPCHECK_SESSION_TOKEN` (the per-session token of `SECURITY.md`; the backend refuses to start without it), `SHIPCHECK_ALLOWED_ORIGINS` (comma-separated CORS origins, never `*`; development default `http://localhost:4200`), `SHIPCHECK_ALLOWED_HOSTS` (comma-separated extra `Host` values, Docker development only; the packaged app sets none). `docs/desktop.md` (D1) says how Electron sets them; B2 lists them in `.env.example` and the backend README and reads nothing else for these four. Database variables belong to B2 and B12. | B2, D1, D2, X2 |

### Approvals

- Wave 0 (X0, commit `a3ef3c0`): approved by the owner on 2026-12-15.
- Wave 1 (X5 `45a28de`, B1: `docs/api.md` + `docs/api.openapi.yaml` 0.1.0): closed on 2026-12-15 at the owner's instruction to review B1 and close the wave, after three independent review passes and a clean OpenAPI lint. The 19 rows of "Decisions for the owner" in `docs/api.md` were settled by the coordinator under the owner's standing instruction to decide; the owner can overturn any of them before wave 2 code depends on it, and a later change bumps the contract version. Docker-development exceptions to localhost binding, Host checking and `/q/*` are recorded in `SECURITY.md`. The X0 follow-up `c7500a6` ("review fixes") is part of wave 0.

## Open questions (answer before the wave that needs them)

None.
