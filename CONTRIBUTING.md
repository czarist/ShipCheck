# Contributing to ShipCheck

Thanks for helping indie developers ship better builds. ShipCheck is free and MIT-licensed; contributions are accepted under the same license.

## Before you start

- Read `docs/SPEC.md`, `ROADMAP.md` and `AGENTS.md` (the rules there apply to human contributors too).
- For anything bigger than a small fix, open an issue first so the design can be agreed.
- Security problems: do not open an issue; follow `SECURITY.md`.

## Development

Everything runs in Docker: you only need Docker, Docker Compose, git and GNU make 4.2 or newer (it runs the root `Makefile`). Do not install the JDK, Maven, Node or Electron on your machine for this project.

The repository has one folder per area (`backend/`, `frontend/`, `desktop/`, `infra/`, `exporters/`). The `make` targets are listed in `AGENTS.md` and `docs/testing.md`.

## Pull requests

- One topic per pull request, on a branch from `main`.
- Tests for every behavior change, in the layers it touches (`docs/testing.md`); coverage stays at or above 80%. A bug fix includes a regression test named after the bug.
- No user-facing text in code: add i18n keys in every shipped language (`frontend/src/locales/index.json`; `docs/i18n.md`). New languages are welcome as separate pull requests.
- Add a line to `CHANGELOG.md` under `[Unreleased]`.
- New dependencies must be compatible with MIT: no GPL or AGPL. Regenerate `THIRD_PARTY_NOTICES.md` with `make notices` when a lockfile changes.
- Code, identifiers, commits and docs in English. Commit messages: short imperative summary.
- Never commit API keys, `.env` files or personal data.

## Adding an analyzer module or engine adapter

Modules and engine adapters plug into the interface in `docs/module-interface.md`. Every rule must be deterministic and work with AI turned off; AI only explains findings in natural language.
