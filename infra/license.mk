# Dependency inventory collection (task X1). Included by the root Makefile and driven on
# its own by infra/tests/probe/Makefile, so it depends on LANES (and INVENTORY) only.
# Plain make functions and plain commands, so sh and cmd.exe behave the same.
#
# A lane may provide a `licenses` target in <lane>/Makefile that prints its dependency
# inventory on stdout (infra/README.md). The root keeps one file per lane in $(INVENTORY).
# For every lane exactly one of these happens:
#   no <lane>/Makefile                          skipped (not an error, the lane does not exist yet)
#   Makefile with a licenses target             the target runs and its stdout is the inventory
#   Makefile without it, no dependency manifest skipped (nothing to inventory yet)
#   Makefile without it, with a manifest        ERROR (fail closed: a lane with dependencies
#                                               must publish its inventory)
#   anything else the probe says                ERROR (syntax error, missing include, ...)

INVENTORY ?= infra/inventory
HASH := \#
INV_HEADER := $(HASH) shipcheck-inventory v1

# The probe `make -q licenses` runs no recipe: it prints nothing when the target exists and
# GNU make's own "No rule to make target 'licenses'." when it does not. Only that message,
# alone, means "no target"; every other output is a hard error. A translated message is not
# recognised and so ends in the hard error too (set LC_ALL=C).
NO_TARGET_MSG := No rule to make target 'licenses'.
NO_TARGET_WORDS := make% *** No rule to make target 'licenses'. Stop.

# $(1) lane, $(2) reason. The skip marker is written with make's own file function, so no
# shell syntax is needed.
define SKIP_INVENTORY
$(file > $(INVENTORY)/$(1).tsv,$(INV_HEADER))$(file >> $(INVENTORY)/$(1).tsv,$(HASH) skipped: $(2))@echo inventory-$(1): skipped, $(2)
endef

define INVENTORY_RULE
$(1)_PROBE := $$(if $$(wildcard $(1)/Makefile),$$(shell $$(MAKE) -s --no-print-directory -C $(1) -q licenses 2>&1),none)
$(1)_NO_TARGET := $$(and $$(findstring $(NO_TARGET_MSG),$$($(1)_PROBE)),$$(if $$(filter-out $(NO_TARGET_WORDS),$$($(1)_PROBE)),,yes))
$(1)_MANIFESTS := $$(wildcard $(1)/package-lock.json $(1)/pom.xml $(1)/*/pom.xml)
# stdout of the lane target is the inventory and nothing else. A lane that builds its image on first use (`docker
# compose run` builds a missing one) would otherwise get the build log in it: Compose writes that log to stdout, which a
# runner with a cold cache always hits and a developer machine never does. Quiet turns the progress off; errors stay.
inventory-$(1): export COMPOSE_PROGRESS := quiet
inventory-$(1):
ifeq ($$($(1)_PROBE),)
	@$$(MAKE) -s --no-print-directory -C $(1) licenses > $(INVENTORY)/$(1).tsv
	@echo inventory-$(1): $(INVENTORY)/$(1).tsv written
else ifeq ($$($(1)_PROBE),none)
	$$(call SKIP_INVENTORY,$(1),$(1)/Makefile not present yet)
else ifeq ($$($(1)_NO_TARGET),)
	$$(error $(1)/Makefile did not answer the licenses probe: $$($(1)_PROBE))
else ifneq ($$($(1)_MANIFESTS),)
	$$(error $(1) has a Makefile and a dependency manifest: $$($(1)_MANIFESTS): but no licenses target. Add it, see infra/README.md)
else
	$$(call SKIP_INVENTORY,$(1),$(1)/Makefile has no licenses target and no dependency manifest yet)
endif
endef
$(foreach l,$(LANES),$(eval $(call INVENTORY_RULE,$(l))))

.PHONY: inventory $(addprefix inventory-,$(LANES))
inventory: $(addprefix inventory-,$(LANES))
