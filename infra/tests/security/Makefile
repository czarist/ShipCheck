# Tests of the wiring of infra/security.mk (task X6); `make test-infra` runs them (test-infra-security).
# What a scanner finds is proved by `make security-selftest` and by test_security.py; here it is which lanes
# are scanned, which are an error, with which thresholds, in which order, and what happens when a tool fails.
#
# Every folder in cases/ is a throwaway layout of a repository (a Makefile, lockfiles, a pom.xml, source
# folders); its Makefile includes wrap.mk, which defines what the root Makefile defines and stands in for
# Docker with fake-compose.sh (no container, no network, nothing outside this folder is touched).
# cases-git/ holds copies of a layout that have a `.git` folder (empty: the fake needs none) and, for two of them,
# a .gitleaksignore; it is made when this file is read, git ignores it and the last line of `test` removes it.
#   - dry runs (`make -n`) check the commands that would run, which lanes are named in them and in which order;
#   - real runs let the recipes run against the fake, which records its arguments in out/<case>.log and fails
#     on request (FAKE_FAIL names an argument of the call, FAKE_EXIT the status): they prove that every part
#     runs to the end, that a failure of a tool fails the run, that only osv-scanner and ESLint may exit 1
#     for "findings", that a report is judged only after its scanner ended well, and that a missing lockfile,
#     source folder or .git is a failure (a dry run does not run `exit 1`, so those are real runs).
# Plain make functions and plain commands only: it needs nothing but GNU make 4.2 and sh.
#
# Phrases in the expectations use ~ for a space: "is~not~set" is the text "is not set".

NOTHING :=
SPACE := $(NOTHING) $(NOTHING)
define NL


endef
OUT := $(abspath out)
HAS_OUT := $(shell mkdir -p out/selftest)  # the selftest folder too: a dry run does not run the `mkdir` of its recipe
# The copies of the `full` layout that have a .git folder: plain, with a .gitleaksignore at the root and with one in a lane.
GIT_CASES := $(shell rm -rf cases-git && mkdir -p cases-git && cp -R cases/full cases-git/full && cp -R cases/full cases-git/root-ignore \
  && cp -R cases/full cases-git/lane-ignore && mkdir cases-git/full/.git cases-git/root-ignore/.git cases-git/lane-ignore/.git \
  && touch cases-git/root-ignore/.gitleaksignore cases-git/lane-ignore/frontend/.gitleaksignore && echo ready)
$(if $(filter ready,$(GIT_CASES)),,$(error the layouts with a .git folder could not be made: $(GIT_CASES)))

# $(1) case, $(2) layout in cases/, $(3) arguments of make. Dry run: stores <case>_OUT and <case>_RC.
# MAKEFLAGS is emptied so that nothing given to this make (a LANES=, a -j) reaches the cases.
define RUN_DRY
$(1)_OUT := $$(shell MAKEFLAGS= $$(MAKE) --no-print-directory -C cases/$(2) -n $(3) 2>&1)
$(1)_RC := $$(.SHELLSTATUS)
endef

# $(1) case, $(2) layout, $(3) arguments, $(4) argument of the fake call that fails ($(5) with this status),
# $(6) an assignment for the ENVIRONMENT of the run (a variable that must not count).
define RUN_REAL
IGNORE_$(1) := $$(file > $(OUT)/$(1).log)
$(1)_OUT := $$(shell FAKE_LOG=$(OUT)/$(1).log FAKE_FAIL=$(4) FAKE_EXIT=$(5) $(6) MAKEFLAGS= $$(MAKE) --no-print-directory -C cases/$(2) $(3) 2>&1)
$(1)_RC := $$(.SHELLSTATUS)
endef

logof = $(file < $(OUT)/$(1).log)
squash = $(subst $(SPACE),~,$(subst $(NL),~,$(1)))
# The text before the first occurrence of the word $(2) (written with ~) in the text $(1).
before = $(firstword $(subst @@@,$(SPACE),$(subst $(2),@@@,$(call squash,$(1)))))

