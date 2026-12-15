# ShipCheck root Makefile. Everything runs in Docker; the host needs only
# Docker, Docker Compose, git and GNU make. Recipes are plain commands so they
# run under sh (Linux, GitHub runner) and cmd.exe (GNU make on Windows) alike.

# Git Bash would rewrite container paths in arguments; harmless elsewhere.
export MSYS_NO_PATHCONV := 1

LANES := backend frontend desktop
ENV_FILE := $(if $(wildcard .env),.env,.env.example)
# -p wins over COMPOSE_PROJECT_NAME (environment or .env), so `make down`
# (--remove-orphans) can never be redirected onto another project.
COMPOSE := docker compose -p shipcheck --env-file $(ENV_FILE)

# VERSION must be MAJOR.MINOR.PATCH.BUILD: exactly four numbers joined by dots,
# no leading zeros, no whitespace. Only make functions, so sh and cmd.exe agree.
VER := $(file < VERSION)
# Dots become separate words, so empty parts (leading, trailing or doubled dot)
# show up as a wrong count of numbers or dots.
VER_TOK := $(subst ., . ,$(VER))
VER_PARTS := $(filter-out .,$(VER_TOK))
VER_DOTS := $(filter .,$(VER_TOK))
# '@' marks both ends so empty or blank values stay visible. After deleting the
# dots and digits only '@@' may remain; anything else (letters, space, tab) is junk.
VER_JUNK := $(filter-out @@,$(subst 0,,$(subst 1,,$(subst 2,,$(subst 3,,$(subst 4,,$(subst 5,,$(subst 6,,$(subst 7,,$(subst 8,,$(subst 9,,$(subst .,,@$(VER)@))))))))))))
# Parts starting with 0 other than a lone 0.
VER_ZEROS := $(filter-out 0,$(filter 0%,$(VER_PARTS)))
# Lanes that provide <lane>/Makefile.
PLUGGED := $(strip $(foreach l,$(LANES),$(if $(wildcard $(l)/Makefile),$(l))))
WORKFLOWS := $(wildcard .github/workflows/*.yml .github/workflows/*.yaml)

.PHONY: help info config lint-workflows check-compose check-infra test-infra \
        test test-all ci-test $(addprefix test-,$(LANES)) version check-version up down \
        test-infra-python test-infra-probe license-check notices notices-check

help:
	@echo Targets: test test-all ci-test check-infra test-infra config lint-workflows version info up down
	@echo Licenses: license-check notices notices-check inventory
	@echo Lane targets: test-backend test-frontend test-desktop delegate to the lane Makefile

# Versions of the host tools; CI prints them first so a runner change is visible in the log.
info:
	@docker --version
	@docker compose version
	@$(MAKE) --version
	@git --version

# A lane plugs in by providing <lane>/Makefile with a `test` target (and a
# `version` target taking SHIPCHECK_VERSION=). Missing lane Makefile: skipped.
define LANE_RULE
test-$(1):
ifneq ($(wildcard $(1)/Makefile),)
	@$$(MAKE) -C $(1) test
else
	@echo test-$(1): skipped, $(1)/Makefile not present yet
endif
endef
$(foreach l,$(LANES),$(eval $(call LANE_RULE,$(l))))

config:
	@$(COMPOSE) config --quiet
	@echo compose config: ok

# PostgreSQL must stay internal: no `ports:` key at all (this also catches a
# random host port such as "5432" and "127.0.0.1:5432:5432") and no host
# networking. Only the postgres service is rendered and checked; other services
# (backend 8080, frontend 4200) may publish ports. If postgres is renamed or
# removed, the render is empty and the check fails instead of passing vacuously.
check-compose: config
	$(eval CFG := $(shell $(COMPOSE) config postgres))
	$(if $(findstring postgres:,$(CFG)),,$(error compose config postgres rendered nothing: was the service renamed or removed?))
	$(if $(or $(findstring published,$(CFG)),$(findstring ports:,$(CFG)),$(findstring network_mode: host,$(CFG))),$(error the postgres service has a ports: key or network_mode: host, which would expose it on the host),@echo compose ports: none published)

lint-workflows:
ifneq ($(WORKFLOWS),)
	@$(COMPOSE) --profile tools run --rm actionlint -color $(WORKFLOWS)
	@echo actionlint: ok
else
	@echo actionlint: skipped, no .github/workflows yet
endif

# Everything the infra lane owns: VERSION, Compose rules, actionlint, tooling tests.
check-infra: check-version check-compose lint-workflows test-infra

test: check-infra $(addprefix test-,$(LANES))
test-all: test license-check notices-check
ci-test:
	@$(MAKE) -k test-all

# --- X1: tooling image, tests, license check and third-party notices -----------
# infra-tools is a Python container (standard library only, no network, read-only
# mounts) that runs infra/scripts/licenses.py and the tests in infra/tests.
# infra/license.mk collects each lane's dependency inventory (`make inventory`), failing
# closed for a lane that has dependencies but no `licenses` target.
include infra/license.mk
TOOLS := $(COMPOSE) --profile tools run --rm -T infra-tools
LICENSES_PY := /repo/infra/scripts/licenses.py
LICENSE_ARGS := --inventory $(INVENTORY) --decisions DECISIONS.md
NOTICES := THIRD_PARTY_NOTICES.md

# Python tests in the tools container, then the tests of the inventory probe, which drive
# infra/license.mk against the throwaway layouts in infra/tests/probe/cases with GNU make.
test-infra: test-infra-python test-infra-probe

test-infra-python:
	@$(TOOLS) -m unittest discover -s /repo/infra/tests

test-infra-probe:
	@$(MAKE) -s --no-print-directory -C infra/tests/probe

license-check: inventory
	@$(TOOLS) $(LICENSES_PY) check $(LICENSE_ARGS) --lanes $(LANES)

# The notices file is mounted into the tools container, so it must exist; a missing one
# is bootstrapped. A malformed inventory is caught by the validation pass before the
# output file is touched, so it cannot truncate the committed file; git restores it in
# any other failure.
notices: inventory
	$(if $(wildcard $(NOTICES)),,$(file > $(NOTICES),$(HASH) bootstrap))
	@$(TOOLS) $(LICENSES_PY) notices --validate $(LICENSE_ARGS) --lanes $(LANES)
	@$(TOOLS) $(LICENSES_PY) notices $(LICENSE_ARGS) --lanes $(LANES) > $(NOTICES)
	@echo notices: $(NOTICES) regenerated

notices-check: inventory
	@$(TOOLS) $(LICENSES_PY) notices-check $(LICENSE_ARGS) --notices $(NOTICES) --lanes $(LANES)

check-version:
	$(if $(or $(VER_JUNK),$(filter-out 4,$(words $(VER_PARTS))),$(filter-out 3,$(words $(VER_DOTS))),$(VER_ZEROS)),$(error VERSION must be MAJOR.MINOR.PATCH.BUILD: four numbers joined by dots and no leading zeros, got "$(VER)"))

version: check-version
	@echo version: $(VER)
	@echo npm: $(word 1,$(VER_PARTS)).$(word 2,$(VER_PARTS)).$(word 3,$(VER_PARTS))
	@$(foreach l,$(PLUGGED),$(MAKE) -C $(l) version SHIPCHECK_VERSION=$(VER) &&) echo $(if $(PLUGGED),propagated to: $(PLUGGED),no lane provides a Makefile yet so nothing was propagated)

up:
	@$(COMPOSE) up -d --wait --wait-timeout 90 postgres

down:
	@$(COMPOSE) --profile tools down --remove-orphans
