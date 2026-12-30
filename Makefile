# ShipCheck root Makefile. Everything runs in Docker; the host needs only
# Docker, Docker Compose, git and GNU make. Recipes are plain commands so they
# run under sh (Linux, GitHub runner) and cmd.exe (GNU make on Windows) alike;
# the exception is `make env`, which needs sh (umask, mv).

# Git Bash would rewrite container paths in arguments; harmless elsewhere.
export MSYS_NO_PATHCONV := 1

LANES := backend frontend desktop exporters
ENV_FILE := $(if $(wildcard .env),.env,.env.example)
# -p wins over COMPOSE_PROJECT_NAME (environment or .env), so `make down`
# can never be redirected onto another project.
COMPOSE := docker compose -p shipcheck --env-file $(ENV_FILE)
# A tool run with only the root file (preflight, tests) would warn about the containers of the lane
# services of the same project ("orphans"); they are not, and nothing here removes them (see `down`).
export COMPOSE_IGNORE_ORPHANS := true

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

.PHONY: help info config lint-workflows check-compose check-stack check-infra test-infra \
        test test-all ci-test $(addprefix test-,$(LANES)) version check-version up down smoke \
        preflight port-check-backend port-check-frontend up-run up-failed \
        smoke-checks smoke-build-integrity smoke-performance-budget smoke-audio-cues smoke-ui-contrast smoke-layout-stress smoke-session-stability smoke-ports smoke-logs e2e e2e-image samples-export env check-stack-external release-check release-build release-windows release-notes release-published release-exporters \
        test-infra-python test-infra-probe test-infra-stack test-infra-security license-check notices notices-check

help:
	@echo Targets: test test-all ci-test check-infra test-infra config lint-workflows version info
	@echo Integrated environment: env up smoke down - the dev server is included, FRONTEND=0 for the backend only
	@echo Electron external run: frontend-build desktop-image, then make up smoke smoke-external EXTERNAL=1
	@echo Exporter round trip: smoke-exporters, the Godot 4, Godot 3, scripted Unreal, Ren'Py, MonoGame and FNA fixtures of lane E through the real backend (exporters-fixture, exporters-import, exporters-check, each also as -godot3, -unreal, -renpy, -monogame and -fna)
	@echo Sample builds and Input Sequence recordings: samples samples-verify samples-clean, generated into the Docker volume samples and never committed. samples-export DEST=folder copies them to the host
	@echo End to end: e2e, the real Electron app drives every screen against the real backend. make env samples frontend-build desktop-image, then make up EXTERNAL=1, then make e2e. E2E_SLOWMO=0 skips the pauses of the video
	@echo Release: release-check release-build release-exporters release-notes - what .github/workflows/release.yml runs for a v-tag, never run it to publish
	@echo Licenses: license-check notices notices-check inventory
	@echo Security scanners: security security-selftest - LANES=frontend narrows the run, SECURITY_FAIL_ON=high|medium|low|critical sets the threshold
	@echo CI cache: cache-maven-restore cache-maven-save - the backend Maven volume as infra/reports/m2-cache/m2.tar, for actions/cache
	@echo CI cache of docker build: cache-buildkit-seed cache-buildkit-save - the BuildKit Maven mount of backend/Dockerfile as infra/reports/m2-buildkit-cache/m2.tar
	@echo Lane targets: test-backend test-frontend test-desktop test-exporters delegate to the lane Makefile
	@echo Exporter CI jobs: test-exporters-godot test-exporters-unity-unreal test-exporters-renpy test-exporters-monogame-fna - together the parts of test-exporters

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
check-infra: check-version check-compose check-stack check-stack-external check-builds check-builds-selftest lint-workflows test-infra

test: check-infra $(addprefix test-,$(LANES))

# X30: `make test-exporters` in four parts, one per job of .github/workflows/exporters.yml. Together they call every
# prerequisite of `test` in exporters/Makefile exactly once (infra/tests/test_workflows.py); -k so a red tree does not
# hide the next one of the same job.
.PHONY: test-exporters-godot test-exporters-unity-unreal test-exporters-renpy test-exporters-monogame-fna
test-exporters-godot:
	@$(MAKE) -k --no-print-directory -C exporters check-compose check-help test-godot test-godot3