# $(1) case, $(2) expected status: zero or nonzero, $(3) phrases that must be in the output,
# $(4) phrases that must not. Fails with the whole output.
CHECK = $(strip \
  $(if $(filter zero,$(2)),$(if $(filter 0,$($(1)_RC)),,$(error case $(1): expected status 0, got $($(1)_RC): $($(1)_OUT))),\
                           $(if $(filter 0,$($(1)_RC)),$(error case $(1): expected a failure, got status 0: $($(1)_OUT)))) \
  $(foreach p,$(3),$(if $(findstring $(subst ~, ,$(p)),$($(1)_OUT)),,$(error case $(1): "$(subst ~, ,$(p))" is missing from: $($(1)_OUT)))) \
  $(foreach p,$(4),$(if $(findstring $(subst ~, ,$(p)),$($(1)_OUT)),$(error case $(1): "$(subst ~, ,$(p))" must not be in: $($(1)_OUT)))))

# The same for the calls the fake recorded: $(1) case, $(2) phrases that must be in them, $(3) that must not.
CALLS = $(strip \
  $(foreach p,$(2),$(if $(findstring $(subst ~, ,$(p)),$(call logof,$(1))),,$(error case $(1): "$(subst ~, ,$(p))" is missing from the calls: $(call logof,$(1))))) \
  $(foreach p,$(3),$(if $(findstring $(subst ~, ,$(p)),$(call logof,$(1))),$(error case $(1): "$(subst ~, ,$(p))" must not be in the calls: $(call logof,$(1))))))

# $(1) case, $(2) a phrase and $(3) another one that must come before it: in the output, and in the calls.
BEFORE_OUT = $(if $(findstring $(3),$(call before,$($(1)_OUT),$(2))),,$(error case $(1): "$(3)" must come before "$(2)" in: $($(1)_OUT)))
BEFORE_CALLS = $(if $(findstring $(3),$(call before,$(call logof,$(1)),$(2))),,$(error case $(1): "$(3)" must come before "$(2)" in the calls: $(call logof,$(1))))

# --- dependencies: which lockfiles and SBOMs are read; a lane of this project without any is an error ---------
# (the lanes are given on the command line where a layout has fewer than the three lanes and the tooling lockfile)
$(eval $(call RUN_DRY,deps_npm_only,npm-only,security-deps LANES='frontend desktop'))
$(eval $(call RUN_DRY,deps_maven,maven,security-deps LANES='backend frontend'))
$(eval $(call RUN_DRY,deps_nested,maven-nested,security-deps LANES='backend frontend'))
$(eval $(call RUN_DRY,deps_full,full,security-deps))
$(eval $(call RUN_DRY,deps_frontend,full,security-deps LANES=frontend))
$(eval $(call RUN_DRY,deps_infra,full,security-deps LANES=infra))
$(eval $(call RUN_DRY,deps_thresholds,full,security-deps SECURITY_FAIL_ON=critical SECURITY_FAIL_ON_DEV=low))
$(eval $(call RUN_DRY,deps_unknown_lane,npm-only,security-deps LANES='frontend desktop docs'))
$(eval $(call RUN_REAL,deps_empty,empty,security-deps,,))
$(eval $(call RUN_REAL,deps_no_backend,npm-only,security-deps,,))
$(eval $(call RUN_REAL,deps_no_pom,npm-only,security-deps LANES=backend,,))
$(eval $(call RUN_REAL,deps_no_desktop,maven,security-deps LANES='backend frontend desktop',,))

# --- secrets: the scope of the tree scan and of the history scan, the .git folder and the ignore files ---------
$(eval $(call RUN_DRY,secrets_all,../cases-git/full,security-secrets))
$(eval $(call RUN_DRY,secrets_lanes,../cases-git/full,security-secrets LANES='frontend desktop'))
$(eval $(call RUN_DRY,secrets_no_git,full,security-secrets))
$(eval $(call RUN_DRY,secrets_skip,full,security-secrets SECURITY_HISTORY=skip))
$(eval $(call RUN_REAL,history_no_git,full,security-secrets,,))
$(eval $(call RUN_REAL,history_skip_env,full,security-secrets,,,SECURITY_HISTORY=skip))
$(eval $(call RUN_REAL,history_skip_argument,full,security-secrets SECURITY_HISTORY=skip,,))
$(eval $(call RUN_REAL,history_skip_other,full,security-secrets SECURITY_HISTORY=yes,,))
$(eval $(call RUN_REAL,ignore_root,../cases-git/root-ignore,security-secrets,,))
$(eval $(call RUN_REAL,ignore_lane,../cases-git/lane-ignore,security-secrets LANES=frontend,,))
# The tree scan of one lane does not read the root file, the history scan of the repository does.
$(eval $(call RUN_REAL,ignore_root_history,../cases-git/root-ignore,security-secrets LANES=frontend,,))

