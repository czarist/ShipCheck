# Tests of the inventory probe in infra/license.mk (task X1); `make test-infra` runs them.
# Every folder in cases/ is a throwaway repository layout with one lane called `lane`.
# This Makefile runs license.mk against it and checks what it printed and what it wrote
# to lane.tsv (ignored by git). Plain make functions only: it needs nothing but GNU make.

LICENSE_MK := $(abspath ../../license.mk)
RUN = $(shell $(MAKE) -s --no-print-directory -C cases/$(1) -f $(LICENSE_MK) LANES=lane INVENTORY=. inventory 2>&1)

# Case name -> text that must appear in the output of `make inventory`.
SAY_no-makefile := inventory-lane: skipped, lane/Makefile not present yet
SAY_with-target := inventory-lane: ./lane.tsv written
SAY_progress-quiet := inventory-lane: ./lane.tsv written
SAY_missing-target-no-manifest := inventory-lane: skipped, lane/Makefile has no licenses target and no dependency manifest yet
SAY_missing-target-package-lock := lane has a Makefile and a dependency manifest: lane/package-lock.json
SAY_missing-target-pom := lane has a Makefile and a dependency manifest: lane/pom.xml
SAY_missing-target-nested-pom := lane has a Makefile and a dependency manifest: lane/service/pom.xml
SAY_broken-makefile := lane/Makefile did not answer the licenses probe
SAY_missing-include := lane/Makefile did not answer the licenses probe
SAY_missing-prerequisite := lane/Makefile did not answer the licenses probe
SAY_extra-output := lane/Makefile did not answer the licenses probe

# Case name -> text that must appear in lane.tsv (only the cases that finish without error).
FILE_no-makefile := skipped: lane/Makefile not present yet
FILE_with-target := org.example:lib
# The Compose build log must not reach the inventory (stdout of the lane target): license.mk turns the progress off.
FILE_progress-quiet := org.example:progress-quiet 1.0.0
FILE_missing-target-no-manifest := skipped: lane/Makefile has no licenses target and no dependency manifest yet

CASES := $(patsubst SAY_%,%,$(filter SAY_%,$(.VARIABLES)))

# $(1) case. Fails with the actual output when the expected text is missing.
CHECK_SAY = $(if $(findstring $(SAY_$(1)),$(call RUN,$(1))),,$(error case $(1): expected "$(SAY_$(1))" in: $(call RUN,$(1))))
CHECK_FILE = $(if $(FILE_$(1)),$(if $(findstring $(FILE_$(1)),$(file < cases/$(1)/lane.tsv)),,$(error case $(1): lane.tsv lacks "$(FILE_$(1))": $(file < cases/$(1)/lane.tsv))))

.PHONY: test
test:
	$(foreach c,$(CASES),$(call CHECK_SAY,$(c)))
	$(foreach c,$(CASES),$(call CHECK_FILE,$(c)))
	@echo probe tests: $(words $(CASES)) cases ok
