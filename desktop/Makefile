# Desktop lane (D1). Called by the root Makefile as `make -C desktop <target>`
# (DECISIONS.md #21, #24); everything runs in Docker through desktop/docker-compose.yml.
#
#   test      typecheck, build, unit tests with the coverage gate, Electron tests under Xvfb
#   version   propagate SHIPCHECK_VERSION (the root `make version` passes it)
#   licenses  the shipped dependency inventory on stdout (infra/README.md)
#   external  the headless `external` entry for the integrated stack (docs/desktop.md, desktop/README.md)
#   package*  the installers: AppImage, deb and NSIS (task D3, docs/desktop.md section 14; targets below)
#
# Recipes are plain commands so they run under sh and cmd.exe alike.

# Git Bash would rewrite container paths in arguments; harmless elsewhere.
export MSYS_NO_PATHCONV := 1

FRONTEND_BUILD_DIR := ../frontend/dist/shipcheck/browser

# `docker compose run` flags: no TTY (CI), remove the container, no progress noise on stdout.
RUN := run --rm -T --quiet-pull --quiet-build
BASE := docker compose -p shipcheck -f docker-compose.yml
# The frontend production build is mounted only when it exists (docker-compose.renderer.yml).
COMPOSE := $(BASE)$(if $(wildcard $(FRONTEND_BUILD_DIR)/index.html), -f docker-compose.renderer.yml)

# Is there a `build` target in frontend/Makefile? Same probe as infra/license.mk: `make -q` runs
# no recipe, prints nothing when the target exists and "No rule to make target" when it does not.
FRONTEND_MAKEFILE := $(wildcard ../frontend/Makefile)
FRONTEND_PROBE := $(if $(FRONTEND_MAKEFILE),$(shell $(MAKE) -s --no-print-directory -C ../frontend -q build 2>&1))
FRONTEND_HAS_BUILD := $(if $(FRONTEND_MAKEFILE),$(if $(or $(findstring No rule to make target,$(FRONTEND_PROBE)),$(findstring ***,$(FRONTEND_PROBE))),,yes))

# When the frontend has a build target its production build is required, not optional: the test
# service learns it through SHIPCHECK_REQUIRE_FRONTEND_BUILD, and tests/functional/frontend-build.spec.ts
# then fails (instead of skipping) when the build was not mounted. Without a target the spec skips.
TEST_RUN := $(RUN)$(if $(filter yes,$(FRONTEND_HAS_BUILD)), -e SHIPCHECK_REQUIRE_FRONTEND_BUILD=1)

# The host user's uid and gid, so `make lock` leaves package-lock.json owned by the host user on a
# Linux host (a root-owned file would break the next `git` operation); same pattern as frontend/Makefile.
DESKTOP_UID := $(or $(shell id -u 2>/dev/null),1000)
DESKTOP_GID := $(or $(shell id -g 2>/dev/null),1000)
export DESKTOP_UID DESKTOP_GID

.PHONY: test test-unit test-functional typecheck build image renderer run-tests run-unit run-functional lock version licenses down external

# --- tests -----------------------------------------------------------------------------------

test: renderer
	@$(MAKE) --no-print-directory run-tests

# Re-invoked after `renderer` so the compose file list sees a build that was just made.
run-tests:
	@$(COMPOSE) $(TEST_RUN) desktop-test test

test-unit: renderer
	@$(MAKE) --no-print-directory run-unit

run-unit:
	@$(COMPOSE) $(RUN) desktop-test unit

test-functional: renderer
	@$(MAKE) --no-print-directory run-functional

run-functional:
	@$(COMPOSE) $(TEST_RUN) desktop-test functional

typecheck:
	@$(COMPOSE) $(RUN) desktop-test typecheck

build:
	@$(COMPOSE) $(RUN) desktop-test build

# Builds frontend/dist/shipcheck/browser/ through `make -C frontend build` (DECISIONS.md #25 point 4).
# The test container mounts it read-only (docker-compose.renderer.yml) and copies it inside the
# container; nothing is written into this folder. The host copy into the git-ignored desktop/renderer
# belongs to D3 packaging. Until frontend/Makefile defines `build`, the step is skipped and the tests
# use the built-in fixture renderer (docs/desktop.md, "Staging and task scope").
renderer:
ifeq ($(FRONTEND_HAS_BUILD),yes)
	@$(MAKE) -C ../frontend build
else
	@echo renderer: skipped, frontend/Makefile has no usable build target yet: the tests use the built-in fixture renderer
endif

# Builds the test image; needed once, and again when package.json or package-lock.json change.
image:
	@$(BASE) build desktop-test

# Regenerates package-lock.json from package.json (needs the npm registry; writes the lane folder).
lock:
	@$(BASE) $(RUN) desktop-lock

down:
	@$(BASE) down

# --- the headless `external` entry (task D2b) ------------------------------------------------

