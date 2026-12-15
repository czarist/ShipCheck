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
| B2 | `make test-backend` builds and runs every backend layer in Docker (JDK 27.0.1.1, Maven), then the coverage gate: lines, methods and classes each at least 80% | `make test-backend`; the gate itself: `tooling/CoverageGateTest` |
| B2 | `GET /health` is 200 `UP` with the database and 503 `DOWN` without it (no stack trace, connection string or password in the answer or the log); `GET /version` answers without the database | `B2AcceptanceTest`, `api/HealthAndVersionTest`, `api/HealthWithoutDatabaseTest`, `db/JdbcDatabaseProbeTest` |
| B2 | Migrations run from an empty database (Flyway baseline) | `db/FlywayMigrationTest` |
| B2 | An invalid `SHIPCHECK_SESSION_TOKEN`, `SHIPCHECK_PORT` or `SHIPCHECK_ALLOWED_ORIGINS` (a missing `SHIPCHECK_PORT` included) exits with 78 within 10 s, before any request is served, naming the variable and never its value | `startup/EnvironmentValidatorTest`, `startup/BootstrapTest` (the application is never started), `it/B2AcceptanceIT` (`givenAnInvalidConfiguration_whenTheBackendStarts_thenItExits78AndNeverServes`, polling the port from the spawn, `desktop` and `prod`) |
| B2 | Desktop profile: the exact origin `app://shipcheck` is allowed, any other origin, `null` and `*` are refused; a foreign `Host` is 403 | `B2AcceptanceTest`, `http/RequestGateTest`, `it/B2AcceptanceIT` (`givenAValidDesktopConfiguration_whenRequestsCarryOtherHostsOrOrigins_...`) |
| B2 | The session token is required on every request except the preflight and compared in constant time; 401 carries `WWW-Authenticate: Bearer`; `Cache-Control: no-store` on every response | `http/RequestGateTest`, `http/PolicyTest`, `B2AcceptanceTest`, `it/B2AcceptanceIT` (`givenAValidDesktopConfiguration_whenTheBackendRuns_thenItServesTheContractWithTheToken`) |
| B2 | The backend binds 127.0.0.1 only in the desktop profile (Linux listener table, every other address of the container refused) | `it/B2AcceptanceIT` (`givenTheDesktopProfileOnLinux_whenTheBackendRuns_thenOnlyTheIpv4LoopbackSocketListensAndNoOtherAddressAnswers`); the `dev` bind to 0.0.0.0 inside Docker is deliberate and not asserted there |
| B2 | The first 200 of `/health` arrives within `START_TIMEOUT_MS` (60 s) of the spawn (CP5); SIGTERM stops the process within `STOP_GRACE_MS` (10 s); the `dev` profile ignores end of file on standard input | `it/B2AcceptanceIT` (`@BeforeAll`, `givenARunningDesktopBackend_whenItReceivesSigterm_...`, `givenTheDevProfile_whenStandardInputIsClosed_...`) |
| B2 | Neither the token nor the database password is logged, in the `desktop` (JSON, UTF-8, no ANSI), `dev` and `prod` (text) profiles | `http/LogHygieneTest`, `api/HealthWithoutDatabaseTest`, `it/B2AcceptanceIT` (`givenARunningDesktopBackend_whenRequestsWithAndWithoutTokensWereMade_...`, `givenARunningTextProfile_...`) |
| B2 | Every error is `{code, params}` with a stable code and no display text, exception detail or secret | `api/ErrorCatalogueTest`, `api/ErrorFormatTest`, `api/RequestBodyInterceptorTest`, `http/HandlerUnitTest`, `contract/OpenApiContractTest` |
| B2 | The implementation matches `docs/api.openapi.yaml` 0.1.1 and `pom.xml` matches `VERSION` | `contract/OpenApiContractTest` |
| B2 | `make licenses` prints the dependency inventory in the format of `infra/README.md`; an unknown license fails closed | `tooling/InventoryTest`, `make license-check` |
| B2 | `make version` writes four numeric parts into the marked line of `pom.xml` only, rejects anything else, and fails when the marker is missing | `tooling/SetVersionScriptTest` |
| D1 | The shell loads the packaged build under `app://shipcheck` with the strict CSP, hardened window and menus from the locale files, and shuts down cleanly | `tests/acceptance/d1.acceptance.spec.ts` (desktop) |
| F1 | Strict CSP with zero violations, the i18n contract, runtime language switch, axe in both languages, the typed client against the mocked API | `src/app/f1.acceptance.spec.ts`, `tools/acceptance/f1.acceptance.test.ts`, `tests/browser/f1.acceptance.pw.ts` (frontend) |
| D2 | Electron starts the backend with a token and a free loopback port, waits for health (401 first, then the token), restarts it after a crash, and stops it with the app leaving no process and no token on disk | `tests/acceptance/d2.acceptance.spec.ts` (desktop) |
| D2 | CP4, CP5, CP9, CP10, CP13, CP15 (packaged layout) and CP17 on real processes against the fake backend | `tests/functional/backend-lifecycle.spec.ts`, `tests/unit/network-surface.test.ts`, `tests/unit/backend-*.test.ts` (desktop) |
| D2 | CP15 (packaged environment at process level), CP18 to CP21 on the real Electron: one backend per userData, quit through every route, `backend.log`, no token on disk or in the HTTP cache | `tests/functional/backend-electron.spec.ts` (desktop) |

