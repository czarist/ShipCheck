# X4: the targets of .github/workflows/release.yml (a `v<version>` tag builds the installers). Included by the root Makefile.
#
#   make release-check   RELEASE_TAG (set by the workflow from the pushed tag) equals VERSION and CHANGELOG.md has the
#                        section of that version; nothing is built or written
#   make release-build   `make -C desktop package package-test`: AppImage, deb and NSIS installer and release/SHA256SUMS.txt
#                        in desktop/release/, then the content checks and the smoke of the Linux packages. Docker only.
#   make release-windows `make -C desktop package-windows`: only the NSIS installer in desktop/release/ (X7, the
#                        on-demand .github/workflows/windows-smoke.yml; the release itself uses release-build)
#   make release-notes   desktop/release/RELEASE_NOTES.md: the CHANGELOG.md section of that version (the Release text)
#
# The workflow never creates the tag and the Release is a draft: the owner publishes it.

RELEASE_TAG ?=
export RELEASE_TAG
RELEASE_NOTES := desktop/release/RELEASE_NOTES.md

.PHONY: release-check release-build release-windows release-notes

release-check:
	@$(TOOLS) /repo/infra/scripts/release.py check

release-windows:
	@$(MAKE) --no-print-directory -C desktop package-windows

release-build:
	@$(MAKE) --no-print-directory -C desktop package package-test

release-notes:
	@mkdir -p desktop/release
	@$(TOOLS) /repo/infra/scripts/release.py notes > $(RELEASE_NOTES)
	@echo release-notes: $(RELEASE_NOTES) written
