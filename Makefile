# ShipCheck root Makefile. Everything runs in Docker; the host needs only
# Docker, Docker Compose, git and GNU make. Recipes are plain commands so they
# run under sh (Linux, GitHub runner) and cmd.exe (GNU make on Windows) alike.

# Git Bash would rewrite container paths in arguments; harmless elsewhere.
export MSYS_NO_PATHCONV := 1

LANES := backend frontend desktop
ENV_FILE := $(if $(wildcard .env),.env,.env.example)
COMPOSE := docker compose --env-file $(ENV_FILE)

VER := $(strip $(file < VERSION))
VER_PARTS := $(subst ., ,$(VER))
# Leftover after deleting every digit; empty when all parts are numeric.
NON_DIGITS := $(strip $(foreach p,$(VER_PARTS),$(subst 0,,$(subst 1,,$(subst 2,,$(subst 3,,$(subst 4,,$(subst 5,,$(subst 6,,$(subst 7,,$(subst 8,,$(subst 9,,$(p)))))))))))))

.PHONY: help config lint-workflows check-compose test test-all ci-test \
        $(addprefix test-,$(LANES)) version check-version up down

help:
	@echo Targets: test test-all ci-test config lint-workflows version up down
	@echo Lane targets: test-backend test-frontend test-desktop delegate to the lane Makefile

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

# PostgreSQL (and everything else) must stay internal: no published host port.
check-compose: config
	$(if $(findstring published,$(shell $(COMPOSE) config)),$(error a Compose service publishes a host port),@echo compose ports: none published)

lint-workflows:
ifneq ($(wildcard .github/workflows),)
	@$(COMPOSE) --profile tools run --rm actionlint -color $(wildcard .github/workflows/*.yml .github/workflows/*.yaml)
	@echo actionlint: ok
else
	@echo actionlint: skipped, no .github/workflows yet
endif

test: check-compose lint-workflows $(addprefix test-,$(LANES))
test-all: test
ci-test:
	@$(MAKE) -k test-all

check-version:
	$(if $(filter 4,$(words $(VER_PARTS))),,$(error VERSION must be MAJOR.MINOR.PATCH.BUILD, got "$(VER)"))
	$(if $(NON_DIGITS),$(error VERSION parts must be numeric, got "$(VER)"),)

version: check-version
	@echo version: $(VER)
	@echo npm: $(word 1,$(VER_PARTS)).$(word 2,$(VER_PARTS)).$(word 3,$(VER_PARTS))
	@$(foreach l,$(LANES),$(if $(wildcard $(l)/Makefile),$(MAKE) -C $(l) version SHIPCHECK_VERSION=$(VER) &&) ) echo propagated to lanes that provide a Makefile

up:
	@$(COMPOSE) up -d --wait --wait-timeout 90 postgres

down:
	@$(COMPOSE) --profile tools down --remove-orphans
