# infra (lane X)

Docker Compose, the root `Makefile`, CI workflows and the license tooling. Everything runs in Docker; the host needs Docker, Compose, git and GNU make 4.2 or newer.

## Targets owned here

| Target | What it does |
| --- | --- |
| `make check-infra` | `check-version`, `check-compose`, `lint-workflows`, `test-infra`; what `.github/workflows/infra.yml` runs |
| `make test-infra` | `test-infra-python` (unit tests of `infra/scripts/licenses.py`, the structure rules for `.github/workflows` and the isolation of `infra-tools` in `docker-compose.yml`, all in Docker) and `test-infra-probe` (the inventory probe against throwaway layouts, with GNU make) |
| `make lint-workflows` | `actionlint` (Docker) on every workflow |
| `make inventory` | Collects each lane's dependency inventory into `infra/inventory/<lane>.tsv` (ignored by git); defined in `infra/license.mk` |
| `make license-check` | Fails on GPL/AGPL and on any license that is not permissive or approved (policy below) |
| `make notices` | Regenerates `THIRD_PARTY_NOTICES.md` from the inventories (deterministic, LF) |
| `make notices-check` | Fails when the committed `THIRD_PARTY_NOTICES.md` is stale |
| `make info` | Versions of the host tools (CI prints them first) |

`make test` runs `check-infra` and every lane's `test-<lane>`; `make test-all` adds `license-check` and `notices-check`.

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

## Tooling container

`infra-tools` (Compose, profile `tools`) is `python:3.15.3-alpine3.25` running standard-library Python: no network, no capabilities, `no-new-privileges`, read-only root and mounts, a small tmpfs `/tmp`, user 65534 (tested by `infra/tests/test_compose.py`). It never writes to the repository: `make notices` redirects its stdout after a validation pass, so a malformed inventory cannot truncate the committed file. In any other failure git restores `THIRD_PARTY_NOTICES.md`.

## CI

| Workflow | Runs | Triggers on changes to |
| --- | --- | --- |
| `backend.yml` | `make test-backend` | `backend/`, the contracts it consumes (`docs/api.md`, `docs/api.openapi.yaml`, `docs/module-interface.md`, `docs/manifest.md`, `docs/input-sequence.md`, `docs/desktop.md`, `docs/i18n.md`), the shared files below, itself |
| `frontend.yml` | `make test-frontend` | `frontend/`, `logos/`, `docs/api.md`, `docs/api.openapi.yaml`, `docs/i18n.md`, `docs/input-sequence.md`, `docs/desktop.md`, the shared files, itself |
| `desktop.yml` | `make test-desktop` | `desktop/`, `frontend/` (build and locale files), `logos/`, `docs/desktop.md`, `docs/api.md`, `docs/api.openapi.yaml`, `docs/i18n.md`, the shared files, itself |
| `infra.yml` | `make -k check-infra` | `.github/`, `infra/`, the shared files |
| `licenses.yml` | `make -k license-check notices-check` | lockfiles and lane Makefiles, `THIRD_PARTY_NOTICES.md`, `DECISIONS.md`, `infra/`, the shared files, itself |

Shared files: `VERSION`, `Makefile`, `docker-compose*.yml`, `.env.example`. `make test-infra` fails if a lane workflow loses one of the paths it needs (`infra/tests/test_workflows.py`), so extend that list together with the workflow.

All run on `ubuntu-24.04` with `permissions: contents: read`, one concurrency group per workflow and ref (a new push cancels the older run), `timeout-minutes` on every job, no secrets, and `actions/checkout` pinned by commit SHA with `persist-credentials: false`. They run on pushes to `main` and `dev`, on pull requests and by hand. Path filters are not evaluated for tag pushes, so a `v<version>` tag runs every workflow: that is the full gate. Releases are the X4 workflow, not these. `make test-infra` enforces these rules on every workflow.

To bump an action: read the new tag's commit SHA from the action's repository (`git ls-remote --tags https://github.com/<owner>/<repo>`; for an annotated tag use the `^{}` line), replace the SHA and the `# vX.Y.Z` comment, update `docs/testing.md` "Tools", and run `make check-infra`.
