# ShipCheck frontend (lane F)

The Angular UI of ShipCheck. It is built here, served by the Electron shell as `app://shipcheck`
(`docs/desktop.md`) and talks to the local backend through the REST contract
(`docs/api.md` + `docs/api.openapi.yaml`). Everything runs in Docker: no Node, npm or browser on the host.

## What exists (task F1)

| Area | Status |
| --- | --- |
| Angular 22 app `shipcheck`: standalone components, signals, zoneless, OnPush | done |
| Tailwind CSS 4 with the brand tokens of `logos/cores.css` (dark theme), Font Awesome Free (`fas fa-*`) and AOS, all bundled | done |
| i18n per `docs/i18n.md`: ICU messages, seven languages (`en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`), runtime switch, `setLanguage` on every change, locale files copied verbatim to `locales/` in the build | done |
| i18n check (rules I18N-01 to I18N-11), part of `make test-frontend` | done |
| API client typed from `docs/api.openapi.yaml` (never throws on unknown enum values or members), mocked API from the YAML examples | done |
| Strict CSP of `docs/desktop.md` 5.3 (no `unsafe-inline`, no `unsafe-eval`), proved with the production build | done |

## What exists (task F2)

The base UI, against the mocked API generated from the examples of `docs/api.openapi.yaml` 0.3.0 (the real backend for
these endpoints is B3 to B6).

| Area | Status |
| --- | --- |
| Shell: header with brand, navigation (`Projects`, `Settings`), the health of the engine and the language picker (hidden on Settings, which has its own); skip link; focus moves to the main region after each navigation | done |
| Projects: paged and sorted list, create with name checks, delete after a confirmation, empty state (`/projects`) | done |
| Project: its runs with status and phase, start a run from an absolute path typed or pasted (one pair of quotes is removed; the desktop adds native choosers, F3), the `422 input.*` answers translated, polling about once a second while a run is `queued` or `running`, cancel a queued run, delete a finished one after a confirmation, `409 run.in_progress` shown (`/projects/:projectId`) | done |
| Run: summary, modules, findings with filters (severity, module, code, path prefix), sort and paging, each finding written from its code and params, location and excerpt as plain text, hint when a limit stopped the reading of the input, the file inventory in a disclosure (`/runs/:runId`) | done |
| Settings: AI on or off, address, model, write-only API key (only `apiKeyConfigured` is known; changing the address warns that the saved key is removed), the language, the analyzer modules read only (`/settings`) | done |
| Untrusted text (names, paths, excerpts, module ids, string params) is plain text in a bidi isolate (`<bdi>` in templates, U+2068 and U+2069 inside messages) after `neutralize` (`bidi.ts`) replaced any of U+2066 to U+2069 in it with U+FFFD, so a pop in the text cannot close the isolate early; no `[innerHTML]`, no `bypassSecurityTrust*` | done |
| Polling stops for good when a page is destroyed (`Poller.dispose`, and the counters of the loaders): an answer that arrives later starts nothing | done |
| Focus after an action that removes the pressed button: Clear filters moves it to the filters group, cancelling a queued run to the heading of the runs list, deleting to the main region | done |
| Accessibility: WCAG 2.1 A and AA with axe on every screen in every shipped language, keyboard use, native `<dialog>` confirmations, no horizontal overflow at 960 x 600, reduced motion | done |

## What exists (task F3)

Build Integrity, the AI report and the native choosers, against the mocked API of `docs/api.openapi.yaml` 0.3.0. The
real backend has the result of Build Integrity from B8 and the AI operations from B9, so these screens are exercised
only against the mock until then; a backend that answers 404 for the AI operations leaves the run page working (the
AI panel shows the failure and keeps the rest).

| Area | Status |
| --- | --- |
| Build Integrity on a finished run (`app-build-integrity-panel`): the state of the manifest, the build, the totals, the count of files per status with a bar each, the groups, a mark when the findings list was cut, and "Show these findings", which filters the list by the module. It does not list every expected file (`docs/manifest.md` BI-9): the totals, the counts and the findings tell what is wrong | done |
| The findings of the module (`build_integrity.*`, 13 codes) are written from their code and params; paths, groups and hashes are plain text | done |
| AI report (`app-ai-report-panel`): preview of exactly what would be sent (instruction, system message, facts), a confirmation, the request, reading again with a growing wait until it ends, the answer as plain text (line breaks from CSS only), the refusal `ai.not_available` with its reason and a link to the settings | done |
| Native choosers in the new-run form, only when the preload has `pickFolder` and `pickFile`; called only from a click; the chosen path fills the editable field and is judged by the backend when the run starts | done |

## Bundle size

