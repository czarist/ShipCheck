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
UNITY := $(COMPOSE) run --rm -T exporters-unity
GODOT3 := $(COMPOSE) run --rm -T exporters-godot3
UNREAL := $(COMPOSE) run --rm -T exporters-unreal
RENPY := $(COMPOSE) run --rm -T exporters-renpy
RENPY_SDK := $(COMPOSE) run --rm -T exporters-renpy-sdk
MONOGAME := $(COMPOSE) run --rm -T exporters-monogame
FNA := $(COMPOSE) run --rm -T exporters-fna
HASH := \#

EXPORTERS_UID := $(or $(shell id -u 2>/dev/null),1000)
EXPORTERS_GID := $(or $(shell id -g 2>/dev/null),1000)
export EXPORTERS_UID EXPORTERS_GID

.PHONY: help check-help build check-compose test test-godot unit unit-unreal seam-unreal test-unreal unit-renpy test-renpy unit-godot3 test-godot3 unit-unity test-unity seam-unity test-monogame unity-meta package-unity licenses version package fixture package-godot3 fixture-godot3 package-unreal fixture-unreal package-renpy fixture-renpy fixture-monogame package-monogame test-fna fixture-fna

help:
	@echo "Exporters lane targets:"
	@echo "  test       the Godot 4 unit tests and the 80 percent gate on its core, then the Godot 3 ones, then the Unity Core tests and gate, then the Unreal core tests and gate, then the RenPy core tests and gate and the SDK levels, then the MonoGame exporter and its FNA side - called by make test-exporters"
	@echo "  test-godot the Godot 4.8 plugin: unit tests, conformance and the 80 percent gate on its core"
	@echo "  test-godot3 the Godot 3.6.3 port: unit tests, conformance, parity with the 4.8 core and the 80 percent gate on its core"
	@echo "  unit-godot3 the Godot 3 unit tests only"
	@echo "  test-unity the Unity Core (C#, netstandard2.1) unit tests, coverlet and the 80 percent gate on lines, methods and classes"
	@echo "  unit-unity the Unity Core unit tests only"
	@echo "  test-unreal the Unreal core (C++17 and C++20, gcc): unit tests, conformance, parity with the other engines and the 80 percent gate on lines, methods and classes"
	@echo "  unit-unreal the Unreal core unit tests only (C++17)"
	@echo "  seam-unreal the Unreal seam only: the plain glue, its tests and the compile check against the stubs"
	@echo "  test-renpy the RenPy core on Python 3.12.8: unit, conformance, parity with the other engines, the source scans and the 80 percent gate on lines, methods and classes, then in the pinned RenPy 8.6.2 SDK levels 2 and 3 (the core on the own Python of the engine, lint and compile of an empty seam), the engine tests of level 4 (audio, stability, reload, command, auto_start) and the fixture with level 5"
	@echo "  unit-renpy the RenPy core unit tests only, level 1 without coverage"
	@echo "  test-monogame the MonoGame 3.8.6.1 exporter: unit and conformance tests on the .NET 8.0 runtime, the 80 percent gate, and the compile checks (DesktopGL and WindowsDX games, never run)"
	@echo "  test-fna   the same exporter against FNA 26.12 (built from source): the compile checks, the seam in FNA on the .NET 8 and 11 runtimes, the fixture without draw calls and the package with a clean FNA game"
	@echo "  fixture-fna dist/fixture-fna/, the exports of the FNA fixture game and its expectations, the input of the round trip (X30)"
	@echo "  package-monogame dist/shipcheck-monogame-VERSION.zip, the MonoGame and FNA exporter source as a release asset (deterministic; SHIPCHECK_VERSION or the VERSION file)"
	@echo "  fixture-monogame dist/fixture-monogame/, the exports of the MonoGame fixture game and its expectations, the input of the round trip (X29)"
	@echo "  unit       the Godot unit tests only"
	@echo "  package    dist/shipcheck-godot-VERSION.zip, the plugin as a release asset (deterministic; SHIPCHECK_VERSION or the VERSION file)"
	@echo "  fixture    dist/fixture/, the exports of the fixture game and its expectations, the input of the round trip (X20)"
	@echo "  package-godot3 dist/shipcheck-godot3-VERSION.zip, the Godot 3.x plugin as a release asset (deterministic; SHIPCHECK_VERSION or the VERSION file)"
	@echo "  fixture-godot3 dist/fixture-godot3/, the exports of the Godot 3 fixture game and its expectations, the input of the round trip (X26)"
	@echo "  package-unreal dist/shipcheck-unreal-VERSION.zip, the Unreal plugin source as a release asset (deterministic; SHIPCHECK_VERSION or the VERSION file)"
	@echo "  fixture-unreal dist/fixture-unreal/, the SCRIPTED exports of the Unreal fixture and its expectations, the input of the round trip (X27)"
	@echo "  package-renpy dist/shipcheck-renpy-VERSION.zip, the RenPy plugin source as a release asset (deterministic; SHIPCHECK_VERSION or the VERSION file)"
	@echo "  fixture-renpy dist/fixture-renpy/, the exports of the RenPy fixture game written in the real engine and its expectations, the input of the round trip (X28)"
	@echo "  licenses   the shipped dependency inventory on stdout: empty by design - called by make inventory"
	@echo "  version    writes SHIPCHECK_VERSION into the Godot version.gd (4.8 and 3.x), plugin.cfg and the Unity Core Version.cs, the Unreal core Version.h and the RenPy core version.py - called by make version"
	@echo "  build      builds the Godot 4, Godot 3, .NET, Unreal (gcc), RenPy (Python and SDK), MonoGame and FNA test images once"

