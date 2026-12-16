<p align="center"><img src="logos/logo-principal.svg" alt="ShipCheck" width="128"></p>

<h1 align="center">ShipCheck</h1>

<h3 align="center">Check your builds before you ship. A free, local desktop QA tool that finds missing assets, broken references and input problems in indie game builds, for any engine.</h3>

<p align="center">
  <a href="README.md">English</a> · <a href="README.pt-BR.md">Português (Brasil)</a>
</p>

<p align="center">
  <img alt="Java 27.0.1.1" src="https://img.shields.io/badge/Java-27.0.1.1-ED8B00?style=flat-square&logo=openjdk&logoColor=white">
  <img alt="Maven" src="https://img.shields.io/badge/build-Maven-C71A36?style=flat-square&logo=apachemaven&logoColor=white">
  <img alt="Quarkus" src="https://img.shields.io/badge/Quarkus-4.0.2-4695EB?style=flat-square&logo=quarkus&logoColor=white">
  <img alt="Angular" src="https://img.shields.io/badge/Angular-22.3.3-DD0031?style=flat-square&logo=angular&logoColor=white">
  <img alt="Electron" src="https://img.shields.io/badge/Electron-45.7.0-47848F?style=flat-square&logo=electron&logoColor=white">
  <img alt="PostgreSQL" src="https://img.shields.io/badge/PostgreSQL-19%20embedded-4169E1?style=flat-square&logo=postgresql&logoColor=white">
  <img alt="Tailwind CSS" src="https://img.shields.io/badge/Tailwind%20CSS-4.3.5-06B6D4?style=flat-square&logo=tailwindcss&logoColor=white">
  <img alt="Font Awesome Free" src="https://img.shields.io/badge/Font%20Awesome-Free-538DD7?style=flat-square&logo=fontawesome&logoColor=white">
  <img alt="AOS" src="https://img.shields.io/badge/AOS-animations-1E88E5?style=flat-square">
  <img alt="Docker" src="https://img.shields.io/badge/dev-Docker-2496ED?style=flat-square&logo=docker&logoColor=white">
  <img alt="Platforms: Windows and Linux" src="https://img.shields.io/badge/platforms-Windows%20%7C%20Linux-555555?style=flat-square">
  <img alt="Languages: English and Portuguese" src="https://img.shields.io/badge/i18n-en%20%7C%20pt--BR-6E40C9?style=flat-square">
  <img alt="Version 0.2.0.1" src="https://img.shields.io/badge/version-0.2.0.1-8957E5?style=flat-square">
  <img alt="Status: planning" src="https://img.shields.io/badge/status-planning-orange?style=flat-square">
  <img alt="License: MIT" src="https://img.shields.io/badge/license-MIT-blue?style=flat-square&logo=opensourceinitiative&logoColor=white">
</p>

<p align="center">
  <a href="#features">Features</a> ·
  <a href="#stack">Stack</a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#ai-setup">AI setup</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#development">Development</a> ·
  <a href="ROADMAP.md">Roadmap</a> ·
  <a href="CHANGELOG.md">Changelog</a>
</p>

> **Status: planning.** There is no runnable code yet. This README describes what the MVP is designed to do; `ROADMAP.md` tracks what is done.

## Features

### Build Integrity

- **Point it at a build, get a list of what is wrong.** Open a build folder or a zip and ShipCheck compares what is packaged with what the project expects: missing assets, broken references, files that should not ship.
- **Deterministic first.** Every finding comes from a rule you can read and test, so the same build always gives the same result.
- **Never runs your build.** Analysis only reads files. Archives are extracted safely (no path traversal, size and depth limits) into a temporary folder that is removed afterwards.

### Input / Sequence

- **Dead zones and response curves.** Load recorded input sequences or gamepad profiles and see where an axis stops responding, where axes disagree and how much responsiveness is lost.
- **Sequences behind intermittent bugs.** Keep the exact input sequence and timing that triggered a bug, on a timeline you can step through.

### Any engine

Engines plug in through adapters behind one module interface. No engine is required: a folder, a zip or an exported log is enough. New modules (performance budgets, audio cues without visual alternatives, UI contrast, layout stress, long-session stability) are listed in [docs/modules.md](docs/modules.md).

### Optional AI, with your own subscription

- **Off until you turn it on.** Every module works without AI.
- **Bring your own key.** Any OpenAI-compatible chat completions API: you set the base URL, model and key. ShipCheck ships no key and runs no proxy.
- **Explains, never decides.** AI writes a plain-language report of the findings in your language; it does not change results, and suggested commands are only shown, never run.

### Languages

The interface starts in English and Portuguese (Brazil) and switches language without a restart. Findings and errors come from the backend as codes and are translated in the app, so adding a language means adding one locale file. AI reports are written in the interface language.

