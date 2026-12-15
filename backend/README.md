# Backend (lane B)

Quarkus 4.0.2 on JDK 27.0.1.1: the local REST API of ShipCheck (`docs/api.md` + `docs/api.openapi.yaml`, the contract this lane owns). Task B2 is the base: request gate, health and version, database connection, migrations, the test pyramid and the coverage gate. Everything runs in Docker; nothing is installed on the host. Versions are pinned in `docs/testing.md`, "Tools".

## Commands

Run from the repository root, or with `make -C backend <target>`.

| Command | What it does |
| --- | --- |
| `make test-backend` | `make -C backend test`: unit, integration, functional and acceptance tests (the Quarkus tests and the process tests on the packaged jar), then the coverage gate |
| `make -C backend unit` / `integration` / `functional` / `acceptance` / `regression` | One layer of `docs/testing.md`, selected by JUnit tag |
| `make -C backend coverage` | The tests that run in the Quarkus test JVM, then the gate: lines, methods and classes each at least 80% |
| `make -C backend licenses` | Dependency inventory (compile and runtime scopes) on stdout, in the format of `infra/README.md`; the root `make inventory` and `make license-check` call it |
| `make -C backend version SHIPCHECK_VERSION=x.y.z.b` | Writes the version into the marked line of `pom.xml` (the root `make version` calls it). The contract test fails when `pom.xml` and the root `VERSION` differ |
| `make -C backend up` / `stop` | The dev backend in Docker (profile `dev`), published on `127.0.0.1:${BACKEND_PORT:-8080}` only; needs `SHIPCHECK_SESSION_TOKEN` |
| `make -C backend build` | Builds the build image once (JDK 27.0.1.1 and Maven 3.10.3); later runs reuse it |

How it runs: the repository is mounted read-only in a container that copies `pom.xml` and `src/` into the volume `shipcheck_backend-work` and runs Maven there, with the dependency cache in `shipcheck_backend-m2`. The test database is the Compose `postgres` service (never published on the host). `docs/` and `VERSION` are mounted read-only so that the contract tests read the real contract. The coverage report stays in the work volume (`/work/target/site/jacoco`).

## Environment

The four names are fixed by `DECISIONS.md` #23. The backend validates them from the process environment only, never from a properties file or a system property: first in `startup/Bootstrap`, before Quarkus starts, and again with the same rules in `startup/SettingsProducer` when the application starts, through the bean `startup/ProcessEnvironment` (the tests replace that bean with `support/TestEnvironment`, which holds a random token per run). Quarkus itself receives the port through `quarkus.http.port=${SHIPCHECK_PORT}` in `application.properties`. The profile comes from `QUARKUS_PROFILE` (or the `quarkus.profile` property).

| Variable | Rule | Default |
| --- | --- | --- |
| `SHIPCHECK_SESSION_TOKEN` | Mandatory in every profile. `[A-Za-z0-9_-]`, at least 43 characters (256 bits as base64url). Never logged, echoed or exported; compared in constant time | none |
| `SHIPCHECK_PORT` | Integer 1024 to 65535, no leading zero. Mandatory outside the `dev` and `test` profiles | `8080` in `dev`, random in `test` |
| `SHIPCHECK_ALLOWED_ORIGINS` | Comma-separated `scheme://host[:port]`, no `*`, no `null`, no path. Mandatory outside `dev` and `test` | `http://localhost:4200` in `dev` and `test` |
| `SHIPCHECK_ALLOWED_HOSTS` | Extra `Host` values besides `127.0.0.1` and `localhost` (host names without port, for Compose service names). Honored in `dev` and `test` only | none |
| `QUARKUS_PROFILE` | `dev` (Docker development), `desktop` (packaged app, set by Electron), none means a plain strict `prod` run | none |
| `QUARKUS_DATASOURCE_JDBC_URL`, `_USERNAME`, `_PASSWORD` | The database, Quarkus-native names. In the `desktop` profile B12 will start an embedded PostgreSQL and set them itself | set by Compose from `POSTGRES_*` |
| `BACKEND_PORT` | Host port for `make -C backend up` only (published on `127.0.0.1`) | `8080` |

A development token is generated locally and kept in the untracked `.env`, for example: `openssl rand -base64 32 | tr '+/' '-_' | tr -d '='`. No token is ever written in a versioned file; the test suite creates a random one per run.

**Invalid configuration** exits with code **78** before the HTTP port is opened, with one `ERROR` line per problem on standard error that names the variable and the rule, never its value. Tests: `startup/EnvironmentValidatorTest`, `startup/BootstrapTest`, and the matrix of `it/B2AcceptanceIT` (launches the packaged jar).

## Request gate

