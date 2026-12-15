# Backend lane Makefile (B2). The root Makefile calls `test`, `version` and `licenses` (DECISIONS.md #21,
# infra/README.md); the other targets are the layers of docs/testing.md for this lane. Everything runs
# in Docker: JDK 27.0.1.1, Maven and the PostgreSQL 19 binaries of the tests live in the image
# `shipcheck-backend-test` (stage `test-tools` of the Dockerfile), the dependency cache
# in the volume `shipcheck_backend-m2`, the build in `shipcheck_backend-work`. The repository is
# mounted read-only, except pom.xml for `version`.
#
# Plain make functions and plain commands, so sh and cmd.exe behave the same.

# Git Bash would rewrite container paths in arguments; harmless elsewhere.
export MSYS_NO_PATHCONV := 1

ROOT := ..
ENV_FILE := $(if $(wildcard $(ROOT)/.env),$(ROOT)/.env,$(ROOT)/.env.example)
# -p wins over COMPOSE_PROJECT_NAME, like in the root Makefile.
COMPOSE := docker compose -p shipcheck --env-file $(ENV_FILE) -f $(ROOT)/docker-compose.yml -f docker-compose.backend.yml
MAVEN := $(COMPOSE) run --rm -T backend-test

.PHONY: help build test unit integration functional acceptance regression coverage licenses version up stop

help:
	@echo Backend lane targets:
	@echo   test         every layer, then the coverage gate - called by make test-backend
	@echo   unit integration functional acceptance regression   one layer each, by JUnit tag
	@echo   coverage     the Quarkus test layers, then the 80 percent gate on lines, methods and classes
	@echo   licenses     dependency inventory on stdout - called by make inventory
	@echo   version      writes SHIPCHECK_VERSION into pom.xml - called by make version
	@echo   build        builds the test image once: JDK 27.0.1.1, Maven and the PostgreSQL 19 binaries of the tests
	@echo   up stop      the dev backend in Docker, published on 127.0.0.1 only

# Built once; later runs reuse the image and the Maven cache volume.
build:
	@$(COMPOSE) build backend-test

# Unit, integration, functional, acceptance (Quarkus and process tests), then the coverage gate.
test:
	@$(MAVEN) verify

unit:
	@$(MAVEN) test -Dgroups=unit

integration:
	@$(MAVEN) test -Dgroups=integration

functional:
	@$(MAVEN) test -Dgroups=functional

# Both the Quarkus test (B2AcceptanceTest) and the process test (B2AcceptanceIT).
acceptance:
	@$(MAVEN) layer -Dgroups=acceptance

regression:
	@$(MAVEN) test -Dgroups=regression

coverage:
	@$(MAVEN) coverage

# stdout is the inventory and nothing else: Maven and Compose write to stderr, and the build
# container does not need the database. No $(MAKE) here: the root probes this target with `make -q`.
licenses:
	@$(COMPOSE) run --rm -T --no-deps backend-test licenses

# SHIPCHECK_VERSION comes from the root `make version` (the VERSION file, four numeric parts).
version:
	@$(COMPOSE) run --rm -T --no-deps backend-version "$(SHIPCHECK_VERSION)"

# The dev backend (profile dev) in Docker, published on 127.0.0.1 only. Needs SHIPCHECK_SESSION_TOKEN
# in .env or the environment (backend/README.md). Builds the runtime image from the sources.
up:
	@$(COMPOSE) up -d --build backend

stop:
	@$(COMPOSE) rm --stop --force backend
