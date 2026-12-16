# Security scanners (task X6). Included by the root Makefile, after TOOLS, STACK and LANES are known, and
# driven on its own by infra/tests/security/Makefile. Plain make functions and plain commands; the recipes
# need sh (`||`, `test`, `mkdir -p`, `tar`), like `make env`: Linux, macOS, Git Bash.
#
#   make security                  dependencies, secrets, static analysis; every part runs to the end and the
#                                  status is non-zero when any part failed
#   make security LANES=frontend   only that lane (its lockfile, its folder in the secret scan, its sources)
#   make security-deps | security-secrets | security-sast  (security-sast-java, security-sast-ts)  one part
#   make security-selftest         plants a vulnerable lockfile, secrets, a vulnerable class and a vulnerable
#                                  TypeScript file and proves that each scanner refuses them (needs the network)
#
# SECURITY_FAIL_ON (default high) is the level from which a shipped dependency or an ESLint finding fails the
# run; SECURITY_FAIL_ON_DEV (default critical) is the level for dependencies that only development uses;
# SECURITY_FAIL_ON_JAVA (default medium) is the level for SpotBugs, whose priorities are high (1), medium (2),
# low (3): Find Security Bugs rates XXE, command injection and path traversal medium, so a gate at high would
# miss exactly what SECURITY.md worries about. low | medium | high | critical. A secret always fails.
# infra/README.md has the rest.
#
# A scanned lane that has no lockfile, no pom.xml or no src folder is a FAILURE for the lanes of this project
# (backend, frontend, desktop and the tooling lockfile of infra/security/eslint): a layout that moved must not
# turn a scan into a silent pass. Only a lane that is not one of those is skipped with a message.
# The infra tooling's own lockfile (infra/security/eslint) is scanned together with the lanes, but not when
# LANES is given on the command line.
#
# The history scan needs the .git folder and fails without it. A source archive has none: say so on purpose
# with `make security SECURITY_HISTORY=skip`. Only the make command line counts; the environment is ignored,
# and CI never sets it.

SECURITY_FAIL_ON ?= high
SECURITY_FAIL_ON_DEV ?= critical
SECURITY_FAIL_ON_JAVA ?= medium
REPORTS ?= infra/reports
INVENTORY ?= infra/inventory

SECURITY_PY := /repo/infra/scripts/security.py
SEC = $(TOOLS) $(SECURITY_PY)
ACCEPTED := --accepted /repo/infra/security/accepted.tsv
# The scanners write their report to stdout and make redirects it, so the container never writes the repository.
# Compose itself must then print nothing on stdout (it writes build progress there when it builds): STACKQ is
# the stack with `--progress quiet`, used only for the runs whose output is a report. Images are built before.
STACKQ = $(COMPOSE) --progress quiet --profile dev --profile tools $(STACK_FILES)
OSV = $(STACKQ) run --rm -T $(OSV_MOUNTS) infra-osv
GITLEAKS = $(STACKQ) run --rm -T infra-gitleaks

