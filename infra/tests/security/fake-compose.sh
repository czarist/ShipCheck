#!/bin/sh
# Stands in for `docker compose` in the real runs of infra/tests/security/Makefile: it runs no container. It
# appends its arguments to $FAKE_LOG and fails with status $FAKE_EXIT (default 1) when one of them is
# $FAKE_FAIL, for example `infra-gitleaks` (a scanner) or `deps` (the judgement of security.py). A `build`
# call is spared unless FAKE_FAIL is `build`, so that `infra-sast-ts` fails the scan and not the image build.
echo "$*" >> "$FAKE_LOG"
building=
for argument in "$@"; do
  if [ "$argument" = build ]; then
    building=yes
  fi
done
if [ -n "$FAKE_FAIL" ] && { [ "$FAKE_FAIL" = build ] || [ -z "$building" ]; }; then
  for argument in "$@"; do
    if [ "$argument" = "$FAKE_FAIL" ]; then
      exit "${FAKE_EXIT:-1}"
    fi
  done
fi
exit 0
