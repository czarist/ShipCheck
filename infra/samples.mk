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
