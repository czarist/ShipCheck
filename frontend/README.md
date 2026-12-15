# ShipCheck frontend (lane F)

The Angular UI of ShipCheck. It is built here, served by the Electron shell as `app://shipcheck`
(`docs/desktop.md`) and talks to the local backend through the REST contract
(`docs/api.md` + `docs/api.openapi.yaml`). Everything runs in Docker: no Node, npm or browser on the host.

## What exists (task F1)

| Area | Status |
| --- | --- |
| Angular 22 app `shipcheck`: standalone components, signals, zoneless, OnPush | done |
| Tailwind CSS 4 with the brand tokens of `logos/cores.css` (dark theme), Font Awesome Free (`fas fa-*`) and AOS, all bundled | done |
| i18n per `docs/i18n.md`: ICU messages, `en` and `pt-BR`, runtime switch, `setLanguage` on every change, locale files copied verbatim to `locales/` in the build | done |
| i18n check (rules I18N-01 to I18N-10), part of `make test-frontend` | done |
| API client typed from `docs/api.openapi.yaml` (never throws on unknown enum values or members), mocked API from the YAML examples | done |
| Shell page: theme, one AOS element, icons, language switch, one health call | done; the real screens are F2 |
| Strict CSP of `docs/desktop.md` 5.3 (no `unsafe-inline`, no `unsafe-eval`), proved with the production build | done |

## Targets

Run from this folder (`make -C frontend <target>`) or, for `test`, from the repository root as `make test-frontend`.

| Target | Does |
| --- | --- |
| `make test` | `scripts/test-all.sh`: lint, API check, unit tests, tool tests, production build, build check, browser tests, coverage gate; every step runs to the end and the summary lists each exit code |
| `make build` | production build into `dist/shipcheck/browser/` (what the desktop shell loads) |
| `make version` | rewrites `package.json` and `package-lock.json` (first three parts) from `SHIPCHECK_VERSION`; the root `make version` calls it |
| `make licenses` | prints the shipped dependency inventory (`infra/README.md`) |
| `make dev` | dev server on `127.0.0.1:${FRONTEND_PORT:-4200}` with the `/api` proxy |
| `make image`, `make shell`, `make lock`, `make down` | build the toolchain image once, open a shell, regenerate `package-lock.json` (then `make notices` at the root), stop what the lane started |

Inside the container (`make shell`): `npm run lint`, `npm run format`, `npm run api:generate`,
`npm run api:check`, `npm run i18n:format`, `npm run i18n:check`.

## Layout

| Path | Content |
| --- | --- |
| `src/app/i18n/` | ICU message formatter, `I18nService`, `LanguageService` (backend language is the source of truth, `localStorage` is a hint), `TranslatePipe`, `code-messages.ts` (finding and error codes to text) |
| `src/app/api/` | `ApiClient` and the generated types (`generated/`, from the YAML, never edited) |
| `src/app/desktop/` | `window.shipcheckDesktop` bridge, backend status screen (`startup.*` keys) |
| `src/app/core/` | tokens, live-region announcer, AOS service |
| `src/app/shell/` | the shell page |
| `src/locales/` | `index.json` (manifest), `en.json`, `pt-BR.json`; copied verbatim to `locales/` in the build |
| `src/testing/` | harness, mocked API (`mock-api.ts`), generated examples |
| `tools/` | i18n check, API generator, build and coverage checks, license inventory, version setter (all tested) |
| `tests/browser/` | Playwright: CSP and acceptance (`f1.acceptance.pw.ts`), axe, runtime language switch, dev proxy |

## i18n

- Every user-visible string is a key in `src/locales/en.json` and `src/locales/pt-BR.json`. Add a language by
  following `docs/i18n.md`; `npm run i18n:format` sorts the keys of `<tag>.json` (the manifest `index.json` keeps its own order) and `npm run i18n:check` runs the checks on the sources.
