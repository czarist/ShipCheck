# Desktop shell and backend lifecycle contract

| | |
| --- | --- |
| Version | **0.2.6** (D10 backend image rebuilt by `package-stage`, `package-check` reads the backend jar name; 0.2.5 is D9, the asar integrity fuse in the Windows build; 0.2.4 is D7, the bootstrap catalogue per shipped language; 0.2.3 is the D5 text clarification of 14.6 and 14.9 after the X7 runner run; 0.2.2 is the D5 clarification; 0.2.1 is the D3 packaging section; 0.2.0 is D4, approved 2026-12-15 by the coordinator, `DECISIONS.md` #31 to #33) |
| Status | **0.1.0 to 0.1.3 approved (2026-12-15)**; 0.2.0 (D4) adds two preload members (4.1, 8.5), approved 2026-12-15 (`DECISIONS.md` #31 to #33). Everything else in 0.2.0 is a clarification; 0.2.1 (D3) adds section 14 and clarifies, with no change to a name, value or member |
| Owner | desktop lane (D1) |
| Consumers | backend (B2, B12: environment, exit codes, shutdown, data folder), infra (X2: Compose for `external` runs), frontend (F1, F2, F3: preload API, origin, CSP, build artifact, the pickers), desktop (D2, D3, D4) |
| Reads | `docs/api.md` + `docs/api.openapi.yaml` (health, token, Host, CORS, caching; the `input.path` rules of 0.2.x for 8.5), `docs/i18n.md` (locale files, the normative list of `menu`, `dialog` and `backend` keys, language resolution), `SECURITY.md` ("Local backend", "Desktop shell"), `backend/README.md` "Embedded database (B12)" (2.9), `DECISIONS.md` #15, #16, #17, #18, #23, #24, #25 |

This is the contract between the Electron shell and everything around it: the backend it starts, the frontend it hosts, and the tests that exercise both. It fixes the process model, how the backend is started, found, waited for and stopped, how the renderer learns where the backend is, the origin the packaged page runs under, the menus, the logs, and the observable points B2, B12 and X2 may rely on. Where `DECISIONS.md` #25 settled a cross-lane point, this document applies it and says so.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-15 | First version, written after the cross review with `docs/i18n.md` (`DECISIONS.md` #25) and approved on 2026-12-15 (open decisions settled by the coordinator, section 13). |
| 0.1.1 | 2026-12-15 | From the D1 implementation; no name, value or member changes (status stays approved). **Three behavior points are ratified here, they are more than clarifications:** (1) the navigation guard allows any URL under `app://shipcheck`, not only the current document (5.5); (2) `onBackendStatus` does not deliver a status equal to the previous one (4.1); (3) when the bootstrap catalogue itself is damaged, the last-resort fatal box shows the product name and the raw message key (8.1). **Clarifications:** a response that is not HTML carries the same CSP without the nonce (5.2, 5.3); File > Quit and any other `app.quit()` end in `before-quit` (reason `quit`), closing the last window goes through `window-all-closed` (reason `window-all-closed`) and ends in `app.exit()`, and the ladder is idempotent either way (6.1, 6.2); `SIGTERM` and `SIGINT` reach the ladder as a graceful quit on Linux (6.2); the third renderer crash inside the window is the fatal one (6.2 and the constant `RENDERER_CRASH_LIMIT`); the frontend build is mounted read-only into the test container and copied inside it, the host copy into `desktop/renderer` belongs to D3 (Staging and task scope). |
| 0.1.2 | 2026-12-15 | From the D2 implementation and its review; clarifications only, no name, value or member changes (status stays approved). (1) `restartBackend()` emits `starting` first, keeps the backend port when it can still be bound and otherwise takes a new one, after which the window reloads (the rule of section 7 applies to the manual restart too), and always takes a new port after `backend.contract_mismatch`, because a foreign server was just seen on the old one (4.1, 7); (2) `external` mode runs the readiness wait at start and again on every `restartBackend()`, not once (2.1); (3) in phase 2 every status other than 200 with `status: "UP"` and any 5xx is a contract violation, 3xx and the 4xx other than the four listed included (section 3); (4) the token of `external` mode is 1 to `EXTERNAL_TOKEN_MAX_CHARS` printable ASCII characters (2.1) |
| 0.1.3 | 2026-12-15 | From D2b and the D2 review; clarifications only, no name, value or member changes (status stays approved). (1) A second `SIGTERM` from the operating system ends the Electron process at once on Linux, because Chromium restores the default action after it has turned the first into a graceful quit; the ladder cannot hold it, and the backend then stops through the stdin lifeline only; a second `SIGINT`, `app.quit()` or a closing window during the ladder is held, as 6.1 says (6.2); (2) the headless `external` entry for X2, `make -C desktop external`, runs the real Electron against the Compose backend and exits 0 only when the shell reached `ready` and the real page's own `GET /api/v1/health` from `app://shipcheck` got 200; its interface and exit codes are in `desktop/README.md` (10.1) |
| 0.2.0 | 2026-12-15 | From D4 (approved 2026-12-15, `DECISIONS.md` #31 to #33). **Additions (minor):** (1) the preload API grows from six to eight members, `pickFolder()` and `pickFile()` (4.1), both without arguments, resolving with the absolute path the user chose or `null` when the dialog was cancelled; `apiVersion` stays 1 because nothing existing changes; (2) two invoke channels `shipcheck:pick-folder` and `shipcheck:pick-file` (4.3) and three rejection codes of the `desktop` group, `desktop.busy`, `desktop.dialog_failed` and, for a call while the app is quitting, `desktop.not_applicable` (4.1); (3) section 8.5, the dialog options, the bounds of the returned path (`PICK_PATH_MAX_CHARS`), one dialog at a time, nothing about the path in logs or on disk, and that the picker is a convenience and not an access control; (4) contract points CP22 to CP26 and the preload key list of CP16 (eight); (5) five new keys requested from `docs/i18n.md` (Appendix A.1), which the frontend lane must add before the D4 code can start. **Clarifications from B12 (no change of behavior):** the backend exits 78 in the `desktop` profile when `SHIPCHECK_DATA_DIR` is missing or relative (2.5, 2.8); the causes of exit 69, the roles of the embedded database, the layout of the data folder, the stop timing and the takeover rule of two backends on one folder (new 2.9; 2.6, 2.8, 10.1 CP4 and CP11, 12 point at it) |
| 0.2.1 | 2026-12-16 | From D3; no name, value or member changes (the status stays approved). New section 14 (packaging): products, names and checksums, what is inside the package (the layout of 2.6, proved on the three Linux products), how the Java runtimes are linked (25 modules, Zulu 27.0.1.1 jmods for both platforms, because Temurin 27 has no jmods), the PostgreSQL 19.0.0 archives and the DLL check, the fuses, the Docker build chain, the licenses, and what the packaged smoke run proves and what only a real desktop proves. Measured start and stop times on the packaged app; the constants are unchanged. |
| 0.2.2 | 2026-12-16 | From D5; text clarification only (patch, by the versioning rule above), no name, value or member changes (the status stays approved). 14.6 and 14.9 state that the Windows installer was run once by hand (`desktop/scripts/smoke-windows.ps1`, Windows 11, 0.2.0.1, 47 checks ok), and that the GitHub runner run is X7's |
| 0.2.3 | 2026-12-16 | From D5 after the X7 runner run; text clarification only (patch), no name, value or member changes (the status stays approved). 14.6 and 14.9 record that the Windows smoke passed on a GitHub `windows-2025` runner (elevated, 71 `ok`), that the runner covers the elevated case and the by-hand run the non-elevated one, and that "no administrator rights are needed" is proved only by the by-hand run |
| 0.2.4 | 2026-12-17 | From D7; patch, no name, value or member changes (the status stays approved). The bootstrap catalogue (8.1, A.3) extends from two files to one per shipped language (`es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW` besides `en`) with the same checks |
| 0.2.5 | 2026-12-17 | From D9; patch (a build setting of the Windows package and its check), no name, value or member changes (the status stays approved). The fuse `EnableEmbeddedAsarIntegrityValidation` is on in the Windows build and off in the Linux builds, where Electron does not support it (5.4, 14.7, 14.8) |
| 0.2.6 | 2026-12-17 | From D10; patch (a build step and a check), no name, value or member changes (the status stays approved). `package-stage` builds the backend image from the current `backend/` before copying the fast-jar out of it (14.6); `package-check` fails when the backend jar of a package is not `shipcheck-backend-<VERSION>.jar` (14.8) |

Versioning follows `docs/api.md`: patch for clarifications, minor for additions (a new preload member, a new menu item, a new environment variable); before 1.0.0 a breaking change (a changed variable name, exit code, origin or preload member) raises the minor, after 1.0.0 the major. The contract version is independent of the application version (`VERSION`).

## Conventions

- "Must" and "must not" are normative. The numbers that code and tests share are the constants of the table below, listed once; code and tests use the constant, never a copy of the number. Other numbers in the text are derived from a constant (the 43 characters of the token follow from `TOKEN_BYTES`), or are examples.
- **Packaged** means `app.isPackaged === true` (an installed ShipCheck). **Unpackaged** means everything else: `electron <dir>`, and the headless runs in Docker (`make test-desktop`, X2 `external` runs).
- `<userData>` is `app.getPath('userData')` with the product name `ShipCheck`: `~/.config/ShipCheck` on Linux, `%APPDATA%\ShipCheck` on Windows. `<resources>` is `process.resourcesPath`; `<appPath>` is `app.getAppPath()`. Tests override `<userData>` with the standard `--user-data-dir` switch.
- The backend origin is `http://127.0.0.1:<port>`; the API base URL is that origin plus `/api/v1` (`docs/api.md`).
- Only Linux and Windows exist (`DECISIONS.md` #11): no macOS branches.

## Constants

| Constant | Value | Meaning |
| --- | --- | --- |
| `ORIGIN` | `app://shipcheck` | Origin of the packaged page and the only value of `SHIPCHECK_ALLOWED_ORIGINS` set by Electron |
| `PARTITION` | `persist:shipcheck` | The Chromium session partition of the window |
| `TOKEN_BYTES` | 32 | Random bytes of the session token (256 bits) |
| `NONCE_BYTES` | 16 | Random bytes of a CSP nonce (128 bits) |
| `PORT_MIN`, `PORT_MAX` | 1024, 65535 | Valid range of `SHIPCHECK_PORT` |
| `PORT_PROBE_ATTEMPTS` | 3 | Tries to obtain a free port before `backend.port_unavailable` |
| `MAX_START_ATTEMPTS` | 3 | Spawns in one start cycle when the backend exits before it is ready |
| `HEALTH_INTERVAL_MS` | 250 | Pause between two health requests |
| `HEALTH_REQUEST_TIMEOUT_MS` | 1000 | Timeout of one health request |
| `START_TIMEOUT_MS` | 60000 | Budget of a whole start cycle, from the first spawn to the first healthy answer |
| `CONFIG_EXIT_MS` | 10000 | Time a backend with an invalid configuration has to exit with 78 |
| `STOP_GRACE_MS` | 10000 | Time the backend gets to exit by itself after the stop request |
| `STOP_KILL_WAIT_MS` | 5000 | Time to wait for the exit after the forced kill |
| `MAX_RESTARTS` | 3 | Automatic restarts allowed inside `RESTART_WINDOW_MS` |
| `RESTART_WINDOW_MS` | 300000 | Sliding window for counting restarts |
| `RESTART_BACKOFF_MS` | 1000, 2000, 4000 | Pause before the 1st, 2nd and 3rd restart in the window |
| `RENDERER_CRASH_LIMIT` | 3 | The renderer crash, counted inside `RENDERER_CRASH_WINDOW_MS`, that is fatal: the crashes before it reload the page once each (so two reloads), this one shows the fatal dialog |
| `RENDERER_CRASH_WINDOW_MS` | 60000 | Window for counting renderer crashes |
| `URL_MAX_CHARS` | 2048 | Longest URL accepted for `SHIPCHECK_DESKTOP_BACKEND_URL` and by `openExternalSafely` |
| `EXTERNAL_TOKEN_MAX_CHARS` | 256 | Longest token accepted from `SHIPCHECK_SESSION_TOKEN` in `external` mode |
| `LOG_MAX_BYTES` | 5242880 | Size at which a log file rotates |
| `LOG_FILES` | 3 | Files kept per log (`<name>.log`, `.1`, `.2`) |
| `LOG_LINE_MAX` | 8192 | Characters kept of one backend output line (after redaction) |
| `PICK_PATH_MAX_CHARS` | 4096 | Longest path `pickFolder` and `pickFile` hand to the renderer, **counted in Unicode code points** (not UTF-16 units; the unit of the backend's `input.path` limit in `docs/api.md`, which answers an `input.*` error above it) |
| `WINDOW_DEFAULT` | 1280 x 800 | Initial window size |
| `WINDOW_MIN` | 960 x 600 | Minimum window size (the frontend designs to it) |
| `EXIT_CONFIG` | 78 | Backend exit code: invalid or missing configuration |
| `EXIT_DATABASE` | 69 | Backend exit code: the database could not start |

## Staging and task scope

This document is written once, in D1, for the whole lifecycle. The tasks implement it in slices:

| Capability | D1 | D2 | D3 |
| --- | --- | --- | --- |
| Window, security flags, CSP, `app://` protocol, navigation and egress lockdown (section 5) | implements | | |
| Preload API and IPC with a `BackendSupervisor` seam; without a configured backend mode the status is `failed` / `backend.not_found` (sections 2.1, 4) | implements, tested with a fake supervisor | wires the real one | |
| Menus, language switch, dialogs, bootstrap catalogue, locale manifest check (section 8) | implements | | |
| Single instance, `desktop.log`, redaction (sections 6, 9) | implements | adds `backend.log` | |
| Token, port probe, environment, spawn, two-phase health wait, restart policy, shutdown ladder (sections 2, 3, 6, 7) | contract only | implements; tests the supervisor against a fake backend process (a Node script that honors section 10; the desktop container has no JRE, so the real backend never runs there) | |
| Lifecycle checks: CP4, CP10, CP17 to CP21 (section 10) | | implements, against the fake backend in the desktop container | re-verifies them on the packaged app |
| Package layout, Electron fuses, JVM options, packaged start (sections 2.6, 5.4, 12) | contract only | | implements |
Other scope the D1 base task carries, because other contracts depend on it:

- **Build artifact:** D1 and D3 call `make -C frontend build` (an optional target of `frontend/Makefile`, `DECISIONS.md` #25 point 4). D1's test container mounts `frontend/dist/shipcheck/browser/` read-only (`/frontend-build`) and copies it inside the container to its own `renderer` folder, so nothing is written into the host's `desktop/` folder. The host copy into `desktop/renderer` (git-ignored through `desktop/.gitignore`) belongs to D3 packaging. The desktop code never imports frontend source (`DECISIONS.md` #7). While `frontend/Makefile` has no `build` target (wave 2, before F1 delivers it), D1's tests use a built-in fixture renderer (a minimal `index.html` and `locales/` in the test folder) and the copy step is skipped with a clear message; `make test-desktop` starts using the real build as soon as the target exists (the step checks whether `make -C frontend -q build` finds the target), with no change to D1's code. From then on the build is required: the Makefile passes `SHIPCHECK_REQUIRE_FRONTEND_BUILD=1` into the test container and the cross-check fails, instead of being skipped, when the build is not there.
- **Real backend and Electron together:** the real backend never runs in the desktop container (no JRE). It meets Electron only in `external` mode against the Compose backend (X2's runs and the coordinator's wave-3 check) and, packaged, in D3.
- **Bootstrap catalogue:** `desktop/locales/<tag>.json` for each shipped language (`en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`; 8.1, Appendix A.3), with a parity test.
- **Dependency inventory:** `desktop/Makefile` provides the optional `licenses` target of `DECISIONS.md` #24 in the base task, next to `test` and `version` (format and CI contract in `infra/README.md`); D3 adds the Java runtime, the PostgreSQL programs and their libraries to the inventory (`packaging/components.json`, 14.7).
- **Pickers (D4, wave 4):** the preload members `pickFolder` and `pickFile`, their IPC handlers, the dialog options and the result bounds (4.1, 4.3, 8.5; CP22 to CP26). The five keys of A.1 are in `docs/i18n.md` 0.3.0 (main's start-up check fails the build without them, 8.1). D3 has nothing to re-verify for them; the real system dialog is a real-desktop check (section 12).
- **Testable platform branches:** code with platform-specific branches (the `taskkill` call, the environment allowlist, process-group handling, path rules) takes the platform as an injected parameter, so both branches run in the Linux container and the coverage gate (80% of lines, functions and files) is met there.

## 1. Process model

| Process | How many | Does | Must not |
| --- | --- | --- | --- |
| **Main** (Node, trusted) | 1 | Single-instance lock; session token and port; the backend supervisor (spawn, health wait, restart, stop); the `app://` protocol handler; window and session hardening; menus and dialogs; IPC handlers; logging | Load remote content; open a listening socket (the 127.0.0.1 port probe is the only exception, section 2.4); read or hold the AI key; read, stat or parse any analyzed file or the path a picker returned; talk to the database |
| **Preload** (sandboxed, one file, runs before page scripts) | 1 per window | Exposes the frozen object `window.shipcheckDesktop` through `contextBridge` (section 4); forwards each call to main on a fixed channel | Expose `ipcRenderer`, `require`, `process` or a generic send/invoke; keep state other than listener registrations |
| **Renderer** (Chromium, `sandbox: true`, untrusted for privileges) | 1 window | The Angular production build served from `app://shipcheck`; REST calls to the backend; shows backend status | Use Node; touch the file system or shell; write the token to disk; load anything outside the allowlist of section 5.5 |
| **Backend** (child of main) | 1 | REST API on `127.0.0.1` (`docs/api.md`); embedded PostgreSQL in the `desktop` profile (`DECISIONS.md` #15) | In the `desktop` profile: listen on another interface; outlive the app |

```text
main --spawn(env: port, token, origins, data dir; stdin = lifeline pipe)--> backend (JVM) --> PostgreSQL (desktop profile)
 |  ^                                                                      ^
 |  +-- GET /api/v1/health (no credentials, then Bearer <token>) -----------+
 | IPC on fixed channels, sender checked
 v
preload --contextBridge--> renderer (origin app://shipcheck) --fetch, Bearer--> http://127.0.0.1:<port>/api/v1
```

- The renderer talks to the backend directly over loopback HTTP. Main never proxies REST calls and never sees request bodies.
- Main makes exactly one kind of network request: `GET /api/v1/health` to the backend's own port (section 3). No telemetry, no update check, no crash reporter, no dictionary download (`spellcheck: false`).
- Later tasks that need main add methods to the preload allowlist by amending this document (minor version). The first was the folder and zip picker (D4, 0.2.0, section 8.5); export is still to come. Main does not read, stat or parse the path a picker returns: that is the backend's work (the process table above).

## 2. Start sequence

### 2.1 Backend modes

Exactly one mode is chosen at start.

| Mode | Selected when | Backend | Token and port |
| --- | --- | --- | --- |
| `packaged` | Packaged | Bundled JRE and fast-jar (2.6), profile `desktop` | Generated by Electron |
| `spawn-dev` | Unpackaged and `SHIPCHECK_DESKTOP_BACKEND_COMMAND` is set | The command in that variable | Generated by Electron |
| `external` | Unpackaged and `SHIPCHECK_DESKTOP_BACKEND_URL` is set | None started: Electron connects to a backend someone else runs (Docker development, X2 `external` runs, end-to-end) | Token read from `SHIPCHECK_SESSION_TOKEN`; port taken from the URL |
| none | Unpackaged and neither variable is set | None | None. Status is `failed` / `backend.not_found`. This is also what D1 ships before D2 exists |

- Both dev variables set is a configuration error: `failed` / `backend.config_invalid`.
- A packaged app ignores every `SHIPCHECK_DESKTOP_*` variable except `SHIPCHECK_DESKTOP_LOG_LEVEL`, and ignores `SHIPCHECK_SESSION_TOKEN`.
- `SHIPCHECK_DESKTOP_BACKEND_COMMAND`: a JSON array of strings, executable first, then arguments. No shell, no expansion. Invalid JSON or an empty array is `backend.config_invalid`.
- `SHIPCHECK_DESKTOP_BACKEND_URL`: `http://<host>:<port>` and nothing else (no path, query, user info or trailing slash), at most `URL_MAX_CHARS` characters. The host is not restricted because this mode exists for Docker networks (`http://backend:8080`). `SHIPCHECK_SESSION_TOKEN` must then be 1 to `EXTERNAL_TOKEN_MAX_CHARS` printable ASCII characters (no whitespace, no control characters: it becomes a header value). Anything else is `backend.config_invalid`.
- The token of `external` mode is the shared development token from the environment (`.env`). It is the same mechanism the frontend dev server uses: for `ng serve`, the dev-server proxy adds the bearer token from the environment, and the token is never in the bundle (`DECISIONS.md` #25 point 4).
- For the Compose backend of an `external` run, `SHIPCHECK_ALLOWED_HOSTS` lists the service name as a host name without a port; it matches the host part of `Host` only (`docs/api.md` 0.1.1), so `Host: backend:8080` is accepted by the entry `backend`.
- In `external` mode Electron does not spawn, restart, supervise or stop anything: it runs the readiness wait (section 3) at start and again on every `restartBackend()`, and reports `ready`, or `failed` with the code of the wait.
- Variables read by Electron (D1 lists them in `.env.example` under the desktop heading and in `desktop/README.md`):

| Variable | Read when | Meaning |
| --- | --- | --- |
| `SHIPCHECK_DESKTOP_BACKEND_COMMAND` | Unpackaged | `spawn-dev` command, JSON array |
| `SHIPCHECK_DESKTOP_BACKEND_URL` | Unpackaged | `external` backend origin |
| `SHIPCHECK_SESSION_TOKEN` | Unpackaged, `external` only | Token of the external backend (the same value the backend runs with) |
| `SHIPCHECK_DESKTOP_RENDERER_DIR` | Unpackaged | Directory with the frontend production build; default `desktop/renderer` (the copy of the artifact, git-ignored) |
| `SHIPCHECK_DESKTOP_LOG_LEVEL` | Always | `error`, `warn`, `info` (default) or `debug` |

### 2.2 The steps, in order

1. **Before `ready`:** set the app name `ShipCheck`; register the `app` scheme as privileged (section 5.1; must happen before `ready`); `app.requestSingleInstanceLock()`. Without the lock: exit with code 0 and do nothing else (no window, no port, no token, no backend). The running instance restores and focuses its window (section 6).
2. **On `ready`:** load the bootstrap catalogue (8.1); read and check the frontend locale manifest (8.1; an unusable one is fatal `renderer_missing`, shown in `en` because no `setLanguage` has happened yet, and the app exits with code 1 here, before any backend is started); take the session `PARTITION`, register the protocol handler and every hardening handler of section 5 **on that session**, and clear its HTTP cache (`session.clearCache()`) before the first load; build the menu in `en` (8.2).
3. **Resolve the mode** (2.1). Managed modes (`packaged`, `spawn-dev`): generate the token (2.3), probe a free port (2.4) and compute the backend origin. `external`: parse the URL. none: skip, status `failed` / `backend.not_found`.
4. **Create the window** hidden, with the backend origin already known, so the CSP of the first document contains it (5.3). Load `app://shipcheck/index.html`; show the window on `ready-to-show`. Status is `starting`.
5. **Managed modes:** create `<userData>/data` if missing (owner-only permissions on Linux), spawn the backend (2.6), attach its output to `backend.log` (section 9), run the readiness wait (section 3).
6. **First healthy answer:** status `ready`, pushed to the renderer (section 4).
7. **Backend exits before it is ready:** section 2.8 (retry with a new port) or a final `failed`. **Backend exits after it was ready:** section 7.
8. **Backend origin changes** (retry with a new port, or a restart that could not keep its port): update the CSP origin and the egress allowlist, then reload the window (`webContents.reload()`), because the CSP of the loaded document is fixed. After a reload the renderer subscribes again and receives the current status (section 4).

The window never waits for the backend (this contract's own decision, approved by the coordinator, section 13). The renderer shows the `starting` state itself, with its own translated text (Appendix A.2).

### 2.3 Session token

- `crypto.randomBytes(TOKEN_BYTES)` encoded as base64url without padding: exactly 43 characters from `[A-Za-z0-9_-]`. `docs/api.md` requires "at least 256 bits, 43+ characters"; Electron always sends exactly 43.
- Generated once per application run, before the first spawn, kept in memory only, reused when the backend restarts, regenerated at the next run. Never written to a file, never put on a command line, never in a URL, never logged (section 9).
- Passed to the backend only in the environment variable `SHIPCHECK_SESSION_TOKEN` (`DECISIONS.md` #23). Given to the renderer only through `getBackendConnection()` (section 4).

### 2.4 Port

- Electron obtains a free port by binding a `net` server to `127.0.0.1` with port 0, reading the assigned port and closing the server immediately. This is the only listening socket main ever opens.
- If the probe fails, retry up to `PORT_PROBE_ATTEMPTS`, then `failed` / `backend.port_unavailable`.
- The port is passed as `SHIPCHECK_PORT`, a decimal integer in `PORT_MIN` to `PORT_MAX` without leading zeros. The probe-to-bind gap is a race. Retrying recovers from it functionally: if the backend cannot bind and exits before it is ready (2.8), the next spawn uses a new probe. The race also has a secrecy side, which is the accepted residual risk of section 3.
- Electron always addresses the backend as `127.0.0.1`, never `localhost`, so the request always carries `Host: 127.0.0.1:<port>`.
- Development keeps 8080 (`DECISIONS.md` #17); that is the backend's default when `SHIPCHECK_PORT` is absent in the dev profile only.

### 2.5 Environment passed to the backend

Variables set by Electron (managed modes). `SHIPCHECK_PORT`, `SHIPCHECK_SESSION_TOKEN`, `SHIPCHECK_ALLOWED_ORIGINS` and `SHIPCHECK_ALLOWED_HOSTS` are the names fixed by `DECISIONS.md` #23; `SHIPCHECK_DATA_DIR` is fixed by `DECISIONS.md` #25 point 7; the use of `QUARKUS_PROFILE` is this contract's own decision (approved by the coordinator, section 13).

| Variable | Value | Notes |
| --- | --- | --- |
| `SHIPCHECK_PORT` | The probed port | Mandatory in the `desktop` profile (no default) |
| `SHIPCHECK_SESSION_TOKEN` | The session token | The backend refuses to start without it |
| `SHIPCHECK_ALLOWED_ORIGINS` | `app://shipcheck` | Exactly this one origin, no list |
| `SHIPCHECK_ALLOWED_HOSTS` | **Not set** (the variable is absent, not empty) | The packaged app sets no extra hosts; Electron also removes it from an inherited environment |
| `QUARKUS_PROFILE` | `desktop` in `packaged` mode; not touched in `spawn-dev` | A Quarkus-native variable, not a ShipCheck one: it only selects the Quarkus profile. See 2.7 |
| `SHIPCHECK_DATA_DIR` | Absolute path `<userData>/data` | Set by Electron, read by B12: the data folder of the embedded PostgreSQL, local settings, key store and run work folders (layout in 2.9). In the `desktop` profile it is mandatory and must be absolute: missing or relative makes the backend exit 78 before it touches a database or serves a request. It is always absolute here because `<userData>` is |

Environment construction:

- **`packaged`:** the child environment is built from an allowlist: `PATH`, `HOME`, `USERPROFILE`, `APPDATA`, `LOCALAPPDATA`, `SystemRoot`, `TEMP`, `TMP`, `TMPDIR`, `LANG`, `LC_*`, plus the variables in the table. Everything else is dropped, including `JAVA_TOOL_OPTIONS`, `JAVA_OPTS`, `NODE_OPTIONS`, `ELECTRON_*` and any `SHIPCHECK_*` set in the user's shell. The builder takes the platform as a parameter (Staging).
- **`spawn-dev`:** the child inherits Electron's environment (so the database variables of B2's `.env` reach it), then the table's variables are set, and `SHIPCHECK_ALLOWED_HOSTS` is removed.
- The token is never on a command line. Electron never receives, passes or logs the AI key; the key lives in the backend's local settings only.
- Residual risk, accepted by `DECISIONS.md` #23: environment variables of a process are readable by other processes of the same OS user. The token protects against other users, other machines and web pages, not against malware running as the same user.

### 2.6 Locating and spawning the backend

Package layout (D3 produces it with electron-builder `extraResources`; B12 relies on it):

```text
<resources>/
  backend/                       working directory of the backend (packaged)
    jre/bin/java[.exe]           jlink'd JRE 27 (DECISIONS.md #16)
    quarkus-app/quarkus-run.jar  Quarkus fast-jar; lib/, app/, quarkus/ stay beside it
    postgres/                    embedded PostgreSQL (internal layout owned by B12 and D3); B12 looks for the binaries in postgres/bin, relative to the working directory (its property `shipcheck.pg.bin-dir`, a property and not a fifth environment variable, `DECISIONS.md` #23)
<appPath>/                       app.asar
  main, preload                  Electron code
  locales/<tag>.json             the desktop bootstrap catalogue (8.1), from desktop/locales/
  renderer/index.html            the frontend production build, as built, at the root of this folder
```

- Command in `packaged` mode: `<resources>/backend/jre/bin/java` with `-jar <resources>/backend/quarkus-app/quarkus-run.jar`. Further JVM options (heap limit, GC) are decided by D3 from measurements; they must not contain secrets. Before spawning, Electron checks that both files exist; otherwise `backend.not_found`.
- Spawn options: `shell: false`, `windowsHide: true`, `stdio: ['pipe', 'pipe', 'pipe']`, `detached: true` on Linux (own process group, used by the group kill of section 6) and `false` on Windows, `cwd` `<resources>/backend` (packaged) or Electron's own cwd (`spawn-dev`).
- **stdin is a lifeline:** Electron keeps the pipe open for the whole life of the child and never writes to it. Closing it (on purpose, or because Electron died) is the stop request of the `desktop` profile (section 6, `DECISIONS.md` #25 point 7).
- stdout and stderr are read continuously, line by line, into `backend.log` (section 9). Not reading them would block the backend when the pipe buffer fills.
- A spawn error (`ENOENT`, `EACCES`, ...) is `failed` / `backend.start_failed`.

### 2.7 Profiles

| Period | `packaged` | `spawn-dev` | `external` |
| --- | --- | --- | --- |
| Until B12 is committed (D2, wave 3) | Not buildable yet (D3 is wave 6) | The command runs the backend in the **dev profile**; the database is the Compose PostgreSQL, its variables come from the inherited environment | The backend runs in the dev profile in Compose |
| After B12 | `QUARKUS_PROFILE=desktop`: embedded PostgreSQL, data under `SHIPCHECK_DATA_DIR`, stdin lifeline active | The developer can select the `desktop` profile in the command's own environment; embedded PostgreSQL then needs the binaries (B12 documents how) | Still the dev profile in Compose |

The stdin lifeline, the graceful stop on Windows and the exit code 69 exist in the `desktop` profile only. The dev profile in Docker has no meaningful stdin (it may be closed or `/dev/null`), so it must not exit on stdin EOF.

The desktop container has no JRE. There `spawn-dev` runs the fake backend of D2's tests (a Node script that honors section 10). Running the real backend through `spawn-dev` needs a machine or image with a JDK and is not part of any `make` target; the real backend meets Electron through `external` mode and, packaged, in D3.

### 2.8 Exit codes and early exit

Exit codes of the backend (B2 and B12 implement them; Electron acts on them):

| Code | Name | Meaning | Electron |
| --- | --- | --- | --- |
| 0 | OK | Clean shutdown | Expected after a stop request. Unexpected otherwise: treated as a crash (section 7) |
| 78 | `EXIT_CONFIG` | Missing or invalid configuration: token missing or empty, `SHIPCHECK_PORT` missing or not an integer in `PORT_MIN` to `PORT_MAX` in the `desktop` profile, `SHIPCHECK_ALLOWED_ORIGINS` empty or containing `*`, `SHIPCHECK_DATA_DIR` missing or not absolute (`desktop` profile). The backend serves no request, and starts no database, before this validation has passed | No retry. `failed` / `backend.config_invalid` |
| 69 | `EXIT_DATABASE` | The embedded database could not start or was refused, migrations failed, a live PostgreSQL still holding the data folder could not be stopped or could not be identified, or the database server stopped while the backend was running (B12; the causes are listed in 2.9) | No retry, also after `ready` (section 7). `failed` / `backend.database_failed` |
| any other, or a signal | | Crash, or failure to bind the port | Before ready: retry with a new port (below). After ready: section 7 |

Early exit (before the first healthy answer), codes other than 78 and 69: Electron spawns again, with a new port, up to `MAX_START_ATTEMPTS` spawns in the cycle and within `START_TIMEOUT_MS` in total. When the attempts are used: `failed` / `backend.exited_early` with `exitCode` (the last one; `-1` when ended by a signal) and `attempts`.

### 2.9 The data folder and the embedded database (B12)

What the `desktop` profile does with `SHIPCHECK_DATA_DIR`, as B12 built it (`backend/README.md`, "Embedded database (B12)", is the description of the backend's own behavior; this section keeps to what Electron and D3 rely on, and the two must not differ).

- **Layout** under `<userData>/data` (Electron creates only `data` itself, an ordinary folder, owner only on Linux; B12 refuses a link or a folder of another owner, so Electron never makes `data` a link): `postgres/` (the cluster `data/`, the password files, `start.lock`, `postgres.log` capped near 4 MB; the binaries are not here but in the package, 2.6), `secrets/` (B6, the key store) and `work/` (B4b, run work folders). Everything under `postgres/` is owner only (0700 folders, 0600 files). Electron neither reads nor writes anything below `data` (10.2), and no database credential is ever visible to Electron or the renderer.
- **Database server:** PostgreSQL 19 started by the backend (`pg_ctl`) from `postgres/bin`, listening on `127.0.0.1` on a free port of its own, with no unix socket on POSIX. That port is not `SHIPCHECK_PORT`, is not part of this contract and is never used by Electron. The backend connects as the application role `shipcheck`, which is not a superuser (no `CREATEDB`, `CREATEROLE`, `REPLICATION`, `BYPASSRLS`), so it cannot run `COPY ... PROGRAM`, `ALTER SYSTEM` or read a server file; the superuser `shipcheck_admin` exists for the one-time bootstrap only and its password file is read by nothing else.
- **First start:** building the cluster takes seconds on a normal disk and counts against `START_TIMEOUT_MS`. A stop request (the ladder after a start timeout included) during that build cancels it without waiting: the half-built folder is removed and the backend exits 0 (143 after `SIGTERM`).
- **Exit 69** (`backend.database_failed`, 2.8) is: no PostgreSQL binaries, `initdb` failed, no free port after three attempts, a leftover server of this folder that cannot be stopped, a leftover that cannot be identified (the start is refused and nothing is touched), another backend starting on the same folder at that moment, a password file that is a link or has the wrong owner or mode, the wrong major or encoding, Flyway or the pool failing while Quarkus starts (a failing migration, a history that no longer matches the jar), and the server stopping while the backend runs (then after `ready`, section 7: not retried). The messages name the failing step and never a password.
- **Stop timing:** the stop request (end of file on stdin, or `SIGTERM`) ends in exit 0 or 143. The backend's own watchdog halts the JVM 9 s after the request at the latest, so its worst case fits inside `STOP_GRACE_MS` (10 s) with one second to spare; a stop that hangs leaves a database server for the next start to stop. D3 measured it on the packaged app: the stop took 0.2 to 0.4 s, the constants stand (14.9).
- **One backend per data folder, and the takeover rule.** Electron's single-instance lock (6.2) is what keeps two ShipChecks from sharing a folder. If two backends do meet (a developer's second `spawn-dev` on the same folder, a copied `userData`), the later one finds the running server of the folder, identifies it from the system (program, folder, start time, not from a pid alone), stops it and takes it over; the first backend sees its server die and exits 69. A server that may be ours but cannot be proven so is never touched and makes the start exit 69; a stale pid file of a dead process or of another program is deleted and the start goes on. After `SIGKILL` of the backend (or of Electron, and the lifeline of 2.6 not yet noticed) the server survives by design, and the next start stops it. Electron takes no part in any of this: it kills only what it spawned in this run (10.2).

## 3. Readiness

Electron polls `GET http://127.0.0.1:<port>/api/v1/health` (`Accept: application/json`, redirects not followed; a redirect is a contract violation) in two phases, so that the session token leaves Electron only after the server has shown that it enforces it (`DECISIONS.md` #25 point 2).

- The first request goes out right after the spawn; then `HEALTH_INTERVAL_MS` after each finished request, except that the first phase 2 request follows the 401 of phase 1 at once. Each request times out after `HEALTH_REQUEST_TIMEOUT_MS`. The loop stops at once when the child exits, when the cycle budget `START_TIMEOUT_MS` is spent, or when shutdown starts.
- **Phase 1, find the server, no credentials.** The request carries no `Authorization` header.

| Answer | Electron does |
| --- | --- |
| 401 with the JSON error body `code: "auth.token_missing"` (`docs/api.md`) | Go to phase 2 |
| Connection refused, reset, request timeout, or any 5xx | Keep polling |
| 200 (health answered without credentials) or any other status or body | Contract violation: stop the child, `failed` / `backend.contract_mismatch` with `status`. No retry |
| Child exited | Section 2.8 |
| `START_TIMEOUT_MS` spent | Stop the child (section 6), `failed` / `backend.start_timeout` with `seconds` (`START_TIMEOUT_MS` / 1000) |

- **A squatter on the port in phase 1.** If another process holds the probed port and answers phase 1 with anything other than the expected 401 (an unrelated web server answering 404, say), two outcomes are possible, and which one happens depends on what the supervisor observes first. (a) The answer is evaluated while the spawned child is still alive: the terminal `backend.contract_mismatch` wins, the child is stopped, there is no retry. (b) The spawned child has already exited (it could not bind) before the answer is evaluated: the exit is handled first, an answer still in flight is discarded, and the supervisor takes the early-exit path of 2.8 (retry with a new port). Either way no credential has been sent.
- **Phase 2, with the token.** The request carries `Authorization: Bearer <token>`. In managed modes the token is sent only while the spawned child is alive at the moment of sending; it is never sent before phase 1 has ended with a 401 `auth.token_missing`.

| Answer | Electron does |
| --- | --- |
| 200 with body `status: "UP"` | `ready` |
| 503 (`status: "DOWN"`, for example the database is still starting) | Keep polling |
| Connection refused, reset, request timeout, or any other 5xx | Keep polling |
| 401, 403, 404, 405, or any other status that is neither 200 nor 5xx (any 3xx, any other 4xx) | Contract violation: stop the child, `failed` / `backend.contract_mismatch` with `status`. No retry |
| 200 with a body that is not JSON or has no `status: "UP"` | Same as the line above, with `status: 200` |
| Child exited | Section 2.8 |
| `START_TIMEOUT_MS` spent | As in phase 1 |

**Accepted residual risk** (`DECISIONS.md` #25 point 2). The port probe and the backend's bind are not atomic (2.4). A process of the same user that takes the port first, and imitates the 401 `auth.token_missing` answer, receives the token in phase 2, even though the spawned child is alive: it is alive while it starts, then fails to bind and exits, and Electron retries with a new port. The "child alive" condition and the retry do not prevent this; they only avoid sending the token to nothing. It is accepted because such a process already runs as the same user and can read the child's environment (2.5).

What the user sees. Electron reports a state and a code; the frontend renders them with its own translated messages, under the `backend.<name>.*`, `fallback.backend.*` and `startup.*` keys of `docs/i18n.md` (Appendix A.2 maps each code to them), never from text sent by Electron:

| State | Frontend shows |
| --- | --- |
| `starting` | The "starting the local engine" message |
| `restarting` | The "restarting" message with `attempt` |
| `failed` | The message of the code with its params (the unknown-code fallback of `docs/i18n.md` for a code it does not know), a hint to open the log folder from the Help menu, and a retry button (calls `restartBackend()`) when the code is retryable |

| Code | When | Params | Retry button |
| --- | --- | --- | --- |
| `backend.not_found` | Packaged files missing; no mode in an unpackaged run | none | no |
| `backend.config_invalid` | Exit 78; bad or conflicting dev variables | none | no |
| `backend.start_failed` | The spawn failed | none | yes |
| `backend.port_unavailable` | No free port after `PORT_PROBE_ATTEMPTS` | none | yes |
| `backend.database_failed` | Exit 69 | none | yes |
| `backend.exited_early` | Exits before ready, `MAX_START_ATTEMPTS` used | `exitCode`, `attempts` | yes |
| `backend.start_timeout` | No healthy answer within `START_TIMEOUT_MS` | `seconds` | yes |
| `backend.contract_mismatch` | A health answer that breaks the contract (phase 1 or 2) | `status` | no |
| `backend.crashed` | Died after ready and the restart budget is spent | `exitCode`, `restarts` | yes |

Params are numbers or strings; `exitCode` is `-1` when the process ended by a signal (the signal name is in the log).

## 4. How the renderer learns the backend

### 4.1 The preload API

`contextBridge.exposeInMainWorld('shipcheckDesktop', api)`. The object is frozen and has exactly these eight members (six until 0.1.3; a test compares the key list; adding one is a minor version of this document). `apiVersion` stays 1: the two members of 0.2.0 only add, and the frontend, which ships inside the same app as the shell, detects them with `typeof api.pickFolder === 'function'` and falls back to its text field when they are absent (an older shell in an `external` run, or no shell at all in `ng serve`):

```ts
interface ShipCheckDesktop {
  /** Version of this preload API (not of the REST contract). The frontend refuses an unknown value. */
  readonly apiVersion: 1;

  /** Calls the listener once, asynchronously, with the current status, then on every change.
   *  A status equal to the previous one is not delivered again. Returns the function that
   *  unsubscribes. */
  onBackendStatus(listener: (status: BackendStatus) => void): () => void;

  /** Where the backend is and how to authenticate. Resolves only when the state is 'ready';
   *  otherwise rejects with Error('desktop.not_ready'). Call it after every 'ready' event;
   *  do not keep the result across 'restarting' or 'failed'. */
  getBackendConnection(): Promise<BackendConnection>;

  /** Starts a new start cycle with fresh counters; the status goes through 'starting' first, so a
   *  failure that repeats still reaches the listener. The backend port is kept when it can still
   *  be bound, else a new one is taken (the window then reloads, 2.2 step 8); after
   *  'backend.contract_mismatch' a new port is always taken. Only valid in 'failed'; otherwise
   *  rejects with Error('desktop.not_applicable'). Resolves when the cycle has started, not when ready. */
  restartBackend(): Promise<void>;

  /** The frontend calls this on every change of its active language: first render, a pick,
   *  the revert after a failed PATCH, a value applied from GET /settings. It is independent
   *  of PATCH /settings. Menus and dialogs follow. One validation rule: it rejects with
   *  Error('desktop.invalid_argument') only for a value that is not a string or not a
   *  well-formed tag (the `LanguageTag` pattern of docs/api.md, at most 35 characters); any
   *  other tag is resolved by main with "Resolving a tag" of docs/i18n.md. */
  setLanguage(locale: string): Promise<void>;

  /** Called when the user clicks a language in the Language menu. The frontend runs its normal
   *  pick flow (docs/i18n.md: apply, PATCH /settings, revert on failure); the menu check moves
   *  only through the setLanguage calls that flow makes. */
  onLanguageRequested(listener: (locale: string) => void): () => void;

  /** Opens the system folder chooser (8.5), modal to the app window. Takes no argument. Resolves
   *  with the absolute path of the folder the user chose, exactly as the system returned it, or
   *  with null when the user cancelled. Never resolves with anything else: no content, no listing,
   *  no existence information. Rejects with Error('desktop.busy') when a picker is already open
   *  (nothing is opened), Error('desktop.not_applicable') when the app is quitting,
   *  Error('desktop.dialog_failed') when the dialog failed or returned a path that does not meet
   *  the bounds of 8.5, Error('desktop.forbidden_sender') as every handler (4.3). Added in 0.2.0. */
  pickFolder(): Promise<string | null>;

  /** The same for one file: the chooser offers *.zip (8.5). The filter is a convenience, not a
   *  check: the backend decides what it accepts (`input.*` errors of docs/api.md). Added in 0.2.0. */
  pickFile(): Promise<string | null>;
}

interface BackendConnection {
  readonly baseUrl: string;   // 'http://127.0.0.1:<port>/api/v1'
  readonly token: string;     // 43 characters; send as 'Authorization: Bearer <token>' to baseUrl only
}

type BackendStatus =
  | { state: 'starting' }
  | { state: 'ready' }
  | { state: 'restarting'; attempt: number }
  | { state: 'failed'; code: string; params: Record<string, string | number | boolean> }
  | { state: 'stopping' };
```

Rejections carry the code as the `Error` message (codes of the `desktop` group: `desktop.not_ready`, `desktop.not_applicable`, `desktop.invalid_argument`, `desktop.forbidden_sender`, and from 0.2.0 `desktop.busy` and `desktop.dialog_failed`). They are not API error codes and not texts: the frontend maps the ones it shows to its own keys.

### 4.2 Rules

- The token and the base URL reach the renderer only through `getBackendConnection()`: never in a URL, a query string, the DOM, `window.name`, a cookie or an event payload; never written to disk by Electron; never logged.
- The frontend must keep the token in memory only: no `localStorage`, `sessionStorage`, IndexedDB, cookie, URL, DOM attribute, console output, error report or log; it uses it only as the `Authorization` header of requests to `baseUrl`. Browser storage persists between runs (5.4: the language hint of `docs/i18n.md` needs it), so a mistake would stay on disk; tests scan `<userData>` for the token (CP21).
- When `restarting` or `failed` arrives, the frontend stops using the connection and shows the state; after `ready` it calls `getBackendConnection()` again (the port can change after a reload).
- Outside Electron (`ng serve`, the mocked API of F1) `window.shipcheckDesktop` is `undefined`; the frontend then uses its own development configuration. For `ng serve` against a real backend, the dev-server proxy adds the bearer token from the environment; the token is never in the bundle (`DECISIONS.md` #25 point 4).
- The sandboxed preload is one self-contained file (a sandboxed preload cannot `require` local files).
- A path from `pickFolder` or `pickFile` is not a secret and not a capability: the frontend shows it in the same text field the user can type into, and sends it as `input.path` of `POST /projects/{id}/runs`, where the backend validates it (8.5). It does not store it beyond what that form needs.

### 4.3 IPC (internal, not part of the renderer-facing contract)

Fixed channels, all prefixed `shipcheck:`: `backend-status` (main to renderer), `get-connection`, `restart-backend`, `set-language`, `pick-folder`, `pick-file` (invoke), `language-requested` (main to renderer). A test asserts that main registers exactly these. Every handler checks that the sender is the main frame of the app window and that the sender origin is `app://shipcheck`; anything else rejects with `desktop.forbidden_sender` and is logged as a warning. Payloads are validated (`set-language` takes a string that is a well-formed tag, the one rule of 4.1; `pick-folder` and `pick-file` take no payload: the preload forwards no argument and main ignores any that arrives, so the renderer can choose no dialog option, no title, no filter and no start folder). Events are sent to the main frame only and carry data, never an event object.

## 5. Origin, protocol, CSP, window

### 5.1 The packaged origin: `app://shipcheck`

A page loaded from `file://` has the opaque origin `null`. Letting the backend answer CORS for `null` would allow any sandboxed frame, `data:` page or local HTML file to call the API (they only lack the token), which is exactly what the exact-origin rule of `SECURITY.md` forbids. Serving the build from an HTTP server in main would open a second listening port with a different origin on every run. Having the backend serve the UI would break the API contract and the lane split.

Decision: Electron registers a custom, privileged, standard scheme `app` and serves the bundled build from it with `protocol.handle`. The page origin is `ORIGIN`, stable across runs, with no extra port. The backend allows exactly that string (`SHIPCHECK_ALLOWED_ORIGINS=app://shipcheck`, `DECISIONS.md` #25 point 7).

- Scheme privileges: `standard`, `secure`, `supportFetchAPI`, `corsEnabled`. Not `bypassCSP`, not `allowServiceWorkers`, not `stream` unless D1 proves it is needed.
- The scheme is not registered with the operating system (`setAsDefaultProtocolClient` is never called); there are no deep links.
- `file://` is never loaded by any window and is cancelled by the egress allowlist (5.5).

### 5.2 Protocol handler

- Registered on the session `PARTITION` (5.4), not on the default session. Serves only GET and HEAD (others: 405), only host `shipcheck` (others: 404), only files under the renderer root (`<appPath>/renderer`, or `SHIPCHECK_DESKTOP_RENDERER_DIR` unpackaged). Nothing else: not `<userData>`, not the backend, not the bootstrap catalogue.
- Path handling: decode once; reject NUL, backslash, an encoded separator, a drive letter and any `..` segment; resolve against the root; the resolved path (symlinks resolved when the file is on disk) must stay inside the root, else 404. No directory listing.
- A path with no file extension and no matching file falls back to `index.html` (Angular routes). A path with an extension that does not exist is 404.
- Content types come from a fixed table (html, js, mjs, css, json, svg, png, jpg, ico, woff, woff2, ttf, txt); an unknown extension is `application/octet-stream`. Every response carries `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer` and the CSP of 5.3 (without a nonce when the response is not HTML, 5.3); HTML responses carry `Cache-Control: no-store`.

### 5.3 Content Security Policy

Sent as a response header by the handler (not a `<meta>`), because the backend origin is dynamic:

```text
default-src 'none';
script-src 'self';
style-src 'self' 'nonce-<nonce>';
img-src 'self' data:;
font-src 'self';
connect-src 'self' <backend origin>;
base-uri 'self';
form-action 'none';
frame-ancestors 'none';
object-src 'none'
```

- `<backend origin>` is `http://127.0.0.1:<port>` (or the `external` URL). Without a backend (mode none) the directive is `connect-src 'self'`.
- Nonce mechanism: if `index.html` contains the literal `__CSP_NONCE__`, the handler replaces every occurrence with a fresh random nonce (base64url, `NONCE_BYTES` bytes) per response and adds `'nonce-<nonce>'` to `style-src`; otherwise `style-src` is `'self'` and the build must contain no inline style. Either way there is no `'unsafe-inline'`, no `'unsafe-eval'` and no remote source anywhere. Only an HTML response gets a nonce; a response that is not HTML carries the same policy with `style-src 'self'` alone.
- No `worker-src`, `media-src`, `frame-src` or `manifest-src`: they fall back to `default-src 'none'`. A frontend need (for example a worker for charts) is raised to the desktop lane and added here.
- If `'self'` is not honoured for the custom scheme, D1 replaces it with the explicit origin `app://shipcheck`; the meaning does not change.

### 5.4 Window and session

| Setting | Value |
| --- | --- |
| Windows | One `BrowserWindow`. No tray, no second window; closing it quits the app. Nothing else creates a `BrowserWindow` or `WebContentsView` |
| `webPreferences` | `partition: 'persist:shipcheck'` (`PARTITION`), `contextIsolation: true`, `nodeIntegration: false`, `sandbox: true`, `webSecurity: true`, `allowRunningInsecureContent: false`, `nodeIntegrationInWorker: false`, `nodeIntegrationInSubFrames: false`, `webviewTag: false`, `navigateOnDragDrop: false`, `spellcheck: false`, `devTools: !app.isPackaged`, `preload` the absolute path of the preload file |
| Session | `session.fromPartition(PARTITION)` is the session of the window. `protocol.handle` (5.2) and every hardening handler of 5.5 (navigation, permissions, `webRequest` egress filter) are registered **on that session**; none of them is attached to the default session only. The default session has no window; it also gets the deny-all permission handlers and the egress filter as defense in depth. Browser storage lives in `<userData>`, keyed by the stable origin `app://shipcheck`; the frontend uses it for the language hint `localStorage["shipcheck.language"]` (`docs/i18n.md`), which avoids a flash of English before `GET /settings` answers, and for nothing secret (4.2) |
| HTTP cache | Cleared at every start, before the first load (2.2 step 2). Every API response carries `Cache-Control: no-store` (`docs/api.md` 0.1.1), so the cache holds no API response (`DECISIONS.md` #25 point 6) |
| Window | `show: false` until `ready-to-show`; `backgroundColor: '#24282f'` (`--brand-bg` of `logos/cores.css`); `autoHideMenuBar: false`; size `WINDOW_DEFAULT`, minimum `WINDOW_MIN` |
| Flags | Main never passes `--no-sandbox` or `--disable-web-security`. Test containers may need `--no-sandbox` (section 12); the `webPreferences` values are still asserted |
| Fuses (D3) | `RunAsNode` off, `EnableNodeOptionsEnvironmentVariable` off, `EnableNodeCliInspectArguments` off, `GrantFileProtocolExtraPrivileges` off, `OnlyLoadAppFromAsar` on; `EnableEmbeddedAsarIntegrityValidation` on in the Windows build only (14.7) |

### 5.5 Navigation, windows, permissions and egress

Applied to every `webContents` (`app.on('web-contents-created')`) and to the session of 5.4:

- `will-navigate`, `will-redirect`, `will-frame-navigate`: cancelled unless the target is a URL under `app://shipcheck` (any path: the Angular routes of 5.2, and a change of the hash, are such targets; the protocol handler decides what exists). `will-attach-webview` is cancelled. A cancelled navigation is logged by main; a `file:` or `javascript:` target is refused by Chromium itself before main sees it, with the same result.
- `setWindowOpenHandler` always returns `{ action: 'deny' }`. A request to open an `https:` URL goes through `openExternalSafely(url)`; everything else is dropped and logged (a `file:` or `javascript:` target is refused by Chromium before the handler runs).
- `openExternalSafely`: parse with `new URL`; scheme must be `https:`; no user info; at most `URL_MAX_CHARS` characters; then `shell.openExternal`. Other schemes (`http:`, `file:`, `javascript:`, `data:`, custom) are refused. The same function serves the Help menu.
- Permissions: `setPermissionRequestHandler`, `setPermissionCheckHandler` and `setDevicePermissionHandler` deny everything.
- Egress allowlist (`webRequest.onBeforeRequest`): requests are allowed only to `app://shipcheck/*`, to the current backend origin (`http://127.0.0.1:<port>/api/v1/*`), to `data:` URLs and to `blob:` URLs of the same origin; unpackaged also to `devtools:`. Everything else is cancelled and logged at warning level (URL without query string). This is what makes "no request leaves the app" testable.
- No `http` or `https` URL is ever loaded in a window.

### 5.6 What the production build must satisfy

This is a requirement on the frontend artifact (`frontend/dist/shipcheck/browser/`), not a description of how Angular achieves it.

- `index.html` at the root of the artifact and `<base href="/">`; routes either path-based (served through the `index.html` fallback) or hash-based.
- No inline `<script>`; no inline event handler attribute; no inline style without the nonce; no `eval` or `new Function`; no remote URL of any kind (fonts, icons, scripts, styles all local, `DECISIONS.md` #18).
- Runtime translation files load from the same origin (`connect-src 'self'`).
- How F1 meets this is F1's choice. Candidates that its test must prove, not facts this contract relies on: disabling the critical-CSS inlining of the production optimization, and a CSP nonce on the root element (`ngCspNonce`) with the placeholder of 5.3.
- Proof: F1's acceptance includes a test that loads the production build under exactly the CSP of 5.3 and asserts zero `securitypolicyviolation` events and zero blocked requests (`DECISIONS.md` #25 point 4). D1 asserts that the header is served exactly (CP16); when the artifact is available it may repeat the load in the desktop container as a cross-check.

## 6. Shutdown and process lifecycle

### 6.1 The stop ladder (managed modes)

On every quit path the same ladder runs once (`shutdown(reason)`); a second trigger while it runs is ignored, with one exception the app cannot hold: a second operating-system `SIGTERM` on Linux, which ends Electron at once (6.2). In `external` mode and in mode none the ladder only hides the window and exits.

1. Set the status `stopping`; cancel pending restart timers; stop the health loop.
2. Hide the window at once (the user sees the app close immediately).
3. Close the child's stdin (the lifeline). In the `desktop` profile this makes the backend shut down: stop serving requests, stop PostgreSQL, exit 0.
4. Linux: also send `SIGTERM` to the child process (not the group). Windows: nothing else exists; step 3 is the only soft signal.
5. Wait up to `STOP_GRACE_MS` for the exit.
6. If the child is still alive, kill it and its descendants (assumptions in 6.3): Linux `kill(-pid, 'SIGKILL')` (the child leads its own process group, 2.6); Windows `%SystemRoot%\System32\taskkill.exe /PID <pid> /T /F` through `execFile` (no shell). Both branches take the platform as a parameter.
7. Wait up to `STOP_KILL_WAIT_MS` for the exit; if the child is still not gone, log it and carry on.
8. Flush the logs and `app.exit(code)`: 0, or 1 when the trigger was a fatal error (6.2).

Total worst case: `STOP_GRACE_MS` + `STOP_KILL_WAIT_MS`, with the window already gone. A non-zero exit code during the ladder is logged as a warning, never shown.

### 6.2 Scenarios

| Scenario | What happens |
| --- | --- |
| Menu File > Quit, any other `app.quit()` | `before-quit` cancels the default quit and runs the ladder with the reason `quit`, then `app.exit(0)` |
| Window close, last window closed | `window-all-closed` runs the ladder with the reason `window-all-closed`, then `app.exit(0)`; `app.exit` raises no `before-quit`. The ladder is idempotent: a second trigger while it runs (6.1) does not start it again, so it runs once either way |
| `SIGTERM` or `SIGINT` to Electron (Linux) | The same ladder, then exit code 0. Chromium turns the signal into a graceful quit, so the log names the reason `quit`; a reason `signal:<name>` is logged only if the signal reaches Node's own handler first |
| A second `SIGTERM` from the OS while the ladder runs (Linux) | Chromium restores the default action after turning the first `SIGTERM` into a graceful quit, so the second one ends the Electron process at once: the ladder does not finish, nothing is flushed and no `SIGTERM` or kill reaches the backend. The backend then stops through the stdin lifeline only (6.1 step 3, `STOP_GRACE_MS`). Any other second trigger, a second `SIGINT`, `app.quit()` or a closing window, is held by `before-quit` and the ladder completes (6.1) |
| Windows logoff or shutdown (`session-end`) | The same ladder; the OS may end the app sooner, and then the lifeline stops the backend |
| Quit while `starting` or `restarting` | The ladder; there may be no child yet; the pending spawn or backoff timer is cancelled |
| Uncaught exception in main | Log (redacted message and stack), show the fatal dialog (`unexpected`) best-effort, run the ladder, exit code 1. An unhandled promise rejection is logged and the app continues |
| Electron killed hard (SIGKILL, crash, power loss) | Nothing in Electron runs. In the `desktop` profile the backend sees stdin EOF and shuts itself down within `STOP_GRACE_MS`, stopping PostgreSQL. Without the lifeline (dev profile) an orphan can remain; the next run uses a new port and token and is not affected |
| Next start after a hard kill | Electron never kills a process it did not spawn in the current run and keeps no PID file. B12 stops a live PostgreSQL still holding the data folder, or exits 69 (`DECISIONS.md` #25 point 7) |
| Backend dies while the app runs | Section 7. Before any restart, Electron makes a best-effort cleanup of the dead child's process group (Linux, `kill(-pid, 'SIGKILL')`) or tree (Windows, `taskkill /T /F`) so that a leftover PostgreSQL does not keep the data folder (assumptions in 6.3; B12's handling of a live PostgreSQL is the backstop) |
| Second launch | The second process fails `requestSingleInstanceLock()` in step 1 and exits with code 0 before touching anything; its command line is ignored. The first instance handles `second-instance`: restores the window if minimized, shows and focuses it |
| Renderer crash (`render-process-gone`) | Log, `webContents.reload()` once per crash. The crash that makes `RENDERER_CRASH_LIMIT` inside `RENDERER_CRASH_WINDOW_MS` (the third, with 3) is fatal: show the fatal dialog (`renderer_crashed`, 8.4) and quit through the ladder. So two crashes reload and the third does not. The backend is not touched |
| `index.html` missing or the window cannot load; `locales/index.json` unreadable or its `version` not 1 (8.1) | Fatal dialog (`renderer_missing`), then exit code 1 |

Electron process exit codes: 0 for a normal quit and for a refused second instance; 1 for a fatal error.

### 6.3 Assumptions D2 and D3 must prove

These are not guarantees of this contract. D2 proves them in the desktop container where the platform allows it, D3 on the packaged app on Windows and Linux; a failed assumption goes back to the coordinator.

- **Linux:** `kill(-pid, 'SIGKILL')` still reaches a leftover PostgreSQL after the group leader (the JVM) has died, because the group lives on while a member is alive, and the pid is not reused for another group in the meantime.
- **Windows:** `taskkill /PID <pid> /T /F` ends the whole tree while the root process is alive. What it finds once the root has already died is not guaranteed, because the tree is rebuilt from recorded parent ids.
- **Both:** closing stdin of the child delivers EOF to the backend promptly, also when the JVM runs hidden (`windowsHide`).

## 7. Backend crash and restart

Applies to managed modes only, once the backend has been `ready`.

- An exit that Electron did not ask for (any code, any signal, including 0) is a crash. Exit 78 or 69 after ready is not retried: `failed` with `backend.config_invalid` or `backend.database_failed`.
- Otherwise: do the cleanup of 6.2, count the restarts in the last `RESTART_WINDOW_MS`. If that count is below `MAX_RESTARTS`: status `restarting` with `attempt` (count + 1); wait `RESTART_BACKOFF_MS[count]`; start again. A restart is a start cycle with one spawn: same port if it can still be bound, else a new one (then the window reloads, 2.2 step 8); same token; the readiness wait of section 3 with `START_TIMEOUT_MS`.
- Any failure of a restart (exit before ready, timeout, spawn error) is another crash and uses up one restart. When the budget is spent: `failed` / `backend.crashed` with `exitCode` and `restarts`. `backend.contract_mismatch` still fails at once.
- Successful restart: status `ready`. The frontend reads `getBackendConnection()` again and retries what failed; requests in flight during the crash fail with network errors, which the frontend reports as a transient state, not as a data error.
- `failed` is final until the user triggers `restartBackend()` (the retry button), which resets the counters, emits `starting` and begins a new start cycle. That cycle follows the rule of a restart above: the same port if it can still be bound, else a new one and a window reload. After `backend.contract_mismatch` it takes a new port at once: something that is not the backend answered on the old one, and going back to it would hand the token to that process again.
- Not in 0.1: a watchdog for a hung backend (a live process that stops answering). The REST errors and the 503 health state are shown by the frontend; no automatic kill.

## 8. Menus, dialogs and language

### 8.1 Where the text comes from

Two catalogues, because the renderer files can be the very thing that is broken (`DECISIONS.md` #25 point 1):

- **Frontend locale files** (`locales/index.json` and `locales/<tag>.json` in the build root that main already serves, 5.2): every menu label and the About dialog. `docs/i18n.md` ("Locale files", "Menus and dialogs") and its list "Keys supplied to the desktop" are normative for them. Main never imports frontend source and never edits a locale file. Their values are simple messages (text with `{name}` arguments, no `plural`, no `select`), so main needs no ICU library; in `menu` values `&` before a letter or digit is the mnemonic (Windows and Linux) and `&&` a literal ampersand.
- **Bootstrap catalogue** (desktop-owned): `desktop/locales/<tag>.json`, packaged as `<appPath>/locales/<tag>.json`, holds only the `dialog.fatal.*` strings, one file per shipped language and nothing else (Appendix A.3). A fatal dialog must be showable from text that main owns even when the renderer or the locale folder is missing, which is why these strings do not come from the frontend files. Be plain about the language: at start-up no `setLanguage` has happened yet, so `renderer_missing` (and any other fatal dialog shown before the first `setLanguage`) is always in `en`. The other files serve the fatal dialogs shown after the first `setLanguage` (`renderer_crashed`, `unexpected`). A desktop test checks parity between the files: the same keys, the same arguments, no other key.

Rules:

- Lookup in the frontend files: the active catalog, then `en`. A key that main references and the `en` file lacks cannot be shown. To make that impossible at run time, main validates at start (2.2 step 2) that `locales/index.json` is readable and has `version` 1, and that `en.json` is readable and contains every key main references (a fixed list in code). If any check fails, the build is damaged: the fatal dialog `renderer_missing` is shown from the bootstrap catalogue and the app exits with code 1. A non-`en` file that cannot be read is logged and the menu stays on `en`.
- There is no "show the key path" fallback: the start-up validation above makes the last step of the lookup in `docs/i18n.md` ("then the key path") unreachable in a working build, and tests throw on any referenced key a locale lacks.
- Every menu item takes its label from a key, built-in roles included (Electron's role labels follow the OS language, not the app's). The development-only items (Reload, Toggle developer tools) are the exception: they use the role defaults, are not translated and never exist in a packaged build (`DECISIONS.md` #25 point 8).
- The desktop lane does not edit locale files. The keys main uses are the `menu.*` and `dialog.about.*` keys of the list in `docs/i18n.md` and, from 0.2.0, the five `dialog.pick_*` keys of the pickers (Appendix A.1 names them; in the list since `docs/i18n.md` 0.3.0). A key an item of 8.3 or 8.4 needs that the list lacks goes to the coordinator, who opens a frontend task. The desktop tests fail on a key that main references and a locale lacks, and on a `menu.*` or `dialog.*` key that no code references.
- **Damaged package (last resort):** if neither the bootstrap file of the tag nor `en` can be read and hold the keys of the dialog (a damaged package), the fatal box is the plain error box with the product name `ShipCheck` as title and the raw message key (`dialog.fatal.<reason>`) as text, and the app still exits with code 1. This is not a frontend-lookup fallback: the frontend locale files and the key-path step of `docs/i18n.md` play no part in it, and no other dialog uses it.
- **Language of the fatal dialogs:** the tag last passed to `setLanguage` and resolved against the manifest (8.2); before any call, `en`. This is the normal case for `renderer_missing`, which is raised at start-up (2.2 step 2) or when the first load fails, both before the renderer could call `setLanguage`: that dialog is always shown in `en`. The dialog reads the bootstrap file of exactly that tag, else `en` (the lookup of `docs/i18n.md`, "Desktop bootstrap catalogue"). There is no nearest-language search here. A language added to the frontend later needs a desktop task that adds its `desktop/locales/<tag>.json`; until then its fatal dialogs are shown in `en`.

### 8.2 Choosing and switching the language

- **Single source of truth:** the backend `settings.language`, handled by the frontend (`docs/i18n.md`, "Where the choice lives"). Main stores nothing and follows.
- **`setLanguage` on every change of the active language** (`DECISIONS.md` #25 point 3): the first render, a pick, the revert after a failed `PATCH /settings`, a value applied from `GET /settings`. The call is independent of `PATCH /settings`; one validation rule (4.1); main resolves the tag with the i18n rule and uses the result.
- **Initial language** (before the frontend reports one): `en`. The operating system language is not read in 0.1 (`docs/i18n.md`). The menu therefore shows English until the first `setLanguage`; the frontend's localStorage hint makes that moment short.
- **Language submenu** (View > Language): one radio item per manifest entry, in manifest order, labelled with its autonym (`name`, not a key), checked on the language last resolved from `setLanguage`. Clicking an item calls `onLanguageRequested(tag)` in the renderer, which runs the normal pick flow; the check follows `setLanguage` only, so a failed pick leaves the check where it was. No restart is needed.
- On `setLanguage`, main rebuilds the whole menu; dialogs read the current language each time they open.

### 8.3 Menu items in 0.1

Linux and Windows only, one window menu bar, always visible. The keys are the 18 `menu.*` keys of "Keys supplied to the desktop" in `docs/i18n.md` (Appendix A.1).

| Menu | Item | Behavior | Packaged |
| --- | --- | --- | --- |
| File | Quit | `role: quit`, runs the ladder of 6.1 | yes |
| Edit | Undo, Redo, Cut, Copy, Paste, Select all | Built-in roles | yes |
| View | Reload | `role: reload`, not translated | no |
| View | Toggle developer tools | `role: toggleDevTools`, not translated | no |
| View | Zoom in, Zoom out, Actual size | Built-in roles | yes |
| View | Toggle full screen | `role: togglefullscreen` | yes |
| View | Language | Submenu of 8.2 | yes |
| Help | About ShipCheck | Opens the About dialog | yes |
| Help | Open logs folder | `shell.openPath(<userData>/logs)` | yes |

New menu items need new keys in every locale (a frontend task) and a minor version of this document.

### 8.4 Dialogs

Native, modal to the window when it exists.

| Dialog | When | Text from | Content |
| --- | --- | --- | --- |
| About | Help > About | Frontend locale files | `dialog.about.title`, `dialog.about.message` with the argument `version`, `dialog.about.detail`, button `dialog.about.close`. `version` is the full four-part `VERSION`, read from the build metadata that `desktop/Makefile version` writes (D1 decides the file). `app.getVersion()` is only three parts and is not used |
| Fatal | The window cannot load the build or the locale manifest is unusable (`renderer_missing`), the renderer keeps crashing (`renderer_crashed`), an uncaught exception in main (`unexpected`) | Bootstrap catalogue | `dialog.fatal.title`, the message `dialog.fatal.<reason>`, button `dialog.fatal.close`; then the app quits through the ladder with exit code 1 (6.2) |

Backend status and failures are not native dialogs: they are shown by the renderer (section 3), so the user keeps the window. The folder and file choosers are system dialogs too, but they are opened on request of the renderer: 8.5.

### 8.5 Folder and file pickers (D4)

`pickFolder()` and `pickFile()` (4.1) open the system chooser so the new-run form can fill `input.path` without the user typing a path. Two methods, because a folder chooser and a file chooser cannot be one dialog on Windows. Main owns every option; the renderer sends none (4.3).

**Dialog options** (`dialog.showOpenDialog(window, options)`, modal to the app window; text from the frontend locale files by the lookup of 8.1, in the language of the moment, read every time a dialog opens, 8.2):

| Option | `pickFolder` | `pickFile` |
| --- | --- | --- |
| `properties` | `openDirectory`, `dontAddToRecent` | `openFile`, `dontAddToRecent` |
| `title` | `dialog.pick_folder.title` | `dialog.pick_file.title` |
| `buttonLabel` | `dialog.pick_folder.select` | `dialog.pick_file.select` |
| `filters` | none | exactly one: `{ name: <dialog.pick_file.filter_zip>, extensions: ['zip'] }` |
| `defaultPath` | `app.getPath('home')` for the first dialog of the run, afterwards the folder that holds the last returned path (for a folder, its parent) | the same |

Never set: `multiSelections` (so at most one path comes back), `showHiddenFiles`, `createDirectory`, `promptToCreate`, `treatPackageAsDirectory`, `message` (macOS only). The text of `buttonLabel` must not contain `_` or `&` (a GTK button label reads `_` as a mnemonic); the keys of A.1 say so. The remembered folder lives in memory for the run only: it is never written to disk, never logged and never sent to the renderer. No filter for "all files": the `.zip` filter only narrows the list, a user can still type any name, and the backend is the one that decides what it accepts.

**What comes back.** A cancelled dialog, or one that returns no path, resolves `null`. Otherwise main checks the single path and resolves it as a string exactly as the system gave it (no `realpath`, no normalization, no `stat`, no read of the file or folder, no check of the extension): not an array, not an object, no file content, no size, no existence information. The check is: exactly one entry, a string of 1 to `PICK_PATH_MAX_CHARS` Unicode code points (an emoji counts once, as in the backend's limit; not UTF-16 units) without a NUL character, and absolute for the platform (the platform is an injected parameter, 'Testable platform branches'). Anything else rejects with `desktop.dialog_failed` and logs a warning with the reason (`invalid_path`, `too_many`, `dialog_error`) and no path. When the dialog call itself throws, the log gets only the class name of the error (`error=<name>`): never its message or stack, which could quote the path. What the backend then refuses stays the backend's answer: a relative path, a `..` segment or a control character is an `input.*` error, and so is a UNC path (`\\server\share\...`, a user can choose a network share on Windows), which `docs/api.md` refuses today; the frontend shows that translated error like any other, and main does not duplicate the backend's rules.

**One at a time.** While a picker is open, another call (of either method) rejects at once with `desktop.busy` and opens nothing. A call while the app is quitting (the ladder has started, 6.1) or without a window rejects with `desktop.not_applicable`. The same holds once a fatal dialog has been shown (6.2). Shutdown never waits for a picker: the ladder runs as in 6.1 whether or not a dialog is open, and a result that arrives after it started is dropped.

**No user gesture is required.** Main opens the dialog on any trusted call from the app window; it does not check that a click caused it. The frontend must call `pickFolder()` and `pickFile()` only from a user action (a button); a call at load time would put a dialog in front of the user unasked.

**Nothing about the path is kept.** `desktop.log` gets one `info` line per use, `pick kind=folder|file result=selected|cancelled`, and nothing else about it (no path, no name, no length); the path is in no file under `<userData>` (CP26). The operating system may keep its own recent-files list: `dontAddToRecent` is documented for Windows only, and on Linux the system dialog (GTK or the desktop portal) may remember the folder or file on its own; that is outside the app.

**It is a convenience, not an access control.** The backend accepts any path its user can read, from anyone holding the token, whether it came from a picker or from the text field (`SECURITY.md`, "Local backend"); a script that ran in the renderer could call `pickFolder()` (the user would see a dialog and would have to choose) but could just as well send any path itself. Narrowing that would need the backend to accept only paths that main issued (a handle instead of a string), which is a change of `docs/api.md` and is not part of D4 (13, row 18).

**Not proved in Docker:** the look and behavior of the real GTK or Windows dialog (section 12). The tests stub `dialog` at the seam, as for the About dialog.

## 9. Logging

- Folder `<userData>/logs` (`app.getPath('logs')`). Files: `desktop.log` (main process) and `backend.log` (the child's stdout and stderr, interleaved by arrival, each line prefixed with the arrival timestamp and its stream).
- Rotation by size: at `LOG_MAX_BYTES` rename to `.1`, `.2`, keep `LOG_FILES` files; also rotate at application start if the file is already over the limit. No logging dependency is mandated (no GPL).
- A `desktop.log` line: `<ISO-8601 UTC> <LEVEL> <component> <message> key=value ...`. Components: `main`, `supervisor`, `protocol`, `menu`. Levels `error`, `warn`, `info`, `debug`; default `info`, `debug` through `SHIPCHECK_DESKTOP_LOG_LEVEL`. Unpackaged runs also mirror to the console; the packaged app writes files only.
- Each application run starts with one `info` line: app version, mode, platform. State transitions, port, pid, exit code or signal, durations and the executable path are logged. The child's environment, request or response bodies and the AI key are never logged.
- **Redaction** runs on every line before it is written, for both files: the exact session token becomes `[redacted]`; `Bearer <anything>` becomes `Bearer [redacted]`; `SHIPCHECK_SESSION_TOKEN=<anything>` becomes `SHIPCHECK_SESSION_TOKEN=[redacted]`. Backend lines are redacted too, as a second line of defense: the backend itself must not log the token or the header (`SECURITY.md`).
- **Redact first, then truncate:** a backend line is redacted in full and only then cut at `LOG_LINE_MAX` (with a marker), so a cut can never leave a fragment of the token. The renderer never receives log content.
- Uninstalling leaves the logs and the data folder (D3 documents it).

## 10. What B2, B12 and X2 can assume

### 10.1 Observable contract points

Three kinds of check, kept apart (`DECISIONS.md` #25 point 5):

- **Backend** tests belong to B2 or B12, against the real backend.
- **Desktop** tests run in the desktop container against a fake backend process (a Node script that honors this table; the container has no JRE, so the real backend never runs there). Each check has one owning task: D1 owns CP16 and the page-fetch half of CP7; D2 owns every other desktop cell, and in particular the lifecycle checks CP4, CP10, CP17 to CP21, the same list as the staging table; D4 owns CP22 to CP26 (the pickers) and the eight-member part of CP16; D3 re-verifies CP4, CP10, CP15 and CP18 to CP21 on the packaged app. D1 still unit-tests its own modules for the coverage gate.
- **X2** `external` runs cover only the API contract points (health, token, CORS, Host, output hygiene: CP1, CP5 to CP8, CP13). The entry X2 calls is `make -C desktop external` (`desktop/README.md`): the real Electron under Xvfb, in the stack's network, in `external` mode; it exits 0 only when the shell reached `ready` and the real page's own `GET /api/v1/health` from `app://shipcheck` got 200 (CP5 and CP7 with the real UI), and otherwise with a code that names the reason (a wrong token, a refused Host, a refused origin, an unreachable backend). X2 does not check process listings, single instance, orphans after quit or crash, logs on disk or the data folder.

| # | Point | Backend (B2, B12) | Desktop (D1, D2; D3 on the packaged app) | X2 (`external` runs) |
| --- | --- | --- | --- | --- |
| CP1 | The environment of 2.5: exact names and formats; in `packaged` mode no `SHIPCHECK_ALLOWED_HOSTS` | Reads only these for the four settings | Environment builder asserted key by key for both platforms (injected), forbidden variables absent | Compose uses the same names; `SHIPCHECK_ALLOWED_ORIGINS` adds `app://shipcheck` |
| CP2 | Missing or empty token: exit 78 within `CONFIG_EXIT_MS`; the backend serves no request before the validation | Starts the process without a token, polls its port during the run (every attempt is refused or reset, none gets an HTTP response), asserts exit 78 | A fake exiting 78 gives `backend.config_invalid`, no retry | |
| CP3 | `desktop` profile: `SHIPCHECK_PORT` missing or invalid, or `SHIPCHECK_ALLOWED_ORIGINS` empty or with `*`: exit 78 | yes | Same handling | |
| CP4 | The `desktop` profile binds `127.0.0.1:<SHIPCHECK_PORT>` only | A connect through a non-loopback local address is refused | D2, fake: Electron probes and addresses only `127.0.0.1` and passes the port (the fake sees `Host: 127.0.0.1:<port>`). D3, packaged: a socket listing shows the backend and PostgreSQL listening on loopback only | |
| CP5 | `GET /api/v1/health`: unauthenticated 401 `auth.token_missing`; with the token 200 `{"status":"UP",...}`; before that a refused connection or, with the token, 503; the first 200 within `START_TIMEOUT_MS` of the spawn | yes | Two-phase client against the fake: the token is never sent before the 401, never when the fake has exited; 200 without credentials or 401 in phase 2 is `backend.contract_mismatch` | The readiness signal of `external` runs; X2 never parses logs |
| CP6 | Wrong token: 401 `auth.token_invalid`; the token is never in a response body | yes | | The same against the real backend |
| CP7 | CORS preflight `OPTIONS /api/v1/settings` with `Origin: app://shipcheck`, `Access-Control-Request-Method: PATCH`, `Access-Control-Request-Headers: authorization,content-type`: 204 and `Access-Control-Allow-Origin: app://shipcheck`, exactly; with `Origin: null` or an origin that is not configured: no CORS headers | yes (exact match, no `*`, no `null`) | A page served as `app://shipcheck` fetches the fake backend end to end | Real UI against the real backend |
| CP8 | `Host: 127.0.0.1:<port>` is accepted (it is what Electron sends); another host: 403 `request.host_not_allowed`; extra hosts match the host part only (`docs/api.md` 0.1.1) | yes | | `Host: backend:<port>` accepted through `SHIPCHECK_ALLOWED_HOSTS=backend` |
| CP9 | Linux: `SIGTERM` makes the backend exit within `STOP_GRACE_MS`, with any exit code | yes | Ladder against the fake | |
| CP10 | `desktop` profile: stdin EOF makes the backend exit within `STOP_GRACE_MS` with PostgreSQL stopped (no leftover process, no `postmaster.pid`) | yes (B12) | D2: ladder with the fake, including a fake that ignores stdin and `SIGTERM` and is force-killed. D3, packaged: no backend and no PostgreSQL process remain after quit | |
| CP11 | After the backend was killed with SIGKILL while PostgreSQL may still run, the next start succeeds (B12 stops the live PostgreSQL or recovers) or exits 69; it never hangs | yes (B12) | | |
| CP12 | Exit codes 78 and 69 as in 2.8; 0 only for a requested shutdown | yes | Policy table of sections 2.8 and 7 | |
| CP13 | The backend logs only to stdout and stderr, UTF-8, one event per line, no ANSI color codes in the `desktop` profile; it never prints the token, the `Authorization` header or its environment | A scan of the captured output | Redaction test: a fake prints the token, `backend.log` does not contain it | The real backend's output contains no token |
| CP14 | The backend needs no TTY and uses stdin only to detect EOF | yes | | |
| CP15 | Package layout of 2.6 (`jre/`, `quarkus-app/quarkus-run.jar`, `postgres/` under `<resources>/backend`, working directory `<resources>/backend`) | B12 resolves the PostgreSQL binaries from it | Existence check before spawn; D3 on the package | |
| CP16 | The packaged page's origin is `app://shipcheck`; its CSP, window flags and session are those of section 5 | | `webPreferences` read back (partition included); the handlers are on that session; renderer has no `require`, `process`, `Buffer`; the exact preload key list (eight members from 0.2.0); CSP header exact; navigation, `window.open` and a request to a remote URL are blocked | UI layer, not X2: `make test-ui` (no request leaves the app) |
| CP17 | Electron opens no listening socket besides the probe, and makes no request except health | | Static check and a runtime check against stubs | |
| CP18 | A second launch exits 0 at once and never starts a second backend | | D2: two real Electron launches on the same `<userData>` against a fake backend: the second exits 0, exactly one fake-backend process. D3 repeats on the packaged app | |
| CP19 | After quit (menu, window close, `SIGTERM`) and after a crash of the Electron process, no backend and no PostgreSQL process remains | | D2: process listing in the desktop container against the fake (ladder, and lifeline after a hard kill of Electron). D3 repeats on the packaged app | |
| CP20 | Logs: `<userData>/logs/desktop.log` and `backend.log`, rotated, no token | | D2: both files in the desktop container against the fake backend: location, rotation, redaction (a fake prints the token). D3 repeats on the packaged app | |
| CP21 | The token is never on disk: no file under `<userData>` (logs, browser storage, the partition's HTTP cache) contains it, and the cache holds no `GET /settings` response | | D2: after a run against a fake that sends `Cache-Control: no-store` (as `docs/api.md` 0.1.1 requires), a recursive scan of `<userData>` including the cache finds neither the token nor a settings body; after a run against a fake that omits `no-store`, the next start has cleared the cache and the scan is clean again. D3 repeats on the packaged app | |
| CP22 | `pickFolder` and `pickFile` (and every other handler) answer only the main frame of the app window at `app://shipcheck`; they take no payload | | D4: raw IPC from a probe preload and from a sender that is not the main frame or has another origin rejects with `desktop.forbidden_sender` and a warning, opens no dialog; arguments passed by the page reach neither the handler nor the dialog; the registered channels are exactly those of 4.3, also in the production entry | |
| CP23 | The dialog options of 8.5: properties, no multi-selection, the single zip filter, title and button label from the locale files in the current language (`en`, `pt-BR`, and `en` for a language whose file lacks the key), modal to the window, `defaultPath` rule | | D4: a recording `dialog` seam asserts every option for both methods and both languages, the home folder first and the parent of the last result afterwards, and that no option is ever taken from the renderer | |
| CP24 | The result is a string or `null`, nothing else: cancelled and empty answers are `null`; a path that is not absolute, is longer than `PICK_PATH_MAX_CHARS` code points, holds NUL, or is more than one entry rejects with `desktop.dialog_failed`; the path is returned exactly as given and never read, stat'ed or resolved | | D4: unit with the platform injected for both path flavors, a limit test at 4096 and 4097 code points, also with astral characters (8192 UTF-16 units still accepted), a dialog that returns a path that does not exist (still returned), a static check that the picker module imports no file-system module; functional: the real preload and window round trip | |
| CP25 | One dialog at a time; shutdown does not wait for a dialog | | D4: a second call while a stubbed dialog is pending rejects `desktop.busy` and the dialog was opened once; after the first resolves a new call opens; while a stubbed dialog never resolves, a quit runs the ladder to the end within its budget and the app exits 0; a call during the ladder rejects `desktop.not_applicable` | |
| CP26 | Nothing about a picked path is in a log or on disk: the log line carries the kind and the result only | | D4: after a pick of a path with a unique segment, `desktop.log` and a recursive scan of every file under `<userData>` (the cache and `backend.log`, when a backend ran, included) do not contain it, nor the folder it was remembered from; the tests run against the fake supervisor, so no `backend.log` is written there and the backend's own logging of a path is B2's, not proved here | |

### 10.2 What each side must not do

**Electron must not:** put the token on a command line, in a URL, in a file or in a log; send it to any host except the backend it spawned (or the configured `external` URL); send it before phase 1 of section 3 has ended with a 401 `auth.token_missing`, or when the spawned child is not alive; bind or probe anything but `127.0.0.1`; set `SHIPCHECK_ALLOWED_HOSTS` in the packaged app; use `file://`, `webSecurity: false` or any CORS workaround; kill a process it did not spawn in this run; open a server socket; import frontend source or edit a locale file; write to the backend's data folder or read the database; read or hold the AI key; take a dialog option from the renderer; read, stat, resolve or log the path of a picker, or return more than that path.

**The backend must not:** require anything other than the variables of 2.5 and the stdin pipe; serve any request before its configuration is validated; bind to a non-loopback interface in the `desktop` profile; use 8080 when `SHIPCHECK_PORT` is missing in the `desktop` profile; accept `*` or `null` as an origin; print the token, the `Authorization` header or the environment; require an `Origin` header (Electron's health polling has none); exit on stdin EOF in the dev profile; open a window or a browser; exit with other codes for the conditions of 2.8; send a response without `Cache-Control: no-store` (`docs/api.md` 0.1.1).

**X2 and infra must not:** assume a fixed port, a token file or a log line as a readiness signal; run Electron on the host; publish the backend beyond `127.0.0.1`; check process listings, single instance or orphans in `external` runs (those are D2 and D3). For `external` runs, Compose gives the backend `SHIPCHECK_ALLOWED_ORIGINS` containing `app://shipcheck` (plus `http://localhost:4200` for the dev server), `SHIPCHECK_ALLOWED_HOSTS` containing the Compose service name the Electron container uses (a host name without a port, `docs/api.md` 0.1.1), and the shared token from `.env`; the Electron container gets `SHIPCHECK_DESKTOP_BACKEND_URL` and `SHIPCHECK_SESSION_TOKEN`.

**The frontend must not:** store or log the token (4.2); call `ipcRenderer` or anything outside `window.shipcheckDesktop`; use `window.open`, remote URLs, inline scripts, `eval`; put the token or any secret in browser storage (only the language hint of `docs/i18n.md` belongs there); treat a picked path as validated (the backend validates `input.path`) or call a picker without a user action.

## 11. What other lanes must provide

| From | What | Why |
| --- | --- | --- |
| Frontend (F1, `docs/i18n.md`) | The keys of "Keys supplied to the desktop" in `en` and `pt-BR` (the one normative list; Appendix A.1 and A.2 only point at them); the desktop lane never edits frontend files. The build root `frontend/dist/shipcheck/browser/` and `locales/` served from the renderer origin | Menus, About dialog, status and error text |
| Frontend (F1) | An optional `build` target in `frontend/Makefile` that produces `frontend/dist/shipcheck/browser/` in Docker (`make -C frontend build`); a production build that satisfies 5.6 and a test that proves zero CSP violations; a dev-server proxy that adds the bearer token from the environment, never in the bundle | The artifact D1 and D3 copy into `desktop/renderer`; the CSP; `ng serve` against a real backend (`DECISIONS.md` #25 point 4) |
| Frontend (F1, F2) | A start and failure screen driven by `onBackendStatus`; `setLanguage` on every change of the active language; handling of `restarting` (stop using the connection, retry after `ready`) | Status, language |
| Frontend (F3a, done: `docs/i18n.md` 0.3.0) | The five `dialog.pick_*` keys of A.1 in `en` and `pt-BR` in the list "Keys supplied to the desktop" of `docs/i18n.md` (a contract change of the frontend lane: list entries, the count of the desktop cross-check, I18N rules unchanged) | Without them the build fails main's start-up check (8.1) |
| Frontend (F3) | The new-run form uses `pickFolder` and `pickFile` after detecting them, keeps the text field, shows a rejected call with its own keys for `desktop.busy` and `desktop.dialog_failed`, and keeps the `input.*` errors of the backend for what a path gets wrong | 4.1, 4.2, 8.5 |
| Backend (B2) | CP1 to CP3, CP5 to CP9, CP12 to CP14, and the backend half of CP4; the CORS configuration accepts the exact string `app://shipcheck`; `SHIPCHECK_PORT` mandatory in the `desktop` profile; `Cache-Control: no-store` on every response; `.env.example` lists the four variables | Section 10 |
| Backend (B12) | CP4 (bind), CP10, CP11, CP15; stdin EOF as the stop request in the `desktop` profile; exit 69; stops a live PostgreSQL still holding the data folder or exits 69; reads `SHIPCHECK_DATA_DIR` | Section 6 |
| Infra (X2) | The Compose variables of 10.2 for `external` runs; the API contract points of 10.1 | CP1, CP5 to CP8, CP13 |
| Desktop (D2) | The lifecycle checks CP4, CP10, CP17 to CP21 against a fake backend in the desktop container | Section 10 |
| Desktop (D4) | The preload members, handlers, dialog options and result bounds of 4.1, 4.3 and 8.5; CP22 to CP26 in the desktop container (unit, plus the headless Playwright layer with a recording `dialog`); the updated preload key list | The pickers |
| Desktop (D3) | The package layout of 2.6; the fuses of 5.4; JVM options; the same lifecycle checks on the packaged app; the assumptions of 6.3 | Packaging |

## 12. Residual risks and what only a real desktop proves

- **Docker cannot prove the OS sandbox.** Headless Electron in a container usually needs `--no-sandbox` (no SUID helper, restricted user namespaces); with it the Chromium process sandbox is off even though `webPreferences.sandbox` is `true`. Tests assert the preferences; only a packaged run on a real desktop proves the sandbox. AppImage and recent Linux distributions that restrict unprivileged user namespaces may need an AppArmor profile or the SUID helper; Docker cannot show it, so D3 leaves it to a real desktop (14.9).
- **Windows behavior:** `taskkill /T /F` (assumptions in 6.3), hidden-console spawn of `java.exe`, the stdin lifeline, `session-end`, SmartScreen on the unsigned installer, antivirus slowing the first start (this is why `START_TIMEOUT_MS` is generous).
- **Port race and the token** (section 3): a same-user process that wins the port and imitates the 401 receives the token. Accepted by `DECISIONS.md` #25 point 2.
- **Things to verify in D1 on the pinned Electron, and to report if false:** `'self'` honored for the custom scheme in CSP; a fetch from `app://shipcheck` to `http://127.0.0.1:<port>` is not blocked as mixed content or by Chromium's private-network checks (if a preflight carrying `Access-Control-Request-Private-Network` appears, the backend lane must be told); a sandboxed single-file preload; that `Cache-Control: no-store` really keeps API responses out of the partition cache (CP21). Result of D1 on Electron 45.7.0 under Linux (Xvfb): the first three held (`'self'` is honoured for the custom scheme, with zero violations also for the frontend's production build; the page's origin is `app://shipcheck` on every request including the preflight, no `Access-Control-Request-Private-Network` header is sent and the fetch is not blocked with every permission handler denying; the sandboxed single-file preload runs with `contextIsolation` on and no `require` of `fs`, `child_process` or `os`); the cache check is left to D2, which owns the backend traffic.
- **Timing:** measured by D3 on the three Linux products in the desktop container (14.9): the first start, which builds the cluster, reached `ready` in 3 to 14 s, and the stop took 0.2 to 0.4 s, far from the watchdog's 9 s and a `STOP_GRACE_MS` of 10 s (2.9). The constants stand. A slow disk, an antivirus or a Windows host can change the start time: that is the one thing a real run adds.
- **The embedded database on Windows** (the owner-only access list is a best effort that has never run there, process identity from the system where Windows says less, `taskkill` and truncating an open log): proved on Linux only (`backend/README.md`, B12). D3 tested it with the by-hand Windows run of 14.9 (the backend and the app started, ran, stopped and left no process); the access list and the log truncation are not checked by that run.
- **The real system dialogs** of the pickers (GTK or the desktop portal on Linux, the common item dialog on Windows): the filter, the labels, the starting folder, `dontAddToRecent` and the paths a dialog returns (a network share, a very long path) are proved by a person on a real desktop, not in Docker, where `dialog` is stubbed. An AppImage under a portal or an AppArmor profile may change what the dialog shows (a real desktop, 14.9).
- **Same-user processes** can read the child's environment (2.5) and can attach a debugger; ShipCheck does not defend against malware running as the user.
- The token travels to the renderer, so a script injection in the renderer could use it; the strict CSP and the absence of remote content are the controls, and `SECURITY.md` is updated only with what the tests prove.

## 13. Decisions for the owner

Rows 1 to 15 are decided and applied above; rows 16 to 18 are D4's and were approved on 2026-12-15 (`DECISIONS.md` #31 to #33). Rows 1, 3, 4, 7, 8 and 13 to 15 were settled by `DECISIONS.md` #25, and row 5 in part (`SHIPCHECK_DATA_DIR`). Rows 2, 6 and 9 to 12, and the `QUARKUS_PROFILE` half of row 5, are this contract's own decisions, approved by the coordinator on 2026-12-15 acting on the owner's standing instruction to decide. The owner can overturn any row before wave 2 code depends on it; a change bumps the version of this contract and the coordinator opens follow-up tasks for the consumers.

| # | Choice | Alternatives |
| --- | --- | --- |
| 1 | **Decided (DECISIONS #25 point 7).** Packaged origin `app://shipcheck`, a privileged custom scheme served by main (5.1). | `file://` (origin `null`; the backend would have to allow `null`, which any sandboxed frame can use); a loopback HTTP server in main (extra port, different origin every run); the backend serves the UI (breaks the API contract). |
| 2 | **Decided (coordinator, 2026-12-15).** The renderer gets the token through the preload `getBackendConnection()` (as requested for D1). | Main injects the `Authorization` header with `webRequest.onBeforeSendHeaders` so the renderer never sees the token (needs verification, relies on Chromium behavior); all REST calls proxied through main over IPC (strongest, but the typed client needs an IPC transport). |
| 3 | **Decided (DECISIONS #25 point 7).** Graceful stop and orphan prevention by a stdin lifeline plus `SIGTERM` on Linux, `taskkill` as the last resort on Windows (6.1); B12 treats stdin EOF as the stop request. | A new authenticated shutdown endpoint (API contract change); forced kill only (PostgreSQL crash recovery at every quit, slower next start, orphans possible on Electron crashes). |
| 4 | **Decided (DECISIONS #25 point 7).** Exit codes 78 (configuration) and 69 (database) are part of the contract (2.8); the backend serves no request before validation. | Electron infers the cause from log text (fragile); one generic failure code. |
| 5 | **Decided.** Variables beyond #23: `SHIPCHECK_DATA_DIR`, set by Electron to `<userData>/data` (DECISIONS #25 point 7); and `QUARKUS_PROFILE` (Quarkus-native, not a ShipCheck variable) to select the profile, which is this contract's own decision (coordinator, 2026-12-15). | Command-line arguments (visible in the process list); B12 derives the data folder itself. |
| 6 | **Decided (this contract's own decision, coordinator, 2026-12-15).** The window opens at once and the frontend draws the start and failure screens; `DECISIONS.md` #25 point 3 only fixes that the backend-status texts are frontend keys under `backend.*`. | The window stays hidden until the backend is ready (nothing visible for seconds, no frontend work, simpler CSP). |
| 7 | **Decided (DECISIONS #25 point 6).** Persistent browser session `persist:shipcheck`, because `docs/i18n.md` keeps the language hint in `localStorage`; the HTTP cache is cleared at start and API responses are `no-store`; CP21 proves the token and settings bodies never reach disk. | An in-memory session (nothing survives, nothing can reach disk by mistake, but every start shows English until `GET /settings` answers; the hint would have to move into main). |
| 8 | **Decided (DECISIONS #25 point 4) as a requirement:** a strict CSP without `'unsafe-inline'`, proved by an F1 test with zero violations; how Angular meets it is F1's choice (5.6). | `style-src 'self' 'unsafe-inline'` (simpler for Angular, weaker): only if F1's test cannot pass the strict policy, and then through the owner. |
| 9 | **Decided (coordinator, 2026-12-15).** Start cycle budget `START_TIMEOUT_MS` (60 s); up to `MAX_RESTARTS` (3) automatic restarts per `RESTART_WINDOW_MS` (5 minutes) with the 1, 2, 4 s backoff; `STOP_GRACE_MS` (10 s) stop grace. | No automatic restart (fail and let the user retry); other values. |
| 10 | **Decided (coordinator, 2026-12-15).** Closing the window quits the app and stops the backend; no tray, no background mode. | A tray icon that keeps the backend running (unreliable on Linux desktops). |
| 11 | **Decided (coordinator, 2026-12-15).** DevTools and Reload exist in unpackaged builds only; the packaged app has `devTools: false` (`DECISIONS.md` #25 point 8 settles that Reload and DevTools are untranslated and unpackaged-only). | DevTools in release builds (the token would be inspectable in the console). |
| 12 | **Decided (coordinator, 2026-12-15).** Development modes `spawn-dev` and `external` driven by `SHIPCHECK_DESKTOP_*` variables, unpackaged builds only (2.1). | A single mode (always spawn); a config file. |
| 13 | **Decided (DECISIONS #25 point 1).** Fatal dialogs come from the desktop-owned bootstrap catalogue `desktop/locales/<tag>.json` (one file per shipped language); an unusable locale manifest is `renderer_missing`; a fatal dialog shown before the first `setLanguage`, `renderer_missing` at start-up included, is in `en`. | Fatal dialogs from the frontend files (blank when the renderer is missing); English only. |
| 14 | **Decided (DECISIONS #25 point 2).** Two-phase health polling: no credentials until the child answers 401 `auth.token_missing`, then the bearer token; the residual risk of section 3 is accepted. | Bearer token from the first request (simpler, sends the token to whatever holds the port); an open health endpoint (API contract change). |
| 15 | **Decided (DECISIONS #25 point 5).** Process-listing lifecycle checks belong to D2 (fake backend, desktop container) and D3 (packaged app); X2 `external` runs cover API contract points only. | X2 checks processes in its smoke run (needs the packaged app or a real backend in the same container). |
| 16 | **Approved (D4, #32).** The picker texts (dialog title, button label, the zip filter name) are `dialog.pick_*` keys in the frontend locale files, read like the About dialog (8.1, A.1); the bootstrap catalogue stays `dialog.fatal.*` only. A picker exists only while the renderer works, so the reason for the bootstrap catalogue (a dialog that must show with a broken renderer) does not apply, and the language switch and the translators' single place stay as they are. | Put the five strings in `desktop/locales/` (no frontend task, but it widens the bootstrap contract of `docs/i18n.md` from "`dialog.fatal.*` and nothing else", puts translations in two places and the picker would not follow a language added by a frontend task alone). |
| 17 | **Approved (D4, #31).** Two methods without arguments, `pickFolder()` and `pickFile()`, resolving the absolute path string or `null` on cancel; every dialog option is main's; `apiVersion` stays 1; the contract moves to 0.2.0 because a new preload member is a minor version by this document's own rule (and the first change of the frozen API). | One `pick({ kind })` (a renderer-chosen option is a larger surface and a folder and a file cannot share one dialog on Windows); options from the renderer (title, filters, start folder); an object result with the name and size (main would have to stat the path); patch version 0.1.4 (the rule above says an addition is minor). |
| 18 | **Approved (D4, #33).** The picker is a convenience for the user, not an access control: main returns the path the user chose and the backend still validates every `input.path` and accepts what its user can read, whatever the origin of the string. `SECURITY.md` must not say the picker narrows the exposure of paths. | Main issues a handle (a random id mapped to the chosen path) that `POST /runs` accepts instead of a string: this does narrow the exposure to what the user picked, but changes `docs/api.md`, removes the typed-path fallback and needs the backend lane; a decision for the owner, not for D4. |

## 14. Packaging (D3)

What D3 builds, with what, and what each part proves. The code is `desktop/packaging/`, `desktop/electron-builder.config.cjs`, `desktop/Dockerfile.package` and `desktop/docker-compose.package.yml`; the targets are in `desktop/README.md`. Nothing here changes a name, value or member of sections 2 to 11: it fills in the package layout of 2.6 and the checks of section 10.

### 14.1 Products and names

| Product | File (`<v>` is the four-part `VERSION`) | Built with |
| --- | --- | --- |
| Linux AppImage | `ShipCheck-<v>-linux-x64.AppImage` | electron-builder 26.18.0, the Electron of `node_modules` |
| Linux deb | `ShipCheck-<v>-linux-x64.deb` (package `shipcheck`, `amd64`, installed under `/opt/ShipCheck`) | the same, with fpm |
| Windows installer | `ShipCheck-<v>-win-x64-setup.exe` (NSIS, per user by default, the folder can be chosen, `asInvoker`) | the same, with Wine for rcedit and for the uninstaller |
| Checksums | `SHA256SUMS.txt` (`sha256sum -c` format, sorted by name, only the files above) | `packaging/build.mjs` |

All three are **unsigned** (SmartScreen and the trust prompts of the AppImage and the deb are expected, section 12) and have **no update channel**: no `publish` entry, no `electron-updater`, no `app-update.yml`; a new version is a new download. The npm version (`package.json`, the deb `Version`) is the first three parts of `VERSION`; the Windows file version and every file name carry all four (`build-info.json`, `buildVersion`). The architecture is written out in the names (`x64`), because the macro would give `x86_64` for the AppImage and `amd64` for the deb.

### 14.2 What is inside

```text
<install root>/                 ShipCheck.exe or shipcheck, LICENSES.chromium.html (Electron's own), the Chromium files
  resources/
    app.asar                    dist/main.js, dist/preload.js, locales/, renderer/, build-info.json, package.json
    legal/                      LICENSE.txt, THIRD_PARTY_NOTICES.md, POSTGRESQL-LICENSE.txt, README.txt
    backend/
      quarkus-app/              the backend fast-jar (the `package` stage of backend/Dockerfile: quarkus-run.jar, lib/, app/)
      jre/                      the jlink'd Java runtime, with legal/<module>/ license texts
      postgres/                 bin/{initdb,pg_ctl,postgres}, lib/ (Linux) or the DLLs next to the programs (Windows), share/
```

This is the layout of 2.6 (CP15). `app.asar` holds no dependency: the main and preload bundles are made by esbuild. `resources/backend` is outside the asar, because a JVM and `postgres` start files from disk. Measured: AppImage 213.4 MiB, deb 180.8 MiB, NSIS installer 186.7 MiB. Unpacked, the backend part is 26 MB (fast-jar), 75 MB (Java runtime) and 58 MB (PostgreSQL) on Linux, and 26, 64 and 101 MB on Windows.

### 14.3 The Java runtime

JDK 27.0.1.1 (build 4), linked by jlink with `--strip-debug --no-header-files --no-man-pages --compress zip-6`. The module list is what `jdeps -R --multi-release 27 --ignore-missing-deps --print-module-deps` finds for the application jars over the class path of the fast-jar, plus the modules that are loaded by name or as a service and that no analysis sees (`jdk.charsets`, `jdk.localedata`, `jdk.net`, `jdk.unsupported`, `jdk.crypto.ec`, `jdk.crypto.cryptoki`, `jdk.zipfs`, `jdk.naming.dns`, `jdk.management`, `java.management`, `java.sql`, `java.naming`, `java.net.http`, `java.security.jgss`, `java.security.sasl`, `java.logging`, `java.xml`); the result, 25 modules (it includes `java.desktop`, which libraries reference through `java.beans`), is written to `build/stage/jre-modules.txt`.

Temurin 27 ships no jmods, a JDK cannot link a runtime for another operating system from its own run-time image, and jlink refuses jmods built by another vendor than the jlink that runs. Both runtimes are therefore linked with the Azul Zulu Community JDK 27.0.1.1 (the same OpenJDK update and build number as Temurin 27.0.1.1+4): Linux against its own jmods, Windows, from Linux, against the jmods of the Windows build (`DECISIONS.md` #16: "from Linux with the Windows JDK's jmods"). The JDK of the backend's dev and test images stays Temurin; the packaged smoke run (14.9) is what proves the backend runs on the Zulu runtime. Both archives are pinned by SHA-256 in `packaging/versions.json`.

### 14.4 PostgreSQL

`io.zonky.test.postgres:embedded-postgres-binaries-linux-amd64` and `-windows-amd64`, version 19.0.0 (`DECISIONS.md` approval "D3 PostgreSQL bundle"), from Maven Central, pinned by SHA-256 and size in `packaging/versions.json`. Staging unpacks the `.txz` inside the jar to `postgres/`, removes what no run needs (`lib/*.a`, `lib/pkgconfig`, the wxWidgets and test-plugin DLLs of the Windows archive) and checks that `initdb`, `pg_ctl` and `postgres` are there. B12 finds them through its default `shipcheck.pg.bin-dir`, `postgres/bin`, relative to the working directory `<resources>/backend` (2.6): the layout is the only coupling.

The Windows archive has none of the Visual C++ runtime DLLs; staging copies `vcruntime140.dll`, `vcruntime140_1.dll` and `msvcp140.dll` from the Windows runtime (Azul Zulu), then reads the imports of `initdb.exe`, `pg_ctl.exe` and `postgres.exe` (and, recursively, of the DLLs they pull in) with `objdump -p`. A DLL that is neither in the folder, nor Windows' own, nor supplied by the package fails the build.

### 14.5 Hardening that the package adds

Electron fuses are set on the packaged binary: `RunAsNode` off, `EnableNodeOptionsEnvironmentVariable` off, `EnableNodeCliInspectArguments` off, `GrantFileProtocolExtraPrivileges` off, `OnlyLoadAppFromAsar` on (the table of 5.4). `packaging/check.mjs` reads the fuse wire from the binary of each platform and fails when one differs. The window options and the CSP of section 5 are untouched and still proved by the tests of section 5. **Embedded asar integrity (D9), Windows only.** `EnableEmbeddedAsarIntegrityValidation` is on in the Windows build: electron-builder 26 (its `addWinAsarIntegrity`, not hand-written) stores the SHA-256 of the `app.asar` header in `ShipCheck.exe` as the resource `INTEGRITY` / `ELECTRONASAR` (`[{ "file": "resources\\app.asar", "alg": "SHA256", "value": ... }]`), and Electron compares it with the archive at start and refuses to run a changed one. Proved by hand in Windows Sandbox (elevated) on 2026-12-17, with the locally built D9 installer: with one byte of the content of `dist/main.js` changed in the installed `app.asar` (header untouched), `ShipCheck.exe` exited within 1 s, never reached `ready` and printed `ASAR Integrity Violation: got a hash mismatch`; after a reinstall, with one byte of the header JSON changed, it exited within 2 s and printed `FATAL:electron\shell\common\asar\asar_util.cc:357] Integrity check failed for asar archive entry '<header>'`. Nothing was left running in either case. With `OnlyLoadAppFromAsar` this closes the edit of `app.asar` in an installed copy. It is off in the Linux builds (AppImage, deb), because Electron supports the validation on macOS and Windows only: on Linux an edited `app.asar` is not detected. The hash covers the header, which holds the SHA-256 of every file inside the archive, and nothing outside `app.asar` (`resources/backend`, the executable itself): it is tamper evidence for the application code, not protection against someone who can also rewrite the executable, which is unsigned. The `homepage` that the deb control file requires is the repository URL of the project (`extraMetadata.homepage`), the only place the repository address appears in a package. Proved on a running Windows build: the rebuilt installer (SHA-256 `4d2e4ea9278eb70020e7b6c15200ffa44b4efed8a553af366a3f899131661f64`, fuse on, backend 0.3.0.0) passed `desktop/scripts/smoke-windows.ps1` on 2026-12-17, in an elevated, offline Windows Sandbox (health 200 after 5.2 s, shell `ready` after 5.1 s), and the installed app with the default profile reached `ready` in 6 s and closed with exit 0, leaving nothing running.

### 14.6 Build and test, in Docker only

| Target (`make -C desktop ...`) | What it does | Container |
| --- | --- | --- |
| `package-stage` | downloads and verifies the pinned inputs; builds the backend image from the current `backend/` (`docker compose build pkg-backend`, a cached no-op when the context is unchanged, so a stale image is never reused: D10) and copies its fast-jar out; jdeps and jlink for both platforms; unpacks PostgreSQL; copies the frontend build, the legal files and the icon (`logos/logo-principal.svg`, rendered at 512 x 512) into `build/stage` | `pkg-stage`, `pkg-backend`, `pkg-jre` (no network) |
| `package-linux`, `package-windows` | electron-builder in the packaging image, from a private working copy; writes `release/` and `SHA256SUMS.txt` | `pkg-build` |
| `package` | `package-stage`, then both | |
| `package-check` | `packaging/check.mjs`: layout, asar content, fuses, names, checksums, deb metadata, the PE file version | `pkg-test`, no network |
| `package-smoke` | `packaging/smoke.mjs` for the unpacked tree, the AppImage and the deb | `pkg-test`, no network |
| `package-test` | `package-check`, then `package-smoke` | |

X4 calls `package` and uploads `release/`. The Windows installer is built and checked here, and was run once by hand on Windows (14.9); and passed on a GitHub runner in task X7's job (14.9). `make test-desktop` does not build packages.

### 14.7 Licenses

`LICENSES.chromium.html` stays in the install root (Electron's own, with Chromium and its bundled components); `resources/legal/README.txt` says where every notice is; `THIRD_PARTY_NOTICES.md` credits Chromium and the components of `desktop/packaging/components.json` (the Java runtime, PostgreSQL and the libraries of each archive), which `make -C desktop licenses` adds to the dependency inventory of `DECISIONS.md` #24. The Java runtime is GPL-2.0 with the Classpath exception and is shipped unmodified, with the license texts that jlink copies to `jre/legal/` and a pointer to the source in `README.txt`. The LGPL libraries of the Windows PostgreSQL (`libiconv`, `libintl`) are separate DLLs that can be replaced.

### 14.8 What `package-check` proves

The content of the built files, not their behavior: the files are where 2.6 says, `app.asar` holds the bundles and the build and neither a packaging tool nor an updater, no `app-update.yml` exists, the fuses are set, the names and checksums agree, the deb says `shipcheck`, `amd64` and the npm version, the Windows executable carries the four-part file version, and the backend application jar of each tree (and of the deb) is exactly `shipcheck-backend-<VERSION>.jar` (D10: a package built from a stale backend image failed no other check). For the integrity fuse (14.7) it reads fuse 4 of each binary (on for Windows, off and unsupported for Linux), reads the `ELECTRONASAR` resource out of `ShipCheck.exe`, compares it with the SHA-256 of the shipped `app.asar` header, and shows that a copy of the archive with a flipped header byte, and one repacked with a changed `dist/main.js`, no longer match it.

### 14.9 What the packaged smoke run proves, and what it does not

`packaging/smoke.mjs` starts the real packaged application under Xvfb, as a normal user, in a memory-backed `/tmp`, with a fresh `userData` (every run builds the database cluster), for the unpacked tree, the AppImage (`APPIMAGE_EXTRACT_AND_RUN`) and the deb (extracted and made read-only, as `/opt` is). It checks that the shell reaches `ready` (CP5 on the real stack); that exactly one `java` runs from `backend/jre`, that `postgres` runs from `backend/postgres` on `<userData>/data/postgres/data` and that `backend.log` shows the embedded PostgreSQL 19 and the Flyway migrations (CP15); that the real API answers through the token (the smoke reads it from the backend's environment, as any same-user process could): a project, then a run over a folder, over a zip and over a zip whose entry name is not UTF-8, each ending `completed`; that one `SIGTERM` ends the application with exit code 0 and leaves no `java` and no `postgres` (CP10, CP19); and that `desktop.log` shows the graceful stop and the backend's exit 143 (6.2). Measured on the three Linux products, first start of a fresh data folder: `ready` after 3 to 14 s (the spread is the disk cache of the bind-mounted package), `SIGTERM` to exit in 0.2 to 0.4 s. The constants of 2.9 hold with a wide margin and are not changed.

Not proved by Docker, left to a real Linux and Windows desktop (section 12): Chromium's OS sandbox (the run uses `--no-sandbox`, because the container offers neither the SUID helper nor user namespaces); whether the AppImage and the deb start on a distribution that restricts unprivileged user namespaces (AppArmor), and what the GTK or portal dialogs show; the NSIS install, upgrade over a previous version and uninstall (the data folder and the logs stay, section 9), the shortcuts, SmartScreen and antivirus; the start of `java.exe` and of the Windows PostgreSQL, `taskkill /T /F` and the stdin lifeline on Windows (6.3). Windows has by-hand passes on one developer machine and one pass on a GitHub runner. `desktop/scripts/smoke-windows.ps1` (Windows PowerShell 5.1) ran on a Windows 11 developer machine on 2026-12-16 against `ShipCheck-0.2.0.1-win-x64-setup.exe` and printed 47 `ok` and 0 `FAIL`: silent NSIS install into a chosen folder, the layout, the bundled backend started with the environment of 2.5 (profile `desktop`, health 200 after 16.8 s, a folder run, a zip run and a Latin-1 zip run `completed`), stdin EOF ending it with exit 0 after 1.1 s and leaving no `java.exe` or `postgres.exe`, `ShipCheck.exe` itself `ready` after 11.2 s (started without `--no-sandbox`; the script does not check that Chromium's sandbox is active), a window close ending with exit 0 after 0.9 s, and an uninstall that removed the program. The later checks, all exercised by the second run: it refuses to start (exit 2) when a ShipCheck is already installed or running; the install is per user (folder under its own work folder, the uninstall key under HKCU and not HKLM; the elevation of the script is only reported unless `-RequireNonElevated` is given, so a run as an administrator, as on a CI runner, does not prove that no administrator rights are needed); every listening TCP socket of the install's `java.exe` and `postgres.exe` is on `127.0.0.1`, with the backend alone and with the app; and after the uninstall no uninstall key, no new Start Menu or Desktop shortcut and no running process of the install is left. On 2026-12-16 the reviewed script, with all of these checks and `-RequireNonElevated`, passed on that machine against 0.2.0.1: 68 `ok` (the path-length preflight line included), 0 `FAIL`, exit 0 (with `-WorkDir C:\sc-smoke`); a run with a deep work folder was refused by the preflight with `FAIL` and exit 2 before anything was installed. Known limit: the NSIS uninstaller cannot delete a file whose full path is 260 characters or more, and leaves it and the folders above it; a custom install folder deep enough for that (the longest path of the package is 128 characters below the install folder today) leaves files behind, as a by-hand run with a deep work folder did (69 `quarkus-app` files). The default per-user folder (`%LOCALAPPDATA%\Programs\ShipCheck`) is far below it, and the script computes the path length before installing and exits 2 when it would pass 259. On a GitHub runner (task X7, workflow run 49824510516, `windows-2025`, elevated as `runneradmin`, commit 8c5df87) the script then passed against the installer built in that same run: 71 `ok`, 0 `FAIL`, after B12e (the data-folder ACLs name the process account) and D3d (download retries); the first runner run had failed in initdb with "Permission denied" on the admin password file while elevated. So the elevated case is covered by the runner and the non-elevated case by the by-hand run; "no administrator rights are needed" is proved only by the by-hand run (the runner is elevated). Two machines, and these remain unproved: the run on a GitHub `windows-latest` runner belongs to task X7, and these remain unproved: SmartScreen, antivirus, an upgrade over an older version, a per-machine install, that the shortcuts work, Chromium's OS sandbox, and a machine without the Visual C++ runtime (a runner has it installed system-wide).

## Appendix A. Requests to other contracts

### A.1 Keys main uses from `docs/i18n.md`

The one normative list, with texts, is "Keys supplied to the desktop" in `docs/i18n.md`; texts are not repeated here. Main uses exactly these keys of it. The first two rows are the 22 keys of the list up to 0.1.3; the last row is the five picker keys of `docs/i18n.md` 0.3.0 (27 in all):

| Where | Keys | Arguments |
| --- | --- | --- |
| Menu bar and menus (8.3) | The 18 `menu.*` keys: `menu.file.title`, `menu.file.quit`, `menu.edit.title`, `menu.edit.undo`, `menu.edit.redo`, `menu.edit.cut`, `menu.edit.copy`, `menu.edit.paste`, `menu.edit.select_all`, `menu.view.title`, `menu.view.zoom_in`, `menu.view.zoom_out`, `menu.view.zoom_reset`, `menu.view.fullscreen`, `menu.view.language`, `menu.help.title`, `menu.help.about`, `menu.help.open_logs` | none |
| About dialog (8.4) | `dialog.about.title`, `dialog.about.message`, `dialog.about.detail`, `dialog.about.close` | `dialog.about.message`: `version` (the full four-part version, string) |
| Pickers (8.5), in the list since `docs/i18n.md` 0.3.0 | `dialog.pick_folder.title`, `dialog.pick_folder.select`, `dialog.pick_file.title`, `dialog.pick_file.select`, `dialog.pick_file.filter_zip` | none |

Language items are labelled with the manifest autonym and need no key; Reload and Toggle developer tools are not translated. The five `dialog.fatal.*` keys are not in that list: they are the bootstrap catalogue of A.3. If a later change of 8.3 or 8.4 needs a key the list lacks, the desktop lane asks for it through the coordinator (key, `en` text, arguments, where used), who opens a frontend task.

**The five picker keys** (added by the frontend lane to "Keys supplied to the desktop" of `docs/i18n.md` 0.3.0, which brought the desktop's referenced keys from 22 to 27; the shape rule `dialog.<group>.<name>` holds, `pick_folder` and `pick_file` being two dialogs; the texts below are those of that list):

| Key | `en` | `pt-BR` |
| --- | --- | --- |
| `dialog.pick_folder.title` | `Choose the build folder` | `Escolher a pasta do build` |
| `dialog.pick_folder.select` | `Select folder` | `Selecionar pasta` |
| `dialog.pick_file.title` | `Choose the build zip file` | `Escolher o arquivo zip do build` |
| `dialog.pick_file.select` | `Select file` | `Selecionar arquivo` |
| `dialog.pick_file.filter_zip` | `Zip archives` | `Arquivos zip` |

The two `select` values are native button labels: they must not contain `_` or `&` (a GTK label reads `_` as a mnemonic), in any language. The texts may be reworded by the frontend lane as the other keys can; keys and the absence of arguments are what main relies on.

### A.2 Where the renderer shows backend status

The renderer, not main, shows these; the keys are those of `docs/i18n.md`, "Keys supplied to the desktop", and this table only fixes which key serves which state or code of section 3 and with which arguments:

| When | Keys | Arguments |
| --- | --- | --- |
| State `starting` | `startup.starting` | none |
| State `restarting` | `startup.restarting` | `attempt` |
| Retry button; the hint under every failure | `startup.retry`; `startup.hint` | none |
| State `failed`, code `backend.<name>` | `backend.<name>.title` and `backend.<name>.description`, for the nine codes of section 3 | `backend.exited_early`: `exitCode`, `attempts`; `backend.start_timeout`: `seconds`; `backend.contract_mismatch`: `status`; `backend.crashed`: `exitCode`, `restarts`; the other five: none |
| State `failed`, a code not listed in section 3 | `fallback.backend.title` and `fallback.backend.description` | `code` (the raw code) |

These codes are not API error codes and are not under `errors.*`, which `docs/i18n.md` keeps equal to the `ErrorCode` enum of the YAML. `exitCode` is `-1` when the process ended by a signal.

### A.3 Bootstrap catalogue (desktop-owned, normative here)

The folder holds one file per shipped language (`en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`) and nothing else; the table gives `en` and `pt-BR`, the other five are translations of `en` checked for keys and format only, in the file format of `docs/i18n.md` ("File format": UTF-8 without BOM, LF, two-space indent, sorted keys, string leaves). Exactly these five keys in each file; the values are simple text without arguments:

| Key | `en` | `pt-BR` |
| --- | --- | --- |
| `dialog.fatal.close` | `Close` | `Fechar` |
| `dialog.fatal.renderer_crashed` | `The window keeps crashing. Restart ShipCheck. If this continues, open the logs folder from the Help menu.` | `A janela continua falhando. Reinicie o ShipCheck. Se persistir, abra a pasta de logs pelo menu Ajuda.` |
| `dialog.fatal.renderer_missing` | `The application files are missing or damaged. Reinstall ShipCheck.` | `Os arquivos do aplicativo estão ausentes ou danificados. Reinstale o ShipCheck.` |
| `dialog.fatal.title` | `ShipCheck cannot continue` | `O ShipCheck não pode continuar` |
| `dialog.fatal.unexpected` | `ShipCheck hit an unexpected error and will close. Details were written to the logs folder.` | `O ShipCheck encontrou um erro inesperado e será fechado. Os detalhes foram gravados na pasta de logs.` |

A desktop test checks that the files have the same keys, that they are exactly these five, and that every `dialog.fatal.*` key referenced in code exists in every file; each non-`en` file is also checked to be non-empty and not a copy of `en`.
