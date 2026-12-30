# X4: the targets of .github/workflows/release.yml (a `v<version>` tag builds the installers). Included by the root Makefile.
#
#   make release-check   RELEASE_TAG (set by the workflow from the pushed tag) equals VERSION and CHANGELOG.md has the
#                        section of that version; nothing is built or written
#   make release-build   `make -C desktop package package-test`: AppImage, deb and NSIS installer and release/SHA256SUMS.txt
#                        in desktop/release/, then the content checks and the smoke of the Linux packages. Docker only.
#   make release-windows `make -C desktop package-windows`: only the NSIS installer in desktop/release/ (X7, the
#                        on-demand .github/workflows/windows-smoke.yml; the release itself uses release-build)
#   make release-published  X23: infra/reports/published-releases.json, the versions of the repository's published
#                        (non-draft) GitHub Releases, from the API with GITHUB_TOKEN and GITHUB_REPOSITORY (the workflow's
#                        job token, `contents: read`). Fails, leaving no file, when the API fails or nothing is published.
#   make release-notes   desktop/release/RELEASE_NOTES.md: every CHANGELOG.md section from the first version after the
#                        last published release up to that version's own (X23), newest first. Needs release-published.
#   make release-exporters  X21, X22, X26, X27, X28, X29: `make -C exporters package package-godot3 package-unreal package-renpy package-unity package-monogame` write exporters/dist/
#                        shipcheck-godot-<version>.zip, shipcheck-godot3-<version>.zip, shipcheck-unreal-<version>.zip (source only), shipcheck-renpy-<version>.zip, shipcheck-unity-<version>.tgz and shipcheck-monogame-<version>.zip (source only), then all six are copied into desktop/release/ and their lines are
#                        added to SHA256SUMS.txt (infra/scripts/release-exporters.sh). Run after release-build.
#                        GitHub release assets only.
#
# The workflow never creates the tag and the Release is a draft: the owner publishes it.

RELEASE_TAG ?=
export RELEASE_TAG
RELEASE_NOTES := desktop/release/RELEASE_NOTES.md
RELEASE_PUBLISHED_FILE := infra/reports/published-releases.json

EXPORTERS_DIST ?= exporters/dist

.PHONY: release-check release-build release-windows release-notes release-published release-exporters

release-check:
	@$(TOOLS) /repo/infra/scripts/release.py check

release-windows:
	@$(MAKE) --no-print-directory -C desktop package-windows

release-build:
	@$(MAKE) --no-print-directory -C desktop package package-test

release-exporters:
	@$(MAKE) --no-print-directory -C exporters package package-godot3 package-unreal package-renpy package-unity package-monogame SHIPCHECK_VERSION=$(VER)
	@sh infra/scripts/release-exporters.sh $(VER) $(EXPORTERS_DIST)

release-published:
	@mkdir -p infra/reports
	@rm -f $(RELEASE_PUBLISHED_FILE)
	@$(COMPOSE) --profile tools run --rm -T infra-github > $(RELEASE_PUBLISHED_FILE) || { rm -f $(RELEASE_PUBLISHED_FILE); exit 1; }
	@echo release-published: $(RELEASE_PUBLISHED_FILE) written

release-notes:
	@mkdir -p desktop/release
	@$(TOOLS) /repo/infra/scripts/release.py notes > $(RELEASE_NOTES)
	@echo release-notes: $(RELEASE_NOTES) written