test-exporters-unity-unreal:
	@$(MAKE) -k --no-print-directory -C exporters test-unity test-unreal
test-exporters-renpy:
	@$(MAKE) -k --no-print-directory -C exporters test-renpy
test-exporters-monogame-fna:
	@$(MAKE) -k --no-print-directory -C exporters test-monogame test-fna

test-all: test license-check notices-check security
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
test-infra: test-infra-python test-infra-probe test-infra-stack test-infra-security

test-infra-python:
	@$(TOOLS) -m unittest discover -s /repo/infra/tests

test-infra-probe:
	@$(MAKE) -s --no-print-directory -C infra/tests/probe

# The wiring of `make up` (preflight first, nothing started on a bad environment) and the negative
# cases of the integrated environment, driven through this Makefile (infra/tests/stack/Makefile).
test-infra-stack:
	@$(MAKE) -s --no-print-directory -C infra/tests/stack

# The wiring of the security scanners (which lanes are scanned, which are an error, in which order), driven
# against throwaway layouts through infra/security.mk (infra/tests/security/Makefile).
test-infra-security:
	@$(MAKE) -s --no-print-directory -C infra/tests/security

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

# --- X2: the integrated environment --------------------------------------------------------------
# `make up`    PostgreSQL (internal only), the dev backend (published as 127.0.0.1:$BACKEND_PORT only) and, by
#              default, the Angular dev server (127.0.0.1:$FRONTEND_PORT; its proxy adds the token);
#              `make up FRONTEND=0` (or no, false) starts the backend only
# `make smoke` `make up`, then the checks of infra/scripts/smoke.py, the Build Integrity flow of the sample builds and the
#              Performance Budget flow of the sample captures and the Audio Cues flow of the sample logs, the UI Contrast flow and the Layout Stress flow of the sample exports
#              (infra/scripts/smoke_bi.py, smoke_pb.py, smoke_ac.py, smoke_uc.py, smoke_ls.py, smoke_ss.py; `make samples` first), inside the project network; every check
#              runs to the end and the exit status is non-zero when any failed
# `make down`  removes the containers of postgres, backend and frontend-dev (stopped first); the network and
#              the volumes stay, never `-v`, never `--remove-orphans`. Lanes share this Compose project and its
#              postgres (`make test-backend` uses it), so do not run it while another lane's test runs.
# `make env`   writes a local .env: a full copy of .env.example with a generated session token.
# `make up EXTERNAL=1` (and smoke, down) adds docker-compose.external.yml for the Electron `external` run, see
#              infra/external.mk (`make smoke-external`).
# The stack is the root file, the lane files and docker-compose.integrated.yml; nothing here edits a lane.
FRONTEND ?= 1
FRONTEND_ON := $(filter-out 0 no false,$(strip $(FRONTEND)))
STACK_FILES := -f docker-compose.yml -f backend/docker-compose.backend.yml -f frontend/docker-compose.yml -f docker-compose.integrated.yml -f docker-compose.security.yml
# EXTERNAL=1 (or yes, true; the default is off) merges docker-compose.external.yml last: the backend then allows the
# origin app://shipcheck and the Host name backend too, which the Electron `external` run needs (make smoke-external,
# infra/external.mk). It is an override, not the default, so the dev stack accepts nothing it does not need.
EXTERNAL ?= 0
EXTERNAL_ON := $(filter 1 yes true,$(strip $(EXTERNAL)))
EXTERNAL_FILE := $(if $(EXTERNAL_ON), -f docker-compose.external.yml)
# E2E_DB=1 (or yes, true; the default is off) merges infra/e2e/docker-compose.db.yml last: a throwaway in-memory PostgreSQL
# (postgres-e2e) for the backend, so `make e2e` never depends on the developer database. `make up`, `make down` and `make e2e`
# must all be given it. STACK_EXTRA_FILES: any more Compose files to merge last, for a local need; the repository never sets it.
E2E_DB ?= 0
E2E_DB_ON := $(filter 1 yes true,$(strip $(E2E_DB)))
STACK_EXTRA_FILES ?=
EXTRA_FILES := $(if $(E2E_DB_ON), -f infra/e2e/docker-compose.db.yml)$(addprefix  -f ,$(STACK_EXTRA_FILES))
# Both profiles, so ps, logs and rm also see the dev server and the tool containers.
STACK := $(COMPOSE) --profile dev --profile tools $(STACK_FILES)$(EXTERNAL_FILE)$(EXTRA_FILES)
UP_SERVICES := $(if $(E2E_DB_ON),postgres-e2e,postgres) backend$(if $(FRONTEND_ON), frontend-dev)
# The first start of the dev server installs its npm dependencies and builds (minutes, network needed once).
UP_TIMEOUT := $(if $(FRONTEND_ON),600,120)
# What `make down` removes: the services `make up` starts, by name.
DOWN_SERVICES := backend frontend-dev $(if $(E2E_DB_ON),postgres-e2e,postgres)
SMOKE := $(STACK) run --rm -T infra-smoke
# The dev server is smoked when this run starts it or an earlier `make up` left one running in the project.
FRONTEND_UP = $(or $(FRONTEND_ON),$(shell $(STACK) ps -q frontend-dev))
PREFLIGHT := $(COMPOSE) --profile tools run --rm -T infra-preflight
PORT_PROBE := $(STACK) run --rm -T --service-ports