# --- what is scanned --------------------------------------------------------------------------------------
SECURITY_LANES := $(LANES)$(if $(filter-out file,$(origin LANES)),, infra)
DEPS_REQUIRED := backend frontend desktop infra
lockfile_of = $(if $(filter infra,$(1)),$(wildcard infra/security/eslint/package-lock.json),$(wildcard $(1)/package-lock.json))
maven_lane = $(if $(filter-out infra,$(1)),$(if $(or $(wildcard $(1)/pom.xml),$(wildcard $(1)/*/pom.xml)),$(1)))
lane_of_file = $(firstword $(subst /, ,$(1)))

NPM_LOCKS := $(strip $(foreach l,$(SECURITY_LANES),$(call lockfile_of,$(l))))
MVN_LANES := $(strip $(foreach l,$(SECURITY_LANES),$(call maven_lane,$(l))))
NO_DEPS := $(strip $(foreach l,$(SECURITY_LANES),$(if $(or $(call lockfile_of,$(l)),$(call maven_lane,$(l))),,$(l))))
MISSING_DEPS := $(strip $(filter $(DEPS_REQUIRED),$(NO_DEPS)))
SKIPPED_DEPS := $(strip $(filter-out $(DEPS_REQUIRED),$(NO_DEPS)))
OSV_MOUNTS := $(strip $(foreach f,$(NPM_LOCKS),-v ./$(f):/repo/$(f):ro))
OSV_INPUTS := $(strip $(foreach f,$(NPM_LOCKS),-L /repo/$(f)) $(foreach l,$(MVN_LANES),-L /reports/$(l).cdx.json))
OSV_EXPECT := $(strip $(foreach f,$(NPM_LOCKS),--expect /repo/$(f)=$(call lane_of_file,$(f))) $(foreach l,$(MVN_LANES),--expect /reports/$(l).cdx.json=$(l)))

# One scope per lane when LANES is given, the whole repository otherwise.
SECRET_SCOPES := $(if $(filter-out file,$(origin LANES)),$(LANES),all)
HISTORY_PATHS := $(if $(filter all,$(SECRET_SCOPES)),.,$(SECRET_SCOPES))
# Leaving the history out is a choice made on the command line (SECURITY_HISTORY=skip), never an environment
# variable, and never the way a missing .git is handled by default.
HISTORY_SKIPPED := $(and $(filter command line,$(origin SECURITY_HISTORY)),$(filter skip,$(SECURITY_HISTORY)))
# --ignore-gitleaks-allow and an empty ignore folder (-i /tmp): a `gitleaks:allow` comment and the .gitleaksignore
# of the working folder do not count. gitleaks still reads a .gitleaksignore that sits in the folder it scans,
# whatever -i says (`make security-selftest` found that out), so guard_ignore refuses such a file before the
# scan; exceptions live in infra/security/gitleaks.toml only.
guard_ignore = test ! -e $(1)/.gitleaksignore || { echo "security-secrets: FAIL $(1)/.gitleaksignore exists: gitleaks reads it from the folder it scans whatever the flags are and it could silence a finding; exceptions live in infra/security/gitleaks.toml" >&2; exit 1; }
GITLEAKS_FLAGS := --no-banner --no-color --redact --exit-code 0 --ignore-gitleaks-allow -i /tmp \
  --config /repo/infra/security/gitleaks.toml --report-format json --report-path -

SAST_JAVA_WANTED := $(filter backend,$(LANES))
SAST_JAVA := $(and $(SAST_JAVA_WANTED),$(wildcard backend/pom.xml),$(wildcard backend/Dockerfile))
SAST_TS_WANTED := $(strip $(filter frontend desktop,$(LANES)))
SAST_TS_LANES := $(strip $(foreach l,$(SAST_TS_WANTED),$(if $(wildcard $(l)/src),$(l))))
SAST_TS_MISSING := $(strip $(filter-out $(SAST_TS_LANES),$(SAST_TS_WANTED)))
TS_MOUNTS := $(foreach l,$(SAST_TS_LANES),-v ./$(l)/src:/scan/$(l)/src:ro)

.PHONY: security security-deps security-secrets security-secrets-history security-sast security-sast-java \
        security-sast-ts security-selftest security-selftest-dirs security-selftest-secrets security-selftest-deps \
        security-selftest-sast-java security-selftest-sast-ts

security:
	@$(MAKE) -k --no-print-directory security-deps security-secrets security-sast-java security-sast-ts

# --- dependencies (OSV-Scanner: osv.dev, deps.dev; needs the network) -----------------------------------
# npm lockfiles are read as they are, development dependencies included (the report says which are which).
# Maven: the resolved runtime tree that `make -C backend licenses` prints, as a CycloneDX file; pom.xml alone
# does not give it (the versions come from the Quarkus BOM). Test-scope and build-plugin artifacts are not in it.
# osv-scanner exits 1 when it found something: that is accepted here and judged by security.py; any other
# status (a network error, a parse error) stops the run.
security-deps: $(addprefix security-sbom-,$(MVN_LANES))
	$(if $(MISSING_DEPS),@echo "security-deps: FAIL $(MISSING_DEPS) has no package-lock.json and no pom.xml: its dependencies were not scanned" >&2; exit 1)
	$(if $(SKIPPED_DEPS),@echo security-deps: skipped $(SKIPPED_DEPS) - no package-lock.json or pom.xml)
ifneq ($(strip $(OSV_INPUTS)),)
	$(file > $(REPORTS)/osv.json)
	@$(OSV) scan source $(OSV_INPUTS) --all-packages --format json > $(REPORTS)/osv.json || test $$? -eq 1
	@$(SEC) deps --report /repo/$(REPORTS)/osv.json $(OSV_EXPECT) --fail-on $(SECURITY_FAIL_ON) --fail-on-dev $(SECURITY_FAIL_ON_DEV) $(ACCEPTED)
else
	@echo security-deps: nothing to scan for LANES=$(LANES)
endif

security-sbom-%: inventory-%
	@$(SEC) sbom --inventory /repo/$(INVENTORY)/$*.tsv --name $* > $(REPORTS)/$*.cdx.json

# --- secrets (gitleaks, no network) ------------------------------------------------------------------------
# The working tree, then the history. The tree scan leaves out the local files that .gitignore keeps out of the
# repository (a generated .env, IDE state), the history scan does not. site/ is masked in the container.
# gitleaks exits 0 with an empty report when git refuses the repository (a bind mount owned by another user,
# as on a CI runner) or when it read nothing, so its stderr is kept and security.py fails a scan that read
# no commit or no byte; the container also gets a safe.directory setting (docker-compose.security.yml).
# The history scan walks every branch and every parent of a merge (--all --full-history), not a simplified
# history, so a secret that a merge dropped is still found.
security-secrets: $(addprefix security-secrets-tree-,$(SECRET_SCOPES)) security-secrets-history

# What git says every .gitignore keeps out (the root one and the nested ones, like desktop/.gitignore): the files and
# folders that are untracked AND ignored. Tracked files are never in it. Without git the list is empty, so nothing is left out.
IGNORED_LIST := $(REPORTS)/ignored-paths.txt

security-secrets-tree-%:
	@$(call guard_ignore,$(if $(filter all,$*),.,$*))
	@git ls-files -z --others --ignored --exclude-standard --directory > $(IGNORED_LIST) 2>/dev/null || : > $(IGNORED_LIST)
	$(file > $(REPORTS)/gitleaks-tree-$*.json)
	@$(GITLEAKS) dir $(if $(filter all,$*),.,$*) $(GITLEAKS_FLAGS) > $(REPORTS)/gitleaks-tree-$*.json 2> $(REPORTS)/gitleaks-tree-$*.log || { cat $(REPORTS)/gitleaks-tree-$*.log >&2; exit 1; }
	@$(SEC) secrets --mode tree --ignored /repo/$(IGNORED_LIST) --report /repo/$(REPORTS)/gitleaks-tree-$*.json --log /repo/$(REPORTS)/gitleaks-tree-$*.log

security-secrets-history:
ifneq ($(HISTORY_SKIPPED),)
	@echo security-secrets: the history scan is skipped as requested on the command line - SECURITY_HISTORY=skip
else ifeq ($(wildcard .git),)
	@echo "security-secrets: FAIL there is no .git folder so the history was not scanned: a source archive has none and can say so with SECURITY_HISTORY=skip on the make command line" >&2; exit 1
else
	@$(call guard_ignore,.)
	$(if $(filter true,$(shell git rev-parse --is-shallow-repository 2>/dev/null)),@echo security-secrets: this clone is shallow so the history scan sees only the commits that were fetched: fetch all of them)
	$(file > $(REPORTS)/gitleaks-history.json)
	@$(GITLEAKS) git . $(GITLEAKS_FLAGS) --log-opts="--all --full-history -- $(HISTORY_PATHS) :(exclude)site" > $(REPORTS)/gitleaks-history.json 2> $(REPORTS)/gitleaks-history.log || { cat $(REPORTS)/gitleaks-history.log >&2; exit 1; }
	@$(SEC) secrets --mode history --report /repo/$(REPORTS)/gitleaks-history.json --log /repo/$(REPORTS)/gitleaks-history.log
endif

# --- static analysis (no network) --------------------------------------------------------------------------
security-sast: security-sast-java security-sast-ts

# The image holds the classes of the `backend` service's image: that one is built first and on its own (its
# own command, so the order is the one written here), then the scanner image on top of it (BuildKit cache), so
# the scan is always of the current sources.
security-sast-java:
ifneq ($(SAST_JAVA),)
	@$(STACK) build backend
	@$(STACK) build infra-sast-java
	$(file > $(REPORTS)/spotbugs.xml)
	@$(STACKQ) run --rm -T infra-sast-java > $(REPORTS)/spotbugs.xml
	@$(SEC) sast-java --report /repo/$(REPORTS)/spotbugs.xml --fail-on $(SECURITY_FAIL_ON_JAVA) $(ACCEPTED)
else ifneq ($(SAST_JAVA_WANTED),)
	@echo "security-sast-java: FAIL the backend has no pom.xml or no Dockerfile: its classes were not analyzed" >&2; exit 1
else
	@echo security-sast-java: skipped - the backend is not in LANES=$(LANES)
endif

# ESLint exits 1 when it found an error: accepted here and judged by security.py (2 is a failure of ESLint).
security-sast-ts:
ifneq ($(SAST_TS_MISSING),)
	@echo "security-sast-ts: FAIL $(SAST_TS_MISSING) has no src folder: its sources were not analyzed" >&2; exit 1
else ifneq ($(SAST_TS_LANES),)
	@$(STACK) build infra-sast-ts
	$(file > $(REPORTS)/eslint.json)
	@$(STACKQ) run --rm -T $(TS_MOUNTS) infra-sast-ts $(addsuffix /src,$(SAST_TS_LANES)) > $(REPORTS)/eslint.json || test $$? -eq 1
	@$(SEC) sast-ts --report /repo/$(REPORTS)/eslint.json --fail-on $(SECURITY_FAIL_ON) $(ACCEPTED)
else
	@echo security-sast-ts: skipped - neither the frontend nor the desktop lane is in LANES=$(LANES)
endif

# --- the negative tests: the scanners must refuse what is planted --------------------------------------------
# Everything planted is made up and generated by `security.py plant` into infra/reports/selftest, which git
# ignores and the scan of the tree skips. The thresholds are fixed here, so a looser SECURITY_FAIL_ON cannot
# make the proof pass or fail.
SELFTEST := $(REPORTS)/selftest
PLANT = $(TOOLS) $(SECURITY_PY) plant
GITLEAKS_CONFIG := /repo/infra/security/gitleaks.toml

security-selftest:
	@$(MAKE) -k --no-print-directory security-selftest-secrets security-selftest-deps security-selftest-sast-java security-selftest-sast-ts

# The folders come first and on their own: make expands a whole recipe before it runs its first line, and
# `$(file > ...)` (which empties a report so an old one is never read) needs the folder to exist by then.
security-selftest-dirs:
	@mkdir -p $(SELFTEST)/lock $(SELFTEST)/java/selftest $(SELFTEST)/ts $(SELFTEST)/empty

# The planted tree is a tar that `security.py plant secrets` writes from gitleaks.toml itself: a made-up GitHub
# token in a plain file, in a file with a `gitleaks:allow` comment and in a file named by a .gitleaksignore; a
# made-up generic token in a file the allowlists do not name; and, for each allowlist of gitleaks.toml, its
# own value in its own path next to a different token. Scanned twice:
#   control  with the defaults of gitleaks (no configuration, the comment and .gitleaksignore honored): every
#            plant is found by its rule and the two silencers are well formed, so they would silence it;
#   real     with the flags and the configuration of `make security`: the comment and .gitleaksignore silence
#            nothing, each allowlist hides its one value, and the different token beside it is found.
# The .gitleaksignore of the planted tree is read by gitleaks even with -i /tmp (it sits in the scanned folder),
# so it is the guard that refuses it: the selftest runs the guard on the planted tree, then removes the file for
# the real scan, whose other plants must still be found.
# A scan of an empty folder exits 0 with `[]`, as one that git refused does: the judge must refuse it, and for
# that reason (no byte read), not for any other.
SELFTEST_SCAN = $(STACKQ) run --rm -T -v ./$(SELFTEST)/tree:/selftest:ro -w /selftest infra-gitleaks dir .
GITLEAKS_DEFAULTS := --no-banner --no-color --redact --exit-code 0 --report-format json --report-path -

security-selftest-secrets: security-selftest-dirs
	@rm -rf $(SELFTEST)/tree
	@mkdir -p $(SELFTEST)/tree
	@$(PLANT) secrets --config $(GITLEAKS_CONFIG) > $(SELFTEST)/plant.tar
	@tar --no-same-owner -xf $(SELFTEST)/plant.tar -C $(SELFTEST)/tree
	$(file > $(SELFTEST)/control.json)
	@$(SELFTEST_SCAN) $(GITLEAKS_DEFAULTS) > $(SELFTEST)/control.json
	@$(SEC) secrets --selftest control --config $(GITLEAKS_CONFIG) --report /repo/$(SELFTEST)/control.json
	@if ( $(call guard_ignore,$(SELFTEST)/tree) ) >/dev/null 2>&1; then echo "secrets: selftest FAILED: a .gitleaksignore in the scanned folder was accepted" >&2; exit 1; else echo "secrets: selftest ok: a .gitleaksignore in the scanned folder is refused before the scan"; fi
	@rm -f $(SELFTEST)/tree/.gitleaksignore
	$(file > $(SELFTEST)/real.json)
	@$(SELFTEST_SCAN) $(GITLEAKS_FLAGS) > $(SELFTEST)/real.json
	@$(SEC) secrets --selftest real --config $(GITLEAKS_CONFIG) --report /repo/$(SELFTEST)/real.json
	$(file > $(SELFTEST)/empty.json)
	@$(STACKQ) run --rm -T -v ./$(SELFTEST)/empty:/selftest-empty:ro -w /selftest-empty infra-gitleaks dir . $(GITLEAKS_FLAGS) > $(SELFTEST)/empty.json 2> $(SELFTEST)/empty.log
	@$(SEC) secrets --selftest empty --report /repo/$(SELFTEST)/empty.json --log /repo/$(SELFTEST)/empty.log

# lodash 4.17.15 (shipped) and minimist 1.2.0 (development only) are known to carry high and critical advisories.
security-selftest-deps: security-selftest-dirs
	@$(PLANT) lockfile > $(SELFTEST)/lock/package-lock.json
	$(file > $(SELFTEST)/osv.json)
	@$(STACKQ) run --rm -T -v ./$(SELFTEST)/lock/package-lock.json:/repo/selftest/package-lock.json:ro infra-osv scan source -L /repo/selftest/package-lock.json --all-packages --format json > $(SELFTEST)/osv.json || test $$? -eq 1
	@$(SEC) deps --selftest --report /repo/$(SELFTEST)/osv.json --expect /repo/selftest/package-lock.json=selftest --fail-on high --fail-on-dev critical

security-selftest-sast-java: security-selftest-dirs
	@$(PLANT) java > $(SELFTEST)/java/selftest/Vulnerable.java
	@$(STACK) build backend
	@$(STACK) build infra-sast-java
	$(file > $(SELFTEST)/spotbugs.xml)
	@$(STACKQ) run --rm -T -v ./$(SELFTEST)/java:/selftest:ro infra-sast-java --selftest /selftest > $(SELFTEST)/spotbugs.xml
	@$(SEC) sast-java --report /repo/$(SELFTEST)/spotbugs.xml --fail-on medium \
	  --selftest-expect WEAK_MESSAGE_DIGEST_MD5 --selftest-expect SQL_NONCONSTANT_STRING_PASSED_TO_EXECUTE \
	  --selftest-expect XXE_DOCUMENT --selftest-expect COMMAND_INJECTION --selftest-expect SQL_INJECTION_JDBC \
	  --selftest-expect PATH_TRAVERSAL_IN

security-selftest-sast-ts: security-selftest-dirs
	@$(PLANT) ts > $(SELFTEST)/ts/planted.ts
	@$(STACK) build infra-sast-ts
	$(file > $(SELFTEST)/eslint.json)
	@$(STACKQ) run --rm -T -v ./$(SELFTEST)/ts:/scan/selftest-src:ro infra-sast-ts selftest-src > $(SELFTEST)/eslint.json || test $$? -eq 1
	@$(SEC) sast-ts --report /repo/$(SELFTEST)/eslint.json --fail-on high \
	  --selftest-expect no-eval --selftest-expect @microsoft/sdl/no-inner-html \
	  --selftest-expect @microsoft/sdl/no-electron-node-integration --selftest-expect @microsoft/sdl/no-insecure-random
