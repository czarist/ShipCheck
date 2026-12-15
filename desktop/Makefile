# Desktop lane (D1). Called by the root Makefile as `make -C desktop <target>`
# (DECISIONS.md #21, #24); everything runs in Docker through desktop/docker-compose.yml.
#
#   test      typecheck, build, unit tests with the coverage gate, Electron tests under Xvfb
#   version   propagate SHIPCHECK_VERSION (the root `make version` passes it)
#   licenses  the shipped dependency inventory on stdout (infra/README.md)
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

.PHONY: test test-unit test-functional typecheck build image renderer run-tests run-unit run-functional lock version licenses down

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
