# Security Policy – ShipCheck

## Reporting a vulnerability

Do not open a public issue. Use GitHub's private vulnerability reporting ("Report a vulnerability" on the Security tab of the repository). Include the affected version, steps to reproduce and, if possible, a sample input.

You will get an acknowledgement within 7 days. Fixes are released as a patch version and credited in `CHANGELOG.md` under `Security`, unless you ask not to be named.

## Supported versions

ShipCheck is pre-1.0. Only the latest release receives security fixes.

## Status

Product code arrives task by task (the backend base B2 is the first). Everything under "Requirements" is a **requirement**: each item names the task that must implement it and prove it with tests. Only "What is proved" states what tests prove today, and only where it names them. Nothing here may be claimed in the README or the website before it is proved.

## Threat model

ShipCheck runs on the developer's machine and reads files the developer points it at. Those files often come from somewhere else (a CI artifact, a teammate, a playtester's log), so **every analyzed input is untrusted**. The main assets are the developer's machine, their project files, and their AI API key.

| Threat | Where it enters |
| --- | --- |
| Malicious or malformed build, archive, manifest, log or input sequence | Ingestion and analyzers |
| A website or another local process calling the local backend | The localhost REST port |
| Code execution through the Electron renderer | Desktop shell |
| Prompt injection through file names, log lines or manifest text sent to the AI | AI report |
| API key leak | Settings, logs, exports, database |
| Compromised dependency | Build and release pipeline |

## Requirements

### Analyzed inputs (B4, B7, B10)