# --- static analysis ---------------------------------------------------------------------------------------------
$(eval $(call RUN_DRY,java_full,full,security-sast-java))
$(eval $(call RUN_DRY,java_threshold,full,security-sast-java SECURITY_FAIL_ON_JAVA=high))
$(eval $(call RUN_DRY,java_not_in_lanes,full,security-sast-java LANES=frontend))
$(eval $(call RUN_DRY,selftest_java,full,security-selftest-sast-java))
$(eval $(call RUN_REAL,java_no_dockerfile,maven,security-sast-java,,))
$(eval $(call RUN_DRY,ts_full,full,security-sast-ts))
$(eval $(call RUN_DRY,ts_desktop_only,full,security-sast-ts LANES=desktop))
$(eval $(call RUN_DRY,ts_not_in_lanes,full,security-sast-ts LANES=backend))
$(eval $(call RUN_REAL,ts_no_src,npm-only,security-sast-ts,,))
$(eval $(call RUN_REAL,ts_no_src_one_lane,npm-only,security-sast-ts LANES=frontend,,))

# --- the whole run -----------------------------------------------------------------------------------------------
$(eval $(call RUN_DRY,security_all,../cases-git/full,security))

# --- real runs against the fake ---------------------------------------------------------------------------------
$(eval $(call RUN_REAL,real_ok,../cases-git/full,security,,))
$(eval $(call RUN_REAL,gitleaks_fails,../cases-git/full,security,infra-gitleaks,1))
$(eval $(call RUN_REAL,osv_findings,../cases-git/full,security,infra-osv,1))
$(eval $(call RUN_REAL,osv_broken,../cases-git/full,security,infra-osv,2))
$(eval $(call RUN_REAL,eslint_findings,../cases-git/full,security,infra-sast-ts,1))
$(eval $(call RUN_REAL,eslint_broken,../cases-git/full,security,infra-sast-ts,2))
$(eval $(call RUN_REAL,spotbugs_fails,../cases-git/full,security,infra-sast-java,1))
$(eval $(call RUN_REAL,judge_fails,../cases-git/full,security,secrets,1))
# A report from an earlier run must not survive a run that stops before its scanner: the build fails here.
STALE := $(file > $(OUT)/spotbugs.xml,STALE)
$(eval $(call RUN_REAL,stale_report,full,security-sast-java,build,1))

LOCK_FRONTEND := -L~/repo/frontend/package-lock.json
LOCK_DESKTOP := -L~/repo/desktop/package-lock.json
LOCK_INFRA := -L~/repo/infra/security/eslint/package-lock.json
NO_LOCK := has~no~package-lock.json~and~no~pom.xml:~its~dependencies~were~not~scanned
LEAKS_FLAGS := --no-banner~--no-color~--redact~--exit-code~0~--ignore-gitleaks-allow~-i~/tmp~--config~/repo/infra/security/gitleaks.toml~--report-format~json~--report-path~-
JUDGES := security.py~sbom security.py~deps security.py~secrets~--mode~tree security.py~secrets~--mode~history security.py~sast-java security.py~sast-ts
GUARD := test~!~-e
NO_GIT := there~is~no~.git~folder~so~the~history~was~not~scanned

