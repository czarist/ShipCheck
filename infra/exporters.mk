# X20: the exporter round trip. Included by the root Makefile.
#
#   make smoke-exporters           make up, then the fixture of the Godot exporters (make -C exporters fixture, in its own
#                                  pinned image), its import into the volume `samples` and the run of every module on it
#                                  through the real backend (infra/scripts/smoke_ex.py); exit 0 only when every check passed
#   make exporters-fixture         only the fixture: exporters/dist/fixture/ (git-ignored), about 15 s once the image is built
#   make exporters-check           only the runs through the backend, on the fixture the volume holds now (exit 0 when all pass)
#   make exporters-import          only the import: the fixture is streamed as a tar into the `infra-samples` container,
#                                  which writes /samples/exporters/ (the module folders, expectations.json, and the build
#                                  folder with the tamper steps applied, `build_integrity-tampered`)
#   make down                      as for every stack target (never -v)
#
# The import replaces /samples/exporters only: `make samples` and its verify never see it, and the volume is mounted read-only
# into the backend and the smoke container as for the other samples. Nothing is written to the repository but exporters/dist/.
# Not part of `make smoke`: it needs the Godot image of lane E (a download the first time). docs/exporters.md EX-16.
EXPORTERS_FIXTURE := exporters/dist/fixture

.PHONY: exporters-fixture exporters-import exporters-check smoke-exporters

exporters-fixture:
	@$(MAKE) --no-print-directory -C exporters fixture

exporters-import:
	@test -s $(EXPORTERS_FIXTURE)/expectations.json || { echo "exporters-import: $(EXPORTERS_FIXTURE)/expectations.json does not exist, run make exporters-fixture first" >&2; exit 1; }
	@{ tar cf - -C $(EXPORTERS_FIXTURE) . || { echo "exporters-import: tar failed" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE) --profile tools run --rm -T --entrypoint python infra-samples -I -B /repo/infra/scripts/exporter_fixture.py import /samples/exporters

# Only the runs through the backend, on the fixture the volume holds now.
exporters-check:
	@$(SMOKE) exporters

smoke-exporters: up
	@$(MAKE) --no-print-directory exporters-fixture
	@$(MAKE) --no-print-directory exporters-import
	@$(MAKE) --no-print-directory exporters-check
