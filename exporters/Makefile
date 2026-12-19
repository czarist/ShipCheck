# Exporters lane Makefile (E1). The root Makefile calls `test`, `version` and `licenses` (DECISIONS.md #21,
# #24, #51; the lane joins the root LANES list in X19, until then run `make -C exporters test`). Everything
# runs in Docker: the pinned Godot 4.8 headless image `shipcheck-exporters-godot` (godot/Dockerfile), built
# once, Compose project `shipcheck`, no network. The repository is mounted read-only.
#
# Plain make functions and plain commands, so sh and cmd.exe behave the same.

# Git Bash would rewrite container paths in arguments; harmless elsewhere.
export MSYS_NO_PATHCONV := 1

COMPOSE := docker compose -p shipcheck -f docker-compose.exporters.yml
GODOT := $(COMPOSE) run --rm -T exporters-godot
HASH := \#

.PHONY: help build test unit licenses version

help:
	@echo Exporters lane targets:
	@echo   test       the Godot unit tests, then the same tests on the instrumented core and the 80 percent gate - called by make test-exporters
	@echo   unit       the Godot unit tests only
	@echo   licenses   the shipped dependency inventory on stdout: empty by design - called by make inventory
	@echo   version    writes SHIPCHECK_VERSION into godot/addons/shipcheck/core/version.gd - called by make version
	@echo   build      builds the Godot test image once

# Built once; later runs reuse the image (testing doctrine item 4).
build:
	@$(COMPOSE) build exporters-godot

test:
	@$(GODOT)

unit:
	@$(GODOT) unit

# The exporters ship no third-party code (docs/exporters.md 6.2, EX-9): the inventory is the header line
# alone. Nothing to compute, so no container (a cold runner would otherwise build the Godot image just to
# print one line); the line is quoted for sh, where a bare `#` starts a comment. stdout is the inventory
# and nothing else. No $(MAKE) and no $(info) here: the root probes this target with `make -q`, which must
# print nothing.
licenses:
	@echo "$(HASH) shipcheck-inventory v1"

# SHIPCHECK_VERSION comes from the root `make version` (the VERSION file, four numeric parts).
version:
ifndef SHIPCHECK_VERSION
	$(error SHIPCHECK_VERSION is not set; run `make version` at the repository root)
endif
	@$(COMPOSE) run --rm -T exporters-version "$(SHIPCHECK_VERSION)"
