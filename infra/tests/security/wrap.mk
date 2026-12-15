# What the root Makefile defines before it includes infra/security.mk, with the real scanners replaced by
# fake-compose.sh. Every folder in cases/ has a Makefile that includes this file, so that the recursive
# `$(MAKE)` of `make security` finds it again (make does not pass -f to a sub-make).
# Paths are relative to a case folder (make -C cases/<case>).

LANES := backend frontend desktop
COMPOSE := sh ../../fake-compose.sh
STACK_FILES := -f docker-compose.yml
STACK := $(COMPOSE) --profile dev --profile tools $(STACK_FILES)
TOOLS := $(COMPOSE) --profile tools run --rm -T infra-tools
REPORTS := ../../out
INVENTORY := .

# The inventory comes from `make -C <lane> licenses` in the real Makefile (infra/license.mk, one phony target per lane).
.PHONY: $(addprefix inventory-,$(LANES))
$(addprefix inventory-,$(LANES)):
	@echo STUB-$@

include ../../../../security.mk