# Built once; later runs reuse the image (testing doctrine item 4).
build:
	@$(COMPOSE) build exporters-godot exporters-godot3 exporters-unity exporters-unreal exporters-renpy exporters-renpy-sdk exporters-monogame exporters-fna

# E11: every service on a locally built image carries its build source (a cold runner has no image to pull).
check-compose:
	@$(COMPOSE) config | sh tools/check-compose.sh
	@$(COMPOSE) config | sh tools/check-compose.sh hardening
	@sh tools/check-curl-retry.sh .
	@sh tools/check-curl-retry.sh selftest

# E31: `make help` once died with a shell syntax error (the parentheses of one echo line); it must exit 0 and name the main targets.
check-help:
	@out="$$($(MAKE) --no-print-directory help)" || exit 1; \
	for name in test test-godot test-godot3 test-unity test-unreal test-renpy test-monogame test-fna package package-monogame fixture fixture-monogame fixture-fna licenses version build; do \
	  printf '%s\n' "$$out" | grep -q "^  $$name " || { echo "make help does not name the target $$name" >&2; exit 1; }; \
	done

# Each tree is its own target, so CI can run them apart. Serial, also under -j: the first failure stops the run.
.NOTPARALLEL:
test: check-compose check-help test-godot test-godot3 test-unity test-unreal test-renpy test-monogame test-fna

# E1: the Godot 4.8 unit tests and the 80% gate on its core.
test-godot:
	@$(GODOT)

# E52: the FNA side of that exporter alone (xna/tools/run-tests-fna.sh).
test-fna:
	@$(FNA)

# E49: the MonoGame exporter alone (xna/tools/run-tests.sh).
test-monogame:
	@$(MONOGAME)

# E15: the Godot 3.6.3 port alone (GDScript 1): the conformance vectors, the parity tests against the 4.8 core read as
# text, then the instrumented core and the 80% gate (godot3/tools/run-tests.sh).
test-godot3:
	@$(GODOT3)

unit-godot3:
	@$(GODOT3) unit

# E8: the Unity Core alone (xunit on net11.0 over the netstandard2.1 Core, then coverlet and the gate).
test-unity:
	@$(UNITY)

unit-unity:
	@$(UNITY) unit

unit:
	@$(GODOT) unit

# E7: the plugin package, exporters/dist/shipcheck-godot-<version>.zip (the release asset of X21). The version
# is SHIPCHECK_VERSION when the root passes it, else the root VERSION file; the plugin must already carry it.
package:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-package "$(SHIPCHECK_VERSION)"

