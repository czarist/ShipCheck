#!/bin/sh
# Entry of the desktop-test container (docs/testing.md layers 1, 3 and 6, desktop lane).
#
#   desktop-run typecheck | build | unit | functional | test | external
#
# /src is the lane folder, mounted read-only. The work happens on a private copy in /opt/desktop
# (which already holds node_modules from the image), so nothing is ever written to the host:
# no ownership problems on a CI runner whose uid differs from the container's.
# `test` runs every step to the end and reports each exit code (AGENTS.md, testing doctrine 2).
#
# `external` (task D2b, docker-compose.external.yml) runs on a read-only root file system: the copy
# goes to a memory-backed folder (/work/app) that links the image's node_modules, the app is built
# there, and scripts/external-check.mjs runs the real Electron under Xvfb against the backend named
# by SHIPCHECK_DESKTOP_BACKEND_URL. The container exits with the script's exit code (desktop/README.md).
set -u

IMAGE=/opt/desktop
WORK=$IMAGE
mode="${1:-test}"
if [ "$#" -gt 0 ]; then shift; fi
if [ "$mode" = external ]; then WORK="${SHIPCHECK_EXTERNAL_WORK:-/work/app}"; fi
failed=0
summary=""
last=0

prepare() {
  # The image is valid while the dependencies are the same: a version bump of package.json
  # (`make version`) is not a reason to rebuild it (scripts/image-sync.mjs).
  node /src/scripts/image-sync.mjs /src "$IMAGE" || return 2
  mkdir -p "$WORK" || return 2
  (cd /src && tar cf - --exclude=./node_modules --exclude=./dist --exclude=./dist-test \
    --exclude=./coverage --exclude=./test-results --exclude=./playwright-report \
    --exclude=./renderer --exclude=./build --exclude=./release .) | (cd "$WORK" && tar xf -) || return 2
  if [ "$WORK" != "$IMAGE" ]; then ln -sfn "$IMAGE/node_modules" "$WORK/node_modules" || return 2; fi
  if [ -f /frontend-build/index.html ]; then
    mkdir -p "$WORK/renderer" && cp -R /frontend-build/. "$WORK/renderer/" || return 2
    echo "renderer: copied the frontend production build"
  elif [ "$mode" = external ]; then
    echo "renderer: no frontend build mounted at /frontend-build: run 'make -C frontend build'"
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
  last=$code
  elapsed=$(($(date +%s) - start))
  summary="${summary}  ${name}: exit ${code} in ${elapsed}s
"
  if [ "$code" -ne 0 ]; then failed=1; fi
}

build_app() { node scripts/build.mjs; }
# Xvfb needs no network (-nolisten tcp); the script talks to the backend itself and to Electron
# through Playwright. The exit code of the script is the result of the run, so it is written to a
# file: xvfb-run replaces it with its own (5) when it cannot remove its temporary folder.
external_check() {
  rm -f external.exit
  xvfb-run -a --server-args="-screen 0 1280x1024x24 -nolisten tcp" \
    sh -c 'node scripts/external-check.mjs; echo $? > external.exit'
  xvfb_code=$?
  if [ -s external.exit ]; then return "$(cat external.exit)"; fi
  return "$xvfb_code"
}

typecheck() { ./node_modules/.bin/tsc -p tsconfig.json --noEmit; }
build() { node scripts/build.mjs && node scripts/build.mjs --test; }
# With arguments (file names, -t "name") only those tests run, without the coverage gate.
unit() {
  if [ "$#" -gt 0 ]; then ./node_modules/.bin/vitest run "$@"; return $?; fi
  ./node_modules/.bin/vitest run --coverage && node scripts/coverage-gate.mjs
}
functional() {
  xvfb-run -a --server-args="-screen 0 1280x1024x24 -nolisten tcp" \
    ./node_modules/.bin/playwright test "$@"
}

if [ "$mode" = external ]; then mkdir -p "${HOME:-/work/home}" || exit 2; fi
prepare || exit $?
cd "$WORK" || exit 2
final=""

case "$mode" in
  typecheck) step typecheck typecheck ;;
  build) step build build ;;
  unit) step unit unit "$@" ;;
  functional) step build build; step functional functional "$@" ;;
  test)
    step typecheck typecheck
    step build build
    step unit unit
    step functional functional
    ;;
  external)
    step build build_app
    if [ "$failed" -eq 0 ]; then
      step external external_check
    fi
    final=$last
    ;;
  *)
    echo "usage: desktop-run typecheck|build|unit|functional|test|external" >&2
    exit 64
    ;;
esac

echo ""
echo "=== desktop: summary ==="
printf '%s' "$summary"
# `external` exits with the code of the check itself: a build failure, or the key of the result.
exit "${final:-$failed}"