- The check understands these call forms (anything else with a dynamic key is rule I18N-07):
  template `{{ 'key' | t }}` and `{{ 'key' | t: { name: value } }}`; code `x.t('key', ...)` and
  `x.i18n.format('key', ...)`. The only dynamic keys are built in `code-messages.ts` (codes to keys); the one other call
  that takes a key it was given is `TranslatePipe.transform`, which only receives the literals of templates.
- `startup.*` has no entry in `i18n.check.json` (`unused`): all four keys are used literally by the backend status screen.
- Backend codes and parameters become text in `code-messages.ts`: `errors.<code>`, `violations.<code>`,
  `findings.<code>.<part>`, `backend.<name>.<part>` and the labels `values.<param>.<value>`; failures of the client itself
  use `client_errors.*` (`desktop_incompatible` is the text for a preload API of an unknown version). An unknown
  code shows the `fallback.*` text with the code, never an exception.

## Development against a backend

`make dev` starts `ng serve` with `proxy.conf.mjs`: the page calls `/api/v1/...` on its own origin and the proxy
forwards it to `SHIPCHECK_BACKEND_URL` (default `http://backend:8080`) with `Authorization: Bearer
$SHIPCHECK_SESSION_TOKEN`, replacing any header the browser sends. The token is read from the environment of the
dev server: it is never in the bundle, a served file or a log (`tests/browser/dev-proxy.pw.ts`). Set it in the
local `.env` (not versioned), the same value the backend gets. In the packaged app there is no proxy: the shell
gives the page the base URL and token through `window.shipcheckDesktop.getBackendConnection()`; the page keeps
them in memory only, calls with `cache: no-store`, `credentials: omit`, `redirect: error` and no referrer, and
drops them when the backend is not ready.

## Content-Security-Policy

The production build runs under the policy of `docs/desktop.md` 5.3 with zero violations
(`tests/browser/f1.acceptance.pw.ts` serves it the way the desktop handler does). What that needs:

- `ngCspNonce="__CSP_NONCE__"` on `<app-root>`: Angular stamps the placeholder on the `<link>` and `<script>` it
  adds, and the desktop handler replaces it with a fresh nonce per response.
- `optimization.styles.inlineCritical: false` and `optimization.fonts: false` (no inline critical CSS, no font
  inlining from the network); no component `styles`, only Tailwind in `src/styles.css`.
- No inline script or handler in `index.html`; the skip link uses a click handler because of `<base href="/">`.

`tools/build/build-output.ts` also checks the build statically (no inline code, no remote URL, no `eval`), and fails
when `SHIPCHECK_SESSION_TOKEN` is set in the environment of `make test` and appears in any file of the build.

## Tests and coverage

`make test` gates 80 % of lines, functions and files (a file counts when at least 80 % of its functions ran):
the Angular unit tests (`src/**/*.spec.ts`, Vitest through `ng test`) and the tool tests (`tools/**/*.test.ts`)
are measured separately and both must pass the gate. Acceptance tests are named after the task:
`src/app/f1.acceptance.spec.ts`, `tools/acceptance/f1.acceptance.test.ts`, `tests/browser/f1.acceptance.pw.ts`.
Reports go to `coverage/` (not versioned).

What the gate measures, and what it does not:

| Measured | Not measured, and why |
| --- | --- |
| `src/app/**/*.ts` except specs and the generated API types (`src/app/api/generated/`) | `src/main.ts` (bootstrap, run by every browser test), `src/testing/**` (test support, covered by `mock-api.spec.ts`) |
| `tools/**/*.ts` except tests and fixtures | `scripts/*.ts` (thin entry points over the modules of `tools/`; `make test` runs them as steps), `proxy.conf.mjs` (tested by `tools/proxy/proxy-config.test.ts` and `tests/browser/dev-proxy.pw.ts`), `tests/**` (the browser tests) |

The browser tests count toward the acceptance and UI layers, not toward the percentages.

## Pinned versions

See "Tools" in `docs/testing.md`; `package.json` pins exact versions, `package-lock.json` the tree, and the image
tag `shipcheck-frontend:node26.15.0-pw1.66.0` the toolchain. The Playwright package version must equal the one
of the browsers in the image (checked at the start of every run).