# The dev server container runs as the host user (like frontend/Makefile), so files it writes into frontend/
# are not root-owned. The dev proxy reaches the backend as `backend:8080`, so the backend must accept that
# Host (docs/api.md, dev profile only): the default lives in docker-compose.integrated.yml and is only set
# when the dev server is part of the run. An explicit SHIPCHECK_ALLOWED_HOSTS always wins.
ifneq ($(FRONTEND_ON),)
export FRONTEND_UID := $(or $(shell id -u 2>/dev/null),1000)
export FRONTEND_GID := $(or $(shell id -g 2>/dev/null),1000)
export STACK_ALLOWED_HOSTS := backend
endif

# Fails before anything is built or started: unset or malformed SHIPCHECK_SESSION_TOKEN, bad ports.
preflight:
	@$(PREFLIGHT) $(if $(FRONTEND_ON),--frontend)

# Asks Docker whether the host port is free by trying the binding the service will use; when it is not,
# the preflight tool says which variable to change. `make up` skips the probe for a service whose container
# is already running (its own port is of course taken). The probe runs after the preflight, so the ports are
# valid numbers when Compose loads the stack files.
PROBE_BACKEND = $(PORT_PROBE) infra-portprobe-backend || $(PREFLIGHT) --busy BACKEND_PORT
PROBE_FRONTEND = $(PORT_PROBE) infra-portprobe-frontend || $(PREFLIGHT) --busy FRONTEND_PORT

port-check-backend:
	@$(PROBE_BACKEND)

port-check-frontend:
	@$(PROBE_FRONTEND)

# `up` builds the backend image every time (BuildKit's cache makes that quick) so a stale image cannot
# pass for the current VERSION; `smoke` catches one anyway (version.matches). When the stack does not come up
# healthy, `up-failed` prints what Compose saw. The sub-make is on its own line: `make -n up` stays a dry run.
up: preflight
	$(if $(shell $(STACK) ps -q backend),@echo up: the backend is already running so its port is not probed,@$(PROBE_BACKEND))
	$(if $(FRONTEND_ON),$(if $(shell $(STACK) ps -q frontend-dev),@echo up: the dev server is already running so its port is not probed,@$(PROBE_FRONTEND)))
	@$(MAKE) --no-print-directory up-run || $(MAKE) --no-print-directory up-failed

up-run:
	@$(STACK) up -d --build --wait --wait-timeout $(UP_TIMEOUT) $(UP_SERVICES)
	@$(STACK) port backend 8080
	$(if $(FRONTEND_ON),@$(STACK) port frontend-dev 4200)

up-failed:
	-@$(STACK) ps --all
	-@$(STACK) logs --no-color --tail 40 backend$(if $(FRONTEND_ON), frontend-dev)
	@$(PREFLIGHT) --up-failed

# The three steps run to the end whatever the earlier ones did (-k), so one run shows every problem; the
# exit status is non-zero when any step failed.
smoke: up
	@$(MAKE) -k --no-print-directory smoke-checks smoke-build-integrity smoke-performance-budget smoke-audio-cues smoke-ui-contrast smoke-layout-stress smoke-session-stability smoke-ports smoke-logs

