# infra (lane X)

Docker Compose, the root `Makefile`, CI workflows and the license tooling. Everything runs in Docker; the host needs Docker, Compose, git and GNU make 4.2 or newer.

## Targets owned here

| Target | What it does |
| --- | --- |
| `make check-infra` | `check-version`, `check-compose`, `check-stack`, `check-stack-external`, `lint-workflows`, `test-infra`; what `.github/workflows/infra.yml` runs |
| `make test-infra` | `test-infra-python` (unit tests of the `infra/scripts` tools and the structure rules for the workflows, Compose files and the Makefile, all in Docker), `test-infra-probe` (the inventory probe against throwaway layouts, with GNU make) `test-infra-stack` (the integrated environment's wiring through the real Makefile, below) and `test-infra-security` (the wiring of `make security` against throwaway layouts and a fake `docker compose`, below) |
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
| `make check-stack` | Parses the rendered, merged Compose configuration of the stack (part of `check-infra`); with `EXTERNAL=1` it applies the rules of the external override too |
| `make check-stack-external` | `check-stack EXTERNAL=1`: the stack with `docker-compose.external.yml` merged must allow exactly `http://localhost:4200,app://shipcheck` and the Host name `backend` (part of `check-infra`) |
| `make frontend-build` | `make -C frontend build`: the production bundle that the Electron `external` run loads (`frontend/dist/shipcheck/browser/`) |
| `make desktop-image` | `make -C desktop image`: the desktop test image (Electron, Xvfb), built once and cached |
| `make smoke-external` | The real Electron app, headless, against the running stack (section "The Electron external run" below); exits with the status of the check |
| `make samples` | The sample builds of `docs/manifest.md` section 8 (X3 stage 1), generated into the Docker volume `samples` and read back (section "Sample builds" below); `make samples-verify` only compares, `make samples-clean` removes the volume |
| `make security` | Dependency audit, secret scan and static analysis over the lanes that exist (below); every part runs to the end, the status is non-zero when any failed; `LANES=frontend` narrows it to one lane |
| `make security-selftest` | Plants a vulnerable lockfile, a secret, a vulnerable class and a vulnerable TypeScript file and proves that each scanner refuses them |

`make test` runs `check-infra` and every lane's `test-<lane>`; `make test-all` adds `license-check`, `notices-check` and `security`.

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

**`SHIPCHECK_ALLOWED_HOSTS`.** The dev proxy reaches the backend as `backend:8080`, so with the dev server in the run the default is `backend` (`docs/api.md` "Host"; the Makefile exports `STACK_ALLOWED_HOSTS=backend` only then). `make up FRONTEND=0` leaves the loopback names only. A value in the environment or `.env` always wins. `SHIPCHECK_ALLOWED_ORIGINS` is not widened here: the packaged app's `app://shipcheck` belongs to the Electron `external` run, which has its own override (next section).

**`make up` order.** (1) `preflight` in a container without network: `SHIPCHECK_SESSION_TOKEN` set, only `[A-Za-z0-9_-]`, at least 43 characters (the backend's own rule, `docs/api.md`); `BACKEND_PORT` and `FRONTEND_PORT` (the latter only with the dev server) a number from 1024 to 65535 (a rule of this environment: lower host ports need privileges on some systems), different from each other. Compose gives it the values the backend will get (shell, then `.env`, then `.env.example`). It prints the rule and how to generate a token, never the token and not even its length. (2) A probe container tries the host port binding, so a taken port fails in a second with the name of the variable to change, before the backend image is built; skipped for a service that already runs. (3) `docker compose up -d --build --wait` of the named services. It always builds: BuildKit's cache makes an unchanged image cheap, and a stale image cannot pass for the current `VERSION` (`make smoke` would catch it too, `version.matches`). Nothing is started when (1) or (2) fails. When (3) fails or times out, `make up` prints `docker compose ps --all`, the last 40 log lines of the backend (and dev server) and an explanation, and returns a failing status; the containers that did start are left for inspection.

**`make smoke`** runs `make up`, then four steps inside the project network, in the `infra-smoke` container (python, standard library, user 65534, read-only, no capabilities, no Docker socket, nothing published). Every step runs to the end whatever the earlier ones did (`make -k`), so one run shows every problem; the status is non-zero when any step failed. The dev server is checked whenever a `frontend-dev` container of the project is running, whether this run started it or an earlier `make up` did.

| Step | What it proves |
| --- | --- |
| `checks` | Waits for `GET /api/v1/health` with the token (never a log line, `START_TIMEOUT_MS` 60 s), then: 401 `auth.token_missing` and a wrong token 401 `auth.token_invalid`, both with `WWW-Authenticate: Bearer`, the token never echoed; 200 `UP` with the database `UP`; `/version` has the `VERSION` file's version (a stale image fails here) and a `MAJOR.MINOR.PATCH` `apiVersion` (its number is not compared with the YAML: a backend that has not implemented the newest contract answers an older one); a foreign `Host` is 403 `request.host_not_allowed` even without a token; `127.0.0.1`, `localhost` and each `SHIPCHECK_ALLOWED_HOSTS` entry are accepted; for EVERY configured origin the CORS preflight is 204 with exactly that origin, `Access-Control-Allow-Methods` (at least `GET`, `PATCH`, `OPTIONS`, no `*`), `Access-Control-Allow-Headers` (`Authorization`, `Content-Type`), `Access-Control-Max-Age: 600` and `Vary: Origin`, and an ordinary response names that origin with `Vary: Origin`; another origin and `null` get an empty 403 without CORS headers and no response carries an origin for them, and so does a name that only starts like an allowed origin (`<origin>.evil.example`); a preflight from an allowed origin to a foreign `Host` is 403 `request.host_not_allowed`, never the 204 of the origin (the Host is checked first; the 403 may carry the origin's headers, like any response to an allowed origin); with `--external` (`make smoke EXTERNAL=1`) the configured origins are exactly the two of `docker-compose.external.yml` and the Host name `backend`; `GET /api/v1/settings` (B6, `docs/api.md` 0.2.3) is 401 `auth.token_missing` without a token and, with it, 200 JSON with `language`, `ai.enabled`, `ai.baseUrl`, `ai.model` and `ai.apiKeyConfigured` and no key or token member (the shape only, not the values, so a stack with changed settings still passes; the smoke never writes settings), and for EVERY configured origin it carries that origin exactly with `Vary: Origin`; an unknown route is 404 `resource.not_found` with the token and 401 without it; `Cache-Control: no-store` on every response seen. With the dev server (flag `--frontend`): the page is served, `/api/v1/health` without `Authorization` is 200 (the proxy adds the token), a forged `Authorization` is replaced, `no-store` survives, another `Host` (DNS rebinding) is not answered with 200, and the token is in no header or body of the page, its scripts and styles or the proxied answers |
| `build-integrity` (X3 stage 2) | `make smoke-build-integrity`, needs `make samples` first (section "Sample builds" below): the sample builds through the real backend, each as a folder and as a zip (39 runs) in one project that is deleted at the end; every run is accepted (202), ends `completed` with `core` and `build_integrity` `completed` and a result, has exactly the findings of the sample (code, severity, `location.path` and params for the complete, broken and wrapped builds as in `docs/manifest.md` 8.3 to 8.5; code, severity, `manifestProblem`, line and candidates for the invalid and hostile manifests; the one `core.entry_skipped` `symlink` of the symlink sample and no other `core` finding) and the result document of `build_integrity.summary/1` with the counts, groups and `hashedBytes` of 8.3 (182) and 8.4 (119); then, with the AI off (`GET /settings`), the preview of the AI report is 200, `POST .../ai-report` is 409 `ai.not_available` and `GET .../ai-report` is still 404 `ai_report.not_found`, so no call was made (the POST is never sent when the settings say the AI is on) |
| `ports` | `docker compose ps --format json` on stdin: PostgreSQL publishes nothing; the backend (and the dev server) only `127.0.0.1:<configured port>` to 8080 (4200); any other service publishes nothing; the stack must be running |
| `logs` | `docker compose logs` of the backend (and the dev server) on stdin: neither the session token nor the database password appears (CP13 of `docs/desktop.md`), and the input is not empty |

Messages pass through a redaction of the token, so a faulty service that echoes it does not make the smoke print it.

**`make down`** is `docker compose rm --stop --force backend frontend-dev postgres`: those three containers, stopped first. The network and the volumes stay, and it never uses `-v` or `--remove-orphans`, so the containers of other services of the project (the desktop lane's, for instance) are left alone. Lanes share one Compose project and its `postgres`: `make test-backend` uses the same container, so do not run `make down` while backend tests run.

**`make check-stack`** (also in `make check-infra`, so CI) is the static counterpart: it parses the merged, rendered configuration and fails on a port published beyond `127.0.0.1` or without a fixed host port, a published PostgreSQL, a published port that is not in the fixed list `ALLOWED_PUBLISHED` of `infra/scripts/check_stack.py` (a lane that adds a port gets a failing check until the infra lane adds it there on purpose, with a line here and in `SECURITY.md`), host networking or a `container:`/`service:` network, `pid` or `ipc`, `userns_mode`, `uts` or `cgroup` set to `host`, a `cgroup_parent`, `privileged`, `cap_add`, `devices`, `extra_hosts`, a `security_opt` that removes a confinement (`unconfined`, `label=disable`, `no-new-privileges:false`), a bind mount of `/`, a drive root, `/run`, `/var/run`, `/proc`, `/sys`, `/etc`, `/dev`, `/var/lib/docker` (and below the trees), any `.sock` file or the Windows Docker pipe, an unpinned image (a `shipcheck-*` image only with a `build:` section), a wildcard origin or a missing backend healthcheck.

**Tests** (`make test-infra`): `test_preflight.py`, `test_mkenv.py`, `test_smoke.py` (an in-process fake backend and dev proxy; the clean run passes, and each injected fault fails the matching check, never printing the token), `test_check_stack.py`, `test_stack_files.py` (structure of the services, the override file and the Makefile wiring), `test_smoke_external.py` (the real `smoke-external.sh`, sourced by `sh` against a stand-in for the `docker` command, `fake_docker.py`, which records every call: each precondition, the status of the check kept as it is for 1, 2, 20 to 30, 64, 126 and 137 and checked against the table of `desktop/README.md` (mounted read-only into `infra-tools` for it), flags, scan and stack comparison, a `TERM` and an `INT` during a long run, the modes of the scratch files, and what the script never does) and `infra/tests/stack/Makefile` (39 cases through the real root Makefile: an unset, short or misspelt token, bad and equal ports, a smoke without a token, dry runs of `up`, `smoke` and `down` with and without the dev server and with `EXTERNAL=1` (and `yes`, `true`; `off`, `OFF`, `False`, `n` and `No` are off: the variable is an allow-list), `smoke-external` refusing, `up-failed`, `make env` end to end, and two host ports occupied by a throwaway container that the test starts and removes by name). Every stack case names a Compose project of its own (`shipcheck-x2-dry-run`), so the real project is never started, stopped or inspected by the tests; it takes about two minutes because each case starts a few Compose commands. The real run (`make up smoke` with and without the dev server, a negative run, `make down`) is the manual check of the task and is recorded, dated, in `docs/testing.md`.

**Known limits.** The smoke container shares the project network, so it can reach the internet like any bridge container; it runs only code of this repository. The host side of the published port (that something on the host can connect to `127.0.0.1:8080`) is not exercised from a container: `ports` proves what Docker publishes, which is what decides the binding. On Docker Desktop (Windows) the engine does not report a clash for a host port it chose itself, only for an explicit one, which is what `make up` asks for; the stack tests hold the port explicitly for that reason. A host process (not a container) that holds the port was not exercised. A Windows host does not enforce the owner of a bind mount, so the uid 1001 case of the GitHub runner was reproduced with a throwaway volume whose files belong to 1001 (preflight and smoke ran as user 65534 and as 1001 on it).

**The settings read** is covered again since B6 (commit 2fe371b): `settings.requires_token`, `settings.read` and `settings.cors` of `make smoke`. The backend needs no new variable for it: the dev profile keeps the key store in `/work/secrets` (`%dev.shipcheck.secrets-dir`, only created when a key is first written), and `/work` is the writable `backend-work` volume that `backend/docker-compose.backend.yml` already gives the backend (B4b). `PATCH /api/v1/settings` is still covered only by its preflight: writing settings or a key from the smoke would change the stack it checks.

**Open item (B4b and X3).** The dev backend container is read-only with a `tmpfs` `/tmp` (`backend/docker-compose.backend.yml`), so the default work folder of an analysis lives in RAM and disappears with the container. B4b/X3 give the backend a work volume (the file already declares an unused `backend-work` volume for the test runs); until then the stack is for the smoke and the Electron run, not for ingesting a large build.

## The Electron external run (X2 stage 2)

```sh
make env                                       # once
make frontend-build desktop-image              # once each (cached afterwards)
make up smoke smoke-external EXTERNAL=1        # the stack with the override, the smoke over both origins, the Electron run
make down EXTERNAL=1
```

`.github/workflows/stack.yml` runs exactly this sequence (`make -k up smoke smoke-external EXTERNAL=1`, `make down EXTERNAL=1` with `if: always()`), 45 minutes at most.

**`docker-compose.external.yml` is an override, not the default.** The dev stack allows the dev server's origin and nothing else. The packaged app's page is `app://shipcheck` and the headless Electron run reaches the backend as `backend:8080`, so both `SHIPCHECK_ALLOWED_ORIGINS=http://localhost:4200,app://shipcheck` and `SHIPCHECK_ALLOWED_HOSTS=backend` are needed, which widens what the backend accepts. That widening is made only for the run that needs it (`EXTERNAL=1`, `yes` or `true` merges the file last, on `up`, `smoke`, `down`, `check-stack`), as two literals (never interpolated, so a stray variable in the shell or `.env` cannot weaken or widen them), on the backend and on the smoke container, which checks every origin the backend lists. No port, no wildcard, no `null`, no change to the token. `make check-stack` (default stack) fails when `app://shipcheck` is allowed without the override; `make check-stack-external` fails unless the override gives exactly those two origins and that one host name to the backend and the smoke container. `make smoke EXTERNAL=1` adds `external.configured` to the checks, so a run started without the override cannot pass with one origin looped over.

**`make smoke-external`** (`infra/external.mk`, `infra/scripts/smoke-external.sh`; needs `sh`) changes nothing in the stack: it never starts, stops or recreates a container of it (checked: the script compares the id, state and start time of each container before and after, `stack.unchanged`), and the only container it removes is its own one-off, by name. In order:

1. Preconditions, each failing with exit status 3, a message and the command that fixes it: the environment is valid (the same `preflight` as `make up`, token included); `frontend/dist/shipcheck/browser/index.html` exists (`make frontend-build`); the image `shipcheck-desktop-test` exists (`make desktop-image`); the backend of the project is `running healthy` (`make up EXTERNAL=1`); the *running* backend has both origins and the Host name `backend` in its own environment (read by name from `docker inspect`, so the token line is never selected); the project's default network is found by its Compose labels (exactly one; the name is not guessed) and the backend is attached to it. `SHIPCHECK_EXTERNAL_NETWORK` in the shell names another network.
2. It runs the desktop service `desktop-external` through `docker compose` itself (project and files of the desktop lane, `--project-directory desktop`, as `make -C desktop external` does), not through that target, which reports every failure as status 2. The one-off container has a name of its own (`shipcheck-desktop-external-smoke-<pid>-<time>`, so no other run shares it, and it is removed only once this invocation has launched it), joins the stack's network (`SHIPCHECK_EXTERNAL_NETWORK`) and publishes nothing. The session token reaches Compose through the environment file (or the shell), never an argument, a file or the output.
3. As soon as the container exists (running, or already finished: it is started without `--rm` and removed by name at the end, because a run on a fast runner can be over in under a second), the script reads `docker inspect` of that container (piped, never stored) and `infra-smoke container` checks the flags it really has: started, numeric non-root `uid:gid`, read-only root, `cap_drop` `ALL` and no `cap_add`, `no-new-privileges` and no removed confinement, not privileged and no device or shared namespace, no published port (`PortBindings`, `NetworkSettings.Ports`, `PublishAllPorts`), only the network of the stack, every mount a read-only bind or a `tmpfs` (a writable bind or a volume fails), none a Docker socket or pipe; `Privileged` and `PublishAllPorts` must be present and `false`. D2b proved the Compose file's content; this proves the running container.
4. The output of the run is scanned by `infra-smoke output` for the token and the database password before it is shown; when one is found it is withheld (status 5). With no secret to look for (`SHIPCHECK_SESSION_TOKEN` unset in the smoke container) `output` and `logs` exit 2 instead of passing. The scratch folder and the log in it are mode 0700 and 0600 (`umask 077`) and are removed on exit, on `INT` and on `TERM` (status 130, the job killed, its container removed).
5. The exit status is the one of the check: 0 (`ok`) or 20 to 30 of `desktop/README.md`, printed with its key on the last lines (`smoke-external: the Electron external check exited 27 (origin_refused)`); the check's own line `external-check: FAILED <key> (exit <n>): ...` is in the output. Other values: 1 and 2 are the container's own (`internal_error`; the image out of step with `package-lock.json`, `make desktop-image`), 64 a usage error, 126 and above no report. When the check passed, 4 means the container's flags do not hold, 5 a secret in the output, 6 a container of the stack changed during the run.

**What it proves** (CP1, CP5 to CP8 and CP13 of `docs/desktop.md`, "X2 `external` runs"): the real shell reaches `ready` against the real backend, the real page's own `GET /api/v1/health` from `app://shipcheck` is 200, a PATCH preflight from that origin gets exactly `Access-Control-Allow-Origin: app://shipcheck`, and the backend accepts `Host: backend:8080`. It does not look at process listings, single instance, orphans after quit, logs on disk or the data folder (D2 and D3 own those).

## Sample builds (X3 stage 1)

`make samples` generates the sample builds of `docs/manifest.md` section 8 (the Starfall builds and the hostile manifests of section 7) as folders and as zips, with `infra/scripts/samples.py`, run by the service `infra-samples` (the same pinned Python, no network, never root, read-only apart from its volume). The output goes to the Docker volume `samples` of the project: `folders/<name>/`, `zips/<name>.zip` and `samples.json` (the index: name, section of the document, folder and zip, SHA-256 of each zip, and what the module must say for the samples the document pins). **Nothing is committed**: a binary in the repository would change its size and hash under the line-ending normalisation of `DECISIONS.md` #20 (`docs/manifest.md` section 8), and a bind mount of the checkout is not writable by the container's user on every machine. The small image `shipcheck-infra-samples:py3.15.3` only adds `/samples` owned by 65534, from which the volume takes its owner when it is first created.

| Sample (folder and zip unless noted) | What it is |
| --- | --- |
| `starfall-complete` (8.3) | The complete build: no finding |
| `starfall-broken` (8.4) | Six differences: wrong size, a file missing, another letter case, a changed file, an unexpected file, an ignored log |
| `starfall-wrapped` (8.5) | The broken build under `Starfall-0.3.1/`, with `__MACOSX/._Starfall.exe` beside it |
| `starfall-no-manifest`, `starfall-invalid-manifest`, `starfall-syntax-error`, `starfall-syntax-error-crlf`, `starfall-version-2` (8.6) | The broken build with no manifest, and with the manifests of 8.6 (the CRLF one is this script's text: the document gives no bytes) |
| `hostile-manifest-*` (section 7) | `too-large` (9 MiB), `deep` (100000 levels), `duplicate-name`, `lone-surrogate`, `utf16`, `long-path` (5000 segments, one string of 9999 characters: `too_long`), `path-outside` (`/etc/passwd`, `../etc/passwd`), `big-number` (5000 digits), `25-problems`, `symlink` (`shipcheck.manifest.json` is a link, in the folder and in the zip), `200-candidates` (200 wrapper folders with a manifest) and `long-wrapper` (a 1000-character wrapper folder; **zip only**, no file system takes that name, so a real backend cannot extract it: the core skips the entry as `unreadable` (rule 13 of `docs/api.md`), the input is empty (`core.input_empty`) and `build_integrity` is `skipped`; the smoke pins exactly that) |

Bytes: every file is the text of the document's table plus one LF, written by the script, never by an editor. The sizes and SHA-256 of 8.1 are written down in the script once and checked against the bytes at every run (a mismatch stops it), and `infra/tests/test_samples.py` reads `docs/manifest.md` itself (mounted read-only into `infra-tools`) and compares the table, the manifest of 8.2, the texts of 8.6 and the totals 119 and 182 with the script. Zips are deterministic: entries sorted by bytes, time 1980-01-01 00:00:00, Unix system code, mode 0644 (0777 for the link), no extra field, no comment, no directory entry, stored (not compressed) except the 9 MiB manifest; folders are 0755/0644 with the fixed time. Two runs give the same bytes (the test compares a hash of both trees). `generate` replaces only `folders`, `zips` and `samples.json` of the directory it is given and then runs `verify`, which reads everything back and fails on a changed byte, a CRLF conversion, a missing or extra file or entry, a zip that is not made as above or a changed index; it never follows the link.

Not shipped, on purpose: "a billion-element array header" (the format has no such header, so no document is defined for it), and the zip-level hostile inputs of ingestion (zip bombs, `../` entries, absolute names), which belong to the ingestion tests of B4 and are not part of section 8. The other rows of the 8.6 table (`{ ..., }` is not a whole document) are golden fixtures of the B7 parser and stay in the backend's test resources.

**Stage 2 (X3, `make smoke`).** `docker-compose.integrated.yml` mounts the volume read-only at `/samples` in the backend (the dev profile reads any absolute path in place and extracts a zip into its own work volume, `docs/api.md` "Ingestion"; there is no list of allowed roots), and `infra-smoke` mounts it read-only too, to read `samples.json`. `make check-stack` fails when any service but `infra-samples` mounts it read-write. `make smoke` does not generate the samples: run `make samples` before `make up smoke` (CI does, `.github/workflows/stack.yml`), or the step `build-integrity` fails with `bi.samples` and says so. The volume is created empty by the first `make up` and filled by `make samples` whenever it runs, so the order of the two does not matter. A run that does not end within `SMOKE_RUN_TIMEOUT_S` (default 180) is a failed check, never a hang. The smoke never sets the AI up and never asks the backend to call a server. `docs/api.md` documents the preview as 200 whatever the AI settings (no server is contacted), so that is what the smoke asserts; the 409 is the answer of `POST .../ai-report`.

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

## Security scanners (X6)

```sh
make security                    # dependencies, secrets, static analysis; needs the network (advisory databases)
make security LANES=frontend     # one lane; also security-deps, security-secrets, security-sast-java, security-sast-ts
make security SECURITY_HISTORY=skip  # a source archive without .git: leaves the history scan out (the command line only; without it a missing .git fails)
make security-selftest           # the negative proof: what is planted must be refused
```

A lane of this project that lacks what is scanned is a **failure**, not a skip: `backend`, `frontend`, `desktop` and the tooling lockfile of `infra` need a `package-lock.json` or a `pom.xml`, the backend needs its `pom.xml` and `Dockerfile` for the static analysis, `frontend` and `desktop` need their `src` folder; a layout that moved must not turn a scan into a silent pass. A lane that is none of those is skipped with a message. The lane Makefiles are not involved. Every tool runs in a container (profile `tools` of `docker-compose.security.yml`, merged into the stack by the root `Makefile`): user 65534, read-only root, no capabilities, `no-new-privileges`, nothing published, the repository mounted read-only. Only OSV-Scanner has a network, on a bridge network of its own (`shipcheck_osv`: it shares nothing with the database or the backend; the empty network stays after a scan and `docker network rm shipcheck_osv` removes it); the other three have none. The scanners write their report to stdout and `make` redirects it into `infra/reports/` (ignored by git), so no container writes the repository. `site/` is masked in the gitleaks container by an empty tmpfs: nothing reads it (`AGENTS.md`).

| Part | Tool (license) | What it reads | Fails on |
| --- | --- | --- | --- |
| `security-deps` | OSV-Scanner 2.7.1 (Apache-2.0) | `frontend/package-lock.json`, `desktop/package-lock.json`, the lockfile of the ESLint tooling below (`infra`, only when `LANES` is not given), and for Maven a CycloneDX SBOM that `infra/scripts/security.py sbom` builds from the `licenses` inventory of the backend (`pom.xml` alone does not resolve the versions the Quarkus BOM manages) | an advisory at or above `SECURITY_FAIL_ON` (default `high`) in a shipped dependency, or `SECURITY_FAIL_ON_DEV` (default `critical`) in a package that only development uses; a missing or unreadable severity counts as `high`, also for a vulnerability that the report lists but names in no group; a lane whose expected input produced no package (the scan did not run) |
| `security-secrets` | gitleaks 8.30.1 (MIT), default rules plus `infra/security/gitleaks.toml` | the working tree and the whole git history (`--all --full-history`: every branch and every parent of a merge, not a simplified history); the history scan needs the `.git` folder and **fails without it**; a source archive says so on purpose with `make security SECURITY_HISTORY=skip` (the make command line only: the environment is ignored and CI never sets it) | any finding, always; reports are redacted; a `gitleaks:allow` comment is ignored (`--ignore-gitleaks-allow`) and a `.gitleaksignore` in a scanned folder is refused before the scan (gitleaks reads it from the scanned folder whatever `-i` says, which the selftest found); a scan that read no byte, or no commit in the history scan, or that logged an error (gitleaks exits 0 with an empty report when git refuses a repository that another user owns, as on a CI runner: `make` keeps its stderr and `security.py` judges it) |
| `security-sast-java` | SpotBugs 4.10.5 (LGPL-2.1+) with Find Security Bugs 1.14.0 (LGPL-3.0), category `SECURITY` | the classes and libraries of the backend's own image (`shipcheck-backend:dev`, built first and on its own, then the scanner image on top of it) | priority at or above `SECURITY_FAIL_ON_JAVA` (default `medium`: Find Security Bugs rates XXE, command injection and path traversal `medium`, so a gate at `high` would miss them); an analysis that read no class, that reported errors or that lacked classes it needed (`missingClasses`) |
| `security-sast-ts` | ESLint 9.39.5 (MIT) with `@microsoft/eslint-plugin-sdl` 1.1.0 and `eslint-plugin-security` 4.2.1 (MIT, Apache-2.0), `infra/security/eslint/eslint.config.mjs` | `frontend/src` and `desktop/src` (`*.spec.ts`, `*.test.ts`, declarations, `frontend/src/testing/` and the generated `frontend/src/app/api/generated/` excluded, named one by one) | an `error` rule (`high`) at or above `SECURITY_FAIL_ON`; a `warn` rule is `medium`; a severity ESLint reports that is neither is `high`; a file that does not parse |

`low | medium | high | critical` are the levels. A CVSS score maps to critical (9.0 and above), high (7.0), medium (4.0), low. `make security SECURITY_FAIL_ON=medium` is how to look at what the default lets through (what is below the threshold is listed as information, the first 40 lines of it).

**Accepted findings.** `infra/security/accepted.tsv` is the only way to let a known finding pass: five tab-separated cells, the key (an advisory id or alias, `spotbugs:<BUG_TYPE>:<class>`, `eslint:<rule>:<path>`), the **count** of findings it covers (1 to 200: the number of sites that were read), the expiry (at most 366 days ahead), a reference (`#<decision>` of `DECISIONS.md` or a task id, with the date of the review when it was one: `X6 review 2026-12-15`) and a reason. An expired line fails again; a line that matched nothing, or fewer findings than its count, is reported. A run that finds **more** findings than the count fails all of them: a second site of the same bug in the same class is a new finding, to be read and counted by whoever approves it. Secrets are never accepted there: a line of `gitleaks.toml` names one file, one exact value of the secret and one rule. The eight lines of the file were read against the source and confirmed by the coordinator on 2026-12-15.

**What these scanners do not cover.**
- Maven test-scope and build-plugin artifacts: the SBOM is the runtime tree.
- Transitive npm dependencies are read from the lockfiles as they are; a lane of this project without a lockfile fails the run, and the lockfile of the ESLint tooling is scanned with the lanes (246 package entries, 245 distinct names and versions: OSV-Scanner reports `semver` 6.3.2, which sits at two paths, once).
- SpotBugs and ESLint are static and heuristic: no data-flow proof, no runtime or DAST, no dependency reachability. `security/detect-unsafe-regex` is a heuristic and only warns.
- A secret that is in a file the working tree skips by design (local, git-ignored files such as `.env`) is not reported; the history scan has no such exception.
- A shallow clone has only the commits it fetched (CI uses `fetch-depth: 0`; a local shallow clone prints a warning).
- The vulnerability databases are fetched when the scan runs: the same commit can turn red later (the workflow also runs every week).

**How it is tested.**
- `infra/tests/test_security.py`: the decisions made from a report (levels, thresholds, accepted findings and their expiry, the SBOM, every parser, fail-closed on a missing or unreadable input) against recorded scanner output in `infra/tests/fixtures/`. No network.
- `infra/tests/test_security_files.py`: the structure rules (images pinned by digest, unprivileged, no network where there should be none, `--redact`, `--ignore-gitleaks-allow`, which exit status each scanner may return, no rule switched off in the ESLint configuration, every allowlist of `gitleaks.toml` for one file and one exact value with `condition = "AND"`, the build order, the network of OSV-Scanner, `accepted.tsv` well formed and within 366 days).
- `infra/tests/security/Makefile` (`make test-infra-security`): `infra/security.mk` against throwaway layouts of a repository (some with a `.git` folder, one with a `.gitleaksignore` at the root and one in a lane), once as a dry run and once for real with `fake-compose.sh` in place of Docker: which lanes are scanned, which are an error and which are skipped, the thresholds and the history scope, a missing `.git` (fails; `SECURITY_HISTORY=skip` on the command line skips, in the environment or with another value it does not), a `.gitleaksignore` (fails before the scan), the backend image built before the scanner image, every part runs to the end, a tool that fails fails the run, only OSV-Scanner and ESLint may exit 1, a report is judged only after its scanner ended well, and a stale report is emptied. When it was written, ten hand-made mutations of `infra/security.mk` (the guards, the build order, `--full-history`, the skip rules) each made it fail.
- `make security-selftest` (needs the network and Docker): a vulnerable lockfile (lodash 4.17.15 shipped, minimist 1.2.0 development only); one planted tree for gitleaks, made by `security.py plant secrets` from `gitleaks.toml` itself, scanned twice. With the defaults of gitleaks every plant is found and the two silencers (a `gitleaks:allow` comment, a `.gitleaksignore` entry) silence theirs, so they are well formed; with the flags and the configuration of `make security` the comment silences nothing, the `.gitleaksignore` is refused by the guard, each of the fourteen allowlists (one file and one value each; the made-up test keys of the desktop, frontend and backend lanes and the pinned checksum of `backend/Dockerfile`) hides its one value and not the different token on the next line of the same file, a token in a file that no allowlist names is found, and an empty folder that gitleaks scans without error is refused for reading nothing. A vulnerable Java class and a vulnerable TypeScript file complete it. The tokens are computed from a seed, so nothing secret-looking is stored in the repository, and everything is written under `infra/reports/selftest/`. The thresholds there are fixed, so a looser `SECURITY_FAIL_ON` cannot change the proof.

CI: `.github/workflows/security.yml` runs `make -k security security-selftest` on pushes to `main` and `dev`, pull requests and tags (path filters apply to the first two), by hand, and every Monday.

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
| `security.yml` | `make -k security security-selftest` | `backend/`, `frontend/`, `desktop/`, `docs/`, `infra/`, `.github/`, the shared files; also every Monday and by hand (the advisory databases change without a commit) |
| `stack.yml` | `make env`, `make frontend-build`, `make desktop-image`, `make -k up smoke smoke-external EXTERNAL=1`, then `make down EXTERNAL=1` with `if: always()` (timeout 45 minutes) | `backend/`, `frontend/`, `desktop/`, `docs/`, `infra/`, `.github/`, the shared files; by hand |

Shared files: `VERSION`, `Makefile`, `docker-compose*.yml`, `.env.example`. `make test-infra` fails if a lane workflow loses one of the paths it needs (`infra/tests/test_workflows.py`), so extend that list together with the workflow.

All run on `ubuntu-24.04` with `permissions: contents: read`, one concurrency group per workflow and ref (a new push cancels the older run), `timeout-minutes` on every job, no secrets, and `actions/checkout` pinned by commit SHA with `persist-credentials: false`. They run on pushes to `main` and `dev`, on pull requests and by hand. Path filters are not evaluated for tag pushes, so a `v<version>` tag runs every workflow: that is the full gate. Releases are the X4 workflow, not these. `make test-infra` enforces these rules on every workflow.

To bump an action: read the new tag's commit SHA from the action's repository (`git ls-remote --tags https://github.com/<owner>/<repo>`; for an annotated tag use the `^{}` line), replace the SHA and the `# vX.Y.Z` comment, update `docs/testing.md` "Tools", and run `make check-infra`.