### Local and free

No account, no payment, no telemetry. The backend listens only on `127.0.0.1`, with a per-session token, and the database runs embedded on your machine.

## Stack

Versions are pinned when each part is introduced: JDK 27.0.1.1, and the latest stable release of everything else (see [DECISIONS.md](DECISIONS.md)).

| Layer | Technology |
|---|---|
| Desktop shell | Electron, packaged with electron-builder (Windows NSIS; Linux AppImage and deb) |
| Interface | Angular, Tailwind CSS, Font Awesome Free (`fas fa-*`), AOS animations, i18n `en` + `pt-BR` |
| Backend | Quarkus on JDK 27.0.1.1 (REST, JDBC, RestClient), built with Maven |
| Java runtime in the installer | jlink'd JRE 27 + Quarkus JVM mode |
| Database | PostgreSQL: Docker in development, embedded binaries in the installed app |
| AI | Any OpenAI-compatible chat completions API (optional, user's own key) |
| Tests | JUnit 5, REST Assured, JaCoCo; Angular and Electron unit tests; Playwright for Electron end-to-end and accessibility (axe) |
| Development | Docker and Docker Compose only; GitHub Actions for CI |

## Quick start

### Use the app

Installers for Windows (NSIS) and Linux (AppImage, deb) are built in Docker by `make -C desktop package` and, from a `v<version>` tag, by the release workflow as a draft release; they are published on the [releases page](https://github.com/czarist/ShipCheck/releases) with SHA-256 checksums (first published release: 0.2.0.1). They are free and unsigned, so Windows may show a SmartScreen warning; there is no auto-update, download new versions by hand.

### Run from source (planned)

Requirements: Docker, Docker Compose, git and GNU make 4.2 or newer. Nothing else is installed on your machine.

```sh
make env     # once: a local .env with a generated session token (never printed)
make up      # database, backend and frontend dev server in Docker (FRONTEND=0: backend only)
make samples   # generate the sample builds (once, before `make smoke`)
make smoke   # HTTP, Build Integrity flow (sample builds), published-port and log checks of the running environment
make test    # fast tests of every part
make smoke-external EXTERNAL=1   # the real Electron app against the stack (after `make up EXTERNAL=1`, `make frontend-build`, `make desktop-image`)
make down    # removes the database, backend and dev-server containers (not while `make test-backend` runs)
```

The integrated environment (`make env`, `make up`, `make smoke`, `make down`) is task X2 and is described in `infra/README.md`, together with the headless Electron run against it (`make smoke-external`); the first run of its GitHub workflow is still to come.

## AI setup

In the app, open **Settings → AI** and fill in:

| Field | Example |
|---|---|
| Base URL | `https://api.openai.com/v1`, or for Z.ai GLM `https://api.z.ai/api/paas/v4` |
| Model | a model name your provider accepts |
| API key | your own key, stored only on your machine, encrypted with the system keystore where available |

Only findings and short excerpts are sent, never whole files, and you can see what will be sent. The key is never written to logs or exports.

## How it works

```text
Electron (main) ── picks a free port + session token ──▶ Quarkus backend (127.0.0.1) ──▶ embedded PostgreSQL
     │                                                        │
     └─ window: Angular UI ── REST + token ───────────────────┤
                                                              ├─ ingestion: folder / zip (safe extraction)
                                                              ├─ modules: Build Integrity, Input / Sequence (engine adapters)
                                                              │     └─ deterministic rules → findings (code + parameters)
                                                              └─ AiAnalysisService ──▶ your OpenAI-compatible API (optional)
```

- The renderer is isolated (`contextIsolation`, `sandbox`, no Node integration, strict CSP) and loads only local files.
- Findings are stored with a code and parameters; the interface turns them into text in the chosen language.

## Development

The project is built by coding agents coordinated in waves, with a human approving each wave. The rules are in [AGENTS.md](AGENTS.md); decisions in [DECISIONS.md](DECISIONS.md); the testing programme, with an 80% coverage gate of lines, methods and classes, in [docs/testing.md](docs/testing.md). To contribute, read [CONTRIBUTING.md](CONTRIBUTING.md). To report a vulnerability, see [SECURITY.md](SECURITY.md).

## Project layout

```text
backend/    Quarkus: REST API, ingestion, analyzer modules, AI client, migrations
frontend/   Angular: screens, i18n locale files, Tailwind theme
desktop/    Electron: shell, backend and database lifecycle, packaging
infra/      Docker Compose, Makefile targets, CI workflows, sample builds
docs/       specification, contracts (API, module interface, formats, i18n), testing
logos/      brand assets
```

## License

[MIT](LICENSE) © 2026 TRENTIN SOLUCOES EM SOFTWARE LTDA - ME.