smoke-checks:
	@$(SMOKE) checks$(if $(FRONTEND_UP), --frontend)$(if $(EXTERNAL_ON), --external)

# X3 stage 2: the Build Integrity flow of the sample builds (`make samples` first: they are mounted read-only at
# /samples in the backend and here) through the real backend, folder and zip; the AI stays off and is never called.
smoke-build-integrity:
	@$(SMOKE) build-integrity

# X14 stage 2: the Performance Budget flow of the sample captures (`make samples` first), through the real backend, folder and zip,
# limited to the module; the AI stays off and is never called.
smoke-performance-budget:
	@$(SMOKE) performance-budget

# X15 stage 2: the Audio Cues flow of the sample logs (`make samples` first), through the real backend, folder and zip,
# limited to the module; the AI stays off and is never called.
smoke-audio-cues:
	@$(SMOKE) audio-cues

# X16 stage 2: the UI Contrast flow of the sample exports (`make samples` first), through the real backend, folder and zip,
# limited to the module; the AI stays off and is never called.
smoke-ui-contrast:
	@$(SMOKE) ui-contrast

# X17 stage 2: the Layout Stress flow of the sample exports (`make samples` first), through the real backend, folder and zip,
# limited to the module; the AI stays off and is never called.
smoke-layout-stress:
	@$(SMOKE) layout-stress

# X18 stage 2: the Session Stability flow of the sample logs (`make samples` first), through the real backend, folder and zip,
# limited to the module; the AI stays off and is never called.
smoke-session-stability:
	@$(SMOKE) session-stability

smoke-ports:
	@$(STACK) ps --all --format json | $(SMOKE) ports

smoke-logs:
	@$(STACK) logs --no-color --no-log-prefix backend$(if $(FRONTEND_UP), frontend-dev) | $(SMOKE) logs

down:
	@$(STACK) rm --stop --force $(DOWN_SERVICES)

# A local .env: .env.example with a generated session token, written by infra/scripts/mkenv.py in the tools
# container (no network, read-only) and redirected here, so the token reaches the file and never the screen.
# Refuses to overwrite. Written under a temporary name and renamed, mode 0600 where the system has modes.
# Needs sh (Linux, macOS, Git Bash). The Makefile picks .env or .env.example when it starts, so run
# `make env` first and `make up smoke` as a second command.
ENV_TARGET ?= .env
MKENV := $(TOOLS) /repo/infra/scripts/mkenv.py

env:
	$(if $(wildcard $(ENV_TARGET)),$(error $(ENV_TARGET) already exists: make env never overwrites it; move it away or edit it by hand))
	@umask 077 && $(MKENV) > $(ENV_TARGET).tmp && mv $(ENV_TARGET).tmp $(ENV_TARGET) || { rm -f $(ENV_TARGET).tmp; exit 1; }
	@echo env: $(ENV_TARGET) written from .env.example with a new session token that is not printed

# The merged configuration of the stack, parsed (infra/scripts/check_stack.py): every published port on
# 127.0.0.1, PostgreSQL unpublished, no host networking, pinned images, no wildcard origin.
check-stack:
	@$(STACK) config --format json | $(TOOLS) /repo/infra/scripts/check_stack.py$(if $(EXTERNAL_ON), --external)

# The same rules for the stack with docker-compose.external.yml merged (EXTERNAL=1), which has stricter ones of its own.
check-stack-external:
	@$(MAKE) --no-print-directory check-stack EXTERNAL=1

# --- X2 stage 2: the Electron `external` run against the integrated stack (make smoke-external) -----------------
include infra/external.mk

# --- X3 stage 1: the sample builds of docs/manifest.md (make samples) ---------------------------------------------
include infra/samples.mk
# --- X20: the exporter round trip (make smoke-exporters) ----------------------------------------------------------
include infra/exporters.mk
include infra/e2e.mk
include infra/release.mk
include infra/builds.mk
include infra/cache.mk

# --- X6: security scanners (make security, make security-selftest) ------------------------------------------
include infra/security.mk