# The real Electron app, under Xvfb, against the backend of the integrated stack (X2). It joins the
# stack's network (`<project>_default`) and publishes nothing; exit 0 only when the shell reached
# `ready` and the real page's own GET /api/v1/health from app://shipcheck got 200. Needs:
#   SHIPCHECK_SESSION_TOKEN          the token the backend runs with (from the environment, never printed)
#   SHIPCHECK_DESKTOP_BACKEND_URL    default http://backend:8080
#   SHIPCHECK_EXTERNAL_PROJECT       the Compose project of the stack, default shipcheck
#   SHIPCHECK_EXTERNAL_NETWORK       the network to join, default <project>_default
#   the frontend production build    `make -C frontend build` (or `make -C desktop renderer`)
# make reports every failure of the run as exit status 2; the code of the check (desktop/README.md)
# is on its last line of output ("Error N") and is the container's exit code when the service is run
# directly. Recipes are expanded when they run, so the checks below cost nothing for other targets.
EXTERNAL_PROJECT := $(or $(SHIPCHECK_EXTERNAL_PROJECT),shipcheck)
EXTERNAL_NETWORK := $(or $(SHIPCHECK_EXTERNAL_NETWORK),$(EXTERNAL_PROJECT)_default)
export SHIPCHECK_EXTERNAL_NETWORK := $(EXTERNAL_NETWORK)
EXTERNAL_COMPOSE := docker compose -p $(EXTERNAL_PROJECT) -f docker-compose.yml -f docker-compose.external.yml

external:
	$(if $(SHIPCHECK_SESSION_TOKEN),,$(error external: SHIPCHECK_SESSION_TOKEN is not set. Export the token of .env that the backend runs with))
	$(if $(wildcard $(FRONTEND_BUILD_DIR)/index.html),,$(error external: the frontend production build is missing. Run make -C frontend build first))
	$(if $(filter $(EXTERNAL_NETWORK),$(shell docker network ls --filter name=$(EXTERNAL_NETWORK) --format {{.Name}})),,$(error external: the Docker network $(EXTERNAL_NETWORK) does not exist. Start the integrated stack first or set SHIPCHECK_EXTERNAL_PROJECT or SHIPCHECK_EXTERNAL_NETWORK))
	@$(EXTERNAL_COMPOSE) $(RUN) desktop-external

# --- version and licenses --------------------------------------------------------------------

version:
ifeq ($(SHIPCHECK_VERSION),)
	$(error SHIPCHECK_VERSION is not set; run `make version` at the repository root)
else
	@$(BASE) $(RUN) desktop-version $(SHIPCHECK_VERSION)
endif

# stdout is the inventory and nothing else (progress and Docker output go to stderr).
licenses:
	@$(BASE) $(RUN) --no-deps desktop-tools

# --- the installers (task D3) ----------------------------------------------------------------
#
#   package-image    build the packaging image (electron-builder, Wine, xz, objdump) and the backend image
#   package-linux    AppImage and deb into release/ (with the SHA-256 sums)
#   package-windows  the NSIS installer into release/ (unsigned; built with Wine's rcedit; run once by hand on Windows 11, desktop/scripts/smoke-windows.ps1)
#   package          both, and release/SHA256SUMS.txt for every installer
#   package-check    content checks of release/ (layout, asar, fuses, versions, licenses, checksums)
#   package-smoke    starts the Linux packages under Xvfb with the real backend and PostgreSQL
#   package-test     package-check and package-smoke
#   package-clean    remove build/ and release/ (the tool downloads in build/cache go too)
#
# The staged inputs (the backend's fast-jar, the two jlink'd runtimes, the PostgreSQL binaries, the
# frontend build, the legal files, the icon) are made once and reused; their versions and SHA-256 sums
# are in packaging/versions.json. Everything runs in Docker as the host user; the frontend production
# build comes from `make -C frontend build`. docs/desktop.md section 14 describes the whole chain.
PKG := docker compose -p shipcheck --profile package -f docker-compose.yml -f docker-compose.package.yml
PKGRUN := $(PKG) run --rm -T --quiet-pull

.PHONY: package-image package-test-image package-init package-stage package-linux package-windows package package-check package-smoke package-test package-clean

package-test-image:
	@$(PKG) build pkg-test

package-image:
	@$(PKG) build pkg-stage pkg-backend

package-init:
	@$(PKGRUN) pkg-stage init

# The backend image is built here, from the current backend/ (D10): `run` alone would reuse a stale image
# (a local 0.3.0.0 installer once shipped a 0.1.0.0 jar). A cached no-op when the context is unchanged.
package-stage: renderer package-init
	@$(PKGRUN) pkg-stage fetch
	@$(PKG) build pkg-backend
	@$(PKGRUN) pkg-backend
	@$(PKGRUN) pkg-jre
	@$(PKGRUN) pkg-stage postgres
	@$(PKGRUN) pkg-stage renderer
	@$(PKGRUN) pkg-stage legal
	@$(PKGRUN) pkg-stage icon

package-linux: package-stage
	@$(PKGRUN) pkg-build linux

package-windows: package-stage
	@$(PKGRUN) pkg-build windows

package: package-linux package-windows

# The test image is built here (a cached no-op when it exists): a clean runner has none and the
# service has no registry to pull it from (D3c).
package-check: package-test-image
	@$(PKGRUN) pkg-test check

package-smoke: package-test-image
	@$(PKGRUN) pkg-test smoke unpacked
	@$(PKGRUN) pkg-test smoke appimage
	@$(PKGRUN) pkg-test smoke deb

package-test: package-check package-smoke

package-clean:
	@$(PKGRUN) --entrypoint node pkg-stage -e "for (const d of ['build','release']) require('fs').rmSync(d, {recursive:true, force:true})"
