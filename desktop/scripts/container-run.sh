#!/bin/sh
# Entry of the desktop-test container (docs/testing.md layers 1, 3 and 6, desktop lane).
#
#   desktop-run typecheck | build | unit | functional | test
#
# /src is the lane folder, mounted read-only. The work happens on a private copy in /opt/desktop
# (which already holds node_modules from the image), so nothing is ever written to the host:
# no ownership problems on a CI runner whose uid differs from the container's.
# `test` runs every step to the end and reports each exit code (AGENTS.md, testing doctrine 2).
set -u

WORK=/opt/desktop
mode="${1:-test}"
if [ "$#" -gt 0 ]; then shift; fi
failed=0
summary=""

prepare() {
  # The image is valid while the dependencies are the same: a version bump of package.json
  # (`make version`) is not a reason to rebuild it (scripts/image-sync.mjs).
  node /src/scripts/image-sync.mjs /src "$WORK" || return 2
  (cd /src && tar cf - --exclude=./node_modules --exclude=./dist --exclude=./dist-test \
    --exclude=./coverage --exclude=./test-results --exclude=./playwright-report \
    --exclude=./renderer .) | (cd "$WORK" && tar xf -) || return 2
  if [ -f /frontend-build/index.html ]; then
    mkdir -p "$WORK/renderer" && cp -R /frontend-build/. "$WORK/renderer/" || return 2
    echo "renderer: copied the frontend production build"
  else
    echo "renderer: no frontend build mounted, the tests use the built-in fixture renderer only"
  fi
}

step() {
  name="$1"
  shift
  echo ""
  echo "=== desktop: $name ==="
  start=$(date +%s)
  "$@"
  code=$?
  elapsed=$(($(date +%s) - start))
  summary="${summary}  ${name}: exit ${code} in ${elapsed}s
"
  if [ "$code" -ne 0 ]; then failed=1; fi
}

typecheck() { ./node_modules/.bin/tsc -p tsconfig.json --noEmit; }
build() { node scripts/build.mjs && node scripts/build.mjs --test; }
unit() { ./node_modules/.bin/vitest run --coverage && node scripts/coverage-gate.mjs; }
functional() {
  xvfb-run -a --server-args="-screen 0 1280x1024x24 -nolisten tcp" \
    ./node_modules/.bin/playwright test "$@"
}

prepare || exit $?
cd "$WORK" || exit 2

case "$mode" in
  typecheck) step typecheck typecheck ;;
  build) step build build ;;
  unit) step unit unit ;;
  functional) step build build; step functional functional "$@" ;;
  test)
    step typecheck typecheck
    step build build
    step unit unit
    step functional functional
    ;;
  *)
    echo "usage: desktop-run typecheck|build|unit|functional|test" >&2
    exit 64
    ;;
esac

echo ""
echo "=== desktop: summary ==="
printf '%s' "$summary"
exit "$failed"
