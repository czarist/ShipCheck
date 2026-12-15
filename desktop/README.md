# ShipCheck desktop (lane D)

The Electron shell of ShipCheck: it serves the Angular build from the privileged scheme
`app://shipcheck`, hardens the window and the session, builds the menus and dialogs from the
frontend's locale files, and supervises the backend (token, port, spawn, health wait, restart, stop). The contract is
[`docs/desktop.md`](../docs/desktop.md); this file only says how to build, test and configure the
lane. Everything runs in Docker: no Node, npm or Electron on the host.

## What exists (tasks D1 and D2)

| Area | Status |
| --- | --- |
| Shell: window, `app://shipcheck` protocol on `persist:shipcheck`, CSP with nonce, navigation, permission and egress allowlists, single instance | done, tested |
| Preload API `window.shipcheckDesktop` (six members, frozen) and its IPC with sender checks | done, tested |
| Menus (File, Edit, View with Language, Help), About and fatal dialogs from the locale files, bootstrap catalogue | done, tested |
| Logging to `<userData>/logs/desktop.log` with redaction and rotation | done, tested |
| Backend lifecycle: token, free port, spawn (`packaged`, `spawn-dev`), two-phase health wait, early-exit retry, crash restart, `external` mode, stdin lifeline and stop ladder, `backend.log` | done (D2), tested against a **fake backend**: the embedded PostgreSQL (B12) and the real backend are not started by any test of this lane |
| Packaging with electron-builder (AppImage, deb, NSIS), fuses | **D3** |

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
| `make down` | stops what the lane started |

The test container has no network (`network_mode: none`), mounts this folder read-only and works on
a private copy, so nothing is written to the host. If `frontend/dist/shipcheck/browser/` exists it
is mounted read-only and copied inside the container, and the production-build cross-check
(`tests/functional/frontend-build.spec.ts`) runs. When `frontend/Makefile` has a `build` target the
Makefile also passes `SHIPCHECK_REQUIRE_FRONTEND_BUILD=1`, and the cross-check then fails instead of
being skipped if the build is missing. Without that target the spec is skipped and every other test
uses the built-in fixture renderer in `tests/fixtures/renderer`. The host copy into `desktop/renderer`
belongs to D3 packaging; D1 writes nothing into this folder. `make lock` runs as the host user.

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
scripts/         build.mjs (esbuild), version.mjs, licenses.mjs, coverage-gate.mjs, container-run.sh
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
                 workspace of one fake-backend run: report folder, unique marker, process listing, the
                 packaged layout of section 2.6 with a `java` that is the fake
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
