# X3 stage 1: the sample builds of docs/manifest.md section 8. Included by the root Makefile.
#
#   make samples          generates them (folders and zips, byte for byte from infra/scripts/samples.py) into the Docker
#                         volume `samples` of the project, then reads them back and compares: exit 0 only when every
#                         sample is what the script writes. The first run builds the small image `shipcheck-infra-samples`.
#   make samples-verify   only the comparison, on what the volume holds now
#   make samples-clean    removes the volume `samples` of this project (found by its Compose labels; nothing else)
#
# Nothing is written to the repository, so no binary is ever committed and no line-ending normalisation can change a
# byte. The volume is read by stage 2 of X3 (the smoke of the full Build Integrity flow): it is mounted read-only
# into the backend there, never here.

SAMPLES_SERVICE := $(COMPOSE) --profile tools run --rm -T infra-samples
SAMPLES_PROJECT := $(shell echo '$(COMPOSE)' | sed -n 's/.* -p \([^ ]*\).*/\1/p')

.PHONY: samples samples-verify samples-clean

samples:
	@$(SAMPLES_SERVICE) generate /samples

samples-verify:
	@$(SAMPLES_SERVICE) verify /samples

samples-clean:
	@volume=$$(docker volume ls -q --filter label=com.docker.compose.project=$(SAMPLES_PROJECT) --filter label=com.docker.compose.volume=samples); \
	if [ -n "$$volume" ]; then docker volume rm "$$volume" >/dev/null && echo "samples: removed the volume $$volume"; else echo "samples: no volume of project $(SAMPLES_PROJECT)"; fi

# X8: a copy of the samples on the host, to open them by hand in an installed ShipCheck (a folder to pick, a zip to pick):
#   make samples-export DEST=C:/Users/me/Desktop/shipcheck-samples
# The volume is streamed out as a tar (nothing is bind-mounted writable, so no uid problem) and unpacked into DEST, which is
# created. The hostile samples (a 9 MiB manifest, 100000 levels of nesting, a folder name of 1000 characters, a link to
# /etc/passwd) are not exported: they are for the automated checks, and a Windows file system could not hold some of them.
# What lands in DEST: folders/<name>/, zips/<name>.zip and samples.json (the index with what each sample should show).
.PHONY: samples-export

samples-export:
	$(if $(DEST),,$(error samples-export: DEST is not set. Run make samples-export DEST=<a folder on this machine>))
	@mkdir -p "$(DEST)"
	@$(COMPOSE) --profile tools run --rm -T --entrypoint tar infra-samples cf - --exclude 'folders/hostile-*' --exclude 'zips/hostile-*' -C /samples . | tar xf - -C "$(DEST)"
	@test -s "$(DEST)/samples.json" || { echo "samples-export: nothing was exported, run make samples first" >&2; exit 1; }
	@echo "samples-export: the samples are in $(DEST) (folders, zips, samples.json)"
