# Testing programme – ShipCheck

Every layer has a `make` target and runs in Docker. Nothing is installed or run on the host besides Docker, Docker Compose, git and GNU make. This is the target programme: each layer is built by the task named in "Who builds what", and the reviewer checks that the task delivered it. Tool versions are pinned by the task that introduces them and recorded in "Tools".

`make test` runs the fast layers of every lane. `make test-all` runs every layer except performance and the manual checklist, each suite once. On a tag, CI runs the five workflows of `.github/workflows/` (path filters are not evaluated for tags), which together cover what `make test-all` runs; `make ci-test` is the local equivalent, with `make -k` so one failure does not hide the others.

Rule for every change: **coverage stays at or above 80% (lines, methods and classes) in each lane, and the layers the change touches are updated** (also in `AGENTS.md`).

## Layers

| # | Layer | Command | What it is | Lanes |
| --- | --- | --- | --- | --- |
| 1 | Unit | `make test-unit` | Pure logic, no I/O: analyzer rules (missing asset, broken reference, dead zone, axis consistency), parsers, value objects; Angular services and pipes; desktop main-process helpers; i18n check (every key in every locale, every finding/error code has a translation, no hardcoded UI text) | B, F, D |
| 2 | Integration | `make test-integration` | Code against a real boundary: PostgreSQL from the compose file (constraints, migrations, transactions), the file system (archive extraction, temp folders), the AI RestClient against a stub HTTP server | B |
| 3 | Functional | `make test-functional` | Through the public interface: every REST endpoint (Quarkus tests + RestAssured, AI faked) validated against the API contract (`docs/api.md` + `docs/api.openapi.yaml`); every Angular component and page mounted with the mocked API; Electron IPC through the preload API | B, F, D |
| 4 | End-to-end | `make e2e` | The real Electron app (Playwright for Electron, under xvfb) driving the real backend and database: open a sample build, get findings, AI on (stub) and off | X |
| 5 | Regression | `make test-regression` | One test per bug fixed (CHANGELOG "Fixed"), named after the bug: JUnit tag `regression`, `regression/` folders in frontend and desktop, `@regression` in Playwright | all |
| 6 | Acceptance | `make test-acceptance` | One file per task of `AGENTS.md`, named by the task ID (`B8AcceptanceTest`, `f3.acceptance.spec.ts`), in given/when/then form | all |
| 7 | Smoke | `make smoke` | The integrated stack and the packaged app start (embedded PostgreSQL on a free port included), answer health checks, bind only to 127.0.0.1, stop cleanly, and ship no local data or credentials | X, D |
| 8 | Performance | `make perf` | Analysis time and memory on a large sample build (budget per module); frontend bundle size budget; app start time | B, F, D |
| 9 | Security | `make security` | Dependency audit (Maven and npm), gitleaks, semgrep; tests for each requirement of `SECURITY.md`: zip slip, symlinks, archive bombs, XXE, session token, `Host` header, CORS, Electron window flags and CSP, key never logged | all |
| 10 | Usability / UI | `make test-ui` | axe (WCAG 2.1 A and AA) on every screen in `en` and `pt-BR`, keyboard navigation, minimum window size without overflow (longest locale), runtime language switch, AOS off under `prefers-reduced-motion`, no request leaves the app (no CDN), visual baselines of the dark theme | F, X |
| 11 | Compatibility | `make test-compat` | Installers built and started on Linux and Windows in CI (macOS is out of scope) | D, X |
| 12 | Manual | (checklist) | Run last, on the packaged app, by a person | `docs/manual-tests.md` |

### Integration versus functional

Integration tests exercise one piece against a real service and assert what only that service guarantees. Functional tests go through the REST layer, mount a component, or call IPC, with the project's fakes (AI client, file picker), and check behaviors.

## Who builds what

| Layer | First built by | Then extended by |
| --- | --- | --- |
| Root targets (`test`, `test-all`, `ci-test`, per-lane `test-<lane>`) | X0 | every lane base task |
| Unit, integration, functional, coverage gate (backend) | B2 | every B task |
| Unit, functional, coverage gate (frontend) | F1 | every F task |
| Unit, functional, coverage gate (desktop, headless) | D1 | every D task |
| Regression and acceptance | the first task of each lane | every task |
| Security (scanners) and CI | X1 | B4, B5, B6, D1 for the `SECURITY.md` tests |
| Smoke and end-to-end | X2 | X3, every UI task |
| Usability / UI | F2 | F3, F4, F5 |
| Performance | X3 | B8, B11 |
| Compatibility and manual checklist | D3 | X4 |

## Acceptance traceability

| Task | Criterion | Test |
| --- | --- | --- |
| X0 | PostgreSQL is internal only: no `ports:` key and no host networking on the `postgres` service | `make check-compose` (part of `make test`) |
| X0 | `VERSION` has four numeric parts; `make version` propagates it to lanes that have a Makefile | `make check-version` (part of `make test`) |
| X0 | Workflows are validated with `actionlint` when any exists | `make lint-workflows` (part of `make test`) |
| X1 | Workflows validated and follow the lane rules (SHA-pinned actions, read-only token, timeouts, `run:` calls only `make`) | `make lint-workflows`, `make test-infra` |
| X1 | No GPL/AGPL dependency; notices match the lane inventories | `make license-check`, `make notices-check` (part of `make test-all`) |

## Regression

| Bug | Test |
| --- | --- |
| (none yet) | |

## Coverage gate

`make coverage` fails if any measure is below 80% in any lane.

| Measure | Backend (JaCoCo) | Frontend and desktop (runner coverage) |
| --- | --- | --- |
| Lines | covered lines over lines | executed lines over lines |
| Methods | fully covered methods over methods | executed functions over functions |
| Classes | classes with at least one executed method **and** at least 80% of their methods fully covered | files with at least 80% of their functions executed |

Nothing is excluded except tests, generated code (API client generated from `docs/api.openapi.yaml`) and type-only files. Reports go to `coverage/` (not versioned).

## Tools

| What | Tool | Version |
| --- | --- | --- |
| Container runtime | Docker Engine / Compose (host, not pinned) | 29.10.1 / v5.8.1 (used in X0) |
| GNU make (host) | make | 4.4.1 (needs 4.2+ for `$(file <)`) |
| Database (dev, tests) | `postgres` image | `19.0-alpine3.25` |
| Workflow lint | `rhysd/actionlint` image | `1.7.12` |
| Infra tooling (license check, notices, infra tests) | `python` image, standard library only (`infra-tools` service, X1) | `3.15.3-alpine3.25` |
| CI runner | GitHub-hosted runner label | `ubuntu-24.04` (X1) |
| CI checkout | `actions/checkout`, pinned by commit SHA | `v7.0.1` = `3d3c42e5aac5ba805825da76410c181273ba90b1` (X1) |
| OpenAPI lint | `redocly/cli` image | `2.92.0` (B1: `docker run --rm -v <repo>/docs:/spec:ro redocly/cli:2.92.0 lint /spec/api.openapi.yaml`) |
| (further rows added by the task that introduces each tool) | | |
