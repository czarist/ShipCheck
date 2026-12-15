# Security Policy – ShipCheck

## Reporting a vulnerability

Do not open a public issue. Use GitHub's private vulnerability reporting ("Report a vulnerability" on the Security tab of the repository). Include the affected version, steps to reproduce and, if possible, a sample input.

You will get an acknowledgement within 7 days. Fixes are released as a patch version and credited in `CHANGELOG.md` under `Security`, unless you ask not to be named.

## Supported versions

ShipCheck is pre-1.0. Only the latest release receives security fixes.

## Status

There is no product code yet. Everything below is a **requirement**: each item names the task that must implement it and prove it with tests. When a task proves an item, it moves to "What is proved". Nothing here may be claimed in the README or the website before it is proved.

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

### Local backend (B2, D1, D2)

- The backend binds to `127.0.0.1` only, never to `0.0.0.0`. The one exception is the Docker development environment, where it listens on all interfaces inside its container and is published on the host only as `127.0.0.1:8080` (`docs/api.md`, owner decision 15).
- Every API request must carry a per-session secret token that Electron generates at start and passes to the backend; a request without it is rejected with 401 and no data (outside `/api/v1`, the Docker development profile also serves Quarkus's `/q/*` developer endpoints on the same `127.0.0.1`-published port; B2 disables them in every other profile, `docs/api.md`). This blocks other local processes and websites (CSRF, DNS rebinding) from calling the API.
- The `Host` header must be `127.0.0.1` or `localhost` (the Docker development environment may add configured hosts, `docs/api.md`, owner decision 16); CORS allows only the app's own origin, never `*`.
- The session token has at least 256 bits from a CSPRNG, is compared in constant time, and the backend refuses to start without one. The token and the `Authorization` header are never logged, echoed in a response or exported.
- The database is not published outside the backend's network and uses credentials generated per installation.
- In the desktop profile the backend exits with code 78 on an invalid token, port or origin list, before serving any request. Every response carries `Cache-Control: no-store`.
- The desktop supervisor probes readiness without credentials until the backend answers 401 `auth.token_missing`, and sends the token only after that and only while the child it spawned is alive (accepted residual risk: a same-user process that wins the port race and imitates that answer; `docs/desktop.md`).

### Desktop shell (D1, D3)

- `contextIsolation: true`, `nodeIntegration: false` and `sandbox: true` in every window; the renderer talks to the main process only through an allowlisted preload API.
- The app loads only its own bundled files, with a strict Content Security Policy; navigation and new windows to other origins are blocked, and external links open in the system browser only after URL validation.
- No automatic update: installers are unsigned (the product is free and has no paid certificate), so new versions are downloaded manually from the release page, with SHA-256 checksums published next to each installer.
- The packaged page is served from the `app://shipcheck` scheme under a strict CSP and an egress allowlist, one app instance at a time, and the backend child is stopped through a stdin lifeline. The session token is never written to disk, argv, a URL or a log, and the persistent browser partition holds no token or settings response (cache cleared at start). Logs redact the token and the AI key before truncating (`docs/desktop.md`).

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

Everything else in this file is still a requirement, including dependency vulnerability scanning and secret scanning (planned as X6).
