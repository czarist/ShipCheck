# Tests of the wiring of `make up`, `make smoke`, `make down` and `make env` (task X2); `make test-infra` runs them.
# Each case runs the real root Makefile with a controlled environment (variables given on the make command
# line reach Compose as environment variables, and the environment wins over .env) and checks the exit
# status and the words of the output. EVERY case names a Compose project that never holds a stack
# ($(NOT_A_STACK)), so the real project `shipcheck` is never started, stopped or even looked at: a stack that
# happens to run is not seen, and the dry runs run nothing. The failing cases fail in the preflight, before
# Compose builds or starts anything; the port cases start one throwaway container each (named below, removed
# by its exact name); the env cases write two files next to this one (ignored by git, removed at the end).
# Plain make functions and plain commands only: it needs nothing but GNU make 4.2, sh and Docker.
#
# Phrases in the expectations use ~ for a space: "is~not~set" is the text "is not set".

ROOT := ../../..
GOOD := 0123456789abcdefghijklmnopqrstuvwxyzABCDEFGH
SHORT := short-but-secret-looking-value
PLUS := 0123456789abcdefghijklmnopqrstuvwxyz+/ABCDEFGH
# The image of infra-tools in docker-compose.yml (test_stack_files.py keeps them equal).
PYTHON_IMAGE := python:3.15.3-alpine3.25
PICKER := shipcheck-x2-test-port-picker
HOLDER := shipcheck-x2-test-port-holder
DRY_PROJECT := shipcheck-x2-dry-run
NOT_A_STACK := COMPOSE="docker compose -p $(DRY_PROJECT) --env-file .env.example"
# The throwaway containers: no privileges, nothing writable, never root.
HARDEN := --read-only --cap-drop ALL --security-opt no-new-privileges --user 65534:65534

# $(1) case name, $(2) arguments of the root make. Stores <case>_OUT and <case>_RC.
define RUN_CASE
$(1)_OUT := $$(shell $$(MAKE) -s --no-print-directory -C $(ROOT) $(2) 2>&1)
$(1)_RC := $$(.SHELLSTATUS)
endef

# What `make up` must never print after a failed preflight (Compose's own words).
STARTED := Building Started Healthy up~-d up-run

# --- cases that never reach Compose (the preflight refuses) ---------------------------------------------
# The dev server is part of `make up` by default, so the preflight checks FRONTEND_PORT too.
$(eval $(call RUN_CASE,token_unset,up SHIPCHECK_SESSION_TOKEN= $(NOT_A_STACK)))
$(eval $(call RUN_CASE,token_short,up SHIPCHECK_SESSION_TOKEN=$(SHORT) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,token_charset,up SHIPCHECK_SESSION_TOKEN=$(PLUS) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,port_low,up SHIPCHECK_SESSION_TOKEN=$(GOOD) BACKEND_PORT=80 $(NOT_A_STACK)))
$(eval $(call RUN_CASE,ports_equal,up SHIPCHECK_SESSION_TOKEN=$(GOOD) BACKEND_PORT=9000 FRONTEND_PORT=9000 $(NOT_A_STACK)))
$(eval $(call RUN_CASE,smoke_unset,smoke SHIPCHECK_SESSION_TOKEN= $(NOT_A_STACK)))
$(eval $(call RUN_CASE,preflight_ok,preflight SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))

