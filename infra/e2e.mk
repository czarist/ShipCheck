# X8: the end-to-end run of the UI against the integrated stack. Included by the root Makefile.
#
#   make env                                  (once) a local .env with a generated session token
#   make samples                              the sample builds and the Input Sequence recordings (X3, X8), into the Docker volume
#   make frontend-build                       the production build of the Angular app
#   make desktop-image                        the desktop test image (Electron, Xvfb, Playwright), built once
#   make up EXTERNAL=1                        the stack with docker-compose.external.yml (origin app://shipcheck, Host name backend)
#   make e2e                                  the run: the real Electron app drives every screen against the real backend
#   make down EXTERNAL=1
#
# `make e2e` builds the image `shipcheck-infra-e2e` (the desktop image plus the ffmpeg of Playwright) if it does not exist, then runs infra/scripts/e2e.sh.
# It changes nothing in the stack. Screenshots (one per screen and state), the video of the whole run and the JSON report are written
# to infra/reports/e2e/ (git-ignored). E2E_SLOWMO is the pause in milliseconds after each step so the video can be followed (default
# 1000; `make e2e E2E_SLOWMO=0` skips the pauses, as CI would); `make e2e E2E_VIDEO=0` skips the recording.
# The script needs sh (like `make env`): Linux, macOS, Git Bash.

E2E_SLOWMO ?= 1000
E2E_VIDEO ?= 1
E2E_COMPOSE := docker compose -p shipcheck --env-file $(ENV_FILE) --project-directory infra/e2e -f infra/e2e/docker-compose.yml
export E2E_SLOWMO E2E_VIDEO

.PHONY: e2e e2e-image

# Built once; a cached build is a no-op. The service needs the external network and volume names to load, which are defaults here.
e2e-image:
	@$(E2E_COMPOSE) build infra-e2e

e2e: e2e-image
	@E2E_STACK="$(STACK)" E2E_PREFLIGHT="$(PREFLIGHT)" E2E_COMPOSE="$(E2E_COMPOSE)" sh infra/scripts/e2e.sh