`angular.json` keeps the hard limit of the initial bundle at 600 kB (`maximumError`) and warns from 450 kB
(`maximumWarning`, raised from 400 kB in F2 because the base UI measured 437 kB raw: `main` 322.9 kB plus `styles`
114.6 kB). Most of the styles are the stylesheet of Font Awesome Free (every icon rule, about 72 kB minified, bundled
whole) and of AOS; F5 lowers the warning again after it reduces Font Awesome to the icons that are used. A warning does
not fail `make test-frontend` (the build step exits 0 with it, as it did with the old 400 kB limit); only the 600 kB
error does.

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
| `src/app/i18n/` | ICU message formatter, `I18nService`, `LanguageService` (backend language is the source of truth, `localStorage` is a hint), `TranslatePipe`, `code-messages.ts` (finding and error codes to text), `enum-labels.ts` (labels of the enums of the API), `bidi.ts` (isolates) |
| `src/app/api/` | `ApiClient` (projects, runs, findings, artifacts, modules, settings, health) and the generated types (`generated/`, from the YAML, never edited) |
| `src/app/desktop/` | `window.shipcheckDesktop` bridge, backend status screen (`startup.*` keys), `whenBackendReady` (a screen asks nothing until the shell says `ready`, and asks again after a restart) |
| `src/app/core/` | tokens (`POLL_INTERVAL_MS`), `Poller`, live-region announcer, page focus, AOS service |
| `src/app/shared/` | `FailureAlert`, `Pager`, `ConfirmDialog`, severity and run status badges, `bytes` pipe, `Loadable` |
| `src/app/shell/` | the header (brand, navigation, health, language picker) |
| `src/app/projects/`, `runs/`, `settings/` | the screens, lazy loaded one by one |
| `src/app/integrity/`, `ai-report/` | the Build Integrity view and the AI report with its preview (F3), shown by the run page |
| `src/locales/` | `index.json` (manifest) and one `<tag>.json` per language; copied verbatim to `locales/` in the build |
| `src/testing/` | harness, mocked API (`mock-api.ts`), generated examples |
| `tools/` | i18n check, API generator, build and coverage checks, license inventory, version setter (all tested) |
| `tests/browser/` | Playwright: CSP and acceptance (`f1.acceptance.pw.ts`, `f2.acceptance.pw.ts`, `f3.acceptance.pw.ts`), axe, runtime language switch, dev proxy |

## i18n

- Every user-visible string is a key in `src/locales/en.json` and in every other `src/locales/<tag>.json`. Add a language by
  following `docs/i18n.md`; `npm run i18n:format` sorts the keys of `<tag>.json` (the manifest `index.json` keeps its own order) and `npm run i18n:check` runs the checks on the sources.
- The check understands these call forms (anything else with a dynamic key is rule I18N-07):
  template `{{ 'key' | t }}` and `{{ 'key' | t: { name: value } }}`; code `x.t('key', ...)` and
  `x.i18n.format('key', ...)`. The only dynamic keys are built in `code-messages.ts` (codes to keys); the one other call
  that takes a key it was given is `TranslatePipe.transform`, which only receives the literals of templates.
- `i18n.check.json` configures the check: `unused` (keys allowed to have no use; none now), `enumLabels` (rule I18N-11: for
  each enum of the API that the UI shows, the key prefix that must have one label per value in every language, plus
  an optional `extra` list of client states under the prefix, such as `checking` and `unknown` for `HealthStatus`; the
  labels are read by literal keys in `enum-labels.ts` and `app-header.html`) and `enumExempt` (an enum that has no
  frontend labels, with a reason; empty now). An enum is skipped only when it is `ErrorCode`, `ViolationCode` or
  `FindingCode`, or when a `params` property of `Error`, `Violation` or a `Finding*` schema references it (its labels
  are the `values.*` keys of I18N-06). The name of a schema skips nothing: a new enum called `FooCode` or `ParamFoo`
  that nothing references fails the check until it is listed. `docs/i18n.md` 0.3.1 documents the rule.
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

`tools/build/build-output.ts` also checks the build statically (no inline code, no remote URL, no `eval`; the only URL
strings allowed are XML namespace names, the router's dummy base `http://fake` and the one documentation link inside
Angular's URL sanitizer warning, which comes with `routerLink`: none of them is ever requested), and fails
when `SHIPCHECK_SESSION_TOKEN` is set in the environment of `make test` and appears in any file of the build.

## Tests and coverage

`make test` gates 80 % of lines, functions and files (a file counts when at least 80 % of its functions ran):
the Angular unit tests (`src/**/*.spec.ts`, Vitest through `ng test`) and the tool tests (`tools/**/*.test.ts`)
are measured separately and both must pass the gate. Acceptance tests are named after the task:
`src/app/f1.acceptance.spec.ts`, `tools/acceptance/f1.acceptance.test.ts`, `tests/browser/f1.acceptance.pw.ts`,
`src/app/f2.acceptance.spec.ts`, `tools/acceptance/f2.acceptance.test.ts` (no HTML sink in the sources),
`tests/browser/f2.acceptance.pw.ts`. Screens are tested with the stateful mocked API
(`src/testing/mock-api.ts`, which also enforces the rules of the contract: paging, filters, name and path grammar,
`settings.ai_incomplete`, a run that advances each time it is read); `src/testing/page-helpers.ts` has the small helpers
(type, pick, submit, wait until). Reports go to `coverage/` (not versioned).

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
