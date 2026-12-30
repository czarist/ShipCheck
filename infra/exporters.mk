# X20: the exporter round trip. Included by the root Makefile.
#
#   make smoke-exporters           make up, then the fixtures of the exporters (make -C exporters fixture, fixture-godot3,
#                                  fixture-unreal, fixture-renpy, fixture-monogame and fixture-fna, each in its own pinned image), their import into the volume `samples` and
#                                  the run of every module on each of them through the real backend (infra/scripts/smoke_ex.py);
#                                  all six checks always run, exit 0 only when every check of all six passed (X26, X27, X28, X29, X30)
#   make exporters-fixture         only the Godot 4 fixture: exporters/dist/fixture/ (git-ignored), about 15 s once the image is built
#   make exporters-check           only the runs through the backend, on the fixture the volume holds now (exit 0 when all pass)
#   make exporters-import          only the import: the fixture is streamed as a tar into the `infra-samples` container,
#                                  which writes /samples/exporters/ (the module folders, expectations.json, and the build
#                                  folder with the tamper steps applied, `build_integrity-tampered`)
#   make exporters-fixture-godot3, exporters-import-godot3, exporters-check-godot3
#                                  the same three steps for the Godot 3.x fixture: exporters/dist/fixture-godot3/ into
#                                  /samples/exporters-godot3/, checks named `ex3.*` (X26)
#   make exporters-fixture-unreal, exporters-import-unreal, exporters-check-unreal
#                                  the same three steps for the Unreal fixture, which is SCRIPTED (a scripted session through the
#                                  engine-free core, engine label `unreal 5.9 scripted`, no Unreal Engine takes part):
#                                  exporters/dist/fixture-unreal/ into /samples/exporters-unreal/, checks named `exu.*` (X27)
#   make exporters-fixture-renpy, exporters-import-renpy, exporters-check-renpy
#                                  the same three steps for the Ren'Py fixture, written by the plugin in the real Ren'Py 8.6.2 engine
#                                  (headless): exporters/dist/fixture-renpy/ into /samples/exporters-renpy/, checks named `exr.*` (X28).
#                                  It feeds five of the seven modules (`notFed` of its expectations names the others, EX-43): 6 runs
#   make exporters-fixture-monogame, exporters-import-monogame, exporters-check-monogame
#                                  the same three steps for the MonoGame fixture, written inside a real MonoGame 3.8.6.1 game (headless)
#                                  from scripted sessions: exporters/dist/fixture-monogame/ into /samples/exporters-monogame/, checks
#                                  named `exm.*` (X29). It feeds five of the seven modules (`notFed`: the two UI ones, E53): 6 runs
#   make exporters-fixture-fna, exporters-import-fna, exporters-check-fna
#                                  the same three steps for the FNA fixture (X30): the MonoGame fixture game written inside a real FNA 26.12
#                                  game (headless): exporters/dist/fixture-fna/ into /samples/exporters-fna/, checks named `exf.*`. Five
#                                  modules as for MonoGame, and no `draw_calls_over` (FNA counts no draw calls): 6 runs
#   make down                      as for every stack target (never -v)
#
# The import replaces /samples/exporters only: `make samples` and its verify never see it, and the volume is mounted read-only
# into the backend and the smoke container as for the other samples. Nothing is written to the repository but exporters/dist/.
# Not part of `make smoke`: it needs the Godot image of lane E (a download the first time). docs/exporters.md EX-16.
EXPORTERS_FIXTURE := exporters/dist/fixture
EXPORTERS_FIXTURE_GODOT3 := exporters/dist/fixture-godot3
EXPORTERS_FIXTURE_UNREAL := exporters/dist/fixture-unreal
EXPORTERS_FIXTURE_RENPY := exporters/dist/fixture-renpy
EXPORTERS_FIXTURE_MONOGAME := exporters/dist/fixture-monogame
EXPORTERS_FIXTURE_FNA := exporters/dist/fixture-fna

.PHONY: exporters-fixture exporters-import exporters-check exporters-fixture-godot3 exporters-import-godot3 exporters-check-godot3 exporters-fixture-unreal exporters-import-unreal exporters-check-unreal exporters-fixture-renpy exporters-import-renpy exporters-check-renpy exporters-fixture-monogame exporters-import-monogame exporters-check-monogame exporters-fixture-fna exporters-import-fna exporters-check-fna smoke-exporters

exporters-fixture:
	@$(MAKE) --no-print-directory -C exporters fixture

