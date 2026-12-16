# X1c: the Maven repository of the backend (the Docker volume shipcheck_backend-m2) carried between CI runs.
# GitHub's actions/cache stores a file, a named volume is not a file, so these two targets turn the volume into
# infra/reports/m2-cache/m2.tar and back; the workflows only call `make cache-maven-restore` and `make cache-maven-save`
# around the actions/cache steps (CI runs make targets, never logic in YAML). Why: Maven Central answers HTTP 429
# to the shared runner addresses, and a cold volume downloads the whole Quarkus tree every run.
# Only the volume of this project is touched, through one throwaway container of an image the stack already uses,
# with no network. The restore is a no-op without a tar; the save leaves out what a failed download writes
# (`*.lastUpdated`, the resolver status files), so a 429 is never replayed from the cache. Nothing here removes
# or prunes anything.
M2_VOLUME := shipcheck_backend-m2
M2_CACHE_DIR := infra/reports/m2-cache
M2_IMAGE := python:3.15.3-alpine3.25
M2_RUN = docker run --rm --network none -v $(M2_VOLUME):/m2 -v "$(CURDIR)/$(M2_CACHE_DIR):/cache" $(M2_IMAGE) sh -c

.PHONY: cache-maven-restore cache-maven-save

# The volume carries the labels Compose gives it, so a later `compose run` does not warn about a foreign volume.
cache-maven-restore:
	@docker volume create --label com.docker.compose.project=shipcheck --label com.docker.compose.volume=backend-m2 $(M2_VOLUME) >/dev/null
	@docker run --rm --network none -v $(M2_VOLUME):/m2 -v "$(CURDIR)/$(M2_CACHE_DIR):/cache:ro" -v "$(CURDIR)/infra/scripts/m2-restore.sh:/m2-restore.sh:ro" $(M2_IMAGE) sh /m2-restore.sh

cache-maven-save:
	@docker volume create --label com.docker.compose.project=shipcheck --label com.docker.compose.volume=backend-m2 $(M2_VOLUME) >/dev/null
	@$(M2_RUN) "mkdir -p /cache && tar -cf /cache/m2.tar --exclude='*.lastUpdated' --exclude=resolver-status.properties -C /m2 . && chmod -R a+rX /cache && echo cache-maven-save: saved \$$(du -sh /cache/m2.tar | cut -f1)"