`http/RequestGate` is the first handler of every request and applies, in the order of `docs/api.md` ("Check order", first failure wins): Host (403), CORS preflight, token (401 with `WWW-Authenticate: Bearer`), routing (404 and 405 with `Allow`), body required but empty (400), media type (415), body size (413, 64 KiB), then JSON parsing and validation in the resource layer. `Cache-Control: no-store` is on every response, the CORS headers only on responses to an allowed origin, redirects never happen, and `/q/*` does not exist. Any failure becomes `{"code": ..., "params": {...}}` through `http/ErrorWriter`, `http/FailureHandler` or `api/ErrorMappers`; display text, exception details and secrets never reach the response. Each rule is a test in `http/RequestGateTest`.

The routes are read from the `@Path` resources (`http/RouteTable`); a resource method that reads a body declares `@Consumes` on the method, and its first media type is the `expected` of a 415.

## For the next tasks

- **B3 and later** add Flyway migrations as `src/main/resources/db/migration/V<n>__<name>.sql` (`V1` is the empty baseline) and resources under `io.shipcheck.backend.api`. A new operation must also be in `docs/api.openapi.yaml`: `contract/OpenApiContractTest` fails for an undocumented route and lists the contract operations that are not implemented yet (settings, until B6).
- **B6**: the `/settings` operations; remove them from `NOT_YET_IMPLEMENTED` in the contract test. `support/TestSupportResource` (test code only) already carries a merge-patch route that shows how a body-taking method is declared.
- **B12** (`desktop` profile): `startup/Bootstrap.launch` is the place after the configuration check and before `Quarkus.run`; `startup/ExitCodes.DATABASE` (69) is reserved. The stdin lifeline (closing standard input is the stop request) and the embedded PostgreSQL belong there. The `dev` profile must keep ignoring end of file on standard input (tested in `it/B2AcceptanceIT`). Until B12 the `desktop` profile takes its database from `QUARKUS_DATASOURCE_*`.
- Logs: no ANSI colors anywhere. The Quarkus log is plain text with ISO timestamps, except in the `desktop` profile, where it is one JSON object per line on standard output, written as UTF-8 even under `LC_ALL=C`. That needs `Main` to call `Bootstrap.useUtf8ForTheLog()` before Quarkus starts: the JBoss console handler takes its charset from `stdout.encoding`, which is the locale's (ASCII under `LC_ALL=C`), and wrote non-ASCII text as `?`. Proved on the packaged jar with a non-ASCII additional field in `it/B2AcceptanceIT`; the `desktop` profile is the only one for which UTF-8 is claimed. The lines printed before Quarkus starts (`ERROR invalid configuration ...`, `ERROR <variable>: <rule>`, `WARN ...`) are not JSON: they go to standard error as plain text, one event per line, no ANSI, in every profile. Nothing logs the token, the `Authorization` header or the database password: `http/LogHygieneTest`, `api/HealthWithoutDatabaseTest`, and the scans of standard output and error of the real process in `it/B2AcceptanceIT` for the `desktop`, `dev` and `prod` profiles.

## Tests

| Layer (tag) | Where | Notes |
| --- | --- | --- |
| unit | `startup/`, `http/PolicyTest`, `http/RouteTableTest`, `http/HandlerUnitTest`, `api/ErrorCatalogueTest`, `api/RequestBodyInterceptorTest`, `db/JdbcDatabaseProbeTest`, `tooling/` (except `SetVersionScriptTest`) | No I/O; `support/Fakes` replaces a Vert.x exchange |
| integration | `db/FlywayMigrationTest`, `tooling/SetVersionScriptTest` | Migrations on a throwaway database of the Compose PostgreSQL, created and dropped by the test; `docker/set-version.sh` run with `sh` on copies of a pom |
| functional | `api/`, `http/RequestGateTest`, `http/LogHygieneTest`, `contract/OpenApiContractTest` | `@QuarkusTest` with REST Assured; the contract test validates every response of an implemented operation, and every example of the contract, against `docs/api.openapi.yaml` (JSON Schema 2020-12) |
| acceptance | `B2AcceptanceTest` (HTTP), `it/B2AcceptanceIT` (process) | The IT starts `target/quarkus-app/quarkus-run.jar` with a controlled environment: exit 78 matrix with a poll that nothing is served, first 200 within `START_TIMEOUT_MS` (60 s), loopback-only bind (listener table of the namespace), JSON log, secret scans per profile, SIGTERM stop, `dev` profile and standard input |
| regression | none yet | A bug fix adds a test named after the bug (tag `regression`) |

`tooling/CoverageGate` is the coverage gate: a method counts when all its lines ran, a class when at least one method ran and at least 80% of its methods count. Classes with no code (interfaces, constant holders) are not counted. `tooling/Inventory` turns the CycloneDX BOM into the license inventory and fails closed on a license it does not know.

Known limits: `Main` is only exercised by the process tests, which JaCoCo does not instrument, so it counts as the one uncovered class. A malformed HTTP request line or header is answered by Netty before the gate runs, with a plain 400 that is not the JSON error format (the contract's error format starts at the application layer).
