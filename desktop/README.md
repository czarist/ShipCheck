# ShipCheck desktop (lane D)

The Electron shell of ShipCheck: it serves the Angular build from the privileged scheme
`app://shipcheck`, hardens the window and the session, builds the menus and dialogs from the
frontend's locale files, and supervises the backend (token, port, spawn, health wait, restart, stop). The contract is
[`docs/desktop.md`](../docs/desktop.md); this file only says how to build, test and configure the
lane. Everything runs in Docker: no Node, npm or Electron on the host.

## What exists (tasks D1, D2, D2b, D4 and D3)

| Area | Status |
| --- | --- |
| Shell: window, `app://shipcheck` protocol on `persist:shipcheck`, CSP with nonce, navigation, permission and egress allowlists, single instance | done, tested |
| Preload API `window.shipcheckDesktop` (eight members, frozen) and its IPC with sender checks | done, tested |
| Native folder and zip pickers (`pickFolder`, `pickFile`, [`docs/desktop.md`](../docs/desktop.md) 8.5) | done (D4), tested with a recording `dialog` stub; the real GTK and Windows dialogs are not driven |
| Menus (File, Edit, View with Language, Help), About and fatal dialogs from the locale files, bootstrap catalogue | done, tested |
| Logging to `<userData>/logs/desktop.log` with redaction and rotation | done, tested |
| Backend lifecycle: token, free port, spawn (`packaged`, `spawn-dev`), two-phase health wait, early-exit retry, crash restart, `external` mode, stdin lifeline and stop ladder, `backend.log` | done (D2), tested against a **fake backend**: the embedded PostgreSQL (B12) and the real backend are not started by any test of this lane |
| Headless `external` entry for the integrated stack: the real Electron, under Xvfb, against the Compose backend (`make -C desktop external`, [below](#the-headless-external-entry-for-the-integrated-stack-d2b)) | done (D2b), proved against the fake backend; the run against the real backend is X2's |
| Packaging with electron-builder (AppImage, deb, NSIS), fuses, `SHA256SUMS.txt` ([`docs/desktop.md`](../docs/desktop.md) 14, [below](#the-installers-d3)) | done (D3). The three Linux products start under Xvfb with the real backend and the embedded PostgreSQL 19 (`make package-smoke`); the Windows installer is built, inspected and, by `scripts/smoke-windows.ps1`, was installed and run by hand on a Windows 11 machine (2026-12-16, 0.2.0.1, non-elevated) and by the X7 job on a `windows-2025` runner (elevated, 71 ok, 0 FAIL) |

## Targets

Run from this folder (`make -C desktop <target>`) or, for `test`, from the repository root as
`make test-desktop`.

| Target | Does |
| --- | --- |
| `make test` | typecheck, build, unit tests with the coverage gate, Electron tests under Xvfb; every step runs to the end and the summary lists each exit code |
| `make test-unit` | vitest with coverage (80 % of lines, functions and files) |
| `make test-functional` | build, then the Playwright tests that drive the real Electron app (`tests/functional`, `tests/acceptance`) |
| `make typecheck`, `make build` | `tsc --noEmit` (strict); esbuild bundles of the main process, the preload and the test harness |
| `make image` | builds the test image; needed once and again when the dependencies change (`package-lock.json`, or the dependency sections of `package.json`). A version bump (`make version`) does not need it: the container compares dependencies only (`scripts/image-sync.mjs`) |
| `make lock` | regenerates `package-lock.json` (needs the npm registry); then `make image` and `make notices` at the root |
| `make version` | rewrites `package.json` (first three parts) and `build-info.json` (all four) from `SHIPCHECK_VERSION`; the root `make version` calls it |
| `make licenses` | prints the shipped dependency inventory (`infra/README.md`) |
| `make external` | the headless `external` entry for the integrated stack (needs `SHIPCHECK_SESSION_TOKEN`, the frontend build and the stack's Docker network; see the section below) |
| `make package`, `package-stage`, `package-linux`, `package-windows`, `package-check`, `package-smoke`, `package-test`, `package-clean` | the installers, [below](#the-installers-d3) (not part of `make test`) |
| `make down` | stops what the lane started |

The test container has no network (`network_mode: none`), mounts this folder read-only and works on
a private copy, so nothing is written to the host. If `frontend/dist/shipcheck/browser/` exists it
is mounted read-only and copied inside the container, and the production-build cross-check
(`tests/functional/frontend-build.spec.ts`) runs. When `frontend/Makefile` has a `build` target the
Makefile also passes `SHIPCHECK_REQUIRE_FRONTEND_BUILD=1`, and the cross-check then fails instead of
being skipped if the build is missing. Without that target the spec is skipped and every other test
uses the built-in fixture renderer in `tests/fixtures/renderer`. The host copy into `desktop/renderer`
belongs to D3 packaging; D1 writes nothing into this folder. `make lock` runs as the host user.

## The headless `external` entry for the integrated stack (D2b)

`make -C desktop external` starts the **real Electron app** (`dist/main.js`, the production entry, not the
test harness) under Xvfb in a container that joins the integrated stack's Docker network, in `external` mode
(`docs/desktop.md` 2.1) against the backend named by `SHIPCHECK_DESKTOP_BACKEND_URL`. It exits **0 only when**

1. the shell's supervisor reached `ready` (the two-phase health wait of `docs/desktop.md` section 3 passed with
   the shared token), **and**
2. the **real page**, served as `app://shipcheck`, made its own `GET /api/v1/health` to the backend and got 200
   (so the browser's CORS preflight passed: CP5 and CP7 with the real UI), **and**
3. a preflight `OPTIONS /api/v1/settings` from `app://shipcheck` asking for `PATCH` with
   `authorization,content-type` gets 204, `Access-Control-Allow-Origin: app://shipcheck` exactly, and the method
   and headers allowed (`docs/api.md`).

Otherwise it exits non-zero with the key of the reason on stderr (`external-check: FAILED <key> (exit <n>): ...`),
the status code that was seen, what to change, and the last lines of the app's own `desktop.log` (redacted).
The first load of the window may have made its call before the check was listening, so the check reloads the
window once, armed, and observes the page's call from its beginning.

**What is proved about the token, and what is not.** The token reaches the script and Electron through the
environment only: no argument (content tests of the Compose file, `Makefile` and `container-run.sh`), no URL, and
no output: every line the script prints goes through a redaction (the token, its percent-encoded and JSON-escaped
spellings, `Bearer <x>` and `SHIPCHECK_SESSION_TOKEN=<x>`), also what Node itself writes to stdout or stderr
(through a writer that holds a line back until it is whole, so a token split across two writes is still caught) and
a crash of the script (`internal_error`, exit 1, printed through the same redaction). **Not proved:** the profile
folder of the run (Electron's user data, `desktop.log`) is deleted by the script when it ends, and no test scans it
for the token.

**The interface X2 calls**

| What | Value |
| --- | --- |
| Make target | `make -C desktop external` (needs `make` 4.2 or newer and Docker; nothing else on the host) |
| Compose service | `desktop-external` in `desktop/docker-compose.external.yml`, merged over `desktop/docker-compose.yml`: `docker compose -p <project> -f docker-compose.yml -f docker-compose.external.yml run --rm -T desktop-external` (from `desktop/`) |
| `SHIPCHECK_SESSION_TOKEN` | **required**: the token the backend runs with (the `.env` one). From the environment of the caller, never an argument |
| `SHIPCHECK_DESKTOP_BACKEND_URL` | default `http://backend:8080`; `http://<service>:<port>`, nothing else |
| `SHIPCHECK_EXTERNAL_PROJECT` | the Compose project of the stack, default `shipcheck` (also used for `-p`) |
| `SHIPCHECK_EXTERNAL_NETWORK` | the network to join, default `<project>_default`; it must exist, the run never creates it |
| `SHIPCHECK_EXTERNAL_READY_MS`, `SHIPCHECK_EXTERNAL_PAGE_MS`, `SHIPCHECK_EXTERNAL_LAUNCH_MS` | optional budgets in milliseconds (500 to 600000), empty means the default: 70000 until the shell reports `ready` or `failed` (the 60 s start budget of the contract plus 10 s), 20000 for the page's call after `ready`, 60000 for Electron to open its window |
| `SHIPCHECK_DESKTOP_LOG_LEVEL` | optional, default `info`; the log level of the app (`desktop.log`, whose last lines are printed on a failure) |
| `SHIPCHECK_EXTERNAL_APP_DIR` | optional, for tests: the folder with `package.json` and `dist/` the script starts; default the lane folder the script is in. Not passed by the Compose service |
| `SHIPCHECK_EXTERNAL_WORK` | optional, read only by `scripts/container-run.sh` inside the container: where the private copy of the lane is made, default `/work/app` (memory-backed). Not passed by the Compose service |
| Before the run | `make -C frontend build` (the production build, mounted read-only and copied inside); the backend started with `SHIPCHECK_ALLOWED_ORIGINS` containing `app://shipcheck` and `SHIPCHECK_ALLOWED_HOSTS` containing the service name used in the URL (`backend`) |
| Fails early (exit 2 of `make`, a message, nothing started) | the token is not set, the frontend build is missing, or the network does not exist |
| Exit status | of the container: a code of the first table below, or one of the second (the container around the check). `make` itself exits 2 for any failed run (its own rule); the code of the check is in make's `Error <n>` line. X2 that needs the code runs the Compose service directly |

**Exit codes** (`scripts/external-check.mjs`; a unit test keeps this table and the script in step)

| Code | Key | Meaning |
| --- | --- | --- |
| 0 | `ok` | the shell reached ready and the real page got 200 from `GET /api/v1/health` |
| 1 | `internal_error` | this script failed unexpectedly |
| 20 | `config_invalid` | the environment or the app folder of this run is unusable (nothing was started) |
| 21 | `electron_failed` | Electron did not start, closed early, or did not report a status |
| 22 | `backend_unreachable` | no HTTP answer from the backend (refused, host name unknown, timeout) |
| 23 | `backend_not_ready` | the backend answers but never reported UP (5xx or 503 DOWN) within the budget |
| 24 | `backend_mismatch` | what answers is not the ShipCheck backend of `docs/api.md`: a status or code the contract does not allow, such as a 403 other than `request.host_not_allowed` |
| 25 | `token_rejected` | 401 `auth.token_invalid` for the session token, also when the page's own call got the same refusal: `SHIPCHECK_SESSION_TOKEN` differs from the backend token |
| 26 | `host_refused` | 403 `request.host_not_allowed`, also when the page's own call or the preflight got the same refusal: the service name is not in `SHIPCHECK_ALLOWED_HOSTS` of the backend |
| 27 | `origin_refused` | the CORS preflight from `app://shipcheck` is refused (403, or a 2xx without exactly that `Access-Control-Allow-Origin`): the origin is not in `SHIPCHECK_ALLOWED_ORIGINS` of the backend |
| 28 | `page_call_failed` | the page's own health call got another status or code, ran at another origin than `app://shipcheck`, or failed in the browser while the preflight probe passes |
| 29 | `page_call_missing` | the page made no health call within the budget |
| 30 | `preflight_mismatch` | the CORS preflight answer is not the documented one (another status than 204, or PATCH, authorization or content-type not allowed) although the origin is not refused |

One code, one cause. 25 and 26 are shared with the page on purpose: the page's own `GET /api/v1/health` is made
with the same Host and token as the probes, so when it got the same refusal (401 `auth.token_invalid`, 403
`request.host_not_allowed`) the cause, and therefore the code, is the same. Any other 401 or 403, from the probes or
from the page, is not a refusal the contract names: from the probes it is 24, from the page 28 (unless the preflight
probe shows a refusal that explains it).

**Exit codes outside the check.** These come from the container around the script, not from the check; the check
never uses them (a unit test keeps this table and `container-run.sh` in step).

| Code | Meaning |
| --- | --- |
| 1 | the build step of the container failed (nothing was checked), or the script's own `internal_error` |
| 2 | the container could not prepare: the image is out of step with the lane's dependencies (`make image`), the private copy or the home folder could not be made |
| 64 | usage: an unknown mode name passed to `container-run.sh` |
| 126 and above | the shell or the system, not the check: a command that is not found or not executable, a signal (137 killed, 143 terminated). The check did not report |

**The container.** Same image as the test container (`shipcheck-desktop-test`; `make image` when the
dependencies change). Non-root (`1000:1000`), read-only root file system, `cap_drop: [ALL]`,
`no-new-privileges`, no published port; `/tmp` and `/work` are memory-backed (the app is copied to `/work/app`,
the image's `node_modules` is linked in, `dist/` is built there, Electron's profile and Xvfb's lock files live
in memory). `/src` (this folder) and `/frontend-build` are mounted read-only. The entrypoint is the mounted
`scripts/container-run.sh`, so a change to it needs no image rebuild. Chromium runs with `--no-sandbox`
(containers cannot create the OS sandbox); the window keeps the production `webPreferences`, and this entry proves
the API contract points CP1, CP5 to CP8 and CP13 with the real UI, not the OS sandbox, process listings, orphans
or the data folder (`docs/desktop.md` 10.1: those are D2 and D3).

## The installers (D3)

`make package` builds, in Docker, `release/ShipCheck-<version>-linux-x64.AppImage`, `...-linux-x64.deb`,
`...-win-x64-setup.exe` (NSIS) and `release/SHA256SUMS.txt`, from the root `VERSION` (`<version>` has four
parts; the npm version of the deb is the first three). Unsigned, no auto-update. Contract:
[`docs/desktop.md`](../docs/desktop.md) 14.

| Step | Target | Notes |
| --- | --- | --- |
| Images | `make package-image` | the packaging image (`Dockerfile.package`: electron-builder, Wine with wine32, objdump, unzip, librsvg) and the backend `package` image; built once |
| Stage | `make package-stage` | needs the network the first time: downloads the pinned JDK archives and PostgreSQL jars (`packaging/versions.json`, SHA-256 checked), builds the frontend (`make -C frontend build`) and the backend image from the current `backend/` (cached when unchanged) and its fast-jar, links the two Java runtimes (`packaging/make-runtime.sh`, no network), unpacks PostgreSQL, copies the legal files and the icon. Output: `build/stage` (git-ignored; `build/cache` keeps the downloads) |
| Build | `make package-linux`, `make package-windows` | electron-builder on a private copy of this folder in a tmpfs; output `release/` (git-ignored) |
| Check | `make package-check` | content of the built files (`packaging/check.mjs`) |
| Smoke | `make package-smoke` | starts the unpacked tree, the AppImage and the deb under Xvfb with the real backend and the embedded PostgreSQL, then one `SIGTERM` (`packaging/smoke.mjs`); Chromium runs with `--no-sandbox` there |
| Clean | `make package-clean` | removes `build/` and `release/` |

`packaging/`: `versions.json` (the pins), `components.json` (what the installers carry that is not an npm
package, read by `make licenses`), `stage.mjs`, `make-runtime.sh`, `build.mjs`, `check.mjs`, `smoke.mjs`,
`smoke-entry.sh`, `container-package.sh`, `lib.mjs` (the helpers that `tests/unit/packaging.test.ts` runs),
`legal/` (the PostgreSQL license and the notice shipped in `resources/legal`). The Windows installer
was run by hand on Windows 11 and then on a GitHub `windows-2025` runner (the Windows smoke below, task X7).

### The Windows smoke script (D5)

`scripts/smoke-windows.ps1` is the Windows twin of `packaging/smoke.mjs`. **It passed once, by hand, on a Windows 11
developer machine on 2026-12-16 against `ShipCheck-0.2.0.1-win-x64-setup.exe`** (47 `ok`, 0 `FAIL`; backend healthy in
16.8 s, stdin EOF stop in 1.1 s, `ShipCheck.exe` ready in 11.2 s (started without `--no-sandbox`; the sandbox itself is not checked), window close exit 0 in 0.9 s,
clean uninstall). It also **passed on a GitHub runner**: the Windows smoke job of task X7 downloads the NSIS installer built by the Linux job and calls the script. The container tests only parse and inspect it
(`tests/unit/smoke-windows.test.ts`). Windows PowerShell 5.1, nothing to install. On 2026-12-16 the reviewed script (every check below, with `-RequireNonElevated`) passed again on that machine against 0.2.0.1: 68 `ok` (the preflight line included), 0 `FAIL`, exit 0 (with `-WorkDir C:\sc-smoke`; see the path limit below). A run with a deep work folder was refused by the path-length preflight (step 0): `FAIL` and exit 2 before anything was installed. On a GitHub runner (X7, workflow run 49824510516, `windows-2025`, elevated as `runneradmin`, commit 8c5df87) the script passed against the NSIS installer built in that same run: 71 `ok`, 0 `FAIL`. That run came after B12e (the data-folder ACLs name the process account) and D3d (download retries); the first runner run had failed, in initdb with "Permission denied" on the admin password file, while elevated. The runner is elevated, so it covers the elevated case and the by-hand run (with `-RequireNonElevated`) the non-elevated one; **that no administrator rights are needed is proved only by the by-hand run**.

```powershell
# On a Windows machine, with release\ShipCheck-<version>-win-x64-setup.exe from `make package-windows`:
powershell -NoProfile -ExecutionPolicy Bypass -File desktop\scripts\smoke-windows.ps1 `
  -Installer C:\path\to\ShipCheck-0.2.0.1-win-x64-setup.exe
# -ReleaseDir <dir>       look for the single installer there instead (default desktop\release)
# -WorkDir <dir>          a PARENT folder: the script makes one new child shipcheck-smoke-<guid> in it for the install
#                         folder, data and logs, and deletes only that child (default parent: RUNNER_TEMP or %TEMP%)
# -KeepWorkDir            keep the child (backend-direct.log, app-userdata\logs) instead of removing it
# -RequireNonElevated     fail when the script runs elevated (otherwise the elevation is only reported)
# -ReadyTimeoutSec <n>    wait for the backend or the app (default 240; the first start builds the database)
# -SkipApp                skip step 6, the start of ShipCheck.exe itself
```

It prints one `ok` or `FAIL` line per check, runs every check it can, never prints the session token, and exits 0
(`PASS smoke-windows`), 1 (a check failed) or 2 (no installer, nothing installed, or a ShipCheck is already on the machine). The steps:

0. before anything is touched it refuses to run (exit 2) when a ShipCheck uninstall key exists under HKCU or HKLM
   or a `ShipCheck.exe` is running: the uninstall at the end would remove somebody's real install; it also computes the install folder's path length plus the longest path of the package (`$MaxPackagePath`, 144, measured 128 on the staged files) and exits 2 with the computed length when that exceeds 259 (see the path limit below);
1. install with `/S /D=<work>\install` (NSIS: silent, folder given on the command line); *added:* the per-user claim is checked
   (the folder is under the work folder, the uninstall key is in HKCU and not in HKLM; the elevation of the script is reported, and a
   run that is elevated, as a CI runner's user is, does not prove that no administrator rights are needed);
2. the installed layout: `ShipCheck.exe` (four-part file version), Java runtime, PostgreSQL programs, the fast-jar, the legal files, no `app-update.yml`;
3. the bundled `java.exe -jar quarkus-run.jar` in `resources\backend`, with the environment of the Electron main
   (`docs/desktop.md` 2.5): `QUARKUS_PROFILE=desktop`, `SHIPCHECK_PORT` (a free loopback port),
   `SHIPCHECK_SESSION_TOKEN` (43-character base64url), `SHIPCHECK_ALLOWED_ORIGINS=app://shipcheck`,
   `SHIPCHECK_DATA_DIR=<work>\backend-data`, `SHIPCHECK_ALLOWED_HOSTS` absent, the rest an allowlist of the user's
   environment, stdin piped and kept open as the lifeline;
4. `GET /api/v1/health` 200, then a project and three runs (folder, plain zip, zip with a Latin-1 entry name; the
   zips are embedded in the script as the Linux smoke builds them) each `completed`; one `java.exe` and a `postgres.exe` on the data folder run from the install; *added:* every listening TCP socket of those processes is on `127.0.0.1` (`Get-NetTCPConnection`);
5. stdin EOF: exit 0 within 10 s, no `java.exe` or `postgres.exe` of the install left, the log shows PostgreSQL 19 and the Flyway migrations;
6. `ShipCheck.exe --user-data-dir=<work>\app-userdata --disable-gpu`: `desktop.log` reaches `state=ready`, the same process and socket checks, then the
   window is closed (`CloseMainWindow`): exit 0, nothing left, the graceful shutdown in `desktop.log`. This is the part with the
   most unknowns (a window on a CI desktop session; the app is started without `--no-sandbox`, and the script does not check that the sandbox is active); a failure there is a real finding or a runner quirk, and `-SkipApp` turns the step off;
7. silent uninstall (`Uninstall ShipCheck.exe /S _?=<install>`): the program and `resources\backend` are gone (polled for up to 30 s; what is left is listed, at most 20 paths); the backend and app runs are checked to have written nothing into the install folder (their working directory is `resources\backend`, as in the Electron main); *added:* no ShipCheck uninstall key is left, no new Start Menu or Desktop shortcut is left, nothing of the install runs.

Other behavior: every HTTP call goes to `127.0.0.1` with the default proxy switched off, so the token never reaches a proxy;
a missing field in an API answer is a `FAIL`, not a stop; the output that can carry the token is redacted.

**Known limit, a path longer than 259 characters.** The NSIS uninstaller cannot delete a file whose full path is 260 characters or more: it leaves that file and the folders above it. With a work folder deep enough that the longest file of the package (`resources\backend\quarkus-app\lib\main\...`, 128 characters below the install folder at most today) passed that length, a by-hand run left 69 files of `quarkus-app` behind; with `-WorkDir C:\sc-smoke` the same run was clean. Installing ShipCheck into a custom folder that deep has the same effect. The default per-user folder (`%LOCALAPPDATA%\Programs\ShipCheck`, about 40 characters) is far below it. The script refuses such a work folder before installing.

What it cannot prove: SmartScreen and antivirus, the per-machine install, an upgrade over an older version, that the
shortcuts work, that Chromium's OS sandbox is active, or a machine without the Visual C++ runtime (a runner has it installed system-wide, so a DLL missing from the package would not show).

## Environment variables

Read by Electron (docs/desktop.md 2.1). Exactly one backend mode is chosen: none of the three first
variables is `none` (`failed` / `backend.not_found` unless the app is packaged), `SHIPCHECK_DESKTOP_BACKEND_COMMAND`
is `spawn-dev`, `SHIPCHECK_DESKTOP_BACKEND_URL` plus `SHIPCHECK_SESSION_TOKEN` is `external`; setting both of the
first two, or an invalid value, is `failed` / `backend.config_invalid` (a variable set to an empty string counts as set).

| Variable | Read when | Meaning |
| --- | --- | --- |
| `SHIPCHECK_DESKTOP_BACKEND_COMMAND` | unpackaged | `spawn-dev` command, a JSON array of strings |
| `SHIPCHECK_DESKTOP_BACKEND_URL` | unpackaged | `external` backend origin, `http://<host>:<port>` |
| `SHIPCHECK_SESSION_TOKEN` | unpackaged, `external` only | token of the external backend (printable ASCII, at most 256 characters); `spawn-dev` and packaged runs generate their own and ignore it |
| `SHIPCHECK_DESKTOP_RENDERER_DIR` | unpackaged | directory with the frontend production build; default `<app>/renderer` (the packaged layout of D3; the D1 test container fills it inside the container) |
| `SHIPCHECK_DESKTOP_LOG_LEVEL` | always | `error`, `warn`, `info` (default) or `debug` |

A packaged app ignores every `SHIPCHECK_DESKTOP_*` variable except `SHIPCHECK_DESKTOP_LOG_LEVEL`.

The headless entry above adds `SHIPCHECK_EXTERNAL_PROJECT` and `SHIPCHECK_EXTERNAL_NETWORK` (read by the Makefile),
`SHIPCHECK_EXTERNAL_READY_MS`, `SHIPCHECK_EXTERNAL_PAGE_MS`, `SHIPCHECK_EXTERNAL_LAUNCH_MS` and
`SHIPCHECK_EXTERNAL_APP_DIR` (read by the script; the last one is for the tests). Electron does not read them.

## Layout

```text
src/main/        main process: app.ts (start sequence), protocol, navigation, session hardening, window,
                 ipc, menu, dialogs, supervisor seam, logging, i18n (locale manifest, catalogue, bootstrap)
src/main/backend/
                 the supervisors: config (mode from the environment), env (the backend's environment),
                 port (the only listening socket), health (the only request), ready (two-phase wait),
                 process (spawn, stdin lifeline), ladder (stop ladder, tree kill), managed (packaged and
                 spawn-dev), external, backend-log (backend.log), factory (picks the supervisor)
src/preload/     the sandboxed preload (one bundled file): api.ts builds window.shipcheckDesktop
src/shared/      names shared by main and preload (channels, error codes, types)
locales/         desktop-owned bootstrap catalogue: the five dialog.fatal.* keys (docs/desktop.md A.3)
scripts/         build.mjs (esbuild), version.mjs, licenses.mjs, coverage-gate.mjs, container-run.sh,
                 external-check.mjs (the headless `external` entry, with its .d.mts)
docker-compose.yml, docker-compose.renderer.yml, docker-compose.external.yml
                 the test and tool services; the frontend build mount; the `desktop-external` service
tests/unit/      vitest: every module against fakes of the Electron API (src/main/electron-like.ts)
tests/functional, tests/acceptance, tests/regression
                 Playwright on the real Electron under Xvfb; tests/harness is the test-only entry that
                 swaps in a scriptable supervisor (or the real one) and recording dialog and shell stubs;
                 backend-lifecycle.spec.ts drives the production supervisor against real processes with no
                 Electron at all
tests/fixtures/renderer
                 the built-in stand-in for the Angular build
tests/fixtures/fake-backend
                 backend.cjs: a plain Node fake of the backend (docs/desktop.md 10.1) that honors the
                 contract points the supervisor relies on and misbehaves on request (FAKE_BACKEND)
tests/support/process-fixtures.ts
                 workspace of one fake-backend run: report folder, unique marker, process listing and kill,
                 the packaged layout of section 2.6 with a `java` that is the fake
tests/support/external-run.ts, frontend-gate.ts
                 the `external` entry's runner (its own TMPDIR, a kill before the test timeout, every run
                 tracked and cleaned up even after a timeout) and the rule for a missing frontend build:
                 skipped while optional, a failure once SHIPCHECK_REQUIRE_FRONTEND_BUILD=1
```

## Testing notes

- Main-process modules depend on the narrow interfaces of `src/main/electron-like.ts`; `src/main/index.ts`
  casts the real `electron` module once. That is what lets the unit tests run under plain Node and
  carry the coverage gate.
- The functional tests start the real app through `dist-test/harness.cjs`, which calls the same
  `run()` as production with a fake supervisor and recording `dialog` and `shell`. One test starts
  `dist/main.js` itself (the production entry, which D2's acceptance test uses with the fake backend
  as `spawn-dev`).
- D2 never starts the real backend or PostgreSQL (the container has no JRE). `tests/fixtures/fake-backend/backend.cjs`
  is a real child process that binds `127.0.0.1:<SHIPCHECK_PORT>`, answers the two-phase health check,
  stops on stdin EOF and on `SIGTERM`, and can ignore either, crash, print the token or flood its output.
  What it saw goes to a report folder outside `<userData>`, and a unique `--marker=` argument lets a test
  list exactly its own processes (`ps`) and prove none is left. Only the container's Linux branch of
  the supervisor runs for real; the Windows branches (`taskkill`, no `SIGTERM`, no process group) are unit
  tests with an injected platform and need a real Windows host to be proved (docs/desktop.md section 12).
- Containers usually need `--no-sandbox`, so the Chromium process sandbox is off in these tests; they
  assert the `webPreferences` and what a sandboxed preload can reach, and only a packaged run on a
  real desktop proves the OS sandbox (docs/desktop.md section 12).
- Tests that compare with a document (constants, CSP, bootstrap catalogue, the keys supplied to the
  desktop) read `docs/desktop.md` and `docs/i18n.md` from `/repo/docs`, mounted read-only.

## Adding a language

Nothing to do here: menus and dialogs read `locales/index.json` and `<tag>.json` from the frontend
build. The five fatal-dialog texts of `locales/` need the same language added (docs/desktop.md A.3);
until then the fatal dialog is shown in English for that language.
