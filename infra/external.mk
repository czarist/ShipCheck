# X2 stage 2: the Electron `external` run against the integrated stack. Included by the root Makefile.
#
#   make env                                         (once) a local .env with a generated session token
#   make frontend-build                              the production build of the Angular app (the Electron run loads it)
#   make desktop-image                               the desktop test image (Electron, Xvfb), built once
#   make up smoke smoke-external EXTERNAL=1          the stack with docker-compose.external.yml, the smoke checks over both
#                                                    origins, then the real Electron app against that backend
#   make down EXTERNAL=1
#
# `make smoke-external` changes nothing in the stack: it does not start, stop or recreate a container of it. It
# checks what the run needs (infra/scripts/smoke-external.sh, with a message that names the fix for each), runs the
# desktop service `desktop-external` through Docker Compose itself, not through `make -C desktop external` (which
# reports every failure as exit status 2), so the exit status of this target is the one of the check: 0, or one of
# the codes of desktop/README.md (20 to 30), printed with its key. The container's flags are read from
# `docker inspect` while it runs and checked by `infra-smoke container`; its output is scanned for the secrets
# before it is shown. The session token never appears on a command line or in any output.
# The script needs sh (like `make env`): Linux, macOS, Git Bash.

.PHONY: frontend-build desktop-image smoke-external

# Each is a sub-make alone on its line, so `make -n` stays a dry run.
frontend-build:
	@$(MAKE) -C frontend build

desktop-image:
	@$(MAKE) -C desktop image

# The compose command lines are passed as they are (they hold no secret: the token is read from the environment
# file or the shell by Compose itself). SMOKE_EXTERNAL_NETWORK, when set in the environment, names another network.
smoke-external:
	@SMOKE_EXTERNAL_STACK="$(STACK)" SMOKE_EXTERNAL_PREFLIGHT="$(PREFLIGHT)" SMOKE_EXTERNAL_ENV_FILE="$(ENV_FILE)" sh infra/scripts/smoke-external.sh