## Regression

| Bug | Test |
| --- | --- |
| A failed restart that failed again with the same code never reached the page (the supervisor did not emit `starting` on restart) | `tests/regression/failed-restart-repeats.spec.ts`, `tests/unit/supervisor.test.ts`, `tests/unit/backend-managed.test.ts` (desktop) |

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
| Desktop shell runtime | `electron` (MIT), pinned in `desktop/package.json` | `45.7.0` (D1) |
| Desktop test image | `node` image, Debian 13 (trixie) | `26.15.0-trixie-slim` (D1) |
| Desktop headless display | Xvfb and `xvfb-run` from the image's Debian 13 apt | `2:21.1.16-1.3+deb13u4` (xauth `1:1.1.2-1.1`), the distro package at the first build of the image (D1) |
| Desktop unit tests and coverage | `vitest`, `@vitest/coverage-v8`, `vite` (peer of vitest) | `5.1.2`, `5.1.2`, `8.4.3` (D1) |
| Desktop Electron tests | `@playwright/test` (`_electron`) | `1.66.0` (D1) |
| Desktop bundler | `esbuild` | `0.28.2` (D1) |
| Desktop typecheck | `typescript` (native port, `tsc`), `@types/node` | `7.0.2`, `24.19.5` (D1) |
| Backend JDK (build and test) | `eclipse-temurin` image, Ubuntu 26.04 | `27.0.1.1_4-jdk-resolute`, digest `sha256:3240edc68020ae7017f807988f1cae752b5d083879a351c1f28dc6b270a084a2` (B2) |
| Backend JRE (dev runtime image) | `eclipse-temurin` image, Ubuntu 26.04 | `27.0.1.1_4-jre-resolute`, digest `sha256:76868e7c0f4a3fe21d1a86c2736fc2d0cf0e486b5164a0ca05e2c7044f9bbcab` (B2) |
| Backend build tool | Apache Maven, SHA-256 and SHA-512 checked in `backend/Dockerfile` | `3.10.3` (B2) |
| Backend framework | Quarkus, platform BOM and `quarkus-maven-plugin` | `4.0.2` (B2; its documentation names Java 21 as the minimum and 25 as recommended, JDK 27 builds, augments and runs it: proved by the B2 tests, `DECISIONS.md` #6) |
| Backend libraries (managed by the Quarkus BOM) | Flyway, PostgreSQL JDBC driver, Jackson 3, Vert.x, Agroal | `13.12.2` (warns that PostgreSQL 19 is newer than the 18 it was verified with; migrations run), `42.7.15`, `3.1.9`, `5.2.3`, `3.2.1` (B2) |
| Backend test libraries | JUnit, REST Assured, Hamcrest (BOM) and `com.networknt:json-schema-validator` (pinned in the pom) | `6.1.3`, `6.3.0`, `2.2`, `3.0.9` (B2) |
| Backend Maven plugins | compiler, resources, jar, surefire, failsafe | `3.16.0`, `3.5.0`, `3.5.1`, `3.7.0`, `3.7.0` (B2) |
| Backend coverage | JaCoCo: `jacoco-maven-plugin` (plain tests) and `quarkus-jacoco` (Quarkus tests), reports merged; gate in `backend/src/test/java/io/shipcheck/backend/tooling/CoverageGate.java` | `0.8.16` (B2) |
| Backend dependency inventory | `cyclonedx-maven-plugin`, turned into the `make licenses` format by `tooling/Inventory.java` | `2.9.3` (B2) |
| Frontend test image | `node` image, Debian 13 (trixie), plus the Chromium headless shell of the pinned Playwright (`frontend/Dockerfile`, image tag `shipcheck-frontend:node26.15.0-pw1.66.0`, built once) | `26.15.0-trixie-slim`, npm `11.21.3` (F1) |
| Frontend framework and build | `@angular/core`, `@angular/common`, `@angular/compiler`, `@angular/platform-browser`, `@angular/router` (zoneless, standalone); `@angular/build`, `@angular/cli`, `@angular/compiler-cli`; `typescript` (6.x, the range Angular 22 supports; desktop uses the native 7.x port); `rxjs`, `tslib` (Angular runtime dependencies); `@types/node` | `22.3.3`; `22.3.1`, `22.3.1`, `22.3.3`; `6.0.3`; `7.8.2`, `2.8.1`; `26.0.0` (F1) |
| Frontend styling and icons | `tailwindcss` with `@tailwindcss/postcss` (theme tokens of `logos/cores.css`); `postcss` (host of the Tailwind plugin); `@fortawesome/fontawesome-free` (`fas fa-*`, bundled, `DECISIONS.md` #18); `aos` with `@types/aos`; `lightningcss` (MPL-2.0, dev-only transitive of Tailwind, not pinned by the lane, never shipped: `DECISIONS.md` #28) | `4.3.5`, `4.3.5`; `8.5.35`; `7.3.1`; `2.3.4` with `3.0.8`; `1.33.0` (lockfile) (F1) |
| Frontend i18n | `@formatjs/icu-messageformat-parser` (ICU message parsing; formatting uses the platform `Intl`) | `3.5.23` (F1) |
| Frontend API client | `openapi-typescript` (types and examples generated from `docs/api.openapi.yaml`), `openapi-fetch`, `yaml` | `7.13.0`, `0.17.0`, `2.9.1` (F1) |
| Frontend unit tests and coverage | `vitest` (through `@angular/build:unit-test`, also runs `frontend/tools`), `@vitest/coverage-v8`, `jsdom`. Measured: `src/app/**` and `tools/**` (generated API types, tests and fixtures excluded); not measured: `src/main.ts`, `src/testing/**`, `scripts/*.ts`, `proxy.conf.mjs`, `tests/**` (`frontend/README.md`) | `5.1.2`, `5.1.2`, `31.3.0` (F1) |
| Frontend browser and accessibility tests | `@playwright/test` (Chromium headless shell, strict CSP, dev-proxy), `@axe-core/playwright` and `axe-core` (both MPL-2.0, dev only, never shipped: `DECISIONS.md` #28) | `1.66.0`, `4.14.1`, `4.14.1` (F1) |
| Frontend formatting | `prettier` | `3.10.3` (F1) |
| (further rows added by the task that introduces each tool) | | |