# --- dry runs: what make would run, in which order ------------------------------------------------------
$(eval $(call RUN_CASE,dry_up,-n up SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_up_backend_only,-n up FRONTEND=0 SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_up_no,-n up FRONTEND=no SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_up_false,-n up FRONTEND=false SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_smoke,-n smoke SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_smoke_backend_only,-n smoke FRONTEND=0 SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_up_failed,-n up-failed $(NOT_A_STACK)))
# The Electron `external` run (stage 2): the override is merged only with EXTERNAL=1, the smoke asks for its rules then,
# and `make smoke-external` refuses (exit 3, before anything is run) when its preconditions do not hold.
$(eval $(call RUN_CASE,dry_up_external,-n up EXTERNAL=1 SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_smoke_external,-n smoke EXTERNAL=1 SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_smoke_external_run,-n smoke-external SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
# EXTERNAL is an allow-list (1, yes, true): every other spelling is off, as is the default (no override merged).
$(eval $(call RUN_CASE,dry_up_external_off,-n up EXTERNAL=off SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_up_external_OFF,-n up EXTERNAL=OFF SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_up_external_False,-n up EXTERNAL=False SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_up_external_n,-n up EXTERNAL=n SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_up_external_No,-n up EXTERNAL=No SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_up_external_yes,-n up EXTERNAL=yes SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_up_external_true,-n up EXTERNAL=true SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
# The sample builds (X3): the generator runs in its own service, inside the volume, and the targets change no stack.
$(eval $(call RUN_CASE,dry_samples,-n samples $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_samples_verify,-n samples-verify $(NOT_A_STACK)))
$(eval $(call RUN_CASE,smoke_external_no_token,smoke-external SHIPCHECK_SESSION_TOKEN= $(NOT_A_STACK)))
$(eval $(call RUN_CASE,smoke_external_refused,smoke-external SHIPCHECK_SESSION_TOKEN=$(GOOD) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_down,-n down $(NOT_A_STACK)))
$(eval $(call RUN_CASE,dry_down_orphans_ignored,-n down ORPHANS=1 $(NOT_A_STACK)))
# `up-failed` for real, against a project that holds nothing: it prints what Compose sees (nothing here) and
# ends with the explanation and a failing status, which is what `make up` returns when the stack is not healthy.
$(eval $(call RUN_CASE,up_failed,up-failed $(NOT_A_STACK)))

# --- a host port that is taken --------------------------------------------------------------------------
# Docker chooses a free port for the picker; that container is removed and a second one holds the same port
# EXPLICITLY. Docker Desktop reported no clash with a port the engine had chosen itself, and always reports one
# for an explicit port, which is the binding `make up` asks for. Leftovers of a crashed run go by their names.
IGNORE1 := $(shell docker rm -f $(PICKER) $(HOLDER) 2>&1)
PICKER_ID := $(shell docker run -d --rm --name $(PICKER) $(HARDEN) -p 127.0.0.1::8000 --entrypoint python $(PYTHON_IMAGE) -I -B -m http.server 8000 2>&1)
PICKED := $(shell docker port $(PICKER) 8000/tcp 2>&1)
HOLDER_PORT := $(lastword $(subst :, ,$(firstword $(PICKED))))
IGNORE2 := $(shell docker rm -f $(PICKER) 2>&1)
HOLDER_ID := $(shell docker run -d --rm --name $(HOLDER) $(HARDEN) -p 127.0.0.1:$(HOLDER_PORT):8000 --entrypoint python $(PYTHON_IMAGE) -I -B -m http.server 8000 2>&1)
$(eval $(call RUN_CASE,port_busy,port-check-backend BACKEND_PORT=$(HOLDER_PORT) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,port_busy_frontend,port-check-frontend FRONTEND_PORT=$(HOLDER_PORT) $(NOT_A_STACK)))
IGNORE3 := $(shell docker rm -f $(HOLDER) 2>&1)
$(eval $(call RUN_CASE,port_free,port-check-backend BACKEND_PORT=$(HOLDER_PORT) $(NOT_A_STACK)))
$(eval $(call RUN_CASE,port_free_frontend,port-check-frontend FRONTEND_PORT=$(HOLDER_PORT) $(NOT_A_STACK)))

# The port must be a number: nothing but digits left after removing them.
PORT_JUNK := $(subst 0,,$(subst 1,,$(subst 2,,$(subst 3,,$(subst 4,,$(subst 5,,$(subst 6,,$(subst 7,,$(subst 8,,$(subst 9,,$(HOLDER_PORT)))))))))))

# --- make env: the local .env ---------------------------------------------------------------------------
# Paths are relative to the root (make -C $(ROOT)) for the case and to this folder for the checks.
ENV_OUT := infra/tests/stack/out.env
ENV_BAD := infra/tests/stack/fail.env
CLEAN1 := $(shell rm -f out.env out.env.tmp fail.env fail.env.tmp)
$(eval $(call RUN_CASE,env_new,env ENV_TARGET=$(ENV_OUT) $(NOT_A_STACK)))
# The token is read from the file the case wrote (never from the output, which must not hold it).
token_of = $(patsubst SHIPCHECK_SESSION_TOKEN=%,%,$(filter SHIPCHECK_SESSION_TOKEN=%,$(file < $(1))))
ENV_TOKEN := $(call token_of,out.env)
ENV_TOKEN_LENGTH := $(strip $(shell printf %s '$(ENV_TOKEN)' | wc -c))
ENV_LINES := $(strip $(shell wc -l < out.env))
EXAMPLE_LINES := $(strip $(shell wc -l < ../../../.env.example))
# Where the system has file modes (not Windows, not WSL's mounted drives) the file must be 0600.
ENV_HAS_MODES := $(and $(filter Linux,$(shell uname -s)),$(if $(findstring microsoft,$(shell uname -r | tr A-Z a-z)),,yes))
ENV_MODE := $(if $(ENV_HAS_MODES),$(shell stat -c %a out.env))
ENV_TMP_AFTER_NEW := $(wildcard out.env.tmp)
$(eval $(call RUN_CASE,env_again,env ENV_TARGET=$(ENV_OUT) $(NOT_A_STACK)))
ENV_TOKEN_AFTER := $(call token_of,out.env)
ENV_TMP_AFTER_AGAIN := $(wildcard out.env.tmp)
$(eval $(call RUN_CASE,env_preflight,preflight COMPOSE="docker compose -p $(DRY_PROJECT) --env-file $(ENV_OUT)"))
# A tool failure (Compose cannot read its environment file) must leave neither the target nor the temporary file.
$(eval $(call RUN_CASE,env_fail,env ENV_TARGET=$(ENV_BAD) COMPOSE="docker compose -p $(DRY_PROJECT) --env-file no-such-file.env"))
ENV_FAIL_FILES := $(wildcard fail.env fail.env.tmp)

# $(1) case, $(2) expected status: zero or nonzero, $(3) phrases that must be in the output,
# $(4) phrases that must not. Fails with the whole output.
CHECK = $(strip \
  $(if $(filter zero,$(2)),$(if $(filter 0,$($(1)_RC)),,$(error case $(1): expected status 0, got $($(1)_RC): $($(1)_OUT))),\
                           $(if $(filter 0,$($(1)_RC)),$(error case $(1): expected a failure, got status 0: $($(1)_OUT)))) \
  $(foreach p,$(3),$(if $(findstring $(subst ~, ,$(p)),$($(1)_OUT)),,$(error case $(1): "$(subst ~, ,$(p))" is missing from: $($(1)_OUT)))) \
  $(foreach p,$(4),$(if $(findstring $(subst ~, ,$(p)),$($(1)_OUT)),$(error case $(1): "$(subst ~, ,$(p))" must not be in: $($(1)_OUT)))))

.PHONY: test
test:
	$(if $(and $(HOLDER_PORT),$(if $(PORT_JUNK),,yes),$(if $(findstring Error,$(PICKER_ID) $(HOLDER_ID)),,yes)),,$(error the port holder container did not start on 127.0.0.1:$(HOLDER_PORT): picker $(PICKER_ID) $(PICKED), holder $(HOLDER_ID)))
	$(call CHECK,token_unset,nonzero,SHIPCHECK_SESSION_TOKEN~is~not~set openssl~rand~-base64~32 secrets.token_urlsafe(32) make~env nothing~was~started,$(STARTED))
	$(call CHECK,token_short,nonzero,too~short at~least~43 nothing~was~started,$(STARTED) $(SHORT) short-but)
	$(call CHECK,token_charset,nonzero,outside~[A-Za-z0-9_-] nothing~was~started,$(STARTED) $(PLUS) 0123456789abcdefghijklmnopqrstuvwxyz)
	$(call CHECK,port_low,nonzero,BACKEND_PORT~must~be~a~whole~number got~'80',$(STARTED))
	$(call CHECK,ports_equal,nonzero,must~differ,$(STARTED))
	$(call CHECK,smoke_unset,nonzero,SHIPCHECK_SESSION_TOKEN~is~not~set,$(STARTED) backend.ready)
	$(call CHECK,preflight_ok,zero,preflight:~ok,$(GOOD))
	$(call CHECK,dry_up,zero,infra-preflight~--frontend infra-portprobe-backend --busy~BACKEND_PORT infra-portprobe-frontend --busy~FRONTEND_PORT up~-d~--build~--wait~--wait-timeout~600~postgres~backend~frontend-dev port~backend~8080 port~frontend-dev~4200,$(GOOD) docker-compose.external.yml)
	$(call CHECK,dry_up_external,zero,-f~docker-compose.security.yml~-f~docker-compose.external.yml up~-d~--build~--wait~--wait-timeout~600~postgres~backend~frontend-dev,$(GOOD))
	$(call CHECK,dry_smoke_external,zero,infra-smoke~checks~--frontend~--external -f~docker-compose.external.yml ps~--all~--format~json infra-smoke~logs,$(GOOD))
	$(call CHECK,dry_up_external_off,zero,-f~docker-compose.security.yml up~-d~--build~--wait,docker-compose.external.yml $(GOOD))
	$(call CHECK,dry_up_external_OFF,zero,-f~docker-compose.security.yml up~-d~--build~--wait,docker-compose.external.yml $(GOOD))
	$(call CHECK,dry_up_external_False,zero,-f~docker-compose.security.yml up~-d~--build~--wait,docker-compose.external.yml $(GOOD))
	$(call CHECK,dry_up_external_n,zero,-f~docker-compose.security.yml up~-d~--build~--wait,docker-compose.external.yml $(GOOD))
	$(call CHECK,dry_up_external_No,zero,-f~docker-compose.security.yml up~-d~--build~--wait,docker-compose.external.yml $(GOOD))
	$(call CHECK,dry_up_external_yes,zero,-f~docker-compose.security.yml~-f~docker-compose.external.yml up~-d~--build~--wait,$(GOOD))
	$(call CHECK,dry_up_external_true,zero,-f~docker-compose.security.yml~-f~docker-compose.external.yml up~-d~--build~--wait,$(GOOD))
	$(call CHECK,dry_samples,zero,--profile~tools~run~--rm~-T~infra-samples~generate~/samples,up~-d down smoke docker-compose.external.yml $(GOOD))
	$(call CHECK,dry_samples_verify,zero,infra-samples~verify~/samples,generate up~-d down $(GOOD))
	$(call CHECK,dry_smoke_external_run,zero,SMOKE_EXTERNAL_STACK= SMOKE_EXTERNAL_PREFLIGHT= SMOKE_EXTERNAL_ENV_FILE= sh~infra/scripts/smoke-external.sh,$(GOOD) docker-compose.external.yml up~-d)
	$(call CHECK,smoke_external_no_token,nonzero,SHIPCHECK_SESSION_TOKEN~is~not~set precondition~failed:~the~environment~is~not~valid smoke-external:~fix:~make~env,external-check $(STARTED))
	$(call CHECK,smoke_external_refused,nonzero,preflight:~ok precondition~failed: smoke-external:~fix:,external-check: $(GOOD) $(STARTED) preconditions~ok)
	$(call CHECK,dry_up_backend_only,zero,infra-preflight infra-portprobe-backend --busy~BACKEND_PORT up~-d~--build~--wait~--wait-timeout~120~postgres~backend port~backend~8080,frontend-dev --frontend infra-portprobe-frontend $(GOOD))
	$(call CHECK,dry_up_no,zero,infra-portprobe-backend --wait-timeout~120~postgres~backend,frontend-dev --frontend infra-portprobe-frontend)
	$(call CHECK,dry_up_false,zero,infra-portprobe-backend --wait-timeout~120~postgres~backend,frontend-dev --frontend infra-portprobe-frontend)
	$(call CHECK,dry_smoke,zero,infra-smoke~checks~--frontend ps~--all~--format~json infra-smoke~ports logs~--no-color~--no-log-prefix~backend~frontend-dev infra-smoke~logs,$(GOOD) --external)
	$(call CHECK,dry_smoke_backend_only,zero,infra-smoke~checks ps~--all~--format~json infra-smoke~ports logs~--no-color~--no-log-prefix~backend infra-smoke~logs,--frontend frontend-dev $(GOOD) --external)
	$(call CHECK,dry_up_failed,zero,ps~--all logs~--no-color~--tail~40~backend~frontend-dev infra-preflight~--up-failed,$(GOOD))
	$(call CHECK,dry_down,zero,rm~--stop~--force~backend~frontend-dev~postgres,--remove-orphans --volumes ~-v~ prune ~down~ stop~-t)
	$(call CHECK,dry_down_orphans_ignored,zero,rm~--stop~--force~backend~frontend-dev~postgres,--remove-orphans --volumes ~-v~ prune)
	$(call CHECK,up_failed,nonzero,did~not~become~healthy make~down,$(GOOD) $(STARTED))
	$(call CHECK,port_busy,nonzero,is~not~available~on~127.0.0.1 BACKEND_PORT untracked~.env,$(STARTED))
	$(call CHECK,port_busy_frontend,nonzero,is~not~available~on~127.0.0.1 FRONTEND_PORT,$(STARTED))
	$(call CHECK,port_free,zero,,is~not~available)
	$(call CHECK,port_free_frontend,zero,,is~not~available)
	$(call CHECK,env_new,zero,out.env~written~from~.env.example~with~a~new~session~token,already~exists)
	$(if $(filter 43,$(ENV_TOKEN_LENGTH)),,$(error env_new: the token of out.env has $(ENV_TOKEN_LENGTH) characters, expected 43))
	$(if $(findstring $(ENV_TOKEN),$(env_new_OUT) $(env_again_OUT) $(env_preflight_OUT) $(env_fail_OUT)),$(error the generated token reached the output of a make run))
	$(if $(filter $(ENV_LINES),$(EXAMPLE_LINES)),,$(error out.env has $(ENV_LINES) lines, .env.example has $(EXAMPLE_LINES): it must be a full copy))
	$(if $(ENV_HAS_MODES),$(if $(filter 600,$(ENV_MODE)),,$(error out.env has mode $(ENV_MODE), expected 600)))
	$(if $(ENV_TMP_AFTER_NEW)$(ENV_TMP_AFTER_AGAIN),$(error a temporary file was left behind: $(ENV_TMP_AFTER_NEW) $(ENV_TMP_AFTER_AGAIN)))
	$(call CHECK,env_again,nonzero,already~exists never~overwrites,written)
	$(if $(filter $(ENV_TOKEN),$(ENV_TOKEN_AFTER)),,$(error env_again: the second make env changed the token of the existing file))
	$(call CHECK,env_preflight,zero,preflight:~ok,$(ENV_TOKEN))
	$(call CHECK,env_fail,nonzero,,written)
	$(if $(ENV_FAIL_FILES),$(error env_fail: a failed make env left $(ENV_FAIL_FILES) behind))
	@rm -f out.env out.env.tmp fail.env fail.env.tmp
	-@docker network rm $(DRY_PROJECT)_default > /dev/null 2>&1
	@echo stack tests: 39 cases ok
