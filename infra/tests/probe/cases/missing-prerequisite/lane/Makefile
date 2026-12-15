# Fixture: the licenses target exists but needs something that cannot be built. make then
# says "No rule to make target 'x', needed by 'licenses'", which is not "no such target".
.PHONY: licenses
licenses: nothing-builds-this
	@echo unreachable
