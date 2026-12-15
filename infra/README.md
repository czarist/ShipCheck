# infra (lane X)

Docker Compose, the root `Makefile`, CI workflows and the license tooling. Everything runs in Docker; the host needs Docker, Compose, git and GNU make 4.2 or newer.

## Targets owned here

| Target | What it does |
| --- | --- |
| `make check-infra` | `check-version`, `check-compose`, `check-stack`, `lint-workflows`, `test-infra`; what `.github/workflows/infra.yml` runs |
| `make test-infra` | `test-infra-python` (unit tests of the `infra/scripts` tools and the structure rules for the workflows, Compose files and the Makefile, all in Docker), `test-infra-probe` (the inventory probe against throwaway layouts, with GNU make) and `test-infra-stack` (the integrated environment's wiring through the real Makefile, below) |
| `make lint-workflows` | `actionlint` (Docker) on every workflow |
| `make inventory` | Collects each lane's dependency inventory into `infra/inventory/<lane>.tsv` (ignored by git); defined in `infra/license.mk` |
| `make license-check` | Fails on GPL/AGPL and on any license that is not permissive or approved (policy below) |
| `make notices` | Regenerates `THIRD_PARTY_NOTICES.md` from the inventories (deterministic, LF) |
| `make notices-check` | Fails when the committed `THIRD_PARTY_NOTICES.md` is stale |
| `make info` | Versions of the host tools (CI prints them first) |
| `make env` | Writes a local `.env`: a full copy of `.env.example` with a generated session token that is never printed; refuses to overwrite an existing file |
| `make up` | The integrated environment (below): `preflight`, then PostgreSQL, the backend and the dev server; `FRONTEND=0` leaves the dev server out |
| `make smoke` | `make up`, then the HTTP checks, the published-port check and the log scan (below); every step runs to the end and any failure makes the status non-zero |
| `make down` | `docker compose rm --stop --force backend frontend-dev postgres`: those containers, stopped first; the network and the volumes stay; never `-v` or `--remove-orphans` |
| `make preflight` | The environment rules of `make up`, without starting anything |
| `make check-stack` | Parses the rendered, merged Compose configuration of the stack (part of `check-infra`) |

`make test` runs `check-infra` and every lane's `test-<lane>`; `make test-all` adds `license-check` and `notices-check`.

## Integrated environment (X2)

```sh
make env                        # once: .env from .env.example with a generated session token (never printed)
make up                         # PostgreSQL (internal), backend on 127.0.0.1:${BACKEND_PORT:-8080}, dev server on 127.0.0.1:${FRONTEND_PORT:-4200}
make up FRONTEND=0              # the backend only (FRONTEND=no or FRONTEND=false do the same)
make smoke                      # `make up`, then the checks; the dev server is checked when it runs
make down
```

`make env` and `make up smoke` are two invocations, never `make env up`: the Makefile picks `.env` or `.env.example` when it starts, so a `.env` written by the same invocation would not be seen by it. `make env` writes a full copy of `.env.example` (the local `.env` replaces it, it is not merged) with `SHIPCHECK_SESSION_TOKEN` set to a fresh 256-bit token. The token is generated in the `infra-tools` container (no network, read-only) and redirected by the shell straight into the file, so it is not printed or logged; the file is written under a temporary name, renamed only on success and removed on any failure, with mode 0600 where the system has modes. It refuses to overwrite an existing file (move it away or edit it by hand) and needs `sh` (Linux, macOS, Git Bash). Without it, `make up` explains the rules and how to generate a token by hand.

The stack is the root `docker-compose.yml`, `backend/docker-compose.backend.yml`, `frontend/docker-compose.yml` and `docker-compose.integrated.yml`, merged in that order (`STACK` in the Makefile). The last file only adds what no lane can know: a readiness probe for `up --wait` (bash's `/dev/tcp`, because the runtime image has no curl; it accepts the 401 of an unauthenticated request), the `SHIPCHECK_ALLOWED_HOSTS` default below and the two port probes. It changes no lane file. Project name `shipcheck`; only `127.0.0.1` is published; PostgreSQL never.

**The dev server is part of `make up` by default.** The first start installs its npm dependencies into the `frontend_node_modules` volume and builds: the network is needed once and it takes minutes (the wait is 600 s, against 120 s for the backend alone); later starts take seconds. `frontend-dev` is lane F's service (`frontend/docker-compose.yml`): it runs as the host user with `frontend/` bind-mounted writable and, unlike the infra tool containers, is not read-only or capability-dropped. Hardening it is lane F's decision; `make check-stack` only enforces the rules listed below on it. `make up FRONTEND=0` starts the backend alone.

**`SHIPCHECK_ALLOWED_HOSTS`.** The dev proxy reaches the backend as `backend:8080`, so with the dev server in the run the default is `backend` (`docs/api.md` "Host"; the Makefile exports `STACK_ALLOWED_HOSTS=backend` only then). `make up FRONTEND=0` leaves the loopback names only. A value in the environment or `.env` always wins. `SHIPCHECK_ALLOWED_ORIGINS` is not widened here: the packaged app's `app://shipcheck` belongs to the Electron `external` run (not part of this stage).

**`make up` order.** (1) `preflight` in a container without network: `SHIPCHECK_SESSION_TOKEN` set, only `[A-Za-z0-9_-]`, at least 43 characters (the backend's own rule, `docs/api.md`); `BACKEND_PORT` and `FRONTEND_PORT` (the latter only with the dev server) a number from 1024 to 65535 (a rule of this environment: lower host ports need privileges on some systems), different from each other. Compose gives it the values the backend will get (shell, then `.env`, then `.env.example`). It prints the rule and how to generate a token, never the token and not even its length. (2) A probe container tries the host port binding, so a taken port fails in a second with the name of the variable to change, before the backend image is built; skipped for a service that already runs. (3) `docker compose up -d --build --wait` of the named services. It always builds: BuildKit's cache makes an unchanged image cheap, and a stale image cannot pass for the current `VERSION` (`make smoke` would catch it too, `version.matches`). Nothing is started when (1) or (2) fails. When (3) fails or times out, `make up` prints `docker compose ps --all`, the last 40 log lines of the backend (and dev server) and an explanation, and returns a failing status; the containers that did start are left for inspection.

**`make smoke`** runs `make up`, then three steps inside the project network, in the `infra-smoke` container (python, standard library, user 65534, read-only, no capabilities, no Docker socket, nothing published). Every step runs to the end whatever the earlier ones did (`make -k`), so one run shows every problem; the status is non-zero when any step failed. The dev server is checked whenever a `frontend-dev` container of the project is running, whether this run started it or an earlier `make up` did.

| Step | What it proves |
| --- | --- |
| `checks` | Waits for `GET /api/v1/health` with the token (never a log line, `START_TIMEOUT_MS` 60 s), then: 401 `auth.token_missing` and a wrong token 401 `auth.token_invalid`, both with `WWW-Authenticate: Bearer`, the token never echoed; 200 `UP` with the database `UP`; `/version` has the `VERSION` file's version (a stale image fails here) and a `MAJOR.MINOR.PATCH` `apiVersion` (its number is not compared with the YAML: a backend that has not implemented the newest contract answers an older one); a foreign `Host` is 403 `request.host_not_allowed` even without a token; `127.0.0.1`, `localhost` and each `SHIPCHECK_ALLOWED_HOSTS` entry are accepted; for EVERY configured origin the CORS preflight is 204 with exactly that origin, `Access-Control-Allow-Methods` (at least `GET`, `PATCH`, `OPTIONS`, no `*`), `Access-Control-Allow-Headers` (`Authorization`, `Content-Type`), `Access-Control-Max-Age: 600` and `Vary: Origin`, and an ordinary response names that origin with `Vary: Origin`; another origin and `null` get an empty 403 without CORS headers and no response carries an origin for them; an unknown route is 404 `resource.not_found` with the token and 401 without it; `Cache-Control: no-store` on every response seen. With the dev server (flag `--frontend`): the page is served, `/api/v1/health` without `Authorization` is 200 (the proxy adds the token), a forged `Authorization` is replaced, `no-store` survives, another `Host` (DNS rebinding) is not answered with 200, and the token is in no header or body of the page, its scripts and styles or the proxied answers |
| `ports` | `docker compose ps --format json` on stdin: PostgreSQL publishes nothing; the backend (and the dev server) only `127.0.0.1:<configured port>` to 8080 (4200); any other service publishes nothing; the stack must be running |
| `logs` | `docker compose logs` of the backend (and the dev server) on stdin: neither the session token nor the database password appears (CP13 of `docs/desktop.md`), and the input is not empty |

Messages pass through a redaction of the token, so a faulty service that echoes it does not make the smoke print it.

**`make down`** is `docker compose rm --stop --force backend frontend-dev postgres`: those three containers, stopped first. The network and the volumes stay, and it never uses `-v` or `--remove-orphans`, so the containers of other services of the project (the desktop lane's, for instance) are left alone. Lanes share one Compose project and its `postgres`: `make test-backend` uses the same container, so do not run `make down` while backend tests run.

**`make check-stack`** (also in `make check-infra`, so CI) is the static counterpart: it parses the merged, rendered configuration and fails on a port published beyond `127.0.0.1` or without a fixed host port, a published PostgreSQL, a published port that is not in the fixed list `ALLOWED_PUBLISHED` of `infra/scripts/check_stack.py` (a lane that adds a port gets a failing check until the infra lane adds it there on purpose, with a line here and in `SECURITY.md`), host networking or a `container:`/`service:` network, `pid` or `ipc`, `userns_mode`, `uts` or `cgroup` set to `host`, a `cgroup_parent`, `privileged`, `cap_add`, `devices`, `extra_hosts`, a `security_opt` that removes a confinement (`unconfined`, `label=disable`, `no-new-privileges:false`), a bind mount of `/`, a drive root, `/run`, `/var/run`, `/proc`, `/sys`, `/etc`, `/dev`, `/var/lib/docker` (and below the trees), any `.sock` file or the Windows Docker pipe, an unpinned image (a `shipcheck-*` image only with a `build:` section), a wildcard origin or a missing backend healthcheck.

**Tests** (`make test-infra`): `test_preflight.py`, `test_mkenv.py`, `test_smoke.py` (an in-process fake backend and dev proxy; the clean run passes, and each injected fault fails the matching check, never printing the token), `test_check_stack.py`, `test_stack_files.py` (structure of the services and the Makefile wiring) and `infra/tests/stack/Makefile` (25 cases through the real root Makefile: an unset, short or misspelt token, bad and equal ports, a smoke without a token, dry runs of `up`, `smoke` and `down` with and without the dev server, `up-failed`, `make env` end to end, and two host ports occupied by a throwaway container that the test starts and removes by name). Every stack case names a Compose project of its own (`shipcheck-x2-dry-run`), so the real project is never started, stopped or inspected by the tests; it takes about two minutes because each case starts a few Compose commands. The real run (`make up smoke` with and without the dev server, a negative run, `make down`) is the manual check of the task and is recorded, dated, in `docs/testing.md`.

**Known limits.** The smoke container shares the project network, so it can reach the internet like any bridge container; it runs only code of this repository. The host side of the published port (that something on the host can connect to `127.0.0.1:8080`) is not exercised from a container: `ports` proves what Docker publishes, which is what decides the binding. On Docker Desktop (Windows) the engine does not report a clash for a host port it chose itself, only for an explicit one, which is what `make up` asks for; the stack tests hold the port explicitly for that reason. A host process (not a container) that holds the port was not exercised. A Windows host does not enforce the owner of a bind mount, so the uid 1001 case of the GitHub runner was reproduced with a throwaway volume whose files belong to 1001 (preflight and smoke ran as user 65534 and as 1001 on it). The Electron `external` run is not part of this stage.

## Lane contract: `licenses` (extends DECISIONS.md #21)

A lane Makefile provides a `licenses` target as soon as the lane has dependencies. The target prints the lane's dependency inventory on **stdout and nothing else** (progress and Docker output go to stderr); it runs in Docker like every other lane target, is `.PHONY`, and does not call `$(MAKE)` (the root probes the target with `make -q`, which still runs `$(MAKE)` lines).

```text
# shipcheck-inventory v1
<name><TAB><version><TAB><SPDX license expression>[<TAB><https URL>]
```

- The first non-blank line is the header above; output without it fails the check (it catches an empty or polluted stdout).
- One component per line, fields separated by a TAB. `#` lines and blank lines are ignored.
- Cells (name, version, license, URL) contain no control or format character (bidi marks and overrides, zero-width characters, line separators) and none of `` ` `` `|` `<` `>` `[` `]` `~`. A URL containing `~` is rejected; leave the URL out. The URL is optional and must be `http(s)`.
- The license is an SPDX expression of at most 512 characters, nested at most 16 parentheses deep, with the operators `AND`, `OR` and `WITH` in upper case (`MIT or ISC` is not valid). Examples: `MIT`, `Apache-2.0 OR MIT`, `(CC-BY-4.0 AND OFL-1.1 AND MIT)`. The lane maps free-text names (Maven POM names, npm `SEE LICENSE IN`) to SPDX; a value that is not valid SPDX is rejected, and one that reads as GPL/AGPL (`GPL v3`, `GNU General Public License`) says so.
- Scope: what ships in the product, that is runtime and bundled components with their transitive dependencies (npm without dev dependencies, Maven `compile` and `runtime` scopes), plus anything bundled into the installer (fonts, icons, the JRE, the PostgreSQL binaries). Test and build tools that are not shipped are out of scope unless the owner decides otherwise.
- Pin the inventory tool's image like every other tool (`docs/testing.md` "Tools").

### What the root does for each lane

`infra/license.mk` runs the probe `make -q licenses` in `<lane>/`. It runs no recipe: it prints nothing when the target exists, and GNU make's own `No rule to make target 'licenses'.` when it does not.

| Lane state | Result |
| --- | --- |
| No `<lane>/Makefile` | skipped (the lane does not exist yet); the notices say "No dependencies yet" |
| Makefile with a `licenses` target | the target runs and its stdout is the inventory |
| Makefile without the target, and no dependency manifest | skipped |
| Makefile without the target, and `<lane>/package-lock.json`, `<lane>/pom.xml` or `<lane>/*/pom.xml` exists | **error**: a lane with dependencies must publish its inventory (fail closed) |
| Any other probe output (syntax error, missing include, warning, a prerequisite of `licenses` that cannot be built) | **error**, with the output shown |

Only the exact "no rule" message counts as "no target". A translated make message is not recognised and so ends in the error row (fail closed, with the output shown): run `LC_ALL=C make ...` if that happens. The GitHub runner is English.

Every row above, with each manifest kind (`package-lock.json`, `pom.xml`, `*/pom.xml`), is exercised by `make test-infra` (`infra/tests/probe/Makefile` drives `infra/license.mk` against the throwaway layouts in `infra/tests/probe/cases/`). It needs nothing but GNU make.

## License policy

Applied to every leaf of the SPDX expression; `OR` needs one acceptable branch, `AND` needs all.

| Class | Examples | Result |
| --- | --- | --- |
| Permissive (built in) | MIT, Apache-2.0, BSD-1/2/3-Clause, ISC, 0BSD, Unlicense, CC0-1.0, Zlib, BlueOak-1.0.0, Python-2.0, PSF-2.0, PostgreSQL, BSL-1.0, X11, NCSA, curl, Unicode-3.0, Unicode-DFS-2016 | passes |
| GPL / AGPL family | GPL-*, AGPL-* (also `WITH` an exception, and `+`), SSPL-1.0 | fails, can never be approved |
| Weak copyleft | LGPL-*, MPL-*, EPL-*, CDDL-*, CPL-*, EUPL-*, OSL-*, CECILL-*, MS-RL | fails unless approved for that package |
| Anything else | CC-BY-4.0, OFL-1.1, custom, `UNKNOWN`, `UNLICENSED`, free text | fails unless approved for that package |

Approvals live in `DECISIONS.md` (decision 13: only the coordinator approves). The check reads the table under a heading that starts with `License approvals` (any level 2 to 6) up to the next heading; each row is `| package | license | decision |`, the package may use `*`, and approval is per package and per license id:

```markdown
### License approvals

| Package | License | Decision |
| --- | --- | --- |
| `@fortawesome/fontawesome-free` | CC-BY-4.0 | #18 |
| `@fortawesome/fontawesome-free` | OFL-1.1 | #18 |
```

No such section means no approvals. A row whose license is GPL/AGPL is an error, and so is one that only spells it differently (`GPL v3`, `GPLv3`, `AGPLv3`, `GNU General Public License`, `GNU Affero General Public License`, any case). Adding to the built-in permissive list is an infra task.

### Font Awesome

DECISIONS #18 approves Font Awesome Free. F1 must use `@fortawesome/fontawesome-free`, which provides the `fas fa-*` classes. The `@fortawesome/free-*-svg-icons` packages (and `font-awesome`) have no approval row; if the frontend ever needs one, the coordinator adds a row for it first.

## THIRD_PARTY_NOTICES.md

Generated, never edited by hand: a header, one section per lane (a table of component, version and license, or "No dependencies yet"), and the Font Awesome Free credit of DECISIONS.md #18, which appears only when an inventory lists `@fortawesome/fontawesome-free` (or, should it ever be approved, a `@fortawesome/free-*-svg-icons` package or `font-awesome`). Run `make notices` and commit the file with every lockfile change; `make notices-check` runs in CI.

The file lists names, versions and licenses. Full license and copyright texts that the installers must ship are a task for D3 and X4.

## Tooling container

`infra-tools` (Compose, profile `tools`) is `python:3.15.3-alpine3.25` running standard-library Python: no network, no capabilities, `no-new-privileges`, read-only root and mounts, a small tmpfs `/tmp`, user 65534 (tested by `infra/tests/test_compose.py`). It never writes to the repository: `make notices` redirects its stdout after a validation pass, so a malformed inventory cannot truncate the committed file. In any other failure git restores `THIRD_PARTY_NOTICES.md`.

## CI

| Workflow | Runs | Triggers on changes to |
| --- | --- | --- |
| `backend.yml` | `make test-backend` | `backend/`, the contracts it consumes (`docs/api.md`, `docs/api.openapi.yaml`, `docs/module-interface.md`, `docs/manifest.md`, `docs/input-sequence.md`, `docs/desktop.md`, `docs/i18n.md`), the shared files below, itself |
| `frontend.yml` | `make test-frontend` | `frontend/`, `logos/`, `docs/api.md`, `docs/api.openapi.yaml`, `docs/i18n.md`, `docs/input-sequence.md`, `docs/desktop.md`, the shared files, itself |
| `desktop.yml` | `make test-desktop` | `desktop/`, `frontend/` (build and locale files), `logos/`, `docs/desktop.md`, `docs/api.md`, `docs/api.openapi.yaml`, `docs/i18n.md`, the shared files, itself |
| `infra.yml` | `make -k check-infra` | `.github/`, `infra/`, the shared files, and the two lane Compose files `make check-stack` merges (`backend/docker-compose.backend.yml`, `frontend/docker-compose.yml`) |
| `licenses.yml` | `make -k license-check notices-check` | lockfiles and lane Makefiles, `THIRD_PARTY_NOTICES.md`, `DECISIONS.md`, `infra/`, the shared files, itself |

Shared files: `VERSION`, `Makefile`, `docker-compose*.yml`, `.env.example`. `make test-infra` fails if a lane workflow loses one of the paths it needs (`infra/tests/test_workflows.py`), so extend that list together with the workflow.

All run on `ubuntu-24.04` with `permissions: contents: read`, one concurrency group per workflow and ref (a new push cancels the older run), `timeout-minutes` on every job, no secrets, and `actions/checkout` pinned by commit SHA with `persist-credentials: false`. They run on pushes to `main` and `dev`, on pull requests and by hand. Path filters are not evaluated for tag pushes, so a `v<version>` tag runs every workflow: that is the full gate. Releases are the X4 workflow, not these. `make test-infra` enforces these rules on every workflow.

To bump an action: read the new tag's commit SHA from the action's repository (`git ls-remote --tags https://github.com/<owner>/<repo>`; for an annotated tag use the `^{}` line), replace the SHA and the `# vX.Y.Z` comment, update `docs/testing.md` "Tools", and run `make check-infra`.
