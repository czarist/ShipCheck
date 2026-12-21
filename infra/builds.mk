# X24, X25: `make check-builds` - every service whose image is not one the project pulls (digest-pinned, or its repository
# on infra/pulled-images.txt), whatever the name, has a `build:` section in the merged definition of the Compose files it is used with (infra/scripts/check_builds.py). The bug it guards: E11, the
# `exporters-package-unity` service had `image: shipcheck-...` and no `build:`; it passed where the image already existed
# and failed on a cold runner. Included by the root Makefile; needs Docker Compose, writes nothing.
#
# Each GROUP is one set of files exactly as a Makefile of the repository merges them (the file list of that Makefile is
# the source of truth, quoted next to it below), rendered with every profile on. A Compose file that is in no group is
# an error here, so a new file cannot escape the check. site/ is out of scope and never listed or read.

# Rendered with fixed placeholders (infra/check-builds.env), never the developer's .env: the required variables
# (`${X:?}`) of the external and database files are missing on a runner that has none (found on GitHub, 9c002e1).
BUILD_COMPOSE := docker compose -p shipcheck --env-file infra/check-builds.env

BUILD_GROUPS := stack backend frontend desktop exporters e2e e2e-mcp

# The integrated stack: STACK_FILES of the root Makefile, then the overrides `make up EXTERNAL=1 E2E_DB=1` merges.
BUILD_FILES_stack := $(STACK_FILES) -f docker-compose.external.yml -f infra/e2e/docker-compose.db.yml
# backend/Makefile, frontend/Makefile (they merge the root file), desktop/Makefile (renderer, external and package
# overrides), exporters/Makefile, infra/e2e.mk.
BUILD_FILES_backend := -f docker-compose.yml -f backend/docker-compose.backend.yml
BUILD_FILES_frontend := -f docker-compose.yml -f frontend/docker-compose.yml
BUILD_FILES_desktop := -f desktop/docker-compose.yml -f desktop/docker-compose.renderer.yml -f desktop/docker-compose.external.yml -f desktop/docker-compose.package.yml
BUILD_FILES_exporters := -f exporters/docker-compose.exporters.yml
BUILD_FILES_e2e := -f infra/e2e/docker-compose.yml
BUILD_FILES_e2e-mcp := -f infra/e2e/docker-compose.mcp.yml

BUILD_COVERED := $(patsubst -f,,$(foreach g,$(BUILD_GROUPS),$(BUILD_FILES_$(g))))
BUILD_ALL := $(filter-out site/%,$(wildcard docker-compose*.yml docker-compose*.yaml */docker-compose*.yml */docker-compose*.yaml */*/docker-compose*.yml */*/docker-compose*.yaml))
BUILD_UNCOVERED := $(filter-out $(BUILD_COVERED),$(BUILD_ALL))

.PHONY: check-builds check-builds-list check-builds-selftest $(addprefix check-builds-,$(BUILD_GROUPS))

check-builds: $(addprefix check-builds-,$(BUILD_GROUPS)) check-builds-list
	$(if $(BUILD_UNCOVERED),$(error check-builds: Compose file(s) in no group of infra/builds.mk: $(BUILD_UNCOVERED)))

# The root file's own services are in the `stack` group; the rest of the groups are the lane files.
$(addprefix check-builds-,$(BUILD_GROUPS)): check-builds-%:
	@$(BUILD_COMPOSE) --profile "*" $(BUILD_FILES_$*) config --format json | $(TOOLS) /repo/infra/scripts/check_builds.py $*

# X25: the list cannot go stale: every entry of infra/pulled-images.txt is the repository of some service of some group.
check-builds-list:
	@{ $(foreach g,$(BUILD_GROUPS),$(BUILD_COMPOSE) --profile "*" $(BUILD_FILES_$(g)) config --format json;) } | $(TOOLS) /repo/infra/scripts/check_builds.py --stale

# Proof that the check can fail on the real files: an override that adds a `shipcheck-*` service and one under another name
# (X25), both without `build:`, to the stack must be refused, naming both, and the real stack must pass. The override is a throwaway file in infra/reports.
BUILD_INJECT := infra/reports/builds-injected.yml
check-builds-selftest:
	@mkdir -p infra/reports
	@printf "services:\n  injected-without-build:\n    image: shipcheck-injected:1\n  injected-renamed-without-build:\n    image: acme-injected/tools:1\n" > $(BUILD_INJECT)
	@$(BUILD_COMPOSE) --profile "*" $(BUILD_FILES_stack) -f $(BUILD_INJECT) config --format json | $(TOOLS) /repo/infra/scripts/check_builds.py injected 2> infra/reports/builds-injected.err; \
	  code=$$?; rm -f $(BUILD_INJECT); \
	  if [ $$code -ne 1 ] || ! grep -q "injected-without-build" infra/reports/builds-injected.err || ! grep -q "injected-renamed-without-build" infra/reports/builds-injected.err; then echo "check-builds-selftest: the injected service was NOT refused (exit $$code)"; cat infra/reports/builds-injected.err; rm -f infra/reports/builds-injected.err; exit 1; fi; \
	  rm -f infra/reports/builds-injected.err; \
	  env -u SHIPCHECK_SESSION_TOKEN -u POSTGRES_PASSWORD $(BUILD_COMPOSE) --profile "*" $(BUILD_FILES_desktop) config --format json | $(TOOLS) /repo/infra/scripts/check_builds.py no-env > /dev/null \
	  || { echo "check-builds-selftest: the desktop group needs a variable the placeholder file does not give"; exit 1; }; \
	  echo "check-builds-selftest: ok, services without build: (shipcheck-* or any other name) are refused and named; renders with no token in the environment"