.PHONY: test
test:
	$(call CHECK,deps_npm_only,zero,$(LOCK_FRONTEND)~$(LOCK_DESKTOP)~--all-packages --expect~/repo/frontend/package-lock.json=frontend~--expect~/repo/desktop/package-lock.json=desktop -v~./frontend/package-lock.json:/repo/frontend/package-lock.json:ro~-v~./desktop/package-lock.json:/repo/desktop/package-lock.json:ro --fail-on~high~--fail-on-dev~critical~--accepted~/repo/infra/security/accepted.tsv,STUB-inventory cdx.json =backend =infra skipped FAIL)
	$(call CHECK,deps_maven,zero,STUB-inventory-backend /repo/infra/scripts/security.py~sbom~--inventory~/repo/./backend.tsv~--name~backend~>~../../out/backend.cdx.json $(LOCK_FRONTEND)~-L~/reports/backend.cdx.json~--all-packages --expect~/repo/frontend/package-lock.json=frontend~--expect~/reports/backend.cdx.json=backend,=desktop =infra skipped FAIL)
	$(call BEFORE_OUT,deps_maven,sbom,STUB-inventory-backend)
	$(call BEFORE_OUT,deps_maven,scan~source,security.py~sbom)
	$(call CHECK,deps_nested,zero,STUB-inventory-backend security.py~sbom~--inventory~/repo/./backend.tsv~--name~backend --expect~/reports/backend.cdx.json=backend,FAIL)
	$(call CHECK,deps_full,zero,STUB-inventory-backend $(LOCK_FRONTEND)~$(LOCK_DESKTOP)~$(LOCK_INFRA)~-L~/reports/backend.cdx.json --expect~/repo/infra/security/eslint/package-lock.json=infra -v~./infra/security/eslint/package-lock.json:/repo/infra/security/eslint/package-lock.json:ro --fail-on~high~--fail-on-dev~critical,skipped FAIL)
	$(call CHECK,deps_frontend,zero,$(LOCK_FRONTEND)~--all-packages --expect~/repo/frontend/package-lock.json=frontend~--fail-on,skipped =desktop =backend =infra eslint/package-lock.json STUB-inventory FAIL)
	$(call CHECK,deps_infra,zero,$(LOCK_INFRA)~--all-packages --expect~/repo/infra/security/eslint/package-lock.json=infra~--fail-on,skipped =frontend =desktop =backend FAIL)
	$(call CHECK,deps_thresholds,zero,--fail-on~critical~--fail-on-dev~low,--fail-on~high)
	$(call CHECK,deps_unknown_lane,zero,security-deps:~skipped~docs~-~no~package-lock.json~or~pom.xml $(LOCK_FRONTEND) $(LOCK_DESKTOP),FAIL)
	$(call CHECK,deps_empty,nonzero,security-deps:~FAIL~backend~frontend~desktop~infra~$(NO_LOCK),skipped scan~source)
	$(call CALLS,deps_empty,,infra-osv)
	$(call CHECK,deps_no_backend,nonzero,security-deps:~FAIL~backend~infra~$(NO_LOCK),skipped scan~source)
	$(call CHECK,deps_no_pom,nonzero,security-deps:~FAIL~backend~$(NO_LOCK),skipped scan~source)
	$(call CHECK,deps_no_desktop,nonzero,security-deps:~FAIL~desktop~$(NO_LOCK),skipped scan~source)
	$(call CALLS,deps_no_desktop,,infra-osv security.py~deps)
	$(call CHECK,secrets_all,zero,infra-gitleaks~dir~.~$(LEAKS_FLAGS)~>~../../out/gitleaks-tree-all.json git~ls-files~-z~--others~--ignored~--exclude-standard~--directory~>~../../out/ignored-paths.txt security.py~secrets~--mode~tree~--ignored~/repo/../../out/ignored-paths.txt~--report~/repo/../../out/gitleaks-tree-all.json~--log~/repo/../../out/gitleaks-tree-all.log infra-gitleaks~git~.~--no-banner --log-opts="--all~--full-history~--~.~:(exclude)site" security.py~secrets~--mode~history~--report~/repo/../../out/gitleaks-history.json~--log~/repo/../../out/gitleaks-history.log 2>~../../out/gitleaks-history.log $(GUARD)~./.gitleaksignore,$(NO_GIT) dir~frontend --log-opts="--all~--~)
	$(call BEFORE_OUT,secrets_all,infra-gitleaks~dir~.,$(GUARD)~./.gitleaksignore)
	$(call BEFORE_OUT,secrets_all,security.py~secrets~--mode~tree,git~ls-files~-z~--others~--ignored~--exclude-standard~--directory)
	$(call BEFORE_OUT,secrets_all,infra-gitleaks~git~.,$(GUARD)~./.gitleaksignore)
	$(call CHECK,secrets_lanes,zero,$(GUARD)~frontend/.gitleaksignore infra-gitleaks~dir~frontend~--no-banner $(GUARD)~desktop/.gitleaksignore infra-gitleaks~dir~desktop~--no-banner gitleaks-tree-frontend.json gitleaks-tree-desktop.json --log-opts="--all~--full-history~--~frontend~desktop~:(exclude)site",dir~.~ gitleaks-tree-all $(NO_GIT))
	$(call BEFORE_OUT,secrets_lanes,infra-gitleaks~dir~frontend,$(GUARD)~frontend/.gitleaksignore)
	$(call CHECK,secrets_no_git,zero,infra-gitleaks~dir~.~--no-banner security.py~secrets~--mode~tree security-secrets:~FAIL~$(NO_GIT),infra-gitleaks~git --mode~history gitleaks-history.json)
	$(call CHECK,secrets_skip,zero,infra-gitleaks~dir~.~--no-banner security.py~secrets~--mode~tree the~history~scan~is~skipped~as~requested~on~the~command~line~-~SECURITY_HISTORY=skip,infra-gitleaks~git --mode~history gitleaks-history.json $(NO_GIT))
	$(call CHECK,history_no_git,nonzero,security-secrets:~FAIL~$(NO_GIT),skipped)
	$(call CALLS,history_no_git,infra-gitleaks~dir~. security.py~secrets~--mode~tree,infra-gitleaks~git security.py~secrets~--mode~history)
	$(call CHECK,history_skip_env,nonzero,security-secrets:~FAIL~$(NO_GIT),skipped~as~requested)
	$(call CALLS,history_skip_env,,infra-gitleaks~git)
	$(call CHECK,history_skip_argument,zero,the~history~scan~is~skipped~as~requested~on~the~command~line,FAIL)
	$(call CALLS,history_skip_argument,infra-gitleaks~dir~. security.py~secrets~--mode~tree,infra-gitleaks~git security.py~secrets~--mode~history)
	$(call CHECK,history_skip_other,nonzero,security-secrets:~FAIL~$(NO_GIT),skipped~as~requested)
	$(call CHECK,ignore_root,nonzero,security-secrets:~FAIL~./.gitleaksignore~exists:~gitleaks~reads~it~from~the~folder~it~scans~whatever~the~flags~are,)
	$(call CALLS,ignore_root,,infra-gitleaks security.py)
	$(call CHECK,ignore_lane,nonzero,security-secrets:~FAIL~frontend/.gitleaksignore~exists:,./.gitleaksignore~exists)
	$(call CALLS,ignore_lane,,infra-gitleaks security.py)
	$(call CHECK,ignore_root_history,nonzero,security-secrets:~FAIL~./.gitleaksignore~exists:,frontend/.gitleaksignore)
	$(call CALLS,ignore_root_history,infra-gitleaks~dir~frontend security.py~secrets~--mode~tree,infra-gitleaks~git security.py~secrets~--mode~history)
	$(call CHECK,java_full,zero,build~backend~sh~../../fake-compose.sh build~infra-sast-java~sh~../../fake-compose.sh --progress~quiet~--profile~dev~--profile~tools~-f~docker-compose.yml~run~--rm~-T~infra-sast-java~>~../../out/spotbugs.xml security.py~sast-java~--report~/repo/../../out/spotbugs.xml~--fail-on~medium~--accepted~/repo/infra/security/accepted.tsv,skipped FAIL build~backend~infra-sast-java)
	$(call BEFORE_OUT,java_full,build~infra-sast-java,build~backend)
	$(call BEFORE_OUT,java_full,run~--rm~-T~infra-sast-java,build~infra-sast-java)
	$(call BEFORE_OUT,java_full,sast-java~--report,infra-sast-java~>)
	$(call CHECK,java_threshold,zero,sast-java~--report~/repo/../../out/spotbugs.xml~--fail-on~high~--accepted,--fail-on~medium)
	$(call CHECK,java_not_in_lanes,zero,security-sast-java:~skipped~-~the~backend~is~not~in~LANES=frontend,FAIL infra-sast-java~> build~backend sast-java~--report)
	$(call CHECK,selftest_java,zero,build~backend~sh~../../fake-compose.sh build~infra-sast-java~sh~../../fake-compose.sh,build~backend~infra-sast-java)
	$(call BEFORE_OUT,selftest_java,build~infra-sast-java,build~backend)
	$(call BEFORE_OUT,selftest_java,infra-sast-java~--selftest,build~infra-sast-java)
	$(call CHECK,java_no_dockerfile,nonzero,security-sast-java:~FAIL~the~backend~has~no~pom.xml~or~no~Dockerfile,skipped)
	$(call CALLS,java_no_dockerfile,,build security.py~sast-java)
	$(call CHECK,ts_full,zero,build~infra-sast-ts -v~./frontend/src:/scan/frontend/src:ro~-v~./desktop/src:/scan/desktop/src:ro~infra-sast-ts~frontend/src~desktop/src~>~../../out/eslint.json security.py~sast-ts~--report~/repo/../../out/eslint.json~--fail-on~high~--accepted,skipped FAIL)
	$(call BEFORE_OUT,ts_full,sast-ts~--report,infra-sast-ts~frontend/src)
	$(call CHECK,ts_desktop_only,zero,-v~./desktop/src:/scan/desktop/src:ro~infra-sast-ts~desktop/src~>,frontend/src skipped FAIL)
	$(call CHECK,ts_not_in_lanes,zero,security-sast-ts:~skipped~-~neither~the~frontend~nor~the~desktop~lane~is~in~LANES=backend,FAIL build~infra-sast-ts sast-ts~--report)
	$(call CHECK,ts_no_src,nonzero,security-sast-ts:~FAIL~frontend~desktop~has~no~src~folder:~its~sources~were~not~analyzed,skipped)
	$(call CALLS,ts_no_src,,infra-sast-ts security.py~sast-ts)
	$(call CHECK,ts_no_src_one_lane,nonzero,security-sast-ts:~FAIL~frontend~has~no~src~folder,desktop)
	$(call CHECK,security_all,zero,-k~--no-print-directory~security-deps~security-secrets~security-sast-java~security-sast-ts infra-osv~scan~source infra-gitleaks~dir~. infra-gitleaks~git~. infra-sast-java~> infra-sast-ts~frontend/src,)
	$(call CHECK,real_ok,zero,,)
	$(call CALLS,real_ok,infra-osv~scan~source~-L~/repo/frontend/package-lock.json infra-gitleaks~dir~.~--no-banner infra-gitleaks~git~.~--no-banner run~--rm~-T~infra-sast-java infra-sast-ts~frontend/src~desktop/src $(JUDGES),)
	$(call BEFORE_CALLS,real_ok,scan~source,security.py~sbom)
	$(call BEFORE_CALLS,real_ok,security.py~deps,infra-osv~scan~source)
	$(call BEFORE_CALLS,real_ok,build~infra-sast-java,build~backend)
	$(call BEFORE_CALLS,real_ok,run~--rm~-T~infra-sast-java,build~infra-sast-java)
	$(call CALLS,real_ok,,build~backend~infra-sast-java)
	$(call BEFORE_CALLS,real_ok,security.py~sast-java,run~--rm~-T~infra-sast-java)
	$(call BEFORE_CALLS,real_ok,security.py~secrets~--mode~tree,infra-gitleaks~dir~.)
	$(call BEFORE_CALLS,real_ok,security.py~sast-ts,infra-sast-ts~frontend/src)
	$(call CHECK,gitleaks_fails,nonzero,,)
	$(call CALLS,gitleaks_fails,infra-osv~scan~source security.py~deps run~--rm~-T~infra-sast-java security.py~sast-java security.py~sast-ts,security.py~secrets)
	$(call CHECK,osv_findings,zero,,)
	$(call CALLS,osv_findings,security.py~deps $(JUDGES),)
	$(call CHECK,osv_broken,nonzero,,)
	$(call CALLS,osv_broken,infra-osv~scan~source security.py~sast-java security.py~sast-ts,security.py~deps)
	$(call CHECK,eslint_findings,zero,,)
	$(call CALLS,eslint_findings,security.py~sast-ts $(JUDGES),)
	$(call CHECK,eslint_broken,nonzero,,)
	$(call CALLS,eslint_broken,infra-sast-ts~frontend/src security.py~deps security.py~sast-java,security.py~sast-ts)
	$(call CHECK,spotbugs_fails,nonzero,,)
	$(call CALLS,spotbugs_fails,run~--rm~-T~infra-sast-java security.py~deps security.py~sast-ts,security.py~sast-java)
	$(call CHECK,judge_fails,nonzero,,)
	$(call CALLS,judge_fails,infra-gitleaks~dir~. security.py~secrets~--mode~tree security.py~deps security.py~sast-ts,)
	$(call CHECK,stale_report,nonzero,,)
	$(call CALLS,stale_report,build~backend,build~infra-sast-java run~--rm~-T~infra-sast-java security.py~sast-java)
	$(if $(strip $(file < $(OUT)/spotbugs.xml)),$(error stale_report: the report of an earlier run is still in spotbugs.xml: $(file < $(OUT)/spotbugs.xml)))
	@rm -rf cases-git
	@echo security tests: 43 cases ok