# E7: the fixture game's exports in exporters/dist/fixture/ (one folder per module and expectations.json).
fixture:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-fixture

# E17: the Godot 3.x plugin package, exporters/dist/shipcheck-godot3-<version>.zip (the release asset of X26).
package-godot3:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-package-godot3 "$(SHIPCHECK_VERSION)"

# E17: the Godot 3 fixture game's exports in exporters/dist/fixture-godot3/ (one folder per module and expectations.json).
fixture-godot3:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-fixture-godot3

# E24: the Unreal plugin package, exporters/dist/shipcheck-unreal-<version>.zip (the release asset of X27). The version
# is SHIPCHECK_VERSION when set, else the VERSION file; the plugin must already carry it (`make version`).
package-unreal:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-package-unreal "$(SHIPCHECK_VERSION)"

# E24: the SCRIPTED fixture in exporters/dist/fixture-unreal/ (one folder per module and expectations.json). No Unreal
# Engine takes part, and a green round trip over it proves nothing about Unreal.
fixture-unreal:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-fixture-unreal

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

# E9: the compile check of the Unity seam against our STUBS of the Unity API (not Unity) and the .meta check of the package.
seam-unity:
	@$(UNITY) seam

# E9: writes the .meta file of every file and folder of the Unity package (run after adding or removing a file).
unity-meta:
	@$(COMPOSE) run --rm -T exporters-unity-meta

# E9: the UPM tarball, exporters/dist/shipcheck-unity-<version>.tgz (the release asset). Refuses a version the package does not carry.
package-unity:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-package-unity "$(SHIPCHECK_VERSION)"

# E20: the Unreal engine-free core alone (gcc 16, C++17 and C++20, doctest, gcov and the 80% gate: unreal/tools/run-tests.sh).
test-unreal:
	@$(UNREAL)

seam-unreal:
	@$(UNREAL) seam

unit-unreal:
	@$(UNREAL) unit

# E27: the Ren'Py core alone. Level 1 on CPython 3.12.8 (unit, conformance, parity with the other trees read as text, the source
# scans, coverage and the 80% class-rule gate: renpy/tools/run-tests.sh), then levels 2 and 3 in the pinned Ren'Py 8.6.2 SDK
# image (the core on the engine's own Python, `lint` and `compile` of an empty seam: renpy/tools/run-sdk-tests.sh).
test-renpy:
	@$(RENPY)
	@$(RENPY_SDK)

unit-renpy:
	@$(RENPY) unit

# E30: the Ren'Py plugin package, exporters/dist/shipcheck-renpy-<version>.zip (the release asset of X28). The version is
# SHIPCHECK_VERSION when set, else the VERSION file; the plugin must already carry it (`make version`).
package-renpy:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-package-renpy "$(SHIPCHECK_VERSION)"

# E30: the Ren'Py fixture game's exports in exporters/dist/fixture-renpy/ (one folder per module the seam feeds and
# expectations.json), written by the plugin in the real Ren'Py 8.6.2 engine under Xvfb: a green round trip over it proves the
# exporter and the backend agree through the real engine, and nothing about another game, a real renderer or a real audio device.
fixture-renpy:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-fixture-renpy

# E51, E52: the MonoGame and FNA exporter package, exporters/dist/shipcheck-monogame-<version>.zip (the release asset of X29), sources only.
# The version is SHIPCHECK_VERSION when set, else the VERSION file; the linked Core must already carry it (`make version`).
package-monogame:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-package-monogame "$(SHIPCHECK_VERSION)"

# E51: the MonoGame fixture game's exports in exporters/dist/fixture-monogame/ (one folder per module the seam feeds and
# expectations.json), written inside a real MonoGame game under Xvfb; the captures are scripted (xna/tests/SeamGame/Fixture.cs).
fixture-monogame:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-fixture-monogame

# E52: the FNA fixture game's exports in exporters/dist/fixture-fna/ (the MonoGame fixture's layout), written inside a real
# FNA game under Xvfb.
fixture-fna:
	@mkdir -p dist
	@$(COMPOSE) run --rm -T exporters-fixture-fna