exporters-import:
	@test -s $(EXPORTERS_FIXTURE)/expectations.json || { echo "exporters-import: $(EXPORTERS_FIXTURE)/expectations.json does not exist, run make exporters-fixture first" >&2; exit 1; }
	@{ tar cf - -C $(EXPORTERS_FIXTURE) . || { echo "exporters-import: tar failed" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE) --profile tools run --rm -T --entrypoint python infra-samples -I -B /repo/infra/scripts/exporter_fixture.py import /samples/exporters

# Only the runs through the backend, on the fixture the volume holds now.
exporters-check:
	@$(SMOKE) exporters

# X26: the Godot 3.x fixture, the same way into its own folder of the volume.
exporters-fixture-godot3:
	@$(MAKE) --no-print-directory -C exporters fixture-godot3

exporters-import-godot3:
	@test -s $(EXPORTERS_FIXTURE_GODOT3)/expectations.json || { echo "exporters-import-godot3: $(EXPORTERS_FIXTURE_GODOT3)/expectations.json does not exist, run make exporters-fixture-godot3 first" >&2; exit 1; }
	@{ tar cf - -C $(EXPORTERS_FIXTURE_GODOT3) . || { echo "exporters-import-godot3: tar failed" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE) --profile tools run --rm -T --entrypoint python infra-samples -I -B /repo/infra/scripts/exporter_fixture.py import /samples/exporters-godot3

exporters-check-godot3:
	@$(SMOKE) exporters-godot3

# X27: the SCRIPTED Unreal fixture, the same way into its own folder of the volume.
exporters-fixture-unreal:
	@$(MAKE) --no-print-directory -C exporters fixture-unreal

exporters-import-unreal:
	@test -s $(EXPORTERS_FIXTURE_UNREAL)/expectations.json || { echo "exporters-import-unreal: $(EXPORTERS_FIXTURE_UNREAL)/expectations.json does not exist, run make exporters-fixture-unreal first" >&2; exit 1; }
	@{ tar cf - -C $(EXPORTERS_FIXTURE_UNREAL) . || { echo "exporters-import-unreal: tar failed" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE) --profile tools run --rm -T --entrypoint python infra-samples -I -B /repo/infra/scripts/exporter_fixture.py import /samples/exporters-unreal

exporters-check-unreal:
	@$(SMOKE) exporters-unreal

# X28: the Ren'Py fixture, the same way into its own folder of the volume.
exporters-fixture-renpy:
	@$(MAKE) --no-print-directory -C exporters fixture-renpy

exporters-import-renpy:
	@test -s $(EXPORTERS_FIXTURE_RENPY)/expectations.json || { echo "exporters-import-renpy: $(EXPORTERS_FIXTURE_RENPY)/expectations.json does not exist, run make exporters-fixture-renpy first" >&2; exit 1; }
	@{ tar cf - -C $(EXPORTERS_FIXTURE_RENPY) . || { echo "exporters-import-renpy: tar failed" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE) --profile tools run --rm -T --entrypoint python infra-samples -I -B /repo/infra/scripts/exporter_fixture.py import /samples/exporters-renpy

exporters-check-renpy:
	@$(SMOKE) exporters-renpy

# X29: the MonoGame fixture, the same way into its own folder of the volume.
exporters-fixture-monogame:
	@$(MAKE) --no-print-directory -C exporters fixture-monogame

exporters-import-monogame:
	@test -s $(EXPORTERS_FIXTURE_MONOGAME)/expectations.json || { echo "exporters-import-monogame: $(EXPORTERS_FIXTURE_MONOGAME)/expectations.json does not exist, run make exporters-fixture-monogame first" >&2; exit 1; }
	@{ tar cf - -C $(EXPORTERS_FIXTURE_MONOGAME) . || { echo "exporters-import-monogame: tar failed" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE) --profile tools run --rm -T --entrypoint python infra-samples -I -B /repo/infra/scripts/exporter_fixture.py import /samples/exporters-monogame

exporters-check-monogame:
	@$(SMOKE) exporters-monogame

# X30: the FNA fixture, the same way into its own folder of the volume.
exporters-fixture-fna:
	@$(MAKE) --no-print-directory -C exporters fixture-fna

exporters-import-fna:
	@test -s $(EXPORTERS_FIXTURE_FNA)/expectations.json || { echo "exporters-import-fna: $(EXPORTERS_FIXTURE_FNA)/expectations.json does not exist, run make exporters-fixture-fna first" >&2; exit 1; }
	@{ tar cf - -C $(EXPORTERS_FIXTURE_FNA) . || { echo "exporters-import-fna: tar failed" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE) --profile tools run --rm -T --entrypoint python infra-samples -I -B /repo/infra/scripts/exporter_fixture.py import /samples/exporters-fna

exporters-check-fna:
	@$(SMOKE) exporters-fna

# Every tree is built and imported in turn and a failed build or import is only counted (status=1), never an exit: the check of every tree whose
# import succeeded still runs, so one red tree never hides another. Exit 0 only when every build, import and check passed.
smoke-exporters: up
	@status=0; checks=""; \
	for tree in "" -godot3 -unreal -renpy -monogame -fna; do \
		if $(MAKE) --no-print-directory exporters-fixture$$tree && $(MAKE) --no-print-directory exporters-import$$tree; then checks="$$checks exporters-check$$tree"; else status=1; fi; \
	done; \
	for check in $$checks; do $(MAKE) --no-print-directory $$check || status=1; done; \
	exit $$status
