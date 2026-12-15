# Frontend lane (F1). Called by the root Makefile as `make -C frontend <target>` (DECISIONS.md #21);
# everything runs in Docker through frontend/docker-compose.yml merged with the root Compose file.
#
#   test      format, typecheck, unit tests, i18n check, production build, browser tests, coverage gate
#   build     production build into dist/shipcheck/browser (what the desktop shell loads, docs/desktop.md 5.6)
#   version   propagate SHIPCHECK_VERSION (the root `make version` passes it)
#   licenses  the shipped dependency inventory on stdout (infra/README.md)
#   dev       Angular dev server on 127.0.0.1:4200 with the /api proxy (see README.md)
#   image     build the toolchain image once; shell, lock, down: see below
#
# Recipes are plain commands so they run under sh and cmd.exe alike.

# Git Bash would rewrite container paths in arguments; harmless elsewhere.
export MSYS_NO_PATHCONV := 1

# The container runs as the host user, so files it writes in frontend/ (dist, coverage, lockfile) are not root-owned.
FRONTEND_UID := $(or $(shell id -u 2>/dev/null),1000)
FRONTEND_GID := $(or $(shell id -g 2>/dev/null),1000)
export FRONTEND_UID FRONTEND_GID

# Same environment file as the root Makefile: .env when present, .env.example otherwise.
ENV_FILE := $(if $(wildcard ../.env),../.env,../.env.example)
COMPOSE := docker compose -p shipcheck --project-directory .. --env-file $(ENV_FILE) -f ../docker-compose.yml -f docker-compose.yml
# No TTY (CI), remove the container afterwards; Docker's own progress goes to stderr.
RUN := $(COMPOSE) run --rm -T --quiet-pull --quiet-build
# For commands that need no node_modules (version, inventory): skip the install check of scripts/run.sh.
RUN_BARE := $(RUN) --no-deps -e SHIPCHECK_SKIP_INSTALL=1

.PHONY: test build version licenses dev image shell lock down

test:
	@$(RUN) frontend-tools sh scripts/test-all.sh

build:
	@$(RUN) frontend-tools npm run build

# Builds the toolchain image (Node, Chromium for Playwright); needed once, and again when the Dockerfile changes.
image:
	@$(COMPOSE) build frontend-tools

dev:
	@$(COMPOSE) --profile dev up frontend-dev

shell:
	@$(COMPOSE) run --rm frontend-tools sh

# Regenerates package-lock.json from package.json (needs the npm registry; writes the lane folder).
lock:
	@$(RUN) frontend-tools npm install --package-lock-only --ignore-scripts

# Only this lane's services: the root `make down` stops the whole project (PostgreSQL and the other lanes included).
down:
	@$(COMPOSE) --profile tools --profile dev rm --stop --force frontend-tools frontend-dev

# --- version and licenses --------------------------------------------------------------------

version:
ifeq ($(SHIPCHECK_VERSION),)
	$(error SHIPCHECK_VERSION is not set; run `make version` at the repository root)
else
	@$(RUN_BARE) frontend-tools node scripts/set-version.ts $(SHIPCHECK_VERSION)
endif

# stdout is the inventory and nothing else (progress and Docker output go to stderr).
licenses:
	@$(RUN_BARE) frontend-tools node scripts/inventory.ts