- Analysis is read-only: ShipCheck never executes, loads, or modifies files from a build.
- Archive extraction rejects entries that escape the target folder (path traversal, absolute paths, "zip slip") and does not follow symbolic links outside the analyzed root.
- Limits on total extracted size, file count, nesting depth and single-file size protect against archive bombs; hitting a limit produces a finding, not a crash.
- XML parsers have external entities and DTDs disabled; JSON and other parsers have depth and size limits.
- Extracted files go to a per-run temporary folder that is deleted when the run ends.
- The input of a run is an absolute local path (`docs/api.md` 0.2.0, "Path grammar"): on every platform a path starting with two slashes or backslashes (UNC, device and `\\?\` forms) is rejected, as are drive-relative forms and any `..` segment, so the backend never opens a network share on behalf of a request. The request-time checks only `stat` the path and never open a pipe, device or special file. The user's own path is followed; no link below the root is followed, in a folder or in a zip. Windows path rules are tested only through an injected platform until the packaged runs (D3, X4).
- The per-run work folder is owner-only, outside the roaming profile (the OS temp folder by default), cleaned when the run ends and at start in the background; a free-space guard runs before extraction, and a wall-clock budget bounds ingestion. `input.path` is not logged above DEBUG.
- Accepted residual risk (`docs/api.md` decision 23): anyone holding the session token, a compromised renderer included, can make the backend read any path its user can read (names and sizes now, excerpts later), learn whether a path exists and what kind it is from the distinct `input.*` errors, and make it write extracted data up to the limits. The token, the loopback binding, the limits and the work-folder rules bound it; a native picker (D4) may later narrow it.

### Local backend (B2, D1, D2)

- The backend binds to `127.0.0.1` only, never to `0.0.0.0`. The one exception is the Docker development environment, where it listens on all interfaces inside its container and is published on the host only as `127.0.0.1:8080` (`docs/api.md`, owner decision 15).
- Every API request must carry a per-session secret token that Electron generates at start and passes to the backend; a request without it is rejected with 401 and no data (outside `/api/v1`, the Docker development profile also serves Quarkus's `/q/*` developer endpoints on the same `127.0.0.1`-published port; B2 disables them in every other profile, `docs/api.md`). This blocks other local processes and websites (CSRF, DNS rebinding) from calling the API.
- The `Host` header must be `127.0.0.1` or `localhost` (the Docker development environment may add configured hosts, `docs/api.md`, owner decision 16); CORS allows only the app's own origin, never `*`.
- The session token has at least 256 bits from a CSPRNG, is compared in constant time, and the backend refuses to start without one. The token and the `Authorization` header are never logged, echoed in a response or exported.
- The database is not published outside the backend's network and uses credentials generated per installation.
- In the desktop profile the backend exits with code 78 on an invalid token, port or origin list, before serving any request. Every response carries `Cache-Control: no-store`.
- The desktop supervisor probes readiness without credentials until the backend answers 401 `auth.token_missing`, and sends the token only after that and only while the child it spawned is alive (accepted residual risk: a same-user process that wins the port race and imitates that answer; `docs/desktop.md`).

### Desktop shell (D1, D2, D3)

- `contextIsolation: true`, `nodeIntegration: false` and `sandbox: true` in every window; the renderer talks to the main process only through an allowlisted preload API.
- The app loads only its own bundled files, with a strict Content Security Policy; navigation and new windows to other origins are blocked, and external links open in the system browser only after URL validation.
- No automatic update: installers are unsigned (the product is free and has no paid certificate), so new versions are downloaded manually from the release page, with SHA-256 checksums published next to each installer.
- The packaged page is served from the `app://shipcheck` scheme under a strict CSP and an egress allowlist, one app instance at a time, and the backend child is stopped through a stdin lifeline. The session token is never written to disk, argv, a URL or a log, and the persistent browser partition holds no token or settings response (cache cleared at start). Logs redact the token before truncating (`docs/desktop.md`); the desktop process never handles the AI key, which only the backend stores.

### AI (B5, B6, B9)

- AI is optional and off until the user configures it with their own OpenAI-compatible endpoint, model and key; ShipCheck ships no key and runs no proxy. Every module produces its deterministic findings without AI.
- Only findings and short excerpts are sent to the AI, never whole files. The user can see what will be sent.
- Text from analyzed files is treated as data in prompts, and AI output is shown as plain text: never rendered as HTML, never executed. A suggested fix command is only displayed, never run.
- The API key is stored only on the local machine, encrypted with the operating system's keystore where available, and never written to logs, exports, crash reports or the database in plain text.
- The AI key is write-only in the API: no response returns it and no error parameter echoes it. An `http` base URL is accepted only for loopback hosts, so the key is never sent in clear over a network.

### Supply chain (X1, X4, D3)

- Lockfiles are committed; CI runs dependency vulnerability scanning and secret scanning.
- Release installers are built only by CI from a tag.
- No GPL or AGPL dependencies; `THIRD_PARTY_NOTICES.md` is regenerated with every lockfile change.
- No telemetry. Any future telemetry would be opt-in and documented here first.

## What is proved

- License policy: `make license-check` fails on GPL/AGPL, and on LGPL/MPL/EPL or unknown licenses without an approval in `DECISIONS.md`; tested in `infra/tests/test_licenses.py`. It covers a lane only once that lane publishes its dependency inventory (`DECISIONS.md` #24).
- Workflows: read-only `GITHUB_TOKEN`, actions pinned by commit SHA, no secrets, `run:` lines that only call `make`; tested by `make test-infra`.

- Backend start (B2, `desktop` profile): an invalid or missing session token, port or origin list ends the process with exit code 78 within 10 s, before any request is served, and no configured value is echoed; the backend never answers on the port while it fails (`it/B2AcceptanceIT` matrix on the real jar, `BootstrapTest`, `EnvironmentValidatorTest`). The four variables are read from the process environment only (`ProcessEnvironment`, `SettingsProducerTest`).
- Backend bind (B2): on Linux, the `desktop` profile listens on the IPv4 loopback only and no other address of the container answers (`it/B2AcceptanceIT`, listener table). The Docker `dev` profile binds all interfaces by design (see "Local backend"); Windows is not covered by this test.
- Backend request gate (B2): a missing or wrong token is 401 with `WWW-Authenticate: Bearer`; a foreign `Host` is 403; only the configured exact origins are allowed (`*` and `null` are refused at start); the check order, body limits, 404 for every path outside `/api/v1` (so Quarkus's `/q/*` is unreachable outside the Docker dev profile) and 405 with `Allow` (`RequestGateTest`, `PolicyTest`, `HandlerUnitTest`, `B2AcceptanceTest`). The token comparison is a SHA-256 digest of both sides with `MessageDigest.isEqual`; its timing is by design, not measured by a test.
- Backend responses (B2): `Cache-Control: no-store` on every response the gate or the application produces, and every error is `{code, params}` with no display text, exception detail or secret (`ErrorFormatTest`, `ErrorCatalogueTest`, `RequestBodyInterceptorTest`, `HealthWithoutDatabaseTest`).
- Backend logs (B2): neither the session token nor the database password reaches the log or the output of the real process, in the `desktop` (JSON lines, UTF-8, no ANSI), `dev` and `prod` profiles (`LogHygieneTest`, `HealthWithoutDatabaseTest`, `it/B2AcceptanceIT`).
- Desktop shell (D1, Electron 45.7.0, tested headless on Linux): the page is served from `app://shipcheck` with a Content Security Policy equal to `docs/desktop.md` 5.3 on every response, and inline script, event handlers, style attributes and `eval` are blocked (`desktop/tests/functional/csp.spec.ts`, `unit/protocol.test.ts`); the Angular production build runs under it with zero violations in real Electron (`functional/frontend-build.spec.ts`). The window flags `contextIsolation`, `sandbox`, `webSecurity`, `nodeIntegration` (off, also in workers and sub-frames) and `webviewTag` read back from Electron as required (`functional/security.spec.ts`), and the renderer has no `require`, `process` or `Buffer`. The preload API has exactly six members and is frozen (`security.spec.ts`, `unit/preload-api.test.ts`), and every IPC handler refuses a forged sender (`unit/ipc.test.ts`, plus a real second window in `security.spec.ts`). Permissions are denied (`security.spec.ts`, `unit/security.test.ts`). Only `app://shipcheck` and the backend's `/api/v1` can be requested: `http`, `https`, `file` and other backend paths fail with `ERR_BLOCKED_BY_CLIENT`, also for `session.fetch` without a page (`security.spec.ts`, `functional/backend-fetch.spec.ts`). Navigation and `window.open` to other targets are blocked, and an external link opens in the system browser only after URL validation (`security.spec.ts`, `unit/security.test.ts`). The developer tools are refused when `app.isPackaged` is true, with the flag injected in the tests (`security.spec.ts`, `menu.spec.ts`). The session token never appears in `desktop.log` (`unit/log.test.ts`, `acceptance/d1.acceptance.spec.ts`), and one app instance runs at a time (`functional/lifecycle.spec.ts`).
- Desktop supervisor (D2, Linux, headless Electron and Node against a fake backend that follows `docs/api.md`): the session token is 32 CSPRNG bytes per run, reaches the backend only through its environment, and is on no command line, in no log (`backend.log` redacts the whole line before truncating; the supervisor never writes the token itself, also with redaction disabled) and in no file under `<userData>`, the HTTP cache included (`desktop/tests/unit/backend-managed.test.ts`, `backend-managed-hardening.test.ts`, `backend-log.test.ts`, `functional/backend-lifecycle.spec.ts`, `functional/backend-electron.spec.ts` CP13, CP20, CP21). The token is sent only after the unauthenticated 401 and only while the spawned child is alive; a squatter and a 200 without credentials never receive it (`unit/backend-ready.test.ts`, `functional/backend-lifecycle.spec.ts`). The packaged child gets an allowlisted environment (`unit/backend-env.test.ts`, `functional/backend-electron.spec.ts` CP15). Quit through any route, a second quit trigger during the stop ladder, and a SIGKILL of Electron leave no backend or database stand-in when the backend honours the stdin lifeline or the group kill (`functional/backend-electron.spec.ts` CP19, `acceptance/d2.acceptance.spec.ts`). The app's own code opens no TCP listening socket except the port probe and sends no request except `GET /api/v1/health` (`unit/network-surface.test.ts`, `functional/backend-lifecycle.spec.ts` CP17), and a second launch never starts a second backend (CP18).
- Not proved by D1 or D2: the operating-system level Chromium sandbox (the tests run with `--no-sandbox` inside Docker), the packaged app (D3), Windows (`taskkill`, the stdin lifeline, a hidden console), the real JRE and the embedded PostgreSQL (B12, D3), real start and stop timings (the tests shorten them), and orphan prevention for a backend that ignores the stdin lifeline when Electron is killed (a second SIGTERM from the operating system ends Electron at once).
- Frontend (F1): when `SHIPCHECK_SESSION_TOKEN` is set at build time, `make test-frontend` fails if any file of the production build contains it (`tools/build/build-output.test.ts`, `scripts/check-build.ts`); the dev proxy replaces a browser-sent `Authorization` header with the token of the environment, and the token is in no file the page loads from the dev server and not in the server output (`tests/browser/dev-proxy.pw.ts`, `tools/proxy/proxy-config.test.ts`). The production build runs under the strict CSP of `docs/desktop.md` 5.3 with zero violations and no remote request, as served by a test handler that replays the desktop policy (`tests/browser/f1.acceptance.pw.ts`, `tools/acceptance/csp-policy.test.ts`) and in real Electron (`desktop/tests/functional/frontend-build.spec.ts`). API calls use `cache: no-store`, `credentials: omit`, `redirect: error` and no referrer; the token goes only to the base URL the desktop supplied and only once the backend is ready, and nothing is sent outside Electron (`src/app/api/api-client.spec.ts`). No template binds `[innerHTML]` or `[outerHTML]` (I18N-08, `tools/i18n-check`); the F2 source scan below covers the TypeScript code and `bypassSecurityTrust*` calls. The backend URL and token are held in a promise that is dropped when the backend is not ready, and are absent from the DOM, `localStorage`, `sessionStorage`, the URL, `window.name` and cookies (`src/app/desktop/desktop-bridge.spec.ts`, `f1.acceptance.pw.ts`); IndexedDB and the console are not tested.
- Frontend (F2, jsdom and the production build in headless Chromium against the mocked API, under the strict CSP of `docs/desktop.md` 5.3; not against the real Electron or the real backend): names, paths, excerpts, module ids, versions, finding codes and the string params of findings are shown only as plain text in a bidirectional isolate (`<bdi>` in templates, U+2068 and U+2069 in sentences and aria-labels) after any U+2066 to U+2069 in them is replaced with U+FFFD; no source file of the UI has `innerHTML`, `outerHTML`, `bypassSecurityTrust*`, `insertAdjacentHTML`, `document.write`, `createContextualFragment`, `DOMParser` or `srcdoc` (source scan with a self-test, `tools/acceptance/f2.acceptance.test.ts`), and a production-build test that injects markup finds no element, script or dialog (`tests/browser/f2.acceptance.pw.ts`, `src/app/f2.acceptance.spec.ts`, `bidi.spec.ts`, `message-args.spec.ts`). An enum value from a newer backend that the build has no label for is shown as plain text without the isolate. The AI key is write-only in the UI: it is never read from the API (only `apiKeyConfigured`), never prefilled, sent only in the `PATCH /settings` after the user types it, emptied from the field after saving, and after saving and after a reload it is in no markup, field value, `localStorage`, `sessionStorage`, address, `window.name` or cookie (`settings-page.spec.ts`, `f2.acceptance.pw.ts`); what the backend does with it is B6's. After each of the four screens the session token is in none of those places, and every API request carries it only in the `Authorization: Bearer` header, never in a URL, query, body or other header (`f2.acceptance.pw.ts`, `api-client.spec.ts`).
- Integrated environment (X2): the merged Docker development stack publishes ports only on `127.0.0.1` and never PostgreSQL, uses no host network, PID or IPC namespace, no `privileged`, `cap_add`, device, Docker socket or sensitive host bind among the keys it checks, and pins its image tags (`make check-stack`, `infra/tests/test_check_stack.py`, `infra/tests/test_stack_files.py`); `make smoke` reads back what Docker really published (step `ports`). The tooling (`make env`, `preflight`, `smoke`, `check-stack`) never prints the development session token (`infra/tests/test_preflight.py`, `test_mkenv.py`, `test_smoke.py`, `test_check_stack.py`). `make smoke` also checks, against the real backend and dev server, the 401 bodies and `WWW-Authenticate`, the foreign `Host` refusal, the exact-origin CORS answer, `no-store` on every response, that the dev proxy replaces a forged `Authorization` and that the token is in no served file and in no service log; those runtime checks are run by hand (a dated real run is in `docs/testing.md`) until a workflow runs them in CI.

Known limit (X2): the stack checks cover the four Compose files of the stack and the keys listed above; Docker's and Compose's own error output, the image digests and the `FROM` lines of the lane Dockerfiles are not checked, the Angular dev container is lane F's and is not hardened, and the host side of a published port was not exercised.

Known limit (B2): failures raised by the HTTP server before the request reaches the gate (a malformed request line or header, an oversized line or header) get the server's plain response, without the JSON error format and without `no-store`. They carry no data of the application.

Everything else in this file is still a requirement, including dependency vulnerability scanning and secret scanning (planned as X6).
